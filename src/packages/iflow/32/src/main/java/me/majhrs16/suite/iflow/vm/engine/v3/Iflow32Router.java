package me.majhrs16.suite.iflow.vm.engine.v3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

import me.majhrs16.suite.api.channel.Channel;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.iflow.PolicyTarget;
import me.majhrs16.suite.api.iflow.RateLimiter;
import me.majhrs16.suite.api.iflow.RouteDecision;
import me.majhrs16.suite.api.iflow.RouteOutcome;
import me.majhrs16.suite.api.iflow.Router;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.api.spi.SyncBus;
import me.majhrs16.suite.iflow.config.Iflow32Config;
import me.majhrs16.suite.iflow.vm.execution.v3.CoreCountConfig;
import me.majhrs16.suite.iflow.vm.execution.v3.ExecutionQuantum;
import me.majhrs16.suite.iflow.vm.execution.v3.ExecutionReport;
import me.majhrs16.suite.iflow.vm.execution.v3.ExecutionStatus;
import me.majhrs16.suite.iflow.vm.execution.v3.MachineRuntime;
import me.majhrs16.suite.iflow.vm.execution.v3.WatchdogConfig;
import me.majhrs16.suite.iflow.vm.host.v3.HostAbi;
import me.majhrs16.suite.iflow.vm.host.v3.HostServiceException;
import me.majhrs16.suite.iflow.vm.host.v3.ProgramIdentity;
import me.majhrs16.suite.iflow.vm.host.v3.V3HostBridge;
import me.majhrs16.suite.iflow.vm.isa.v3.CsrFile;
import me.majhrs16.suite.iflow.vm.isa.v3.VirtualClock;
import me.majhrs16.suite.iflow.vm.memory.v3.HostMailbox;
import me.majhrs16.suite.iflow.vm.memory.v3.MachineMemory;
import me.majhrs16.suite.iflow.vm.rom.RomImage;
import me.majhrs16.suite.iflow.vm.rom.RomParser;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.iflow.vm.rom.RomProgram;

/**
 * Router of the {@code iflow-32} engine.
 *
 * <p>Loads one validated v4 ROM ({@code policy.flow}) and evaluates each
 * {@code (message × recipient)} pair on a real v3 machine. The ROM contains at
 * least two {@code PROGRAM} segments in TOC order: the userspace event bus
 * ({@code PIDENT 0}, no {@code HOST} capabilities) followed by one or more
 * routing policies ({@code PIDENT 1..0xFFFFFFFE}). The number of policies is
 * limited by the RAM and the page tables, not by a fixed cap. The host maps the
 * ROM, hands a {@code MIDENT} to the guest and lets each policy call {@code HOST}.
 * The guest returns at most one {@code ROUTE_DECISION}; a second decision is
 * rejected with {@code DECISION_CONFLICT}. The host applies the committed
 * journal and maps the ABI target to a {@link PolicyTarget}.</p>
 *
 * <p>Lifecycle of this slice: the guest kernel loads every program and, on the
 * first {@code BUS_WAIT}, starts each policy once so it registers its
 * subscriptions; after that it idles in {@code HALT}. Every message is published
 * through the host mailbox ({@code TYPE_MESSAGE} + IRQ 5); the kernel captures
 * the raw entry, wakes the bus, and the bus freezes a subscriber snapshot and
 * activates them in {@code (runlevel, reg_order)} order. Each policy reads the
 * message, optionally emits a decision and returns to the bus with
 * {@code USER_EXIT}; the frame is inherited between subscribers. The router
 * keeps one {@link MachineRuntime} and boots it once per reload. Distinct
 * messages are published under one serialized mailbox handshake but execute as
 * independent units: the guest bus freezes one snapshot per event, spawns a
 * worker context per free secondary core and the host runs every vCPU in
 * parallel. The same event remains strictly serialized by the bus and by the
 * per-policy busy flag.</p>
 *
 * <p>Failures never degrade to a default success. A faulted guest, an exhausted
 * watchdog, a malformed ROM or a policy without a decision produce
 * {@link PolicyTarget#REJECT} with an explicit reason. After a guest failure the
 * machine is not reused: every later route reports {@code RESTART_REQUIRED}
 * until {@link #reload()} succeeds.</p>
 */
public final class Iflow32Router implements Router, AutoCloseable {

    /** ROM file expected in the engine configuration directory. */
    public static final String POLICY_FILE = "policy.flow";

