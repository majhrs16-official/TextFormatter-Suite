package me.majhrs16.suite.iflow.vm.engine;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.iflow.Router;
import me.majhrs16.suite.api.iflow.RouteDecision;
import me.majhrs16.suite.api.iflow.RouteOutcome;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.iflow.RateLimiter;
import me.majhrs16.suite.api.iflow.PolicyTarget;
import me.majhrs16.suite.api.channel.Channel;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.spi.SyncBus;
import me.majhrs16.suite.api.sync.HostActionContext;
import me.majhrs16.suite.api.sync.Principal;
import me.majhrs16.suite.api.sync.SyncCall;
import me.majhrs16.suite.api.sync.SyncResult;
import me.majhrs16.suite.api.sync.SyncSurface;
import me.majhrs16.suite.logger.Logger;
import me.majhrs16.suite.iflow.vm.engine.PolicyResultValidator;
import me.majhrs16.suite.iflow.vm.execution.ExecutionContext;
import me.majhrs16.suite.iflow.vm.execution.ExecutionContextPool;
import me.majhrs16.suite.iflow.vm.execution.ModificationJournal;
import me.majhrs16.suite.iflow.vm.execution.VmInterpreter;
import me.majhrs16.suite.iflow.vm.PassThroughProgram;
import me.majhrs16.suite.iflow.vm.isa.ProgramImage;
import me.majhrs16.suite.iflow.vm.isa.ProgramSegment;
import me.majhrs16.suite.iflow.vm.irq.VmPic;
import me.majhrs16.suite.iflow.vm.isa.VmException;
import me.majhrs16.suite.iflow.vm.memory.PageEntry;
import me.majhrs16.suite.iflow.vm.memory.PageTable;
import me.majhrs16.suite.iflow.vm.memory.SoftMMU;
import me.majhrs16.suite.iflow.vm.memory.VmBus;
import me.majhrs16.suite.iflow.vm.memory.VmMemoryMap;
import me.majhrs16.suite.iflow.vm.memory.VmNvram;
import me.majhrs16.suite.iflow.vm.service.HostContext;
import me.majhrs16.suite.iflow.vm.service.HostServiceRegistry;
import me.majhrs16.suite.iflow.vm.video.VmDisplay;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.function.Supplier;

/**
 * VM-based policy engine implementing the Router interface.
 * <p>
 * Executes pre-compiled VM bytecode programs (.flow files).
 * No YAML, no compilation. Pure bytecode execution.
 * Uses flat 64KB address space with SoftMMU (4KB paging).
 * </p>
 */
public final class VmPolicyEngine implements Router, AutoCloseable {

    private final ChannelRegistry channels;
    private final PermissionChecker permissions;
    private final RateLimiter rateLimit;
    private final AtomicReference<LoadedProgram> loadedProgramRef = new AtomicReference<>();
    private final HostServiceRegistry serviceRegistry;
    private final ExecutionContextPool contextPool;
    private final PolicyResultValidator validator;

    /**
     * Persistent state exposed to policies through {@code STATE_READ}/{@code STATE_WRITE}
     * (the host side of {@link HostContext}). It survives across evaluations and is
     * keyed by the 16-bit key the program passes in {@code options}.
     */
    private final Map<Integer, Object> hostState = new ConcurrentHashMap<>();

    /**
     * Resolves the sync bus lazily: the engine may start before the
     * {@code sync-bus} module is active. Returning {@code null} means the
     * bridge is not installed, which the HOST services report as
     * {@code UNSUPPORTED} instead of failing silently.
     */
    private volatile Supplier<SyncBus> syncBusSupplier = () -> null;

    /**
     * Serializes executions on the program's single physical machine (one core).
     * The machine memory is long-lived and mutated in place (see {@code route}),
     * so two messages must not interleave their execution.
     */
    private final java.util.concurrent.locks.ReentrantLock machineLock =
        new java.util.concurrent.locks.ReentrantLock();

    // Configuration
    private final long defaultFuelBudget = 100_000; // 100K fuel units per evaluation

    // Standard memory layout is defined once in VmMemoryMap; the engine only
    // consumes it. See that class for the page map.

