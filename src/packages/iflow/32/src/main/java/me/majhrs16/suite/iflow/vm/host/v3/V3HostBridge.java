package me.majhrs16.suite.iflow.vm.host.v3;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import me.majhrs16.suite.api.channel.Channel;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.iflow.TlvCodec;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.ColorMode;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.spi.SyncBus;
import me.majhrs16.suite.api.sync.HostActionContext;
import me.majhrs16.suite.api.sync.SyncBridgeCodec;
import me.majhrs16.suite.api.sync.Principal;
import me.majhrs16.suite.api.sync.SyncCall;
import me.majhrs16.suite.api.sync.SyncResult;
import me.majhrs16.suite.api.sync.SyncSurface;

/**
 * Host bridge of the {@code iflow-32} router.
 *
 * <p>One instance owns the open message units of one VM. A unit is a
 * {@code (message × recipient)} pair identified by its {@code MIDENT}: the
 * shared bridge resolves properties, permissions and message ids against that
 * unit, while {@link HostContext} keeps the provisional write set and the
 * single {@code ROUTE_DECISION} latch per handle. Two units never share state,
 * even when the VM runs them on different cores.</p>
 *
 * <p>The bridge is not the per-unit journal. {@link #propertyWrite} is
 * implemented by {@link HostContext}; if called directly it fails instead of
 * pretending to store a write. Committed writes arrive through
 * {@link #commitRouteDecision} together with the unit decision as one atomic
 * operation. A host action may return a working {@link Message} (for example
 * {@code textformatter.channel.set}); the bridge applies it to the unit so
 * read-your-writes holds and the unit still commits or aborts as a whole.</p>
 *
 * <p>Only verified policy identities are registered in the
 * {@code PIDENT 1..0xFFFFFFFE} range. {@code PIDENT 0} is the event bus and
 * never receives a {@code HOST} capability; {@code 0xFFFFFFFF} is invalid.</p>
 */
public final class V3HostBridge implements HostBridge {

    /** Route decision latched by one unit, in ABI target codes. */
    public record Decision(int target, String reason, String error) {
    }

    private static final class Unit {
        private volatile Message message;
        private final Message originalMessage;
        private final Actor emitter;
        private final Actor recipient;
        private volatile Decision decision;
        private volatile boolean invalidated;

        private Unit(Message message, Actor emitter, Actor recipient) {
            this.message = Objects.requireNonNull(message, "message");
            this.originalMessage = message;
            this.emitter = Objects.requireNonNull(emitter, "emitter");
            this.recipient = Objects.requireNonNull(recipient, "recipient");
        }

        private void invalidateLocked() {
            invalidated = true;
            decision = null;
            message = originalMessage;
        }
    }

    private final ChannelRegistry channels;
    private final PermissionChecker permissions;
    private final Supplier<SyncBus> syncBus;
    private final Map<Integer, ProgramIdentity> programs;
    private final Map<Integer, Unit> units = new ConcurrentHashMap<>();

    public V3HostBridge(ChannelRegistry channels,
                        PermissionChecker permissions,
                        Supplier<SyncBus> syncBus,
                        Map<Integer, ProgramIdentity> programs) {
        this.channels = Objects.requireNonNull(channels, "channels");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        this.syncBus = Objects.requireNonNull(syncBus, "syncBus");
        this.programs = requirePrograms(programs);
    }

    private static Map<Integer, ProgramIdentity> requirePrograms(
            Map<Integer, ProgramIdentity> programs) {
        Objects.requireNonNull(programs, "programs");
        Map<Integer, ProgramIdentity> copy = new LinkedHashMap<>();
        for (Map.Entry<Integer, ProgramIdentity> entry : programs.entrySet()) {
            int pident = Objects.requireNonNull(entry.getKey(), "pident");
            if (pident == 0) {
                throw new IllegalArgumentException(
                        "PIDENT 0 is the event bus and has no HOST identity");
            }
            if (pident == -1) {
                throw new IllegalArgumentException(
                        "PIDENT must be 1..0xFFFFFFFE for HOST: "
                                + Integer.toUnsignedString(pident));
            }
            copy.put(pident, Objects.requireNonNull(entry.getValue(), "identity"));
        }
        return Map.copyOf(copy);
    }