    /** RAM of the VM: the ADR-037 default of 64 MiB (sparse frames). */
    public static final int RAM_SIZE = 64 * 1024 * 1024;

    /**
     * First policy identity reserved by ADR-037 §6.2. {@code PIDENT 0} belongs
     * to the event bus and has no {@code HOST} access; policies use
     * {@code 1..0xFFFFFFFE}.
     */
    public static final int POLICY_PIDENT = 1;

    private static final int MAX_SLICES = 4_000;

    /**
     * Window used to coalesce concurrent route calls into one guest batch.
     * Without it, the first caller could drain the queue before the other
     * callers publish their units and distinct events would not overlap.
     */
    private static final long BATCH_WINDOW_NANOS = 2_000_000L;

    /**
     * One batch never exceeds the four event frames of the guest. The raw ring
     * holds more entries, but keeping the batch aligned with the worker slots
     * avoids publishing more events than the bus can admit before it parks.
     */
    private static final int MAX_BATCH = 4;

    /**
     * Small slice used only to advance core 0 until the mailbox ACK is visible.
     * It must not run a whole event: the remaining events of the batch are
     * published while the first workers are still pending.
     */
    private static final ExecutionQuantum ACK_QUANTUM =
            new ExecutionQuantum(1_024L, 5_000_000L);

    private static final int MAX_ACK_SLICES = 10_000;

    private final Path configDir;
    private final ConfigStorage configStorage;
    private final ChannelRegistry channels;
    private final PermissionChecker permissions;
    private final PluginLogger logger;
    private final RateLimiter rateLimiter = new RateLimiter();
    private final Object machineLock = new Object();
    private final ReentrantReadWriteLock lifecycleGate = new ReentrantReadWriteLock();
    private final ReentrantLock pumpLock = new ReentrantLock();
    private final Object pendingLock = new Object();
    private final Deque<PendingRoute> pending = new ArrayDeque<>();
    private final AtomicInteger nextMident = new AtomicInteger(1);

    private Supplier<SyncBus> syncBus = () -> null;

    private volatile RomImage rom;
    private Map<Integer, ProgramIdentity> identities = Map.of();
    private volatile String programSha256;
    private volatile String lastError = "policy.flow has not been loaded";
    private CoreCountConfig coreCount = CoreCountConfig.defaults();
    private WatchdogConfig watchdog = WatchdogConfig.defaults();

    private MachineRuntime runtime;
    private HostAbi host;
    private V3HostBridge bridge;
    private ExecutorService corePool;
    private boolean booted;
    private int boots;
    private volatile String machineFailure;
    private volatile boolean closed;

    public Iflow32Router(Path configDir,
                         ConfigStorage configStorage,
                         ChannelRegistry channels,
                         PermissionChecker permissions,
                         PluginLogger logger) {
        this.configDir = Objects.requireNonNull(configDir, "configDir")
                .toAbsolutePath().normalize();
        this.configStorage = Objects.requireNonNull(configStorage, "configStorage");
        this.channels = Objects.requireNonNull(channels, "channels");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        this.logger = Objects.requireNonNull(logger, "logger");
        load();
    }

    /**
     * Resolves the sync bus on every call. It must be configured before the
     * first message: the SYSINFO feature bits are fixed when the machine is
     * created.
     */
    public void syncBus(Supplier<SyncBus> supplier) {
        Objects.requireNonNull(supplier, "supplier");
        lifecycleGate.writeLock().lock();
        try {
            synchronized (machineLock) {
                if (runtime != null) {
                    throw new IllegalStateException(
                            "sync bus must be configured before the first message");
                }
                this.syncBus = supplier;
            }
        } finally {
            lifecycleGate.writeLock().unlock();
        }
    }

    /** @return {@code true} when a validated ROM is loaded and the VM can run. */
    public boolean isAvailable() {
        return rom != null && !closed;
    }

    /** @return last load/verification error, or an empty string when available. */
    public String lastError() {
        return lastError;
    }

    /** @return SHA-256 of the loaded ROM, or {@code null} when unavailable. */
    public String policySha256() {
        return programSha256;
    }

    /** @return times the guest kernel was booted since the last reload. */
    public int boots() {
        synchronized (machineLock) {
            return boots;
        }
    }