    /**
     * Immutable container for a loaded program: bytecode + initialized SoftMMU +
     * the per-program interpreter. Published atomically to ensure program, memory
     * and interpreter are always in sync.
     */
    public static final class LoadedProgram {
        public final ProgramImage program;
        /**
         * The machine's live memory: mapped once at boot and then mutated in place
         * by every execution, so program data persists across messages (D30). It is
         * not a per-execution fork.
         */
        public final SoftMMU softMMU;
        /**
         * The machine's text screen (D31): a memory-mapped peripheral attached to
         * {@link #softMMU}. It is the same object across messages (the machine is
         * long-lived), so what a program draws stays on screen.
         */
        public final VmDisplay display;
        /**
         * The machine's BIOS NVRAM (D32): a small persistent scratch window the
         * reset routine uses for state that must survive across messages (the
         * cold-boot flag). Same instance across messages, like {@link #display}.
         */
        public final VmNvram nvram;
        /**
         * The machine's interrupt controller (D33): a memory-mapped slave that
         * latches interrupt lines. Same instance across messages, like
         * {@link #display} and {@link #nvram}, so a line raised in one message is
         * still pending in the next.
         */
        public final VmPic pic;
        /**
         * The interpreter is immutable and stateless (it reads the bus/MMU from the
         * execution context), so one instance serves every execution of this program
         * (IFLOW-AUD-029).
         */
        public final VmInterpreter interpreter;

        public LoadedProgram(ProgramImage program, SoftMMU softMMU, VmDisplay display,
                             VmNvram nvram, VmPic pic, VmInterpreter interpreter) {
            this.program = program;
            this.softMMU = softMMU;
            this.display = display;
            this.nvram = nvram;
            this.pic = pic;
            this.interpreter = interpreter;
        }
    }

    public VmPolicyEngine(ChannelRegistry channels,
                          PermissionChecker permissions,
                          RateLimiter rateLimit) {
        this.channels = channels;
        this.permissions = permissions;
        this.rateLimit = rateLimit;

        this.serviceRegistry = createServiceRegistry();
        this.contextPool = new ExecutionContextPool(serviceRegistry, this::configureContext);
        this.validator = new PolicyResultValidator(channels);

        // Initialize with empty program (pass-through)
        setProgram(PassThroughProgram.INSTANCE);
    }

    private HostServiceRegistry createServiceRegistry() {
        HostServiceRegistry registry = new HostServiceRegistry();

        // Declare standard capabilities
        registry.declareCapability("property.read");
        registry.declareCapability("property.write");
        registry.declareCapability("permission.check");
        registry.declareCapability("routing.decide");
        registry.declareCapability("state.read");
        registry.declareCapability("state.write");
        registry.declareCapability("channel.resolve");
        registry.declareCapability("message.clone");
        registry.declareCapability("message.id");
        registry.declareCapability("sync.surface");
        registry.declareCapability("sync.invoke");

        // Inject host dependencies. The message/property/state/channel views are
        // supplied per execution through the HostContext port (see route()),
        // not as engine-level lambdas.
        registry.permissionChecker((actorName, perm) -> permissions.has(
            Actor.unknown(actorName), perm));
        registry.rateLimiter(rateLimit);

        return registry;
    }

    private void configureContext(ExecutionContext ctx) {
        // Set standard configuration
        ctx.fuelBudget(defaultFuelBudget);
    }

    /**
     * Installs the sync bridge supplier (ADR-036 §16.7).
     *
     * <p>The supplier is evaluated on every invocation so the engine tolerates
     * the module activation order: {@code iflow-16} may start before
     * {@code sync-bus} and still see the bus as soon as it is registered.</p>
     *
     * @param supplier resolves the bus, or {@code null} when it is absent
     * @return this engine, for chaining
     */
    public VmPolicyEngine syncBus(Supplier<SyncBus> supplier) {
        this.syncBusSupplier = Objects.requireNonNull(supplier, "supplier");
        return this;
    }

