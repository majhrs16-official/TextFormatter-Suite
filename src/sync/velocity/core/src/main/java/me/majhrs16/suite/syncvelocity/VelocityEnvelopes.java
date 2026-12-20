package me.majhrs16.suite.syncvelocity;

import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.transport.MessageCodec;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Typed bodies of protocol {@code velocity-sync/1} with strict validation. */
public final class VelocityEnvelopes {

    public static final int MAX_NAMES = 4096;

    public enum Stage {
        REGISTER("register"),
        CATALOG("catalog"),
        QUERY("query"),
        ROUTE("route"),
        DELIVERY("delivery");

        private final String wire;

        Stage(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }

        static Stage parse(String wire) throws VelocityPayloadException {
            for (Stage stage : values()) {
                if (stage.wire.equals(wire)) {
                    return stage;
                }
            }
            throw invalid("invalid stage");
        }
    }

    public enum Outcome {
        DELIVERED,
        DUPLICATE,
        REJECTED,
        TIMED_OUT
    }

    public sealed interface Envelope permits Register, RegisterAck, WorldCatalog,
            WorldQuery, WorldReport, Route, Deliver, Ack, Nack, Result, ResultAck {
        VelocityFrameType frameType();
    }

    public record Register(UUID sessionId, int minVersion, int maxVersion,
                           long revision, List<String> worlds, String messageCodec)
            implements Envelope {
        public Register {
            worlds = List.copyOf(worlds);
        }

        @Override public VelocityFrameType frameType() { return VelocityFrameType.REGISTER; }
    }

    public record RegisterAck(UUID sessionId, String server, long proxyTimeMillis)
            implements Envelope {
        @Override public VelocityFrameType frameType() { return VelocityFrameType.REGISTER_ACK; }
    }

    public record WorldCatalog(UUID sessionId, long revision, List<String> worlds)
            implements Envelope {
        public WorldCatalog {
            worlds = List.copyOf(worlds);
        }

        @Override public VelocityFrameType frameType() { return VelocityFrameType.WORLD_CATALOG; }
    }

    public record WorldQuery(String world) implements Envelope {
        @Override public VelocityFrameType frameType() { return VelocityFrameType.WORLD_QUERY; }
    }

    public record WorldReport(UUID replyTo, String world, boolean loaded, long revision)
            implements Envelope {
        @Override public VelocityFrameType frameType() { return VelocityFrameType.WORLD_REPORT; }
    }

    public record Route(UUID messageId, String channel, String type, Message message)
            implements Envelope {
        @Override public VelocityFrameType frameType() { return VelocityFrameType.ROUTE; }
    }

    public record Deliver(UUID messageId, String origin, String channel, String type,
                          String targetWorld, Message message) implements Envelope {
        @Override public VelocityFrameType frameType() { return VelocityFrameType.DELIVER; }
    }

    public record Counts(int considered, int delivered, int queued, int failed, int discarded) {
        public static final Counts ZERO = new Counts(0, 0, 0, 0, 0);
    }

    public record Ack(UUID replyTo, String stage, String target, String world,
                      boolean duplicate, Counts counts) implements Envelope {
        @Override public VelocityFrameType frameType() { return VelocityFrameType.ACK; }
    }

    public record Nack(UUID replyTo, String stage, VelocityErrorCode code,
                       String target, String world, String detail) implements Envelope {
        @Override public VelocityFrameType frameType() { return VelocityFrameType.NACK; }
    }

    public record Result(UUID resultId, UUID messageId, String target, String world,
                         String outcome, VelocityErrorCode code) implements Envelope {
        @Override public VelocityFrameType frameType() { return VelocityFrameType.RESULT; }
    }

    public record ResultAck(UUID replyTo, UUID resultId, UUID messageId,
                            String target, String world) implements Envelope {
        @Override public VelocityFrameType frameType() { return VelocityFrameType.RESULT_ACK; }
    }

    private VelocityEnvelopes() {
    }