    /** Reloads {@code policy.flow} and discards the current machine. */
    public boolean reload() {
        lifecycleGate.writeLock().lock();
        try {
            synchronized (machineLock) {
                discardMachine();
                load();
                return rom != null;
            }
        } finally {
            lifecycleGate.writeLock().unlock();
        }
    }

    @Override
    public RouteOutcome route(Message message, Actor recipient) {
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(recipient, "recipient");
        Actor emitter = message.sender() == null ? Actor.unknown("console") : message.sender();
        String path = message.channel() == null || message.channel().isBlank()
                ? "chat" : message.channel();
        Channel channel = channels.resolve(path);

        lifecycleGate.readLock().lock();
        try {
            if (!recipient.equals(emitter) && !allowed(emitter, channel.sendPolicy())) {
                return outcome(PolicyTarget.REJECT,
                        "emitter lacks send permission on " + path, recipient, emitter, message);
            }
            if (!allowed(recipient, channel.receivePolicy())) {
                return outcome(PolicyTarget.DROP,
                        "recipient lacks receive permission on " + path, recipient, emitter, message);
            }
            if (closed) {
                return outcome(PolicyTarget.REJECT,
                        "iflow-32 is closed", recipient, emitter, message);
            }
            if (rom == null) {
                return outcome(PolicyTarget.REJECT,
                        "iflow-32 unavailable: " + lastError, recipient, emitter, message);
            }
            synchronized (machineLock) {
                if (machineFailure != null) {
                    return outcome(PolicyTarget.REJECT,
                            "iflow-32 requires restart: " + machineFailure,
                            recipient, emitter, message);
                }
            }

            PendingRoute request = new PendingRoute(message, emitter, recipient);
            synchronized (pendingLock) {
                pending.addLast(request);
                pendingLock.notifyAll();
            }
            pump();
            return await(request);
        } finally {
            lifecycleGate.readLock().unlock();
        }
    }

    /**
     * Serializes mailbox publishing and batches concurrent callers. The thread
     * that acquires {@code pumpLock} is the leader: it collects up to one frame
     * per worker slot, opens every unit, publishes each unit through the single
     * mailbox, runs all vCPUs in parallel and commits only after every core is
     * idle. Callers that arrive later are handled by the next iteration.
     */
    private void pump() {
        pumpLock.lock();
        try {
            while (true) {
                List<PendingRoute> batch = collectBatch();
                if (batch.isEmpty()) {
                    return;
                }
                processBatch(batch);
            }
        } finally {
            pumpLock.unlock();
        }
    }