    @Override
    public RouteOutcome route(Message message, Actor recipient) {
        Actor emitter = message.sender();
        String path = message.channel() == null ? "chat" : message.channel();

        // Check channel send policy (emitter)
        if (!recipient.equals(emitter) && !allowed(emitter, channels.resolve(path).sendPolicy())) {
            return RouteOutcome.of(new RouteDecision(PolicyTarget.REJECT,
                "emitter lacks send permission on " + path, 0, recipient, emitter), message);
        }

        // Check channel receive policy (recipient)
        if (!allowed(recipient, channels.resolve(path).receivePolicy())) {
            return RouteOutcome.of(new RouteDecision(PolicyTarget.DROP,
                "recipient lacks receive permission on " + path, 0, recipient, emitter), message);
        }

        // One physical machine per program: executions are serialized on the
        // single core, so the long-lived memory below needs neither a per-message
        // fork nor locking inside the MMU. This is what makes the VM instance
        // persist across messages: a counter a program leaves at 0x9000+ is still
        // there on the next message, because the runtime never clears it.
        machineLock.lock();
        try {
            // Get current loaded program (program + live machine memory)
            LoadedProgram loaded = loadedProgramRef.get();
            if (loaded == null) {
                throw new IllegalStateException("No program loaded");
            }

            // Acquire execution context from pool
            ExecutionContext ctx = contextPool.acquire();
            try {
                // Configure context for this evaluation. The MMU is the machine's
                // live memory, shared by every message (no fork): writes land in
                // the program's own RAM and stay there.
                ctx.executionId(java.util.UUID.randomUUID().toString())
                   .programId(programId(loaded.program))
                   .messageId(message.id().toString())
                   .actorId(recipient.name())
                   .softMMU(loaded.softMMU)
                   .pic(loaded.pic)
                   .nvram(loaded.nvram)
                   .hostCalls(serviceRegistry)
                   .allowedCapabilities(grantedCapabilities(
                       loaded.program.capabilities(), serviceRegistry.declaredCapabilities()));

                // Initialize context (resets registers, fuel, clears I/O buffers)
                ctx.initialize();

                // Install the host view for this message: property reads, channel
                // resolution and persistent state now go through the HostContext port.
                ctx.hostContext(new MessageHostContext(ctx, message, emitter, recipient, path,
                    programPrincipal(loaded.program)));

                // Prepare input: serialize message to the input buffer (see VmMemoryMap)
                prepareInput(ctx, message, emitter, recipient, path);

                // I/O interrupt source (D33): the input buffer now holds the
                // message, so raise the "message ready" line. It stays masked until
                // a program enables it; a handler then runs at the next boundary.
                loaded.pic.raise(VmPic.IRQ_MESSAGE);

                // Execute VM (the per-program interpreter is immutable and reused)
                loaded.interpreter.execute(ctx);

                // Validate and produce outcome. In debug builds, dump the text
                // screen (D31) so a policy's output is visible on the console;
                // the supplier is never called when debug is off.
                Logger.debug(() -> "iflow screen:\n" + loaded.display.renderTextTrimmed());
                return validator.validate(ctx, message, recipient, emitter);

            } catch (VmException e) {
                // VM execution error (IFLOW-AUD-035): record it as fatal so the
                // validator discards the partial journal and rejects through a single
                // path, instead of leaving a dead "fatal" branch in the validator.
                ctx.setFatalError(e);
                return validator.validate(ctx, message, recipient, emitter);
            } catch (RuntimeException e) {
                // Safety net for the message path: an unexpected runtime failure must
                // never escape the router (it would propagate to the server's chat
                // pipeline). Reject the message instead.
                return RouteOutcome.of(new RouteDecision(PolicyTarget.REJECT,
                    "VM internal error: " + e.getMessage(), 0, recipient, emitter), message);
            } finally {
                contextPool.release(ctx);
            }
        } finally {
            machineLock.unlock();
        }
    }

    /**
     * Stable identity of the loaded program: its SHA-256 when the image was
     * verified, or a diagnostic marker when it has no hash (the pass-through
     * program). The marker is never used as a sync principal.
     */
    static String programId(ProgramImage program) {
        String sha256 = sha256(program);
        return sha256 != null ? sha256 : "unhashed:" + program.hashCode();
    }

    /**
     * Builds the sync principal of the loaded program, or {@code null} when the
     * image has no verified SHA-256. A program without identity cannot invoke
     * actions: {@code sync_invoke} reports {@code UNSUPPORTED} instead of
     * inventing an authority.
     */
    static Principal.Program programPrincipal(ProgramImage program) {
        String sha256 = sha256(program);
        return sha256 == null ? null : new Principal.Program(sha256);
    }

    private static String sha256(ProgramImage program) {
        byte[] hash = program.hash();
        return hash != null && hash.length == 32 ? HexFormat.of().formatHex(hash) : null;
    }