    /**
     * Opens one unit. Reusing a handle that is still open fails: the host must
     * commit or abort the previous unit first.
     */
    public void open(int mident, Message message, Actor emitter, Actor recipient) {
        Unit unit = new Unit(message, emitter, recipient);
        if (units.putIfAbsent(mident, unit) != null) {
            throw new IllegalStateException("message unit already open: " + mident);
        }
    }

    /** Closes a unit and discards its provisional state. */
    public void close(int mident) {
        units.remove(mident);
    }

    /** @return decision latched by the committed unit, if any. */
    public Optional<Decision> decision(int mident) {
        Unit unit = units.get(mident);
        return unit == null ? Optional.empty() : Optional.ofNullable(unit.decision);
    }

    /** @return working message of the unit, including committed writes. */
    public Optional<Message> message(int mident) {
        Unit unit = units.get(mident);
        return unit == null ? Optional.empty() : Optional.of(unit.message);
    }

    @Override
    public boolean verifyProgram(int pident) {
        return programs.containsKey(pident);
    }

    @Override
    public boolean verifyMessage(int mident) {
        return units.containsKey(mident);
    }

    @Override
    public Set<String> capabilities(int pident) {
        ProgramIdentity identity = programs.get(pident);
        return identity == null ? Set.of() : identity.capabilities();
    }

    @Override
    public Optional<TlvCodec.TlvValue> propertyRead(int pident, int mident,
                                                   String scope, String property,
                                                   Map<String, TlvCodec.TlvValue> arguments)
            throws HostServiceException {
        return read(requireUnit(mident), scope, property);
    }

    @Override
    public void propertyWrite(int pident, int mident, String scope, String property,
                              TlvCodec.TlvValue value) throws HostServiceException {
        throw HostServiceException.unsupported(
                "PROPERTY_WRITE belongs to the per-unit journal of MIDENT " + mident);
    }

    @Override
    public void validatePropertyWrite(int pident, int mident, String scope, String property,
                                      TlvCodec.TlvValue value) throws HostServiceException {
        Unit unit = requireUnit(mident);
        synchronized (unit) {
            if (unit.invalidated) {
                throw HostServiceException.conflict(
                        "DECISION_CONFLICT: the unit was invalidated");
            }
        }
        HostProperties.Writability writability = HostProperties.writability(scope, property);
        if (writability == HostProperties.Writability.UNKNOWN) {
            throw HostServiceException.notFound(
                    "unknown property: " + scope + "." + property);
        }
        if (writability == HostProperties.Writability.READ_ONLY) {
            throw HostServiceException.denied(
                    "read-only property: " + scope + "." + property);
        }
        requireValueType(scope, property, value);
    }

    @Override
    public void commitRouteDecision(int pident, int mident, int target,
                                    String reason, String error,
                                    List<PropertyWrite> writes)
            throws HostServiceException {
        if (target < HostAbi.TARGET_DELIVER || target > HostAbi.TARGET_ERROR) {
            throw HostServiceException.invalidArgument("unknown route target: " + target);
        }
        Objects.requireNonNull(writes, "writes");
        if (target != HostAbi.TARGET_DELIVER && !writes.isEmpty()) {
            throw HostServiceException.invalidArgument(
                    "property writes require a DELIVER decision");
        }
        for (PropertyWrite write : writes) {
            if (write.mident() != mident) {
                throw HostServiceException.invalidArgument(
                        "write MIDENT does not match the decision unit");
            }
        }
        Unit unit = requireUnit(mident);
        synchronized (unit) {
            if (unit.invalidated) {
                throw HostServiceException.conflict(
                        "DECISION_CONFLICT: the unit was invalidated");
            }
            if (unit.decision != null) {
                unit.invalidateLocked();
                throw HostServiceException.conflict(
                        "DECISION_CONFLICT: the unit already has a ROUTE_DECISION");
            }
            Message.Builder builder = null;
            if (target == HostAbi.TARGET_DELIVER && !writes.isEmpty()) {
                builder = unit.message.toBuilder();
                for (PropertyWrite write : writes) {
                    if (!HostProperties.SCOPE_MESSAGE.equals(write.scope())) {
                        throw HostServiceException.denied(
                                "scope is read-only: " + write.scope());
                    }
                    applyToBuilder(builder, write);
                }
            }
            // Build and validate before touching the unit: the decision and
            // its write set are visible together or not at all.
            Message committed = builder == null ? null : builder.build();
            if (committed != null) {
                unit.message = committed;
            }
            unit.decision = new Decision(target, reason, error);
        }
    }