    public static byte[] encode(Envelope envelope) throws VelocityPayloadException {
        Objects.requireNonNull(envelope, "envelope");
        VelocityJson.Obj body;
        if (envelope instanceof Register r) {
            body = encodeRegister(r);
        } else if (envelope instanceof RegisterAck r) {
            body = encodeRegisterAck(r);
        } else if (envelope instanceof WorldCatalog r) {
            body = encodeWorldCatalog(r);
        } else if (envelope instanceof WorldQuery r) {
            body = VelocityJson.object("world", VelocityJson.str(
                world(r.world(), "world")));
        } else if (envelope instanceof WorldReport r) {
            body = encodeWorldReport(r);
        } else if (envelope instanceof Route r) {
            body = encodeRoute(r);
        } else if (envelope instanceof Deliver r) {
            body = encodeDeliver(r);
        } else if (envelope instanceof Ack r) {
            body = encodeAck(r);
        } else if (envelope instanceof Nack r) {
            body = encodeNack(r);
        } else if (envelope instanceof Result r) {
            body = encodeResult(r);
        } else if (envelope instanceof ResultAck r) {
            body = encodeResultAck(r);
        } else {
            throw invalid("unsupported envelope");
        }
        byte[] payload = VelocityJson.bytes(body);
        if (payload.length > VelocityFrame.MAX_PAYLOAD_BYTES) {
            throw new VelocityPayloadException(
                VelocityErrorCode.PAYLOAD_TOO_LARGE, "payload too large");
        }
        return payload;
    }

    public static Envelope decode(VelocityFrameType type, byte[] payload)
            throws VelocityPayloadException {
        if (type == null) {
            throw invalid("missing frame type");
        }
        VelocityJson.Obj object;
        try {
            object = VelocityJson.parseObject(payload);
        } catch (VelocityJson.JsonException error) {
            throw invalid("invalid JSON: " + error.getMessage());
        }
        return switch (type) {
            case REGISTER -> decodeRegister(object);
            case REGISTER_ACK -> decodeRegisterAck(object);
            case WORLD_CATALOG -> decodeWorldCatalog(object);
            case WORLD_QUERY -> decodeWorldQuery(object);
            case WORLD_REPORT -> decodeWorldReport(object);
            case ROUTE -> decodeRoute(object);
            case DELIVER -> decodeDeliver(object);
            case ACK -> decodeAck(object);
            case NACK -> decodeNack(object);
            case RESULT -> decodeResult(object);
            case RESULT_ACK -> decodeResultAck(object);
        };
    }

    private static VelocityJson.Obj encodeRegister(Register r) throws VelocityPayloadException {
        if (r.sessionId() == null) {
            throw invalid("missing sessionId");
        }
        versions(r.minVersion(), r.maxVersion());
        revision(r.revision());
        List<String> worlds = names(r.worlds(), "names");
        if (r.messageCodec() == null || r.messageCodec().isBlank()
                || utf8(r.messageCodec()) > 64) {
            throw invalid("invalid messageCodec");
        }
        VelocityJson.Obj worldsJson = VelocityJson.object(
            "revision", VelocityJson.num(r.revision()),
            "names", VelocityJson.strings(worlds));
        VelocityJson.Obj capabilities = VelocityJson.object(
            "messageCodec", VelocityJson.str(r.messageCodec()));
        return VelocityJson.object(
            "sessionId", VelocityJson.str(r.sessionId().toString()),
            "minVersion", VelocityJson.num(r.minVersion()),
            "maxVersion", VelocityJson.num(r.maxVersion()),
            "worlds", worldsJson,
            "capabilities", capabilities);
    }

    private static Register decodeRegister(VelocityJson.Obj o) throws VelocityPayloadException {
        Fields f = fields(o, Set.of("sessionId", "minVersion", "maxVersion",
            "worlds", "capabilities"));
        UUID sessionId = f.uuid("sessionId");
        int min = f.intValue("minVersion");
        int max = f.intValue("maxVersion");
        versions(min, max);
        VelocityJson.Obj worlds = f.object("worlds");
        Fields wf = fields(worlds, Set.of("revision", "names"));
        long revision = revision(wf.longValue("revision"));
        List<String> names = names(wf.array("names"));
        VelocityJson.Obj cap = f.object("capabilities");
        Fields cf = fields(cap, Set.of("messageCodec"));
        String messageCodec = cf.string("messageCodec");
        if (messageCodec.isBlank() || utf8(messageCodec) > 64) {
            throw invalid("invalid messageCodec");
        }
        return new Register(sessionId, min, max, revision, names, messageCodec);
    }