    /**
     * Prepares a SoftMMU with program mappings (code, constants).
     * Called when program is loaded/changed.
     */
    private void setupProgramMappings(ProgramImage program, SoftMMU mmu) {
        PageTable pageTable = mmu.getPageTable();
        // Boot-time loads are bus transactions too (D18): the host writes the
        // image through the same interconnection the CPU and DMA use. The loader
        // is a supervisor master, so it may write kernel-owned pages (design.md §14).
        VmBus bus = VmBus.supervisor(mmu);

        // The image is a TOC of typed segments. Each segment is mapped at its
        // declared virtual address, written through the supervising bus and then
        // demoted to its final permissions. The loader never assumes a fixed
        // code/constants layout: BIOS, optional bootloader/kernel, program and
        // constants all travel the same path.
        for (ProgramSegment segment : program.segments()) {
            if (segment.isLoadable()) {
                loadSegment(segment, pageTable, bus);
            }
        }

        // Map data pages - R/W
        for (int p = 0; p < VmMemoryMap.DATA_PAGES; p++) {
            int page = VmMemoryMap.pageOf(VmMemoryMap.DATA_BASE) + p;
            pageTable.mapPage(page, VmMemoryMap.DATA_BASE + p * VmMemoryMap.PAGE,
                PageEntry.PERM_READ | PageEntry.PERM_WRITE);
        }

        // Map stack pages - R/W
        for (int p = 0; p < VmMemoryMap.STACK_PAGES; p++) {
            int page = VmMemoryMap.pageOf(VmMemoryMap.STACK_BASE) + p;
            pageTable.mapPage(page, VmMemoryMap.STACK_BASE + p * VmMemoryMap.PAGE,
                PageEntry.PERM_READ | PageEntry.PERM_WRITE);
        }

        // Map I/O buffer pages - R/W
        pageTable.mapPage(VmMemoryMap.pageOf(VmMemoryMap.INPUT_BASE), VmMemoryMap.INPUT_BASE,
            PageEntry.PERM_READ | PageEntry.PERM_WRITE);
        pageTable.mapPage(VmMemoryMap.pageOf(VmMemoryMap.OUTPUT_BASE), VmMemoryMap.OUTPUT_BASE,
            PageEntry.PERM_READ | PageEntry.PERM_WRITE);

        // Map the general-purpose user RAM - R/W. This is plain memory the
        // program owns; it is not a device and is never cleared by the runtime.
        for (int p = 0; p < VmMemoryMap.USER_PAGES; p++) {
            int page = VmMemoryMap.pageOf(VmMemoryMap.USER_BASE) + p;
            pageTable.mapPage(page, VmMemoryMap.USER_BASE + p * VmMemoryMap.PAGE,
                PageEntry.PERM_READ | PageEntry.PERM_WRITE);
        }
    }

    /**
     * Maps, writes and protects one loadable TOC segment.
     * <p>
     * The loader is a supervisor master, so it temporarily grants write access
     * to every page of the segment, writes the stored payload (skipping the MMIO
     * aperture), zero-fills any reserved tail, and finally applies the segment's
     * declared permissions. Ownership comes from the segment type, never from a
     * hardcoded address.
     * </p>
     */
    private static void loadSegment(ProgramSegment segment, PageTable pageTable, VmBus bus) {
        int vaddr = segment.virtualAddress();
        int pages = (segment.memSize() + VmMemoryMap.PAGE - 1) / VmMemoryMap.PAGE;
        int firstPage = VmMemoryMap.pageOf(vaddr);
        int writable = segment.permissions() | PageEntry.PERM_WRITE;
        for (int p = 0; p < pages; p++) {
            int page = firstPage + p;
            int frameBase = vaddr + p * VmMemoryMap.PAGE;
            if (segment.isUserOwned()) {
                pageTable.mapPage(page, frameBase, writable);
            } else {
                pageTable.mapPageKernel(page, frameBase, writable);
            }
        }

        byte[] data = segment.data();
        writeSkippingMmio(bus, vaddr, data);
        int tail = segment.memSize() - data.length;
        if (tail > 0) {
            writeSkippingMmio(bus, vaddr + data.length, new byte[tail]);
        }

        for (int p = 0; p < pages; p++) {
            pageTable.protect(firstPage + p, segment.permissions());
        }
    }

