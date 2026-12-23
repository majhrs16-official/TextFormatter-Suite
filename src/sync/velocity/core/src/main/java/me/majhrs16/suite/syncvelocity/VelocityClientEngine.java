package me.majhrs16.suite.syncvelocity;

import me.majhrs16.suite.api.message.Direction;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageOrigin;
import me.majhrs16.suite.api.pipeline.DeliverySummary;
import me.majhrs16.suite.api.pipeline.OutputPlan;
import me.majhrs16.suite.api.pipeline.OutputOutcome;
import me.majhrs16.suite.api.pipeline.PipelineStatus;
import me.majhrs16.suite.api.security.Secret;
import me.majhrs16.suite.api.spi.DispatchOutcome;
import me.majhrs16.suite.api.spi.MessageDispatch;
import me.majhrs16.suite.api.spi.SuiteLogger;
import me.majhrs16.suite.api.spi.SyncListener;
import me.majhrs16.suite.api.spi.SyncConnector;
import me.majhrs16.suite.api.sync.SyncResult;
import me.majhrs16.suite.api.velocity.VelocityBackendTransport;
import me.majhrs16.suite.api.velocity.VelocityWorldDirectory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Backend role engine published as the {@code velocity} sink.
 *
 * <p>Registers one session with the Velocity proxy, publishes the loaded world
 * catalog, routes outbound messages through a bounded sender queue, receives
 * {@code DELIVER} frames and dispatches them through the normal pipeline with
 * recovered origin, and acknowledges only real local success. All failure
 * paths are explicit and observable.</p>
 */
public final class VelocityClientEngine implements SyncConnector, AutoCloseable {

    public enum LifecycleState {
        NEW,
        PENDING_CARRIER,
        REGISTERING,
        REGISTERED,
        DOWN
    }

    private static final SuiteLogger SILENT = new SuiteLogger() {
        @Override public void info(String message, Object... args) { }
        @Override public void warn(String message, Object... args) { }
        @Override public void error(String message, Object... args) { }
        @Override public void error(String message, Throwable throwable) { }
        @Override public void debug(String message, Object... args) { }
    };

    private record EncodedFrame(byte[] bytes, UUID envelopeId, UUID sessionId,
                                UUID resultId) {
    }

    private static final class PendingRoute {
        final UUID messageId;
        final byte[] payload;
        final VelocityRetryTracker retry;
        boolean terminal;
        ScheduledFuture<?> timer;

        PendingRoute(UUID messageId, byte[] payload, VelocityRetryTracker retry) {
            this.messageId = messageId;
            this.payload = payload;
            this.retry = retry;
        }
    }

    private static final class DeliveryState {
        final VelocityKeys.BackendDedupKey key;
        final VelocityEnvelopes.Deliver deliver;
        final List<UUID> waiters = new ArrayList<>();
        UUID firstEnvelopeId;
        boolean completed;
        boolean ack;
        VelocityEnvelopes.Counts counts;
        VelocityErrorCode code;
        String detail;

        DeliveryState(VelocityKeys.BackendDedupKey key,
                      VelocityEnvelopes.Deliver deliver) {
            this.key = key;
            this.deliver = deliver;
        }
    }

    private record DedupResult(UUID resultId, UUID messageId, String target,
                               String world, String outcome,
                               VelocityErrorCode code) {
    }

    private final VelocityBackendTransport transport;
    private final VelocityWorldDirectory worldDirectory;
    private final MessageDispatch dispatch;
    private final VelocityClientConfig config;
    private final SuiteLogger logger;
    private final LongSupplier clock;
    private final Supplier<Set<String>> localBackends;
    private final VelocityMetrics metrics = new VelocityMetrics();
    private final UUID sessionId = UUID.randomUUID();
    private final VelocityFrameCodec codec;
    private final VelocityDedupStore<VelocityKeys.BackendDedupKey, DeliveryState>
        deliveryDedup;
    private final VelocityDedupStore<UUID, DedupResult> resultDedup;

    private final ThreadPoolExecutor inbound;
    private final ThreadPoolExecutor outbound;
    private final ThreadPoolExecutor deliveries;
    private final ScheduledThreadPoolExecutor scheduler;

    private final Map<UUID, PendingRoute> routesByMessage = new LinkedHashMap<>();
    private final Map<UUID, PendingRoute> routeAttempts = new LinkedHashMap<>();

    private volatile LifecycleState state = LifecycleState.NEW;
    private volatile boolean closed;
    private long lifecycleEpoch;
    private String assignedServer;
    private long revision = 1L;
    private List<String> currentWorlds = List.of();
    private VelocityRetryTracker registrationRetry;
    private ScheduledFuture<?> registrationTimer;
    private ScheduledFuture<?> carrierTimer;
    private AutoCloseable worldSubscription;
    private boolean transportStarted;
    private boolean everStarted;
    private SyncListener listener;