    @Override
    public boolean propertyExists(int pident, int mident, String scope, String property)
            throws HostServiceException {
        return read(requireUnit(mident), scope, property).isPresent();
    }

    @Override
    public boolean permissionCheck(int pident, int mident, String actor,
                                   String channel, String permission) {
        if (actor == null || actor.isBlank()
                || channel == null || channel.isBlank()
                || permission == null || permission.isBlank()
                || !channels.has(channel)) {
            return false;
        }
        return permissions.has(Actor.unknown(actor), permission);
    }

    @Override
    public void routeDecision(int pident, int mident, int target, String reason, String error)
            throws HostServiceException {
        Unit unit = requireUnit(mident);
        if (target < HostAbi.TARGET_DELIVER || target > HostAbi.TARGET_ERROR) {
            throw HostServiceException.invalidArgument("unknown route target: " + target);
        }
        synchronized (unit) {
            if (unit.invalidated || unit.decision != null) {
                if (!unit.invalidated) {
                    unit.invalidateLocked();
                }
                throw HostServiceException.conflict(
                        "DECISION_CONFLICT: the unit already has a ROUTE_DECISION");
            }
            unit.decision = new Decision(target, reason, error);
        }
    }

    @Override
    public TlvCodec.TlvValue transformApply(int pident, int mident, String kind,
                                            TlvCodec.TlvValue input)
            throws HostServiceException {
        throw HostServiceException.unsupported(
                "TRANSFORM_APPLY is not configured for iflow-32: kind=" + kind);
    }

    @Override
    public String messageId(int mident) throws HostServiceException {
        return requireUnit(mident).message.id().toString();
    }

    @Override
    public Optional<List<SyncSurface>> syncSurfaces(int pident) {
        SyncBus bus = syncBus.get();
        return bus == null ? Optional.empty() : Optional.of(List.copyOf(bus.surfaces()));
    }

    @Override
    public SyncResult syncInvoke(int pident, int mident, String backend, String action,
                                 TlvCodec.TlvValue args, String idempotencyKey,
                                 String reason) throws HostServiceException {
        SyncBus bus = syncBus.get();
        if (bus == null) {
            return new SyncResult.Unsupported("sync bus is not installed");
        }
        ProgramIdentity identity = programs.get(pident);
        if (identity == null) {
            return new SyncResult.Unsupported("the program has no verified HOST identity");
        }
        Unit unit = requireUnit(mident);
        synchronized (unit) {
            if (unit.invalidated) {
                return new SyncResult.Conflict(
                        "DECISION_CONFLICT: the unit was invalidated");
            }
        }
        Map<String, Object> javaArgs = new LinkedHashMap<>();
        args.asMap().forEach((key, value) ->
                javaArgs.put(key, SyncBridgeCodec.decodeValue(value)));
        SyncCall call;
        try {
            call = new SyncCall(backend, action, javaArgs, new Principal.Program(identity.sha256()),
                    idempotencyKey == null ? mident + ":" + backend + "." + action : idempotencyKey,
                    reason == null ? "iflow-32 program " + identity.sha256() : reason);
        } catch (IllegalArgumentException failure) {
            return new SyncResult.InvalidArgument(failure.getMessage());
        }
        try {
            SyncResult result;
            if (bus.sinkNames().contains(backend)) {
                result = bus.invoke(call);
            } else {
                result = bus.invokeHost(call, new HostActionContext(
                        unit.message, unit.emitter, unit.recipient, channels, permissions));
            }
            return applyActionValue(unit, result);
        } catch (RuntimeException failure) {
            return new SyncResult.HostFailure("sync bridge failure: " + failure.getMessage());
        }
    }