    private static VelocityJson.Obj encodeRegisterAck(RegisterAck r)
            throws VelocityPayloadException {
        if (r.sessionId() == null) {
            throw invalid("missing sessionId");
        }
        return VelocityJson.object(
            "sessionId", VelocityJson.str(r.sessionId().toString()),
            "server", VelocityJson.str(name(r.server(), "server")),
            "proxyTimeMillis", VelocityJson.num(unsigned(r.proxyTimeMillis(), "proxyTimeMillis")));
    }

    private static RegisterAck decodeRegisterAck(VelocityJson.Obj o)
            throws VelocityPayloadException {
        Fields f = fields(o, Set.of("sessionId", "server", "proxyTimeMillis"));
        return new RegisterAck(
            f.uuid("sessionId"),
            name(f.string("server"), "server"),
            f.longValue("proxyTimeMillis"));
    }

    private static VelocityJson.Obj encodeWorldCatalog(WorldCatalog r)
            throws VelocityPayloadException {
        if (r.sessionId() == null) {
            throw invalid("missing sessionId");
        }
        return VelocityJson.object(
            "sessionId", VelocityJson.str(r.sessionId().toString()),
            "revision", VelocityJson.num(revision(r.revision())),
            "worlds", VelocityJson.strings(names(r.worlds(), "worlds")));
    }

    private static WorldCatalog decodeWorldCatalog(VelocityJson.Obj o)
            throws VelocityPayloadException {
        Fields f = fields(o, Set.of("sessionId", "revision", "worlds"));
        return new WorldCatalog(
            f.uuid("sessionId"),
            revision(f.longValue("revision")),
            names(f.array("worlds")));
    }

    private static WorldQuery decodeWorldQuery(VelocityJson.Obj o)
            throws VelocityPayloadException {
        Fields f = fields(o, Set.of("world"));
        return new WorldQuery(world(f.string("world"), "world"));
    }

    private static VelocityJson.Obj encodeWorldReport(WorldReport r)
            throws VelocityPayloadException {
        if (r.replyTo() == null) {
            throw invalid("missing replyTo");
        }
        return VelocityJson.object(
            "replyTo", VelocityJson.str(r.replyTo().toString()),
            "world", VelocityJson.str(world(r.world(), "world")),
            "loaded", VelocityJson.bool(r.loaded()),
            "revision", VelocityJson.num(revision(r.revision())));
    }

    private static WorldReport decodeWorldReport(VelocityJson.Obj o)
            throws VelocityPayloadException {
        Fields f = fields(o, Set.of("replyTo", "world", "loaded", "revision"));
        return new WorldReport(
            f.uuid("replyTo"),
            world(f.string("world"), "world"),
            f.bool("loaded"),
            revision(f.longValue("revision")));
    }

    private static VelocityJson.Obj encodeRoute(Route r) throws VelocityPayloadException {
        if (r.messageId() == null || r.message() == null) {
            throw invalid("missing route fields");
        }
        String channel = channel(r.channel(), "channel");
        String type = type(r.type(), r.message());
        return VelocityJson.object(
            "messageId", VelocityJson.str(r.messageId().toString()),
            "channel", VelocityJson.str(channel),
            "type", VelocityJson.str(type),
            "message", messageJson(r.message()));
    }

    private static Route decodeRoute(VelocityJson.Obj o) throws VelocityPayloadException {
        Fields f = fields(o, Set.of("messageId", "channel", "type", "message"));
        UUID messageId = f.uuid("messageId");
        String channel = channel(f.string("channel"), "channel");
        String typeValue = f.string("type");
        Message message = messageFrom(f.object("message"));
        return new Route(messageId, channel, type(typeValue, message), message);
    }