    /**
     * Writes memory through the bus without touching the device MMIO aperture.
     * The BIOS page contains the aperture at 0x0F00-0x0FFF; the image may store
     * zeros there (the ROM layout reserves it), but those bytes are device
     * registers, not RAM, and must never be written during boot.
     */
    private static void writeSkippingMmio(VmBus bus, int vaddr, byte[] data) {
        if (data.length == 0) {
            return;
        }
        int start = vaddr;
        int end = vaddr + data.length;
        int mmioStart = VmMemoryMap.DEVICE_MMIO_BASE;
        int mmioEnd = mmioStart + VmMemoryMap.DEVICE_MMIO_SIZE;
        if (end <= mmioStart || start >= mmioEnd) {
            bus.writeBlock(start, data, 0, data.length);
            return;
        }
        if (start < mmioStart) {
            bus.writeBlock(start, data, 0, mmioStart - start);
        }
        if (end > mmioEnd) {
            bus.writeBlock(mmioEnd, data, mmioEnd - start, end - mmioEnd);
        }
    }

    private void prepareInput(ExecutionContext ctx, Message message, Actor emitter,
                              Actor recipient, String channelPath) {
        // Write message properties to the input buffer (see VmMemoryMap). Every
        // field is clamped to the space that is actually left, so a message whose
        // UTF-8 size exceeds the input page degrades gracefully instead of
        // producing a negative System.arraycopy length (IndexOutOfBoundsException).
        int inputVAddr = ctx.inputBufferVAddr();
        int size = ctx.ioBufferSize();
        int offset = 0;

        offset = writeField(ctx, inputVAddr, offset, size,
            message.text().getBytes(StandardCharsets.UTF_8), 256); // keep room for the rest
        offset = writeField(ctx, inputVAddr, offset, size,
            channelPath.getBytes(StandardCharsets.UTF_8), 1);
        offset = writeField(ctx, inputVAddr, offset, size,
            message.direction().toString().getBytes(StandardCharsets.UTF_8), 1);
        offset = writeField(ctx, inputVAddr, offset, size,
            emitter.name().getBytes(StandardCharsets.UTF_8), 1);
        writeField(ctx, inputVAddr, offset, size,
            recipient.name().getBytes(StandardCharsets.UTF_8), 1);
    }

    /**
     * Writes one NUL-terminated field into the input buffer, reserving {@code keep}
     * bytes for the fields that follow.
     *
     * @return the offset after the field (and its terminator, when it fits)
     */
    private static int writeField(ExecutionContext ctx, int base, int offset, int size,
                                  byte[] bytes, int keep) {
        int room = Math.max(0, size - offset - keep);
        int len = Math.min(bytes.length, room);
        if (len > 0) {
            ctx.dma().writeBlock(base + offset, bytes, 0, len);
            offset += len;
        }
        if (offset < size) {
            ctx.dma().writeByte(base + offset, 0);
            offset++;
        }
        return offset;
    }

    private boolean allowed(Actor actor, String permission) {
        return permission == null || permissions.has(actor, permission);
    }

    // ===== Host port implementation (IFLOW-AUD-016) =====

    /**
     * Read/write view of the current message, its actors, the channel and the
     * engine's persistent state. Installed on the execution context for the
     * duration of one evaluation, so the HOST services no longer depend on
     * engine-level lambdas.
     */
    private final class MessageHostContext implements HostContext {
        private final ExecutionContext ctx;
        private Message message;
        private final Actor emitter;
        private final Actor recipient;
        private final String path;
        private final Principal.Program principal;

        MessageHostContext(ExecutionContext ctx, Message message, Actor emitter,
                           Actor recipient, String path, Principal.Program principal) {
            this.ctx = ctx;
            this.message = message;
            this.emitter = emitter;
            this.recipient = recipient;
            this.path = path;
            this.principal = principal;
        }

        @Override
        public Optional<String> readProperty(int scope, int propId) {
            return Optional.ofNullable(switch (scope) {
                case HostServiceRegistry.SCOPE_MESSAGE -> messageProperty(propId);
                case HostServiceRegistry.SCOPE_EMITTER -> actorProperty(emitter, propId);
                case HostServiceRegistry.SCOPE_RECIPIENT -> actorProperty(recipient, propId);
                case HostServiceRegistry.SCOPE_CHANNEL -> channelProperty(propId);
                default -> null;
            });
        }