    /**
     * Applies a working message returned by a host action. A second channel
     * change in the same unit is a {@code DECISION_CONFLICT} and rejects the
     * whole unit instead of delivering a partial mutation.
     */
    private static SyncResult applyActionValue(Unit unit, SyncResult result) {
        if (!(result instanceof SyncResult.Ok ok)
                || !(ok.value() instanceof Message updated)) {
            return result;
        }
        synchronized (unit) {
            if (unit.invalidated) {
                return new SyncResult.Conflict(
                        "DECISION_CONFLICT: the unit was invalidated");
            }
            boolean alreadyMutated = !Objects.equals(
                    unit.originalMessage.channel(), unit.message.channel());
            boolean changesChannel = !Objects.equals(
                    unit.message.channel(), updated.channel());
            if (alreadyMutated && changesChannel) {
                unit.invalidateLocked();
                return new SyncResult.Conflict(
                        "DECISION_CONFLICT: the channel was already mutated in this unit");
            }
            unit.message = updated;
        }
        return new SyncResult.Ok(null);
    }

    private Unit requireUnit(int mident) throws HostServiceException {
        Unit unit = units.get(mident);
        if (unit == null) {
            throw HostServiceException.notFound("no open message unit: " + mident);
        }
        return unit;
    }

    private Optional<TlvCodec.TlvValue> read(Unit unit, String scope, String property) {
        if (HostProperties.writability(scope, property) == HostProperties.Writability.UNKNOWN) {
            return Optional.empty();
        }
        if (HostProperties.SCOPE_MESSAGE.equals(scope)) {
            Message message = unit.message;
            return Optional.of(switch (property) {
                case HostProperties.MESSAGE_CONTENT -> TlvCodec.stringValue(message.text());
                case HostProperties.MESSAGE_CHANNEL -> nullableString(message.channel());
                case HostProperties.MESSAGE_DIRECTION ->
                        TlvCodec.stringValue(message.direction().kind().name());
                case HostProperties.MESSAGE_TYPE -> TlvCodec.stringValue(message.type().name());
                case HostProperties.MESSAGE_LANG_SOURCE -> nullableString(code(message.langSource()));
                case HostProperties.MESSAGE_LANG_TARGET -> nullableString(code(message.langTarget()));
                case HostProperties.MESSAGE_COLOR_MODE ->
                        nullableString(message.colorMode() == null
                                ? null : message.colorMode().name());
                case HostProperties.MESSAGE_FORMAT_PAPI ->
                        TlvCodec.boolValue(message.formatPapi());
                case HostProperties.MESSAGE_TRANSLATE ->
                        TlvCodec.boolValue(message.shouldTranslate());
                default -> throw new IllegalStateException("unreachable property: " + property);
            });
        }
        if (HostProperties.SCOPE_EMITTER.equals(scope)) {
            return Optional.of(actorProperty(unit.emitter, property));
        }
        if (HostProperties.SCOPE_RECIPIENT.equals(scope)) {
            return Optional.of(actorProperty(unit.recipient, property));
        }
        return channelOf(unit.message).map(channel -> switch (property) {
            case HostProperties.CHANNEL_NAME -> TlvCodec.stringValue(channel.name());
            case HostProperties.CHANNEL_RATE ->
                    TlvCodec.i64Value(channel.rateLimitPerSecond());
            case HostProperties.CHANNEL_SEND_POLICY -> nullableString(channel.sendPolicy());
            case HostProperties.CHANNEL_RECEIVE_POLICY -> nullableString(channel.receivePolicy());
            default -> throw new IllegalStateException("unreachable property: " + property);
        });
    }