    private static VelocityJson.Obj encodeDeliver(Deliver r) throws VelocityPayloadException {
        if (r.messageId() == null || r.message() == null) {
            throw invalid("missing deliver fields");
        }
        if (!r.messageId().equals(r.message().id())) {
            throw invalid("message.id differs from messageId");
        }
        String origin = name(r.origin(), "origin");
        String channel = channel(r.channel(), "channel");
        String type = type(r.type(), r.message());
        String targetWorld = r.targetWorld() == null ? null : world(r.targetWorld(), "targetWorld");
        return VelocityJson.object(
            "messageId", VelocityJson.str(r.messageId().toString()),
            "origin", VelocityJson.str(origin),
            "channel", VelocityJson.str(channel),
            "type", VelocityJson.str(type),
            "targetWorld", targetWorld == null
                ? VelocityJson.Null.INSTANCE : VelocityJson.str(targetWorld),
            "message", messageJson(r.message()));
    }

    private static Deliver decodeDeliver(VelocityJson.Obj o) throws VelocityPayloadException {
        Fields f = fields(o, Set.of("messageId", "origin", "channel", "type",
            "targetWorld", "message"));
        UUID messageId = f.uuid("messageId");
        String origin = name(f.string("origin"), "origin");
        String channel = channel(f.string("channel"), "channel");
        String typeValue = f.string("type");
        String targetWorld = f.nullableString("targetWorld");
        if (targetWorld != null) {
            targetWorld = world(targetWorld, "targetWorld");
        }
        Message message = messageFrom(f.object("message"));
        if (!messageId.equals(message.id())) {
            throw invalid("message.id differs from messageId");
        }
        return new Deliver(messageId, origin, channel, type(typeValue, message),
            targetWorld, message);
    }

    private static VelocityJson.Obj encodeAck(Ack r) throws VelocityPayloadException {
        if (r.replyTo() == null || r.counts() == null) {
            throw invalid("missing ack fields");
        }
        Stage stage = stage(r.stage());
        if (stage != Stage.ROUTE && stage != Stage.DELIVERY) {
            throw invalid("ACK stage must be route or delivery");
        }
        String target = r.target() == null ? null : name(r.target(), "target");
        String world = r.world() == null ? null : world(r.world(), "world");
        Counts c = r.counts();
        if (c.considered() < 0 || c.delivered() < 0 || c.queued() < 0
                || c.failed() < 0 || c.discarded() < 0) {
            throw invalid("negative count");
        }
        return VelocityJson.object(
            "replyTo", VelocityJson.str(r.replyTo().toString()),
            "stage", VelocityJson.str(stage.wire()),
            "target", target == null ? VelocityJson.Null.INSTANCE : VelocityJson.str(target),
            "world", world == null ? VelocityJson.Null.INSTANCE : VelocityJson.str(world),
            "duplicate", VelocityJson.bool(r.duplicate()),
            "counts", VelocityJson.object(
                "considered", VelocityJson.num(c.considered()),
                "delivered", VelocityJson.num(c.delivered()),
                "queued", VelocityJson.num(c.queued()),
                "failed", VelocityJson.num(c.failed()),
                "discarded", VelocityJson.num(c.discarded())));
    }

    private static Ack decodeAck(VelocityJson.Obj o) throws VelocityPayloadException {
        Fields f = fields(o, Set.of("replyTo", "stage", "target", "world",
            "duplicate", "counts"));
        UUID replyTo = f.uuid("replyTo");
        Stage stage = stage(f.string("stage"));
        if (stage != Stage.ROUTE && stage != Stage.DELIVERY) {
            throw invalid("ACK stage must be route or delivery");
        }
        String target = nullableName(f.nullableString("target"), "target");
        String world = nullableWorld(f.nullableString("world"));
        boolean duplicate = f.bool("duplicate");
        VelocityJson.Obj counts = f.object("counts");
        Fields cf = fields(counts, Set.of("considered", "delivered", "queued",
            "failed", "discarded"));
        Counts c = new Counts(
            nonNegative(cf.intValue("considered"), "considered"),
            nonNegative(cf.intValue("delivered"), "delivered"),
            nonNegative(cf.intValue("queued"), "queued"),
            nonNegative(cf.intValue("failed"), "failed"),
            nonNegative(cf.intValue("discarded"), "discarded"));
        return new Ack(replyTo, stage.wire(), target, world, duplicate, c);
    }