    private List<PendingRoute> collectBatch() {
        synchronized (pendingLock) {
            PendingRoute first = pending.pollFirst();
            if (first == null) {
                return List.of();
            }
            List<PendingRoute> batch = new ArrayList<>(MAX_BATCH);
            batch.add(first);
            long deadline = System.nanoTime() + BATCH_WINDOW_NANOS;
            while (batch.size() < MAX_BATCH) {
                PendingRoute next = pending.pollFirst();
                if (next != null) {
                    batch.add(next);
                    continue;
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                try {
                    pendingLock.wait(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return batch;
        }
    }

    private void processBatch(List<PendingRoute> batch) {
        List<PendingRoute> prepared = new ArrayList<>(batch.size());
        try {
            synchronized (machineLock) {
                if (machineFailure != null) {
                    failAll(batch, "iflow-32 requires restart: " + machineFailure);
                    return;
                }
                ensureMachine();
            }
            if (!booted) {
                runUntilIdle();
                synchronized (machineLock) {
                    booted = true;
                    boots++;
                }
            }
            for (PendingRoute request : batch) {
                int mident = allocateMident();
                request.mident = mident;
                bridge.open(mident, request.message, request.emitter, request.recipient);
                host.beginExecution(mident);
                prepared.add(request);
            }
            for (PendingRoute request : prepared) {
                runtime.memory().mailbox().publish(HostMailbox.TYPE_MESSAGE, request.mident);
                awaitMailboxAck();
            }
            runUntilIdle();
            for (PendingRoute request : prepared) {
                commit(request);
            }
        } catch (RuntimeException failure) {
            String reason = message(failure);
            synchronized (machineLock) {
                machineFailure = reason;
                booted = false;
            }
            failBatch(batch, "iflow-32 requires restart: " + reason);
        }
    }

    private void awaitMailboxAck() {
        HostMailbox mailbox = runtime.memory().mailbox();
        for (int slice = 0; slice < MAX_ACK_SLICES; slice++) {
            if (!mailbox.pending()) {
                return;
            }
            ExecutionReport report = runtime.runCore(0, ACK_QUANTUM);
            checkReport(0, report);
            if (report.status() == ExecutionStatus.HALTED && mailbox.pending()) {
                throw new IllegalStateException("mailbox IRQ was not acknowledged");
            }
        }
        throw new IllegalStateException("mailbox IRQ was not acknowledged");
    }

    private ParallelRun runCoresOnce() {
        int cores = runtime.coreCount();
        if (cores == 1) {
            ExecutionReport report = runtime.runCore(0);
            checkReport(0, report);
            return new ParallelRun(report.steps(), runtime.core(0).cpu().halted());
        }
        ExecutorService pool = corePool;
        if (pool == null) {
            throw new IllegalStateException("vCPU pool is not available");
        }
        CyclicBarrier barrier = new CyclicBarrier(cores);
        List<Future<ExecutionReport>> futures = new ArrayList<>(cores);
        for (int core = 0; core < cores; core++) {
            final int coreId = core;
            futures.add(pool.submit(() -> {
                try {
                    barrier.await();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(
                            "COREID " + coreId + " was interrupted before its slice", failure);
                } catch (BrokenBarrierException failure) {
                    throw new IllegalStateException(
                            "COREID " + coreId + " could not start its slice", failure);
                }
                return runtime.runCore(coreId);
            }));
        }
        long steps = 0;
        boolean allHalted = true;
        for (int core = 0; core < cores; core++) {
            ExecutionReport report;
            try {
                report = futures.get(core).get();
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(
                        "interrupted while waiting for COREID " + core, failure);
            } catch (ExecutionException failure) {
                Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                throw new IllegalStateException(
                        "COREID " + core + " failed: " + message(cause), cause);
            }
            checkReport(core, report);
            steps += report.steps();
            if (!runtime.core(core).cpu().halted()) {
                allHalted = false;
            }
        }
        if (runtime.faulted()) {
            throw new IllegalStateException("guest faulted");
        }
        return new ParallelRun(steps, allHalted);
    }

    private void checkReport(int core, ExecutionReport report) {
        if (report.status() == ExecutionStatus.WATCHDOG) {
            throw new IllegalStateException("watchdog expired on COREID " + core);
        }
        if (runtime.core(core).faulted()) {
            throw new IllegalStateException("COREID " + core + " is FAULTED");
        }
    }

    private RouteOutcome await(PendingRoute request) {
        try {
            return request.result.join();
        } catch (CompletionException failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            return outcome(PolicyTarget.REJECT,
                    "iflow-32 internal error: " + message(cause),
                    request.recipient, request.emitter, request.message);
        }
    }

    private void commit(PendingRoute request) {
        int mident = request.mident;
        boolean journalCommitted = false;
        try {
            host.commitExecution(mident);
            journalCommitted = true;
            V3HostBridge.Decision decision = bridge.decision(mident).orElse(null);
            Message routed = bridge.message(mident).orElse(request.message);
            request.committed = true;
            request.result.complete(toOutcome(decision, routed, request));
        } catch (HostServiceException failure) {
            request.committed = true;
            request.result.complete(outcome(PolicyTarget.REJECT,
                    "iflow-32 internal error: " + message(failure),
                    request.recipient, request.emitter, request.message));
        } catch (RuntimeException failure) {
            request.committed = true;
            request.result.complete(outcome(PolicyTarget.REJECT,
                    "iflow-32 requires restart: " + message(failure),
                    request.recipient, request.emitter, request.message));
            throw failure;
        } finally {
            if (!journalCommitted && host.isExecutionOpen(mident)) {
                try {
                    host.abortExecution(mident);
                } catch (RuntimeException ignored) {
                    // The batch is already failing closed; keep the original cause.
                }
            }
            bridge.close(mident);
        }
    }

    private void failAll(List<PendingRoute> batch, String reason) {
        for (PendingRoute request : batch) {
            request.result.complete(outcome(PolicyTarget.REJECT, reason,
                    request.recipient, request.emitter, request.message));
        }
    }

    private void failBatch(List<PendingRoute> batch, String reason) {
        for (PendingRoute request : batch) {
            if (request.committed) {
                continue;
            }
            int mident = request.mident;
            if (mident != 0) {
                try {
                    if (host != null && host.isExecutionOpen(mident)) {
                        host.abortExecution(mident);
                    }
                } catch (RuntimeException ignored) {
                    // Keep the original failure.
                }
                try {
                    if (bridge != null) {
                        bridge.close(mident);
                    }
                } catch (RuntimeException ignored) {
                    // Keep the original failure.
                }
            }
            request.result.complete(outcome(PolicyTarget.REJECT, reason,
                    request.recipient, request.emitter, request.message));
        }
    }

    private int allocateMident() {
        while (true) {
            int current = nextMident.get();
            if (Integer.compareUnsigned(current, 0xFFFFFFFE) > 0) {
                throw new IllegalStateException("MIDENT space exhausted");
            }
            int next = current + 1;
            if (nextMident.compareAndSet(current, next)) {
                return current;
            }
        }
    }

    private static RouteOutcome toOutcome(V3HostBridge.Decision decision,
                                          Message routed,
                                          PendingRoute request) {
        if (decision == null) {
            return outcome(PolicyTarget.REJECT,
                    "iflow-32 policy produced no decision",
                    request.recipient, request.emitter, routed);
        }
        PolicyTarget target = switch (decision.target()) {
            case HostAbi.TARGET_DELIVER -> PolicyTarget.LOG;
            case HostAbi.TARGET_CANCEL_EVENT -> PolicyTarget.DROP;
            default -> PolicyTarget.REJECT;
        };
        String reason = decision.reason();
        if (reason == null || reason.isBlank()) {
            reason = decision.error();
        }
        if (reason == null || reason.isBlank()) {
            reason = "iflow-32 " + target.name().toLowerCase(java.util.Locale.ROOT);
        }
        return outcome(target, reason, request.recipient, request.emitter, routed);
    }

    private static final class PendingRoute {

        private final Message message;
        private final Actor emitter;
        private final Actor recipient;
        private final CompletableFuture<RouteOutcome> result = new CompletableFuture<>();
        private int mident;
        private boolean committed;

        private PendingRoute(Message message, Actor emitter, Actor recipient) {
            this.message = message;
            this.emitter = emitter;
            this.recipient = recipient;
        }
    }

    private record ParallelRun(long steps, boolean allHalted) {
    }

    @Override
    public boolean hasPermission(Actor actor, String permission) {
        return permissions.has(actor, permission);
    }

    @Override
    public boolean checkEmissionRateLimit(Message message) {
        Objects.requireNonNull(message, "message");
        String path = message.channel() == null || message.channel().isBlank()
                ? "chat" : message.channel();
        Channel channel = channels.resolve(path);
        Actor emitter = message.sender() == null ? Actor.unknown("console") : message.sender();
        if (channel.rateLimitPerSecond() > 0) {
            String key = path + "\u0000" + emitter.uuid();
            return rateLimiter.tryAcquire(key, channel.rateLimitPerSecond());
        }
        return true;
    }

    @Override
    public long nanosUntilNextRateLimitWindow(Message message) {
        Objects.requireNonNull(message, "message");
        String path = message.channel() == null || message.channel().isBlank()
                ? "chat" : message.channel();
        Channel channel = channels.resolve(path);
        if (channel.rateLimitPerSecond() > 0) {
            Actor emitter = message.sender() == null
                    ? Actor.unknown("console") : message.sender();
            return rateLimiter.nanosUntilNextWindow(path + "\u0000" + emitter.uuid());
        }
        return 0;
    }

    @Override
    public void close() {
        lifecycleGate.writeLock().lock();
        try {
            synchronized (machineLock) {
                if (closed) {
                    return;
                }
                closed = true;
                discardMachine();
                rom = null;
                lastError = "router is closed";
            }
        } finally {
            lifecycleGate.writeLock().unlock();
        }
        rateLimiter.close();
    }

    private void load() {
        try {
            Iflow32Config config = Iflow32Config.load(configStorage, logger::warn);
            this.coreCount = config.coreCount();
            this.watchdog = config.watchdog();
        } catch (RuntimeException failure) {
            unavailable("invalid configuration in " + configStorage.moduleId()
                    + "/config: " + message(failure));
            return;
        }
        Path file = configDir.resolve(POLICY_FILE);
        if (!Files.isRegularFile(file)) {
            unavailable("missing " + POLICY_FILE + " in " + configDir);
            return;
        }
        try {
            RomImage image = RomParser.parse(Files.readAllBytes(file));
            int programs = image.programs().size();
            if (programs < 2) {
                unavailable("policy.flow must contain at least two PROGRAM "
                        + "segments (bus, policies); found " + programs);
                return;
            }
            RomProgram bus = image.programs().get(0);
            if (!bus.capabilities().isEmpty()) {
                unavailable("the first PROGRAM is the event bus and must declare "
                        + "no capabilities; found " + bus.capabilities());
                return;
            }
            String sha = sha256(image.bytes());
            Map<Integer, ProgramIdentity> loaded = new LinkedHashMap<>();
            for (int index = 1; index < programs; index++) {
                RomProgram policy = image.programs().get(index);
                if (policy.capabilities().isEmpty()) {
                    unavailable("PROGRAM " + index + " (policy " + index
                            + ") must declare at least one capability");
                    return;
                }
                loaded.put(index,
                        new ProgramIdentity(sha, Set.copyOf(policy.capabilities())));
            }
            this.rom = image;
            this.identities = Map.copyOf(loaded);
            this.programSha256 = sha;
            this.lastError = "";
            logger.info("iFlow-32 bus+{} policies loaded: {} (sha256 {})",
                    programs - 1, file, this.programSha256);
        } catch (IOException | RuntimeException failure) {
            unavailable("invalid " + POLICY_FILE + " in " + configDir + ": "
                    + message(failure));
        }
    }

    private void ensureMachine() {
        if (runtime != null) {
            return;
        }
        if (rom == null) {
            throw new IllegalStateException("iflow-32 is unavailable: " + lastError);
        }
        VirtualClock clock = new VirtualClock();
        MachineMemory memory = MachineMemory.fromRom(new CsrFile(0), rom, RAM_SIZE,
                clock, syncBus.get() != null, coreCount.coreCount());
        this.bridge = new V3HostBridge(channels, permissions, syncBus, identities);
        this.host = new HostAbi(bridge);
        HostAbi abi = this.host;
        this.runtime = new MachineRuntime(memory, clock, rom.header().resetVector(),
                ExecutionQuantum.defaults(), watchdog, ignored -> abi, System::nanoTime);
        AtomicInteger index = new AtomicInteger();
        int cores = coreCount.coreCount();
        this.corePool = Executors.newFixedThreadPool(cores, runnable -> {
            Thread thread = new Thread(runnable, "iflow-32-vcpu-" + index.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
        this.booted = false;
        this.machineFailure = null;
    }

    /**
     * Runs every core until all of them are idle in {@code HALT} and the round
     * attempted no instruction. A pending mailbox IRQ wakes the halted core
     * inside {@code runCore}, so halted cores are executed instead of skipped;
     * the zero-step round closes the IPI race where a worker finishes after core
     * 0 already halted in the same round.
     */
    private void runUntilIdle() {
        for (int round = 0; round < MAX_SLICES; round++) {
            ParallelRun run = runCoresOnce();
            if (run.steps() == 0 && run.allHalted()
                    && !runtime.memory().mailbox().pending()) {
                return;
            }
        }
        throw new IllegalStateException(
                "guest did not become idle within " + MAX_SLICES + " rounds");
    }

    private void discardMachine() {
        shutdownCorePool();
        runtime = null;
        host = null;
        bridge = null;
        booted = false;
        boots = 0;
        machineFailure = null;
    }

    private void shutdownCorePool() {
        ExecutorService pool = corePool;
        corePool = null;
        if (pool == null) {
            return;
        }
        pool.shutdownNow();
        try {
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                logger.warn("iFlow-32 vCPU pool did not stop in time");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        }
    }

    private void unavailable(String reason) {
        rom = null;
        identities = Map.of();
        programSha256 = null;
        lastError = reason;
        logger.warn("iFlow-32 unavailable: {}", reason);
    }

    private boolean allowed(Actor actor, String permission) {
        return permission == null || permission.isBlank()
                || permissions.has(actor, permission);
    }

    private static RouteOutcome outcome(PolicyTarget target, String reason,
                                        Actor recipient, Actor emitter, Message message) {
        return RouteOutcome.of(new RouteDecision(
                target, reason == null ? "" : reason, 0, recipient, emitter), message);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 not available", failure);
        }
    }

    private static String message(Throwable failure) {
        String text = failure.getMessage();
        return text == null || text.isBlank()
                ? failure.getClass().getSimpleName() : text;
    }
}
