package me.majhrs16.suite.syncvelocity;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Channel;
import me.majhrs16.suite.api.message.Direction;
import me.majhrs16.suite.api.message.Formats;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityEnvelopesTest {

    private static final UUID ID1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ID2 = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static Message message(UUID id) {
        Actor sender = new Actor(ID1, "Alice", Actor.ActorKind.PLAYER, Language.ES, null);
        Actor target = new Actor(ID2, "Bob", Actor.ActorKind.PLAYER, Language.EN, null);
        return Message.builder()
            .id(id)
            .type(MessageType.CHAT)
            .sender(sender)
            .direction(Direction.specific(Channel.PRIVATE, target))
            .messages(new Formats(new String[]{"hola"}, new String[]{"<verde>%ct_messages%"}))
            .toolTips(new Formats(new String[]{"tip"}, new String[]{"<hover>tip</hover>"}))
            .build();
    }

    private static void roundTrip(VelocityEnvelopes.Envelope envelope) throws Exception {
        byte[] encoded = VelocityEnvelopes.encode(envelope);
        VelocityEnvelopes.Envelope decoded =
            VelocityEnvelopes.decode(envelope.frameType(), encoded);
        assertEquals(envelope.frameType(), decoded.frameType());
        assertArrayEquals(encoded, VelocityEnvelopes.encode(decoded));
    }

    @Test
    void roundTripsAllEnvelopeTypes() throws Exception {
        Message msg = message(ID2);
        roundTrip(new VelocityEnvelopes.Register(
            ID1, 1, 1, 3, List.of("world", "world_nether"), "v1"));
        roundTrip(new VelocityEnvelopes.RegisterAck(ID1, "survival", 1_700_000_000_000L));
        roundTrip(new VelocityEnvelopes.WorldCatalog(ID1, 4, List.of("world_nether")));
        roundTrip(new VelocityEnvelopes.WorldQuery("world_nether"));
        roundTrip(new VelocityEnvelopes.WorldReport(ID1, "world_nether", true, 5));
        roundTrip(new VelocityEnvelopes.Route(ID2, "chat.global", "CHAT", msg));
        roundTrip(new VelocityEnvelopes.Deliver(
            ID2, "survival", "chat.global", "CHAT", "world_nether", msg));
        roundTrip(new VelocityEnvelopes.Ack(
            ID1, "route", null, null, false, VelocityEnvelopes.Counts.ZERO));
        roundTrip(new VelocityEnvelopes.Ack(
            ID1, "delivery", "survival", "world_nether", true,
            new VelocityEnvelopes.Counts(1, 1, 0, 0, 0)));
        roundTrip(new VelocityEnvelopes.Nack(
            ID1, "route", VelocityErrorCode.NO_ROUTE, null, null, "sin ruta"));
        roundTrip(new VelocityEnvelopes.Nack(
            null, "register", VelocityErrorCode.INVALID_PAYLOAD, null, null, "bad"));
        roundTrip(new VelocityEnvelopes.Result(
            ID1, ID2, "survival", "world_nether", "DELIVERED", null));
        roundTrip(new VelocityEnvelopes.Result(
            ID1, ID2, "survival", null, "TIMED_OUT", VelocityErrorCode.DELIVERY_FAILED));
        roundTrip(new VelocityEnvelopes.ResultAck(
            ID1, ID2, ID2, "survival", null));
    }

    @Test
    void rejectsExtraMissingDuplicateAndDeepJson() {
        assertInvalid(() -> VelocityEnvelopes.decode(VelocityFrameType.WORLD_QUERY,
            "{\"world\":\"a\",\"extra\":1}".getBytes(StandardCharsets.UTF_8)));
        assertInvalid(() -> VelocityEnvelopes.decode(VelocityFrameType.WORLD_QUERY,
            "{\"world\":\"a\",\"world\":\"b\"}".getBytes(StandardCharsets.UTF_8)));
        assertInvalid(() -> VelocityEnvelopes.decode(VelocityFrameType.WORLD_QUERY,
            "{}".getBytes(StandardCharsets.UTF_8)));
        assertInvalid(() -> VelocityEnvelopes.decode(VelocityFrameType.WORLD_QUERY,
            "{\"world\":null}".getBytes(StandardCharsets.UTF_8)));
        assertInvalid(() -> VelocityEnvelopes.decode(VelocityFrameType.WORLD_QUERY,
            "{\"world\":[1,2]}".getBytes(StandardCharsets.UTF_8)));
        String deep = "{\"world\":" + "[".repeat(17) + "0" + "]".repeat(17) + "}";
        assertInvalid(() -> VelocityEnvelopes.decode(VelocityFrameType.WORLD_QUERY,
            deep.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void validatesNamesWorldsChannelsAndUuids() {
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.WorldQuery("")));
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.WorldQuery(" " + "a")));
        assertInvalid(() -> VelocityEnvelopes.encode(
            new VelocityEnvelopes.WorldQuery("x".repeat(129))));
        assertInvalid(() -> VelocityEnvelopes.encode(
            new VelocityEnvelopes.WorldQuery("bad\u0001world")));
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.WorldCatalog(
            ID1, 0, List.of("world"))));
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.WorldCatalog(
            ID1, 1, List.of("world", "world"))));
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.RegisterAck(
            ID1, " server", 1)));
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.RegisterAck(
            ID1, "server", -1)));
        assertInvalid(() -> VelocityEnvelopes.decode(VelocityFrameType.REGISTER,
            "{\"sessionId\":\"short\",\"minVersion\":1,\"maxVersion\":1,\"worlds\":{\"revision\":1,\"names\":[]},\"capabilities\":{\"messageCodec\":\"v1\"}}"
                .getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void validatesTypeMatchAndDeliverIdentity() {
        Message msg = message(ID2);
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.Route(
            ID2, "chat.global", "CONSOLE", msg)));
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.Deliver(
            ID1, "survival", "chat.global", "CHAT", null, msg)));
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.Route(
            ID2, "chat.*", "CHAT", msg)));
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.Deliver(
            ID2, "survival", "chat.global", "CHAT", "", msg)));
    }

    @Test
    void validatesCountsStagesCodesAndDetailLimit() {
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.Ack(
            ID1, "query", null, null, false, VelocityEnvelopes.Counts.ZERO)));
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.Ack(
            ID1, "delivery", null, null, false,
            new VelocityEnvelopes.Counts(-1, 0, 0, 0, 0))));
        assertInvalid(() -> VelocityEnvelopes.encode(new VelocityEnvelopes.Nack(
            ID1, "route", VelocityErrorCode.NO_ROUTE, null, null, "x".repeat(513))));
        assertInvalid(() -> VelocityEnvelopes.decode(VelocityFrameType.NACK,
            "{\"replyTo\":null,\"stage\":\"route\",\"code\":\"BOGUS\",\"target\":null,\"world\":null,\"detail\":\"x\"}"
                .getBytes(StandardCharsets.UTF_8)));
        assertInvalid(() -> VelocityEnvelopes.decode(VelocityFrameType.RESULT,
            "{\"resultId\":\"11111111-1111-1111-1111-111111111111\",\"messageId\":\"22222222-2222-2222-2222-222222222222\",\"target\":\"survival\",\"world\":null,\"outcome\":\"UNKNOWN\",\"code\":null}"
                .getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void oversizedEnvelopeFailsWithPayloadTooLarge() {
        List<String> worlds = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            worlds.add(String.format("%0" + 120 + "d", i));
        }
        VelocityEnvelopes.Register register = new VelocityEnvelopes.Register(
            ID1, 1, 1, 1, worlds, "v1");
        VelocityPayloadException error = assertThrows(VelocityPayloadException.class,
            () -> VelocityEnvelopes.encode(register));
        assertEquals(VelocityErrorCode.PAYLOAD_TOO_LARGE, error.code());
    }

    @Test
    void wireShapeHasNoOriginAndUsesNullTokens() throws Exception {
        Message msg = message(ID2);
        String deliver = new String(VelocityEnvelopes.encode(new VelocityEnvelopes.Deliver(
            ID2, "survival", "chat.global", "CHAT", null, msg)), StandardCharsets.UTF_8);
        assertTrue(deliver.contains("\"targetWorld\":null"));
        assertTrue(!deliver.contains("\"origin\"") || !deliver.contains("\"remoteMessageId\""));
        String nack = new String(VelocityEnvelopes.encode(new VelocityEnvelopes.Nack(
            null, "route", VelocityErrorCode.NO_ROUTE, null, null, "x")),
            StandardCharsets.UTF_8);
        assertTrue(nack.contains("\"replyTo\":null"));
    }

    private static void assertInvalid(Executable executable) {
        VelocityPayloadException error = assertThrows(VelocityPayloadException.class, executable);
        assertEquals(VelocityErrorCode.INVALID_PAYLOAD, error.code());
    }
}