    private static VelocityJson.Obj encodeNack(Nack r) throws VelocityPayloadException {
        if (r.code() == null || r.detail() == null) {
            throw invalid("missing nack fields");
        }
        Stage stage = stage(r.stage());
        String target = r.target() == null ? null : name(r.target(), "target");
        String world = r.world() == null ? null : world(r.world(), "world");
        if (utf8(r.detail()) > 512) {
            throw invalid("detail exceeds 512 bytes");
        }
        return VelocityJson.object(
            "replyTo", r.replyTo() == null
                ? VelocityJson.Null.INSTANCE : VelocityJson.str(r.replyTo().toString()),
            "stage", VelocityJson.str(stage.wire()),
            "code", VelocityJson.str(r.code().name()),
            "target", target == null ? VelocityJson.Null.INSTANCE : VelocityJson.str(target),
            "world", world == null ? VelocityJson.Null.INSTANCE : VelocityJson.str(world),
            "detail", VelocityJson.str(r.detail()));
    }

    private static Nack decodeNack(VelocityJson.Obj o) throws VelocityPayloadException {
        Fields f = fields(o, Set.of("replyTo", "stage", "code", "target",
            "world", "detail"));
        UUID replyTo = f.nullableUuid("replyTo");
        Stage stage = stage(f.string("stage"));
        VelocityErrorCode code = errorCode(f.string("code"));
        String target = nullableName(f.nullableString("target"), "target");
        String world = nullableWorld(f.nullableString("world"));
        String detail = f.string("detail");
        if (utf8(detail) > 512) {
            throw invalid("detail exceeds 512 bytes");
        }
        return new Nack(replyTo, stage.wire(), code, target, world, detail);
    }

    private static VelocityJson.Obj encodeResult(Result r) throws VelocityPayloadException {
        if (r.resultId() == null || r.messageId() == null || r.outcome() == null) {
            throw invalid("missing result fields");
        }
        Outcome outcome;
        try {
            outcome = Outcome.valueOf(r.outcome());
        } catch (IllegalArgumentException error) {
            throw invalid("invalid outcome");
        }
        String target = name(r.target(), "target");
        String world = r.world() == null ? null : world(r.world(), "world");
        return VelocityJson.object(
            "resultId", VelocityJson.str(r.resultId().toString()),
            "messageId", VelocityJson.str(r.messageId().toString()),
            "target", VelocityJson.str(target),
            "world", world == null ? VelocityJson.Null.INSTANCE : VelocityJson.str(world),
            "outcome", VelocityJson.str(outcome.name()),
            "code", r.code() == null
                ? VelocityJson.Null.INSTANCE : VelocityJson.str(r.code().name()));
    }

    private static Result decodeResult(VelocityJson.Obj o) throws VelocityPayloadException {
        Fields f = fields(o, Set.of("resultId", "messageId", "target",
            "world", "outcome", "code"));
        UUID resultId = f.uuid("resultId");
        UUID messageId = f.uuid("messageId");
        String target = name(f.string("target"), "target");
        String world = nullableWorld(f.nullableString("world"));
        String outcome = f.string("outcome");
        try {
            Outcome.valueOf(outcome);
        } catch (IllegalArgumentException error) {
            throw invalid("invalid outcome");
        }
        String codeText = f.nullableString("code");
        VelocityErrorCode code = codeText == null ? null : errorCode(codeText);
        return new Result(resultId, messageId, target, world, outcome, code);
    }

    private static VelocityJson.Obj encodeResultAck(ResultAck r)
            throws VelocityPayloadException {
        if (r.replyTo() == null || r.resultId() == null || r.messageId() == null) {
            throw invalid("missing result ack fields");
        }
        String target = name(r.target(), "target");
        String world = r.world() == null ? null : world(r.world(), "world");
        return VelocityJson.object(
            "replyTo", VelocityJson.str(r.replyTo().toString()),
            "resultId", VelocityJson.str(r.resultId().toString()),
            "messageId", VelocityJson.str(r.messageId().toString()),
            "target", VelocityJson.str(target),
            "world", world == null ? VelocityJson.Null.INSTANCE : VelocityJson.str(world));
    }