        @Override
        public boolean writeProperty(int scope, int propId, String value) {
            if (value == null) {
                return false;
            }
            // Message mutation is deferred: journal the edit that matches the
            // requested (scope, propId), which the engine validates and commits
            // after execution. Unknown pairs are rejected (AUD-028).
            ModificationJournal.Entry entry = switch (scope) {
                case HostServiceRegistry.SCOPE_MESSAGE -> switch (propId) {
                    case HostServiceRegistry.PROP_CONTENT -> new ModificationJournal.Entry(
                        ModificationJournal.OpType.SET_TEXT, value, "propWrite:" + propId);
                    case HostServiceRegistry.PROP_CHANNEL -> new ModificationJournal.Entry(
                        ModificationJournal.OpType.SET_CHANNEL, value, "propWrite:" + propId);
                    case HostServiceRegistry.PROP_LANG_SOURCE -> new ModificationJournal.Entry(
                        ModificationJournal.OpType.SET_LANG_SOURCE, value, "propWrite:" + propId);
                    case HostServiceRegistry.PROP_LANG_TARGET -> new ModificationJournal.Entry(
                        ModificationJournal.OpType.SET_LANG_TARGET, value, "propWrite:" + propId);
                    case HostServiceRegistry.PROP_COLOR_MODE -> me.majhrs16.suite.api.message.ColorMode
                        .of(value).isPresent()
                        ? new ModificationJournal.Entry(
                            ModificationJournal.OpType.SET_COLOR_MODE, value, "propWrite:" + propId)
                        : null;
                    default -> null;
                };
                case HostServiceRegistry.SCOPE_CHANNEL ->
                    propId == HostServiceRegistry.PROP_CHAN_NAME ? new ModificationJournal.Entry(
                        ModificationJournal.OpType.SET_CHANNEL, value, "propWrite:" + propId) : null;
                default -> null;
            };
            if (entry == null) {
                return false;
            }
            ctx.journal().record(entry);
            return true;
        }

        @Override
        public Optional<String> resolveChannel(String name) {
            if (name == null) {
                return Optional.empty();
            }
            return channels.get(name).map(ch -> ch.name());
        }

        @Override
        public Optional<String> readChannelProperty(String channelName, int propId) {
            if (channelName == null) {
                return Optional.empty();
            }
            return channels.get(channelName)
                .map(ch -> channelProperty(ch, ch.name(), propId));
        }

        @Override
        public Optional<Object> readState(int key) {
            return Optional.ofNullable(hostState.get(key));
        }

        @Override
        public void writeState(int key, Object value) {
            if (value != null) {
                hostState.put(key, value);
            }
        }

        @Override
        public Optional<List<SyncSurface>> syncSurfaces() {
            SyncBus bus = syncBusSupplier.get();
            if (bus == null) {
                return Optional.empty();
            }
            return Optional.of(List.copyOf(bus.surfaces()));
        }

        @Override
        public SyncResult invokeHostAction(String backend, String action,
                                           Map<String, Object> args) {
            SyncBus bus = syncBusSupplier.get();
            if (bus == null) {
                return new SyncResult.Unsupported("sync bus is not installed");
            }
            if (principal == null) {
                return new SyncResult.Unsupported(
                    "the program has no verified SHA-256 identity");
            }

            SyncCall call;
            try {
                call = new SyncCall(backend, action, args, principal,
                    message.id() + ":" + backend + "." + action,
                    "iflow program " + principal.sha256());
            } catch (IllegalArgumentException e) {
                return new SyncResult.InvalidArgument(e.getMessage());
            }

            SyncResult result;
            try {
                // Sink actions and host actions share the same wire contract but
                // not the same dispatcher. The namespace decides: a registered
                // sink is invoked directly, anything else is a host action.
                result = bus.sinkNames().contains(backend)
                    ? bus.invoke(call)
                    : bus.invokeHost(call, new HostActionContext(
                        message, emitter, recipient, channels, permissions));
            } catch (RuntimeException e) {
                return new SyncResult.HostFailure(
                    "sync bridge failure: " + e.getMessage());
            }
            return applyActionValue(result);
        }