    private Optional<Channel> channelOf(Message message) {
        String path = message.channel();
        if (path == null || path.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(channels.resolve(path));
    }

    private static TlvCodec.TlvValue actorProperty(Actor actor, String property) {
        return switch (property) {
            case HostProperties.ACTOR_NAME -> TlvCodec.stringValue(actor.name());
            case HostProperties.ACTOR_UUID ->
                    nullableString(actor.uuid() == null ? null : actor.uuid().toString());
            case HostProperties.ACTOR_LANGUAGE -> nullableString(code(actor.language()));
            default -> throw new IllegalStateException("unreachable property: " + property);
        };
    }

    private static TlvCodec.TlvValue nullableString(String value) {
        return value == null ? TlvCodec.nullValue() : TlvCodec.stringValue(value);
    }

    private static String code(Language language) {
        return language == null ? null : language.code();
    }

    private static void requireValueType(String scope, String property, TlvCodec.TlvValue value)
            throws HostServiceException {
        if (!HostProperties.SCOPE_MESSAGE.equals(scope)) {
            throw HostServiceException.denied("scope is read-only: " + scope);
        }
        switch (property) {
            case HostProperties.MESSAGE_CONTENT -> {
                if (value.type() != TlvCodec.TYPE_STRING) {
                    throw HostServiceException.invalidArgument("content must be a TLV string");
                }
            }
            case HostProperties.MESSAGE_LANG_SOURCE, HostProperties.MESSAGE_LANG_TARGET -> {
                if (value.type() != TlvCodec.TYPE_STRING
                        || Language.of(value.asString()).isEmpty()) {
                    throw HostServiceException.invalidArgument(
                            property + " must be a known language code");
                }
            }
            case HostProperties.MESSAGE_COLOR_MODE -> {
                if (value.type() != TlvCodec.TYPE_STRING
                        || ColorMode.of(value.asString()).isEmpty()) {
                    throw HostServiceException.invalidArgument(
                            "colorMode must be a known color mode");
                }
            }
            case HostProperties.MESSAGE_FORMAT_PAPI, HostProperties.MESSAGE_TRANSLATE -> {
                if (value.type() != TlvCodec.TYPE_BOOL) {
                    throw HostServiceException.invalidArgument(property + " must be a TLV bool");
                }
            }
            default -> throw HostServiceException.notFound("unknown property: " + property);
        }
    }

    private static void applyToBuilder(Message.Builder builder, PropertyWrite write)
            throws HostServiceException {
        String property = write.property();
        TlvCodec.TlvValue value = write.value();
        try {
            switch (property) {
                case HostProperties.MESSAGE_CONTENT -> builder.text(value.asString());
                case HostProperties.MESSAGE_LANG_SOURCE ->
                        builder.langSource(Language.of(value.asString()).orElseThrow());
                case HostProperties.MESSAGE_LANG_TARGET ->
                        builder.langTarget(Language.of(value.asString()).orElseThrow());
                case HostProperties.MESSAGE_COLOR_MODE ->
                        builder.colorMode(ColorMode.of(value.asString()).orElseThrow());
                case HostProperties.MESSAGE_FORMAT_PAPI -> builder.formatPapi(value.asBool());
                case HostProperties.MESSAGE_TRANSLATE -> builder.translate(value.asBool());
                default -> throw HostServiceException.notFound(
                        "unknown property: " + write.scope() + "." + property);
            }
        } catch (IllegalStateException | IllegalArgumentException failure) {
            throw HostServiceException.invalidArgument(
                    "invalid value for " + property + ": " + failure.getMessage());
        }
    }
}