    private static ResultAck decodeResultAck(VelocityJson.Obj o)
            throws VelocityPayloadException {
        Fields f = fields(o, Set.of("replyTo", "resultId", "messageId",
            "target", "world"));
        return new ResultAck(
            f.uuid("replyTo"),
            f.uuid("resultId"),
            f.uuid("messageId"),
            name(f.string("target"), "target"),
            nullableWorld(f.nullableString("world")));
    }

    private static VelocityJson.Obj messageJson(Message message)
            throws VelocityPayloadException {
        try {
            return VelocityJson.parseObject(MessageCodec.toJsonString(message));
        } catch (VelocityJson.JsonException error) {
            throw invalid("invalid message encoding");
        }
    }

    private static Message messageFrom(VelocityJson.Obj object)
            throws VelocityPayloadException {
        try {
            return MessageCodec.fromJson(VelocityJson.stringify(object));
        } catch (RuntimeException error) {
            throw invalid("invalid message payload");
        }
    }

    private static void versions(int min, int max) throws VelocityPayloadException {
        if (min < 1 || max < min) {
            throw invalid("invalid protocol version range");
        }
    }

    private static long revision(long revision) throws VelocityPayloadException {
        if (revision == 0) {
            throw invalid("revision must be positive");
        }
        return revision;
    }

    private static List<String> names(List<String> values, String field)
            throws VelocityPayloadException {
        if (values == null || values.size() > MAX_NAMES) {
            throw invalid(field + " exceeds limit");
        }
        Set<String> unique = new HashSet<>();
        List<String> normalized = new ArrayList<>(values.size());
        for (String value : values) {
            String checked = world(value, field);
            if (!unique.add(checked)) {
                throw invalid("duplicate " + field);
            }
            normalized.add(checked);
        }
        return List.copyOf(normalized);
    }

    private static List<String> names(VelocityJson.Arr array)
            throws VelocityPayloadException {
        if (array.values().size() > MAX_NAMES) {
            throw invalid("names exceed limit");
        }
        Set<String> unique = new HashSet<>();
        List<String> values = new ArrayList<>();
        for (VelocityJson.Value value : array.values()) {
            if (!(value instanceof VelocityJson.Str string)) {
                throw invalid("name must be string");
            }
            String checked = world(string.value(), "world");
            if (!unique.add(checked)) {
                throw invalid("duplicate world");
            }
            values.add(checked);
        }
        return List.copyOf(values);
    }

    static String name(String value, String field) throws VelocityPayloadException {
        if (value == null || value.isBlank() || utf8(value) > 64
                || !value.equals(value.trim()) || hasControl(value)) {
            throw invalid("invalid " + field);
        }
        return value;
    }

    static String channel(String value, String field) throws VelocityPayloadException {
        if (value == null || value.isBlank() || utf8(value) > 128
                || hasControl(value) || value.indexOf('*') >= 0 || value.indexOf('?') >= 0) {
            throw invalid("invalid " + field);
        }
        return value;
    }

    static String type(String value, Message message) throws VelocityPayloadException {
        if (value == null || value.isBlank() || utf8(value) > 128 || hasControl(value)) {
            throw invalid("invalid type");
        }
        if (!value.equals(message.type().name())) {
            throw invalid("type does not match message.type");
        }
        return value;
    }

    static String world(String value, String field) throws VelocityPayloadException {
        if (value == null || value.isEmpty() || utf8(value) > 128
                || !value.equals(value.trim()) || hasControl(value)) {
            throw invalid("invalid " + field);
        }
        return value;
    }

    private static String nullableWorld(String value) throws VelocityPayloadException {
        return value == null ? null : world(value, "world");
    }

    private static String nullableName(String value, String field)
            throws VelocityPayloadException {
        return value == null ? null : name(value, field);
    }

    private static Stage stage(String value) throws VelocityPayloadException {
        for (Stage stage : Stage.values()) {
            if (stage.wire().equals(value)) {
                return stage;
            }
        }
        throw invalid("invalid stage");
    }