        /**
         * Applies the message an action returned and normalizes the wire value.
         *
         * <p>A host action returns {@code Ok(Message)} to express a mutation of
         * the current routing unit. The engine journals the diff so the
         * validator commits it atomically; a second channel mutation in the same
         * unit is a {@link SyncResult.Conflict}. The program receives
         * {@code Ok(null)} because the effect is the message, not a value.</p>
         */
        private SyncResult applyActionValue(SyncResult result) {
            if (!(result instanceof SyncResult.Ok ok)
                    || !(ok.value() instanceof Message updated)) {
                return result;
            }
            Message current = message;
            if (updated != current) {
                boolean channelChanged = !Objects.equals(current.channel(), updated.channel());
                if (channelChanged && journaledChannelChange()) {
                    return new SyncResult.Conflict(
                        "channel was already mutated in this routing unit");
                }
                if (channelChanged) {
                    ctx.journal().record(new ModificationJournal.Entry(
                        ModificationJournal.OpType.SET_CHANNEL, updated.channel(), "syncInvoke"));
                }
                if (!Objects.equals(current.text(), updated.text())) {
                    ctx.journal().record(new ModificationJournal.Entry(
                        ModificationJournal.OpType.SET_TEXT, updated.text(), "syncInvoke"));
                }
                if (!Objects.equals(current.langSource(), updated.langSource())) {
                    ctx.journal().record(new ModificationJournal.Entry(
                        ModificationJournal.OpType.SET_LANG_SOURCE,
                        String.valueOf(updated.langSource()), "syncInvoke"));
                }
                if (!Objects.equals(current.langTarget(), updated.langTarget())) {
                    ctx.journal().record(new ModificationJournal.Entry(
                        ModificationJournal.OpType.SET_LANG_TARGET,
                        String.valueOf(updated.langTarget()), "syncInvoke"));
                }
                if (!Objects.equals(current.colorMode(), updated.colorMode())) {
                    ctx.journal().record(new ModificationJournal.Entry(
                        ModificationJournal.OpType.SET_COLOR_MODE,
                        String.valueOf(updated.colorMode()), "syncInvoke"));
                }
                message = updated;
            }
            return new SyncResult.Ok(null);
        }

        private boolean journaledChannelChange() {
            for (ModificationJournal.Entry entry : ctx.journal().entries()) {
                if (entry.type == ModificationJournal.OpType.SET_CHANNEL
                        || entry.type == ModificationJournal.OpType.REDIRECT_CHANNEL) {
                    return true;
                }
            }
            return false;
        }

        private String messageProperty(int propId) {
            return switch (propId) {
                case HostServiceRegistry.PROP_CONTENT -> message.text();
                case HostServiceRegistry.PROP_CHANNEL ->
                    message.channel() != null ? message.channel() : path;
                case HostServiceRegistry.PROP_DIRECTION -> message.direction().toString();
                case HostServiceRegistry.PROP_TYPE -> message.type().toString();
                case HostServiceRegistry.PROP_LANG_SOURCE -> String.valueOf(message.langSource());
                case HostServiceRegistry.PROP_LANG_TARGET -> String.valueOf(message.langTarget());
                case HostServiceRegistry.PROP_COLOR_MODE -> String.valueOf(message.colorMode());
                case HostServiceRegistry.PROP_FORMAT_PAPI -> String.valueOf(message.formatPapi());
                case HostServiceRegistry.PROP_SLEEP_MILLIS -> String.valueOf(message.sleepMillis());
                case HostServiceRegistry.PROP_CANCELLED -> String.valueOf(message.isCancelled());
                default -> null;
            };
        }

        private String actorProperty(Actor actor, int propId) {
            if (actor == null) {
                return null;
            }
            return switch (propId) {
                case HostServiceRegistry.PROP_ACTOR_NAME -> actor.name();
                case HostServiceRegistry.PROP_ACTOR_UUID -> String.valueOf(actor.uuid());
                case HostServiceRegistry.PROP_ACTOR_LANG -> String.valueOf(actor.language());
                default -> null;
            };
        }

        private String channelProperty(int propId) {
            return channelProperty(channels.resolve(path), path, propId);
        }

        private String channelProperty(Channel channel, String name, int propId) {
            return switch (propId) {
                case HostServiceRegistry.PROP_CHAN_NAME -> name;
                case HostServiceRegistry.PROP_CHAN_RATE ->
                    String.valueOf(channel.rateLimitPerSecond());
                case HostServiceRegistry.PROP_CHAN_SEND_POL -> channel.sendPolicy();
                case HostServiceRegistry.PROP_CHAN_RECV_POL -> channel.receivePolicy();
                default -> null;
            };
        }
    }