    public VelocityClientEngine(VelocityBackendTransport transport,
                                VelocityWorldDirectory worldDirectory,
                                MessageDispatch dispatch,
                                VelocityClientConfig config,
                                Secret secret,
                                LongSupplier clock,
                                SuiteLogger logger,
                                Supplier<Set<String>> localBackends) {
        this.transport = Objects.requireNonNull(transport, "transport");
        this.worldDirectory = Objects.requireNonNull(worldDirectory, "worldDirectory");
        this.dispatch = Objects.requireNonNull(dispatch, "dispatch");
        this.config = Objects.requireNonNull(config, "config");
        this.logger = logger == null ? SILENT : logger;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.localBackends = Objects.requireNonNull(localBackends, "localBackends");
        Objects.requireNonNull(secret, "secret");
        long skewMillis = config.security().clockSkew().toMillis();
        this.codec = new VelocityFrameCodec(secret, skewMillis, new ReplayGuard(
            Math.max(4096, config.inboundCapacity() * 4)), clock);
        this.deliveryDedup = new VelocityDedupStore<>(config.dedupMaxEntries(),
            config.dedupWindow().toMillis(), clock);
        this.resultDedup = new VelocityDedupStore<>(config.resultsMaxEntries(),
            config.resultsWindow().toMillis(), clock);
        this.inbound = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(config.inboundCapacity()),
            namedFactory("velocity-client-inbound"),
            new ThreadPoolExecutor.AbortPolicy());
        this.outbound = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(config.outboundCapacity()),
            namedFactory("velocity-client-outbound"),
            new ThreadPoolExecutor.AbortPolicy());
        this.deliveries = new ThreadPoolExecutor(
            config.deliveryWorkers(), config.deliveryWorkers(),
            0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(config.deliveryCapacity()),
            namedFactory("velocity-client-delivery"),
            new ThreadPoolExecutor.AbortPolicy());
        this.scheduler = new ScheduledThreadPoolExecutor(1,
            namedFactory("velocity-client-scheduler"));
        this.scheduler.setRemoveOnCancelPolicy(true);
        this.scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    private static ThreadFactory namedFactory(String prefix) {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + "-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    public VelocityMetrics metrics() {
        return metrics;
    }

    public LifecycleState state() {
        return state;
    }

    public synchronized String assignedServer() {
        return assignedServer;
    }

    // ------------------------------------------------------------------
    // SyncConnector contract
    // ------------------------------------------------------------------

    @Override
    public String name() {
        return "velocity";
    }

    @Override
    public DeliverySemantics deliverySemantics() {
        return DeliverySemantics.AT_LEAST_ONCE;
    }

    @Override
    public Ordering ordering() {
        return Ordering.NONE;
    }

    @Override
    public boolean localDelivery() {
        return false;
    }

    @Override
    public void setListener(SyncListener listener) {
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    @Override
    public synchronized void start() throws Exception {
        if (closed) {
            throw new IOException("velocity client engine is closed");
        }
        if (state != LifecycleState.NEW && state != LifecycleState.DOWN) {
            return;
        }
        lifecycleEpoch++;
        assignedServer = null;
        registrationRetry = null;
        cancel(registrationTimer);
        registrationTimer = null;
        cancel(carrierTimer);
        carrierTimer = null;
        routesByMessage.clear();
        routeAttempts.clear();
        deliveryDedup.close();
        resultDedup.close();
        // Restart after stop reuses the same session identity and announces a
        // fresh authoritative catalog revision, never a stale previous state.
        if (everStarted) {
            if (revision == Long.MAX_VALUE) {
                throw new IOException("velocity catalog revision exhausted");
            }
            revision++;
        }
        if (state == LifecycleState.DOWN && worldSubscription != null) {
            closeSubscription();
        }
        if (transportStarted) {
            try {
                transport.close();
            } catch (RuntimeException failure) {
                logger.warn("velocity client transport close during restart failed: {0}",
                    failure.getClass().getSimpleName());
            }
            transportStarted = false;
        }
        Set<String> initial;
        try {
            initial = snapshotWorlds();
        } catch (RuntimeException failure) {
            throw new IOException("cannot read velocity world directory: "
                + failure.getClass().getSimpleName(), failure);
        }
        currentWorlds = sorted(initial);
        try {
            worldSubscription = worldDirectory.subscribe(this::onWorldsChanged);
        } catch (RuntimeException failure) {
            transportStarted = false;
            throw new IOException("cannot subscribe to world directory: "
                + failure.getClass().getSimpleName(), failure);
        }
        try {
            transport.start(this::onRawFrame);
            transportStarted = true;
        } catch (RuntimeException failure) {
            closeSubscription();
            throw new IOException("cannot start velocity backend transport: "
                + failure.getClass().getSimpleName(), failure);
        }
        everStarted = true;
        state = LifecycleState.PENDING_CARRIER;
        metrics.increment("lifecycle.started");
        scheduleRegistrationPump();
    }

    @Override
    public synchronized void stop() {
        if (closed) {
            return;
        }
        lifecycleEpoch++;
        state = LifecycleState.DOWN;
        assignedServer = null;
        cancel(registrationTimer);
        registrationTimer = null;
        cancel(carrierTimer);
        carrierTimer = null;
        registrationRetry = null;
        for (PendingRoute route : new ArrayList<>(routesByMessage.values())) {
            stopRoute(route, false);
        }
        routesByMessage.clear();
        routeAttempts.clear();
        if (worldSubscription != null) {
            closeSubscription();
        }
        deliveryDedup.close();
        resultDedup.close();
        if (transportStarted) {
            try {
                transport.close();
            } catch (RuntimeException failure) {
                logger.warn("velocity client transport close failed: {0}",
                    failure.getClass().getSimpleName());
            }
            transportStarted = false;
        }
        metrics.increment("lifecycle.stopped");
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            stop();
            closed = true;
        }
        inbound.shutdownNow();
        outbound.shutdownNow();
        deliveries.shutdownNow();
        scheduler.shutdownNow();
        deliveryDedup.close();
        resultDedup.close();
        codec.clearReplayCache();
        codec.close();
        try {
            inbound.awaitTermination(2, TimeUnit.SECONDS);
            outbound.awaitTermination(2, TimeUnit.SECONDS);
            deliveries.awaitTermination(2, TimeUnit.SECONDS);
            scheduler.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public synchronized void send(Message message) throws Exception {
        if (closed) {
            throw new IOException("velocity sink is closed");
        }
        if (message == null) {
            throw new IOException("velocity route requires a message");
        }
        if (state != LifecycleState.REGISTERED) {
            throw new IOException("velocity sink is not registered (" + state + ")");
        }
        if (!transport.hasCarrier()) {
            metrics.increment("send.no_carrier");
            throw new IOException("velocity transport has no carrier");
        }
        if (routesByMessage.containsKey(message.id())) {
            throw new IOException("velocity route already pending for message "
                + message.id());
        }
        VelocityEnvelopes.Route route = new VelocityEnvelopes.Route(
            message.id(), message.channel(), message.type().name(), message);
        byte[] payload;
        try {
            payload = VelocityEnvelopes.encode(route);
        } catch (VelocityPayloadException invalid) {
            metrics.increment("route.encode_failed");
            metrics.increment("error." + invalid.code().name());
            throw new IOException("velocity route rejected: " + invalid.code(), invalid);
        }
        PendingRoute pending = new PendingRoute(message.id(), payload,
            new VelocityRetryTracker(config.retry(), false));
        routesByMessage.put(message.id(), pending);
        EncodedFrame frame = frame(VelocityFrameType.ROUTE, true, payload);
        if (frame == null) {
            routesByMessage.remove(message.id(), pending);
            throw new IOException("velocity frame encoding failed");
        }
        routeAttempts.put(frame.envelopeId(), pending);
        CompletableFuture<VelocityBackendTransport.SendStatus> sent =
            transmit(frame.bytes(), VelocityFrameType.ROUTE);
        if (sent == null) {
            routesByMessage.remove(message.id(), pending);
            routeAttempts.values().removeIf(value -> value == pending);
            metrics.increment("send.queue_full");
            throw new IOException("velocity outbound queue full");
        }
        VelocityBackendTransport.SendStatus status;
        try {
            status = sent.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            routesByMessage.remove(message.id(), pending);
            routeAttempts.values().removeIf(value -> value == pending);
            throw new IOException("velocity send interrupted", interrupted);
        } catch (TimeoutException timeout) {
            routesByMessage.remove(message.id(), pending);
            routeAttempts.values().removeIf(value -> value == pending);
            metrics.increment("send.timeout");
            throw new IOException("velocity send timed out", timeout);
        } catch (ExecutionException failure) {
            routesByMessage.remove(message.id(), pending);
            routeAttempts.values().removeIf(value -> value == pending);
            metrics.increment("send.failed");
            throw new IOException("velocity send failed", failure.getCause());
        }
        if (status != VelocityBackendTransport.SendStatus.OK) {
            routesByMessage.remove(message.id(), pending);
            routeAttempts.values().removeIf(value -> value == pending);
            metrics.increment("send." + status.name());
            throw new IOException("velocity transport rejected frame: " + status);
        }
        long now = clock.getAsLong();
        pending.retry.onAttempt(now, 0.5);
        metrics.increment("route.sent");
        scheduleRouteTimer(pending, now);
    }

    // ------------------------------------------------------------------
    // World directory and callbacks
    // ------------------------------------------------------------------

    private Set<String> snapshotWorlds() {
        Set<String> snapshot = worldDirectory.loadedWorlds();
        if (snapshot == null) {
            throw new IllegalStateException("world directory returned a null snapshot");
        }
        return snapshot;
    }

    private static List<String> sorted(Set<String> worlds) {
        return List.copyOf(new TreeSet<>(worlds));
    }

    private void onWorldsChanged(Set<String> snapshot) {
        if (closed || snapshot == null) {
            metrics.increment("world.snapshot.invalid");
            return;
        }
        Set<String> copy = Set.copyOf(snapshot);
        long epoch = lifecycleEpoch;
        submitInbound(() -> processWorldsChanged(epoch, copy), false);
    }

    private synchronized void processWorldsChanged(long epoch, Set<String> snapshot) {
        if (closed || epoch != lifecycleEpoch || state == LifecycleState.DOWN
                || state == LifecycleState.NEW) {
            return;
        }
        List<String> next = sorted(snapshot);
        if (next.equals(currentWorlds)) {
            return;
        }
        currentWorlds = next;
        if (revision == Long.MAX_VALUE) {
            markDown("revision exhausted");
            return;
        }
        revision++;
        metrics.increment("world.catalog_changed");
        if (state == LifecycleState.REGISTERED) {
            sendWorldCatalog();
        }
    }

    private void closeSubscription() {
        AutoCloseable handle = worldSubscription;
        worldSubscription = null;
        if (handle != null) {
            try {
                handle.close();
            } catch (Exception failure) {
                logger.warn("velocity world subscription close failed: {0}",
                    failure.getClass().getSimpleName());
            }
        }
    }

    // ------------------------------------------------------------------
    // Registration state machine
    // ------------------------------------------------------------------

    private void scheduleRegistrationPump() {
        if (closed || state != LifecycleState.PENDING_CARRIER) {
            return;
        }
        long delay = Math.max(1L, Math.min(250L, config.retry().initialDelayMillis()));
        cancel(carrierTimer);
        try {
            carrierTimer = scheduler.schedule(() -> {
                synchronized (VelocityClientEngine.this) {
                    carrierTimer = null;
                    pumpRegistration();
                }
            }, delay, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException stopped) {
            // Terminal shutdown.
        }
    }

    private void pumpRegistration() {
        if (closed || state != LifecycleState.PENDING_CARRIER) {
            return;
        }
        if (!transport.hasCarrier()) {
            metrics.increment("register.waiting_carrier");
            scheduleRegistrationPump();
            return;
        }
        state = LifecycleState.REGISTERING;
        registrationRetry = new VelocityRetryTracker(config.retry(), false);
        sendRegisterAttempt();
    }

    private void sendRegisterAttempt() {
        if (closed || state != LifecycleState.REGISTERING) {
            return;
        }
        if (!transport.hasCarrier()) {
            beginPendingCarrier();
            return;
        }
        byte[] payload;
        try {
            VelocityEnvelopes.Register register = new VelocityEnvelopes.Register(
                sessionId, config.protocolMinVersion(), config.protocolMaxVersion(),
                revision, currentWorlds, "v1");
            payload = VelocityEnvelopes.encode(register);
        } catch (VelocityPayloadException invalid) {
            metrics.increment("register.failed_payload");
            markDown("invalid register payload");
            return;
        }
        EncodedFrame frame = frame(VelocityFrameType.REGISTER, true, payload);
        if (frame == null) {
            markDown("frame encoding failed");
            return;
        }
        long now = clock.getAsLong();
        if (registrationRetry == null) {
            registrationRetry = new VelocityRetryTracker(config.retry(), false);
        }
        registrationRetry.onAttempt(now, 0.5);
        metrics.increment("register.attempt");
        long epoch = lifecycleEpoch;
        CompletableFuture<VelocityBackendTransport.SendStatus> future =
            transmit(frame.bytes(), VelocityFrameType.REGISTER);
        if (future == null) {
            metrics.increment("register.queue_full");
        } else {
            future.whenComplete((status, error) -> {
                if (status == VelocityBackendTransport.SendStatus.NO_CARRIER
                        || status == VelocityBackendTransport.SendStatus.TOO_LARGE
                        || error != null) {
                    submitInbound(() -> onRegisterSendFailure(epoch, status, error), false);
                }
            });
        }
        scheduleRegisterTimer(now);
    }

    private void onRegisterSendFailure(
            long epoch, VelocityBackendTransport.SendStatus status, Throwable error) {
        synchronized (this) {
            if (closed || epoch != lifecycleEpoch
                    || state != LifecycleState.REGISTERING) {
                return;
            }
            if (error != null || status == VelocityBackendTransport.SendStatus.NO_CARRIER) {
                metrics.increment("register.no_carrier");
                beginPendingCarrier();
            } else if (status == VelocityBackendTransport.SendStatus.TOO_LARGE) {
                metrics.increment("register.too_large");
                markDown("register frame too large");
            }
        }
    }

    private void beginPendingCarrier() {
        cancel(registrationTimer);
        registrationTimer = null;
        registrationRetry = null;
        state = LifecycleState.PENDING_CARRIER;
        scheduleRegistrationPump();
    }

    private void scheduleRegisterTimer(long now) {
        cancel(registrationTimer);
        if (closed || state != LifecycleState.REGISTERING
                || registrationRetry == null) {
            return;
        }
        long windowEnd = saturatedAdd(registrationRetry.startedAt(),
            config.retry().windowMillis());
        if (now >= windowEnd || registrationRetry.timedOut(now)) {
            registrationTimeout();
            return;
        }
        boolean attemptLeft = registrationRetry.hasAttemptLeft(now);
        long next = attemptLeft ? registrationRetry.nextAttemptAt() : windowEnd;
        long wake = Math.min(next, windowEnd);
        long delay = Math.max(1L, wake - now);
        registrationTimer = scheduler.schedule(() -> {
            synchronized (VelocityClientEngine.this) {
                onRegisterTimer();
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    private void onRegisterTimer() {
        if (closed || state != LifecycleState.REGISTERING
                || registrationRetry == null) {
            return;
        }
        long now = clock.getAsLong();
        long windowEnd = saturatedAdd(registrationRetry.startedAt(),
            config.retry().windowMillis());
        if (now >= windowEnd || registrationRetry.timedOut(now)) {
            registrationTimeout();
            return;
        }
        if (registrationRetry.hasAttemptLeft(now)
                && now >= registrationRetry.nextAttemptAt()) {
            metrics.increment("retry.register");
            sendRegisterAttempt();
        } else {
            scheduleRegisterTimer(now);
        }
    }

    private void registrationTimeout() {
        cancel(registrationTimer);
        registrationTimer = null;
        registrationRetry = null;
        markDown("registration timeout");
    }

    private void markDown(String reason) {
        lifecycleEpoch++;
        state = LifecycleState.DOWN;
        assignedServer = null;
        cancel(registrationTimer);
        registrationTimer = null;
        cancel(carrierTimer);
        carrierTimer = null;
        registrationRetry = null;
        metrics.increment("lifecycle.down");
        logger.warn("velocity sink DOWN: {0}", reason);
        for (PendingRoute route : new ArrayList<>(routesByMessage.values())) {
            stopRoute(route, false);
        }
        routesByMessage.clear();
        routeAttempts.clear();
        deliveryDedup.close();
        resultDedup.close();
    }

    private void sendWorldCatalog() {
        if (closed || state != LifecycleState.REGISTERED) {
            return;
        }
        try {
            VelocityEnvelopes.WorldCatalog catalog = new VelocityEnvelopes.WorldCatalog(
                sessionId, revision, currentWorlds);
            byte[] payload = VelocityEnvelopes.encode(catalog);
            EncodedFrame frame = frame(VelocityFrameType.WORLD_CATALOG, true, payload);
            if (frame == null) {
                metrics.increment("catalog.encode_failed");
                return;
            }
            if (transmit(frame.bytes(), VelocityFrameType.WORLD_CATALOG) == null) {
                metrics.increment("catalog.queue_full");
            } else {
                metrics.increment("catalog.sent");
            }
        } catch (VelocityPayloadException invalid) {
            metrics.increment("catalog.invalid");
            metrics.increment("error." + invalid.code().name());
        }
    }

    // ------------------------------------------------------------------
    // Inbound frame dispatch
    // ------------------------------------------------------------------

    private void onRawFrame(byte[] raw) {
        if (closed || raw == null) {
            return;
        }
        byte[] copy = raw.clone();
        submitInbound(() -> processFrame(copy), true);
    }

    private void submitInbound(Runnable task, boolean frame) {
        try {
            inbound.execute(task);
        } catch (RejectedExecutionException full) {
            metrics.increment(frame ? "queue.full.inbound.frames" : "queue.full.inbound.events");
            if (frame) {
                metrics.increment("frames.dropped.queue_full");
            }
        }
    }

    private synchronized void processFrame(byte[] raw) {
        if (closed) {
            return;
        }
        VelocityFrameCodec.DecodeResult decoded = codec.decode(raw);
        if (decoded instanceof VelocityFrameCodec.Drop) {
            metrics.increment("frames.drop");
            return;
        }
        if (decoded instanceof VelocityFrameCodec.Error error) {
            metrics.increment("frames.invalid");
            metrics.increment("error." + error.code().name());
            return;
        }
        VelocityFrame frame = ((VelocityFrameCodec.Decoded) decoded).frame();
        metrics.increment("frames.recv");
        metrics.increment("frames.recv." + frame.type().name());
        VelocityEnvelopes.Envelope envelope;
        try {
            envelope = VelocityEnvelopes.decode(frame.type(), frame.payload());
        } catch (VelocityPayloadException invalid) {
            metrics.increment("payload.invalid");
            metrics.increment("error." + invalid.code().name());
            sendNackResponse(frame.envelopeId(), stageFor(frame.type()),
                invalid.code(), null, null, invalid.code().name());
            return;
        }
        if (envelope instanceof VelocityEnvelopes.RegisterAck ack) {
            handleRegisterAck(ack);
        } else if (envelope instanceof VelocityEnvelopes.WorldQuery query) {
            handleWorldQuery(frame, query);
        } else if (envelope instanceof VelocityEnvelopes.Deliver deliver) {
            handleDeliver(frame, deliver);
        } else if (envelope instanceof VelocityEnvelopes.Ack ack) {
            if (!"route".equals(ack.stage())) {
                metrics.increment("ack.unexpected." + ack.stage());
            } else {
                handleRouteAckOrNack(frame, ack.replyTo(), "ack", null);
            }
        } else if (envelope instanceof VelocityEnvelopes.Nack nack) {
            handleNack(frame, nack);
        } else if (envelope instanceof VelocityEnvelopes.Result result) {
            handleResult(frame, result);
        } else if (envelope instanceof VelocityEnvelopes.ResultAck) {
            metrics.increment("result_ack.unexpected");
        } else {
            metrics.increment("frame.unexpected." + frame.type().name());
            sendNackResponse(frame.envelopeId(), stageFor(frame.type()),
                VelocityErrorCode.INVALID_FRAME, null, null, "unexpected frame direction");
        }
    }

    private void handleNack(VelocityFrame frame, VelocityEnvelopes.Nack nack) {
        switch (nack.stage()) {
            case "route" -> handleRouteAckOrNack(frame, nack.replyTo(), "nack", nack.code());
            case "register" -> {
                metrics.increment("nack.register");
                metrics.increment("nack.register." + nack.code().name());
                markDown("register rejected: " + nack.code().name());
            }
            case "catalog" -> {
                metrics.increment("nack.catalog");
                metrics.increment("nack.catalog." + nack.code().name());
                markDown("catalog rejected: " + nack.code().name());
            }
            case "query" -> {
                metrics.increment("nack.query");
                metrics.increment("nack.query." + nack.code().name());
            }
            default -> metrics.increment("nack.unexpected." + nack.stage());
        }
    }

    private static VelocityEnvelopes.Stage stageFor(VelocityFrameType type) {
        if (type == null) {
            return VelocityEnvelopes.Stage.ROUTE;
        }
        return switch (type) {
            case REGISTER, REGISTER_ACK -> VelocityEnvelopes.Stage.REGISTER;
            case WORLD_CATALOG -> VelocityEnvelopes.Stage.CATALOG;
            case WORLD_QUERY, WORLD_REPORT -> VelocityEnvelopes.Stage.QUERY;
            case DELIVER, ACK, NACK -> VelocityEnvelopes.Stage.DELIVERY;
            case ROUTE, RESULT, RESULT_ACK -> VelocityEnvelopes.Stage.ROUTE;
        };
    }

    private void handleRegisterAck(VelocityEnvelopes.RegisterAck ack) {
        if (!sessionId.equals(ack.sessionId())) {
            metrics.increment("register.ack_stale_session");
            return;
        }
        if (state == LifecycleState.REGISTERED) {
            metrics.increment("register.ack_duplicate");
            return;
        }
        if (state != LifecycleState.REGISTERING) {
            metrics.increment("register.ack_unexpected");
            return;
        }
        cancel(registrationTimer);
        registrationTimer = null;
        registrationRetry = null;
        assignedServer = ack.server();
        state = LifecycleState.REGISTERED;
        metrics.increment("register.ack");
        logger.debug("velocity sink registered server={0}", assignedServer);
        sendWorldCatalog();
    }

    private void handleWorldQuery(VelocityFrame frame, VelocityEnvelopes.WorldQuery query) {
        if (state != LifecycleState.REGISTERED || assignedServer == null) {
            VelocityErrorCode code = state == LifecycleState.DOWN
                ? VelocityErrorCode.CLIENT_DISCONNECTED : VelocityErrorCode.NOT_REGISTERED;
            sendNackResponse(frame.envelopeId(), VelocityEnvelopes.Stage.QUERY,
                code, assignedServer, query.world(), code.name());
            return;
        }
        Set<String> loaded;
        try {
            loaded = snapshotWorlds();
        } catch (RuntimeException failure) {
            metrics.increment("world.report.directory_failed");
            sendNackResponse(frame.envelopeId(), VelocityEnvelopes.Stage.QUERY,
                VelocityErrorCode.INTERNAL_ERROR, assignedServer, query.world(),
                "world directory unavailable");
            return;
        }
        boolean contains = loaded.contains(query.world());
        try {
            VelocityEnvelopes.WorldReport report = new VelocityEnvelopes.WorldReport(
                frame.envelopeId(), query.world(), contains, revision);
            byte[] payload = VelocityEnvelopes.encode(report);
            EncodedFrame response = frame(VelocityFrameType.WORLD_REPORT, false, payload);
            if (response == null || transmit(response.bytes(),
                    VelocityFrameType.WORLD_REPORT) == null) {
                metrics.increment("world.report.queue_full");
            } else {
                metrics.increment("world.report.sent");
            }
        } catch (VelocityPayloadException invalid) {
            metrics.increment("world.report.encode_failed");
        }
    }

    // ------------------------------------------------------------------
    // DELIVER, multi-world dedup and local dispatch validation
    // ------------------------------------------------------------------

    private void handleDeliver(VelocityFrame frame, VelocityEnvelopes.Deliver deliver) {
        if (state == LifecycleState.DOWN) {
            sendNackResponse(frame.envelopeId(), VelocityEnvelopes.Stage.DELIVERY,
                VelocityErrorCode.CLIENT_DISCONNECTED, assignedServer,
                deliver.targetWorld(), "CLIENT_DISCONNECTED");
            return;
        }
        if (state != LifecycleState.REGISTERED) {
            sendNackResponse(frame.envelopeId(), VelocityEnvelopes.Stage.DELIVERY,
                VelocityErrorCode.NOT_REGISTERED, assignedServer,
                deliver.targetWorld(), "NOT_REGISTERED");
            return;
        }
        VelocityKeys.BackendDedupKey key = new VelocityKeys.BackendDedupKey(
            deliver.origin(), deliver.messageId(), deliver.targetWorld());
        Optional<DeliveryState> existing = deliveryDedup.find(key);
        if (existing.isPresent()) {
            DeliveryState stateValue = existing.get();
            metrics.increment("dedup.hit.delivery");
            if (stateValue.completed) {
                respondDeliveryWaiter(stateValue, frame.envelopeId(), true);
            } else {
                stateValue.waiters.add(frame.envelopeId());
            }
            return;
        }
        DeliveryState created = new DeliveryState(key, deliver);
        created.waiters.add(frame.envelopeId());
        created.firstEnvelopeId = frame.envelopeId();
        DeliveryState stored;
        try {
            stored = deliveryDedup.getOrCreate(key, () -> created);
        } catch (VelocityDedupStore.FullException full) {
            metrics.increment("dedup.full.delivery");
            sendNackResponse(frame.envelopeId(), VelocityEnvelopes.Stage.DELIVERY,
                VelocityErrorCode.OVERLOADED, assignedServer, deliver.targetWorld(),
                "dedup store full");
            return;
        }
        if (stored != created) {
            metrics.increment("dedup.hit.delivery");
            if (stored.completed) {
                respondDeliveryWaiter(stored, frame.envelopeId(), true);
            } else {
                stored.waiters.add(frame.envelopeId());
            }
            return;
        }
        metrics.increment("dedup.miss.delivery");
        String targetWorld = deliver.targetWorld();
        boolean worldLoaded;
        try {
            worldLoaded = targetWorld == null || snapshotWorlds().contains(targetWorld);
        } catch (RuntimeException failure) {
            metrics.increment("unknown_world.directory_failed");
            completeDelivery(created, false, null, VelocityErrorCode.DELIVERY_FAILED,
                "world directory unavailable");
            return;
        }
        if (!worldLoaded) {
            metrics.increment("unknown_world");
            completeDelivery(created, false, null,
                VelocityErrorCode.UNKNOWN_WORLD, "UNKNOWN_WORLD");
            return;
        }
        final long epoch = lifecycleEpoch;
        try {
            deliveries.execute(() -> runDelivery(epoch, created));
        } catch (RejectedExecutionException full) {
            metrics.increment("queue.full.delivery");
            completeDelivery(created, false, null, VelocityErrorCode.OVERLOADED,
                "delivery queue full");
        }
    }

    private void runDelivery(long epoch, DeliveryState stateValue) {
        if (closed || epoch != lifecycleEpoch || state != LifecycleState.REGISTERED) {
            return;
        }
        VelocityEnvelopes.Deliver deliver = stateValue.deliver;
        String targetWorld = deliver.targetWorld();
        if (epoch != lifecycleEpoch || closed || state != LifecycleState.REGISTERED) {
            return;
        }
        boolean beforeWorldLoaded;
        try {
            beforeWorldLoaded = targetWorld == null
                || snapshotWorlds().contains(targetWorld);
        } catch (RuntimeException failure) {
            metrics.increment("unknown_world.directory_failed");
            completeDelivery(stateValue, false, null, VelocityErrorCode.DELIVERY_FAILED,
                "world directory unavailable");
            return;
        }
        if (!beforeWorldLoaded) {
            metrics.increment("unknown_world.race");
            completeDelivery(stateValue, false, null, VelocityErrorCode.DELIVERY_FAILED,
                "world unloaded before delivery");
            return;
        }
        Message inbound = deliver.message().toBuilder()
            .direction(targetWorld == null ? deliver.message().direction()
                : Direction.world(targetWorld))
            .origin(new MessageOrigin(name(), deliver.messageId(), deliver.origin()))
            .outputPlan(OutputPlan.inherit())
            .build();
        DispatchOutcome outcome;
        try {
            outcome = dispatch.dispatchAndReport(inbound);
        } catch (RuntimeException failure) {
            logger.warn("velocity delivery dispatch crashed: {0}",
                failure.getClass().getSimpleName());
            completeDelivery(stateValue, false, null, VelocityErrorCode.DELIVERY_FAILED,
                "dispatch failure");
            return;
        }
        if (epoch != lifecycleEpoch || closed || state != LifecycleState.REGISTERED) {
            return;
        }
        if (targetWorld != null) {
            boolean afterWorldLoaded;
            try {
                afterWorldLoaded = snapshotWorlds().contains(targetWorld);
            } catch (RuntimeException failure) {
                metrics.increment("unknown_world.directory_failed");
                completeDelivery(stateValue, false, null,
                    VelocityErrorCode.DELIVERY_FAILED, "world directory unavailable");
                return;
            }
            if (!afterWorldLoaded) {
                metrics.increment("unknown_world.race_after_dispatch");
                completeDelivery(stateValue, false, null, VelocityErrorCode.DELIVERY_FAILED,
                    "world unloaded during delivery");
                return;
            }
        }
        if (outcome == null) {
            completeDelivery(stateValue, false, null, VelocityErrorCode.DELIVERY_FAILED,
                "missing dispatch outcome");
            return;
        }
        if (outcome.status() != PipelineStatus.READY) {
            metrics.increment("dispatch.not_ready." + outcome.status().name());
            completeDelivery(stateValue, false, null, VelocityErrorCode.DELIVERY_FAILED,
                "pipeline status " + outcome.status().name());
            return;
        }
        if (outcome.considered() < 0 || outcome.delivered() < 0 || outcome.queued() < 0
                || outcome.failed() < 0 || outcome.discarded() < 0) {
            completeDelivery(stateValue, false, null, VelocityErrorCode.DELIVERY_FAILED,
                "negative dispatch counters");
            return;
        }
        long summaryFailed = 0L;
        long summaryDiscarded = 0L;
        for (OutputOutcome output : outcome.outputs()) {
            if (output != null
                    && output.result() instanceof SyncResult.Ok ok
                    && ok.value() instanceof DeliverySummary summary) {
                summaryFailed += summary.failed();
                summaryDiscarded += summary.discarded();
            }
        }
        if (outcome.discarded() > summaryDiscarded) {
            completeDelivery(stateValue, false, null, VelocityErrorCode.OVERLOADED,
                "local delivery discarded recipients");
            return;
        }
        if (outcome.failed() > summaryFailed) {
            completeDelivery(stateValue, false, null, VelocityErrorCode.DELIVERY_FAILED,
                "pipeline reported failures");
            return;
        }
        Set<String> local;
        try {
            Set<String> resolved = localBackends.get();
            local = resolved == null ? Set.of() : Set.copyOf(resolved);
        } catch (RuntimeException failure) {
            metrics.increment("delivery.local_backends_failed");
            completeDelivery(stateValue, false, null, VelocityErrorCode.DELIVERY_FAILED,
                "local backend directory unavailable");
            return;
        }
        boolean localOutcomePresent = false;
        boolean localSuccess = false;
        boolean localFailure = false;
        long localConsidered = 0L;
        long localDelivered = 0L;
        long localQueued = 0L;
        for (OutputOutcome output : outcome.outputs()) {
            if (output == null) {
                continue;
            }
            String backend;
            try {
                backend = OutputPlan.backend(output.target());
            } catch (IllegalArgumentException invalid) {
                metrics.increment("delivery.invalid_output_target");
                completeDelivery(stateValue, false, null, VelocityErrorCode.DELIVERY_FAILED,
                    "invalid output target");
                return;
            }
            if (!local.contains(backend)) {
                continue;
            }
            localOutcomePresent = true;
            if (output.result() instanceof SyncResult.Ok ok
                    && ok.value() instanceof DeliverySummary summary
                    && summary.failed() == 0 && summary.discarded() == 0) {
                localSuccess = true;
                localConsidered += summary.total();
                localDelivered += summary.delivered();
                localQueued += summary.queued();
            } else {
                localFailure = true;
            }
        }
        if (!localSuccess || localFailure) {
            VelocityErrorCode code = localOutcomePresent
                ? VelocityErrorCode.DELIVERY_FAILED
                : VelocityErrorCode.NO_LOCAL_BACKEND;
            completeDelivery(stateValue, false, null, code,
                localOutcomePresent ? "local delivery failed or missing"
                    : "NO_LOCAL_BACKEND");
            return;
        }
        if (localConsidered > Integer.MAX_VALUE
                || localDelivered > Integer.MAX_VALUE
                || localQueued > Integer.MAX_VALUE) {
            completeDelivery(stateValue, false, null, VelocityErrorCode.DELIVERY_FAILED,
                "local delivery counters overflow");
            return;
        }
        VelocityEnvelopes.Counts counts = new VelocityEnvelopes.Counts(
            (int) localConsidered, (int) localDelivered, (int) localQueued, 0, 0);
        metrics.increment("delivery.local_success");
        completeDelivery(stateValue, true, counts, null, null);
    }

    private synchronized void completeDelivery(DeliveryState stateValue, boolean ack,
                                                VelocityEnvelopes.Counts counts,
                                                VelocityErrorCode code, String detail) {
        if (stateValue.completed) {
            return;
        }
        stateValue.completed = true;
        stateValue.ack = ack;
        stateValue.counts = counts;
        stateValue.code = code;
        stateValue.detail = detail;
        if (!closed && state != LifecycleState.DOWN) {
            for (UUID waiter : stateValue.waiters) {
                respondDeliveryWaiter(stateValue, waiter,
                    ack && !waiter.equals(stateValue.firstEnvelopeId));
            }
        }
        stateValue.waiters.clear();
        metrics.increment(ack ? "delivery.ack" : "delivery.nack");
    }

    private void respondDeliveryWaiter(DeliveryState stateValue, UUID replyTo,
                                       boolean duplicate) {
        String target = assignedServer;
        String world = stateValue.deliver.targetWorld();
        if (stateValue.ack) {
            if (target == null) {
                target = "unknown";
            }
            sendAckResponse(replyTo, VelocityEnvelopes.Stage.DELIVERY, target, world,
                duplicate, stateValue.counts);
        } else {
            sendNackResponse(replyTo, VelocityEnvelopes.Stage.DELIVERY,
                stateValue.code, target, world, stateValue.detail);
        }
    }

    // ------------------------------------------------------------------
    // ROUTE acknowledgements and retries
    // ------------------------------------------------------------------

    private void handleRouteAckOrNack(VelocityFrame frame, UUID replyTo,
                                      String kind, VelocityErrorCode code) {
        if (frame.type() == VelocityFrameType.ACK) {
            // Only route ACKs are expected from the proxy toward the backend.
        } else if (frame.type() != VelocityFrameType.NACK) {
            metrics.increment("route_reply.unexpected_type");
            return;
        }
        PendingRoute route = routeAttempts.get(replyTo);
        if (route == null || route.terminal) {
            metrics.increment("late." + kind + ".route");
            return;
        }
        if ("ack".equals(kind)) {
            metrics.increment("ack.route");
        } else {
            metrics.increment("nack.route");
            if (code != null) {
                metrics.increment("nack.route." + code.name());
            }
        }
        stopRoute(route, true);
        metrics.increment("route.completed." + kind);
    }

    private void scheduleRouteTimer(PendingRoute route, long now) {
        cancel(route.timer);
        if (closed || route.terminal) {
            return;
        }
        long windowEnd = saturatedAdd(route.retry.startedAt(),
            config.retry().windowMillis());
        if (now >= windowEnd || route.retry.timedOut(now)) {
            routeTimeout(route);
            return;
        }
        boolean attemptLeft = route.retry.hasAttemptLeft(now);
        long next = attemptLeft ? route.retry.nextAttemptAt() : windowEnd;
        long wake = Math.min(next, windowEnd);
        long delay = Math.max(1L, wake - now);
        route.timer = scheduler.schedule(() -> {
            synchronized (VelocityClientEngine.this) {
                onRouteTimer(route);
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    private void onRouteTimer(PendingRoute route) {
        if (closed || route.terminal || !routesByMessage.containsKey(route.messageId)) {
            return;
        }
        long now = clock.getAsLong();
        long windowEnd = saturatedAdd(route.retry.startedAt(),
            config.retry().windowMillis());
        if (now >= windowEnd || route.retry.timedOut(now)) {
            routeTimeout(route);
            return;
        }
        if (route.retry.hasAttemptLeft(now)
                && now >= route.retry.nextAttemptAt()) {
            metrics.increment("retry.route");
            transmitRouteAttempt(route, now);
        } else {
            scheduleRouteTimer(route, now);
        }
    }

    private void transmitRouteAttempt(PendingRoute route, long now) {
        EncodedFrame frame = frame(VelocityFrameType.ROUTE, true, route.payload);
        if (frame != null) {
            routeAttempts.put(frame.envelopeId(), route);
            if (transmit(frame.bytes(), VelocityFrameType.ROUTE) == null) {
                metrics.increment("route.retry_queue_full");
            } else {
                metrics.increment("route.retry_sent");
            }
        } else {
            metrics.increment("route.retry_encode_failed");
        }
        route.retry.onAttempt(now, 0.5);
        scheduleRouteTimer(route, now);
    }

    private void routeTimeout(PendingRoute route) {
        metrics.increment("route.timeout");
        stopRoute(route, false);
    }

    private void stopRoute(PendingRoute route, boolean terminalReply) {
        if (route.terminal) {
            return;
        }
        route.terminal = true;
        cancel(route.timer);
        route.timer = null;
        routesByMessage.remove(route.messageId, route);
        routeAttempts.values().removeIf(value -> value == route);
    }

    // ------------------------------------------------------------------
    // RESULT dedup acknowledgement
    // ------------------------------------------------------------------

    private void handleResult(VelocityFrame frame, VelocityEnvelopes.Result result) {
        metrics.increment("result.received");
        metrics.increment("result.outcome." + result.outcome());
        if (state != LifecycleState.REGISTERED) {
            VelocityErrorCode code = state == LifecycleState.DOWN
                ? VelocityErrorCode.CLIENT_DISCONNECTED : VelocityErrorCode.NOT_REGISTERED;
            metrics.increment("result.not_registered");
            sendNackResponse(frame.envelopeId(), VelocityEnvelopes.Stage.ROUTE,
                code, assignedServer, result.world(), code.name());
            return;
        }
        boolean duplicate = false;
        try {
            Optional<DedupResult> existing = resultDedup.find(result.resultId());
            if (existing.isPresent()) {
                duplicate = true;
                metrics.increment("result.duplicate");
                DedupResult old = existing.get();
                if (!old.messageId().equals(result.messageId())
                        || !old.target().equals(result.target())
                        || !Objects.equals(old.world(), result.world())
                        || !old.outcome().equals(result.outcome())
                        || old.code() != result.code()) {
                    metrics.increment("result.identity_conflict");
                }
            } else {
                DedupResult fresh = new DedupResult(result.resultId(),
                    result.messageId(), result.target(), result.world(),
                    result.outcome(), result.code());
                DedupResult stored = resultDedup.getOrCreate(
                    result.resultId(), () -> fresh);
                if (stored != fresh) {
                    duplicate = true;
                    metrics.increment("result.duplicate");
                } else {
                    metrics.increment("result.recorded");
                }
            }
        } catch (VelocityDedupStore.FullException full) {
            metrics.increment("overloaded.results");
            return;
        }
        if (duplicate) {
            metrics.increment("result.late_not_reapplied");
        }
        try {
            VelocityEnvelopes.ResultAck ack = new VelocityEnvelopes.ResultAck(
                frame.envelopeId(), result.resultId(), result.messageId(),
                result.target(), result.world());
            byte[] payload = VelocityEnvelopes.encode(ack);
            EncodedFrame response = frame(VelocityFrameType.RESULT_ACK, false, payload);
            if (response == null || transmit(response.bytes(),
                    VelocityFrameType.RESULT_ACK) == null) {
                metrics.increment("result_ack.queue_full");
            } else {
                metrics.increment("result_ack.sent");
            }
        } catch (VelocityPayloadException invalid) {
            metrics.increment("result_ack.encode_failed");
        }
    }

    // ------------------------------------------------------------------
    // Low-level transport and frame helpers
    // ------------------------------------------------------------------

    private CompletableFuture<VelocityBackendTransport.SendStatus> transmit(
            byte[] raw, VelocityFrameType type) {
        if (closed || outbound.isShutdown()) {
            return null;
        }
        long epoch = lifecycleEpoch;
        CompletableFuture<VelocityBackendTransport.SendStatus> future =
            new CompletableFuture<>();
        try {
            outbound.execute(() -> {
                if (closed || epoch != lifecycleEpoch) {
                    future.completeExceptionally(new IOException("stale velocity lifecycle"));
                    return;
                }
                try {
                    VelocityBackendTransport.SendStatus status = transport.send(raw);
                    metrics.increment("frames.send_attempt." + type.name());
                    if (status == VelocityBackendTransport.SendStatus.OK) {
                        metrics.increment("frames.sent");
                        metrics.increment("frames.sent." + type.name());
                    } else {
                        metrics.increment("send_failed." + status.name());
                    }
                    future.complete(status);
                } catch (RuntimeException failure) {
                    metrics.increment("send_failed.exception");
                    future.completeExceptionally(failure);
                }
            });
        } catch (RejectedExecutionException full) {
            metrics.increment("queue.full.outbound");
            return null;
        }
        return future;
    }

    private EncodedFrame frame(VelocityFrameType type, boolean request, byte[] payload) {
        try {
            VelocityFrame frame = codec.create(type, request, !request, payload);
            return new EncodedFrame(codec.encode(frame), frame.envelopeId(), null, null);
        } catch (RuntimeException failure) {
            metrics.increment("frame.encode_failed");
            return null;
        }
    }

    private void sendAckResponse(UUID replyTo, VelocityEnvelopes.Stage stage,
                                 String target, String world, boolean duplicate,
                                 VelocityEnvelopes.Counts counts) {
        try {
            VelocityEnvelopes.Ack ack = new VelocityEnvelopes.Ack(
                replyTo, stage.wire(), target, world, duplicate, counts);
            byte[] payload = VelocityEnvelopes.encode(ack);
            EncodedFrame frame = frame(VelocityFrameType.ACK, false, payload);
            if (frame == null || transmit(frame.bytes(), VelocityFrameType.ACK) == null) {
                metrics.increment("ack.send_queue_full");
            } else {
                metrics.increment("ack.sent." + stage.wire());
            }
        } catch (VelocityPayloadException invalid) {
            metrics.increment("ack.encode_failed");
        }
    }

    private void sendNackResponse(UUID replyTo, VelocityEnvelopes.Stage stage,
                                  VelocityErrorCode code, String target, String world,
                                  String detail) {
        try {
            String safeDetail = detail == null ? code.name() : detail;
            if (safeDetail.length() > 512) {
                safeDetail = safeDetail.substring(0, 512);
            }
            VelocityEnvelopes.Nack nack = new VelocityEnvelopes.Nack(
                replyTo, stage.wire(), code, target, world, safeDetail);
            byte[] payload = VelocityEnvelopes.encode(nack);
            EncodedFrame frame = frame(VelocityFrameType.NACK, false, payload);
            if (frame == null || transmit(frame.bytes(), VelocityFrameType.NACK) == null) {
                metrics.increment("nack.send_queue_full");
            } else {
                metrics.increment("nack.sent." + stage.wire());
            }
        } catch (VelocityPayloadException invalid) {
            metrics.increment("nack.encode_failed");
        }
    }

    private static void cancel(ScheduledFuture<?> future) {
        if (future != null) {
            future.cancel(false);
        }
    }

    private static long saturatedAdd(long base, long delta) {
        return base > Long.MAX_VALUE - delta ? Long.MAX_VALUE : base + delta;
    }
}