    private static VelocityErrorCode errorCode(String value) throws VelocityPayloadException {
        try {
            return VelocityErrorCode.valueOf(value);
        } catch (IllegalArgumentException error) {
            throw invalid("invalid error code");
        }
    }

    private static int nonNegative(int value, String field) throws VelocityPayloadException {
        if (value < 0) {
            throw invalid("negative " + field);
        }
        return value;
    }

    private static boolean hasControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isISOControl(c)) {
                return true;
            }
        }
        return false;
    }

    private static int utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static long unsigned(long value, String field) throws VelocityPayloadException {
        if (value < 0) {
            throw invalid("invalid " + field);
        }
        return value;
    }

    private static VelocityPayloadException invalid(String detail) {
        return new VelocityPayloadException(VelocityErrorCode.INVALID_PAYLOAD, detail);
    }

    private static Fields fields(VelocityJson.Obj object, Set<String> expected)
            throws VelocityPayloadException {
        Set<String> keys = object.fields().keySet();
        if (!keys.equals(expected)) {
            Set<String> extra = new LinkedHashSet<>(keys);
            extra.removeAll(expected);
            if (!extra.isEmpty()) {
                throw invalid("unknown field: " + extra.iterator().next());
            }
            Set<String> missing = new LinkedHashSet<>(expected);
            missing.removeAll(keys);
            throw invalid("missing field: " + missing.iterator().next());
        }
        return new Fields(object);
    }

    private static final class Fields {
        private final VelocityJson.Obj object;

        Fields(VelocityJson.Obj object) {
            this.object = object;
        }

        private VelocityJson.Value require(String key) throws VelocityPayloadException {
            VelocityJson.Value value = object.get(key);
            if (value == null || value == VelocityJson.Null.INSTANCE) {
                throw invalid("null/missing " + key);
            }
            return value;
        }

        String string(String key) throws VelocityPayloadException {
            if (!(require(key) instanceof VelocityJson.Str string)) {
                throw invalid(key + " must be string");
            }
            return string.value();
        }

        String nullableString(String key) throws VelocityPayloadException {
            VelocityJson.Value value = object.get(key);
            if (value == null) {
                throw invalid("missing " + key);
            }
            if (value == VelocityJson.Null.INSTANCE) {
                return null;
            }
            if (!(value instanceof VelocityJson.Str string)) {
                throw invalid(key + " must be string or null");
            }
            return string.value();
        }

        UUID uuid(String key) throws VelocityPayloadException {
            return parseUuid(string(key));
        }

        UUID nullableUuid(String key) throws VelocityPayloadException {
            String value = nullableString(key);
            return value == null ? null : parseUuid(value);
        }

        private UUID parseUuid(String value) throws VelocityPayloadException {
            if (value.length() != 36) {
                throw invalid("invalid uuid");
            }
            try {
                return UUID.fromString(value);
            } catch (IllegalArgumentException error) {
                throw invalid("invalid uuid");
            }
        }

        VelocityJson.Obj object(String key) throws VelocityPayloadException {
            if (!(require(key) instanceof VelocityJson.Obj object)) {
                throw invalid(key + " must be object");
            }
            return object;
        }

        VelocityJson.Arr array(String key) throws VelocityPayloadException {
            if (!(require(key) instanceof VelocityJson.Arr array)) {
                throw invalid(key + " must be array");
            }
            return array;
        }

        boolean bool(String key) throws VelocityPayloadException {
            if (!(require(key) instanceof VelocityJson.Bool bool)) {
                throw invalid(key + " must be boolean");
            }
            return bool.value();
        }

        long longValue(String key) throws VelocityPayloadException {
            if (!(require(key) instanceof VelocityJson.Num number)) {
                throw invalid(key + " must be integer");
            }
            return number.bits();
        }

        int intValue(String key) throws VelocityPayloadException {
            long value = longValue(key);
            if (Long.compareUnsigned(value, Integer.MAX_VALUE) > 0) {
                throw invalid(key + " exceeds int range");
            }
            return (int) value;
        }
    }
}