    /**
     * Intersects the capabilities a program <em>requests</em> (its
     * {@code .capability} directives) with the capabilities the host
     * <em>grants</em>. The program can never widen its own privileges: a
     * capability the host has not declared is dropped.
     */
    static String[] grantedCapabilities(String[] requested, Set<String> granted) {
        List<String> effective = new ArrayList<>(requested.length);
        for (String cap : requested) {
            if (granted.contains(cap)) {
                effective.add(cap);
            }
        }
        return effective.toArray(new String[0]);
    }

    @Override
    public boolean hasPermission(Actor actor, String permission) {
        return allowed(actor, permission);
    }

    /**
     * @throws UnsupportedOperationException always. iflow VM executes binary programs only.
     * Use {@link #setProgram(ProgramImage)} for hot-reload of .flow files.
     */
    public void setRules(Collection<?> rules) {
        throw new UnsupportedOperationException("iflow VM executes binary .flow programs only. " +
            "Use setProgram(ProgramImage) for hot-reload, or compile rules externally via web editor.");
    }

    public Collection<?> rules() {
        return Collections.emptyList();
    }

    /**
     * Sets the VM program (hot-reload).
     * This replaces setRules for VM-based policies.
     * Program and memory mappings are published atomically.
     */
    public void setProgram(ProgramImage program) {
        Objects.requireNonNull(program, "program");
        // Create the machine's memory and lay the program out on it (boot).
        SoftMMU newMMU = new SoftMMU();
        setupProgramMappings(program, newMMU);
        // Publish the boot image (code/constants) as an immutable snapshot. The
        // machine memory is then mutated in place across messages (D30), so the
        // program's data survives from one message to the next.
        newMMU.freeze();
        // Attach the text screen (D31): a memory-mapped peripheral the BIOS will
        // configure at boot. It starts disabled so it decodes nothing until the
        // BIOS enables it.
        VmDisplay display = new VmDisplay();
        newMMU.attach(display);
        // Attach the BIOS NVRAM (D32): persistent scratch the reset routine uses
        // to tell a cold boot from a warm one (see VmNvram).
        VmNvram nvram = new VmNvram();
        newMMU.attach(nvram);
        // Attach the interrupt controller (D33): latches interrupt lines raised by
        // I/O sources or software, and exposes them to the runtime for dispatch.
        VmPic pic = new VmPic();
        newMMU.attach(pic);
        // The interpreter is stateless (bus/MMU come from the execution context) and
        // the program is immutable, so build it once per program, not per message.
        VmInterpreter interpreter = new VmInterpreter(program, serviceRegistry, new LoggerVmDebug());
        // Atomically publish program + memory + display + nvram + pic + interpreter
        loadedProgramRef.set(new LoadedProgram(program, newMMU, display, nvram, pic, interpreter));
    }

    /** The current machine's text screen (D31), or {@code null} before a program loads. */
    public VmDisplay display() {
        LoadedProgram loaded = loadedProgramRef.get();
        return loaded != null ? loaded.display : null;
    }

    /** The current machine's BIOS NVRAM (D32), or {@code null} before a program loads. */
    public VmNvram nvram() {
        LoadedProgram loaded = loadedProgramRef.get();
        return loaded != null ? loaded.nvram : null;
    }

    /** The current machine's interrupt controller (D33), or {@code null} before a program loads. */
    public VmPic pic() {
        LoadedProgram loaded = loadedProgramRef.get();
        return loaded != null ? loaded.pic : null;
    }

    public ProgramImage program() {
        LoadedProgram loaded = loadedProgramRef.get();
        return loaded != null ? loaded.program : null;
    }

    @Override
    public boolean checkEmissionRateLimit(Message message) {
        String path = message.channel() == null ? "chat" : message.channel();
        var channel = channels.resolve(path);
        Actor emitter = message.sender();

        if (channel.rateLimitPerSecond() > 0) {
            String key = path + "\u0000" + emitter.uuid();
            return rateLimit.tryAcquire(key, channel.rateLimitPerSecond());
        }
        return true;
    }

    @Override
    public long nanosUntilNextRateLimitWindow(Message message) {
        String path = message.channel() == null ? "chat" : message.channel();
        var channel = channels.resolve(path);
        Actor emitter = message.sender();

        if (channel.rateLimitPerSecond() > 0) {
            String key = path + "\u0000" + emitter.uuid();
            return rateLimit.nanosUntilNextWindow(key);
        }
        return 0;
    }

    @Override
    public void close() {
        contextPool.close();
        if (rateLimit != null) {
            rateLimit.close();
        }
    }
}