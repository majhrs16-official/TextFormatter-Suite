package me.majhrs16.suite.transport;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Channel;
import me.majhrs16.suite.api.message.ColorMode;
import me.majhrs16.suite.api.message.Direction;
import me.majhrs16.suite.api.message.Formats;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageOrigin;
import me.majhrs16.suite.api.message.MessageType;
import me.majhrs16.suite.api.pipeline.OutputPlan;
import me.majhrs16.suite.api.pipeline.ParallelMode;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MessageCodecLosslessTest {

    private static final UUID SENDER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID RECIPIENT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Test
    void preservesFormatsTooltipFormatsActorLanguageAndSpecificChannel() {
        Actor sender = new Actor(SENDER_ID, "Alice", Actor.ActorKind.PLAYER, Language.ES, null);
        Actor recipient = new Actor(
            RECIPIENT_ID, "Bob", Actor.ActorKind.PLAYER, Language.EN, null);
        Formats body = new Formats(
            new String[]{"hola", "mundo"},
            new String[]{"<verde>%ct_messages%", "<rojo>%ct_messages%", "<extra>"});
        Formats tooltips = new Formats(
            new String[]{"pista"},
            new String[]{"<hover>pista</hover>", "<extra>"});
        Message original = Message.builder()
            .type(MessageType.CHAT)
            .sender(sender)
            .direction(Direction.specific(Channel.PRIVATE, recipient))
            .messages(body)
            .toolTips(tooltips)
            .sounds("entity.experience_orb.pickup")
            .colorMode(ColorMode.FORCE)
            .langSource(Language.FR)
            .langTarget(Language.DE)
            .translate(false)
            .cancelled(true)
            .show(false)
            .formatPapi(true)
            .channel("chat.global")
            .sleepMillis(42)
            .outputPlan(OutputPlan.of(List.of("sync.velocity"), ParallelMode.INHERIT))
            .origin(new MessageOrigin("velocity", UUID.randomUUID(), "survival"))
            .build();

        Message decoded = MessageCodec.fromJson(
            MessageCodec.toJsonString(original));

        assertEquals(original.id(), decoded.id());
        assertEquals(original.type(), decoded.type());
        assertEquals(original.channel(), decoded.channel());
        assertEquals(original.sender().uuid(), decoded.sender().uuid());
        assertEquals(original.sender().name(), decoded.sender().name());
        assertEquals(original.sender().kind(), decoded.sender().kind());
        assertEquals(Language.ES, decoded.sender().language());

        assertEquals(Direction.Kind.SPECIFIC, decoded.direction().kind());
        assertEquals(Channel.PRIVATE, decoded.direction().channel());
        assertEquals(1, decoded.direction().recipients().length);
        Actor decodedRecipient = decoded.direction().recipients()[0];
        assertEquals(RECIPIENT_ID, decodedRecipient.uuid());
        assertEquals("Bob", decodedRecipient.name());
        assertEquals(Language.EN, decodedRecipient.language());

        assertArrayEquals(body.texts(), decoded.messages().texts());
        assertArrayEquals(body.formats(), decoded.messages().formats());
        assertArrayEquals(tooltips.texts(), decoded.toolTips().texts());
        assertArrayEquals(tooltips.formats(), decoded.toolTips().formats());
        assertArrayEquals(original.sounds(), decoded.sounds());
        assertEquals(original.colorMode(), decoded.colorMode());
        assertEquals(original.langSource(), decoded.langSource());
        assertEquals(original.langTarget(), decoded.langTarget());
        assertEquals(original.shouldTranslate(), decoded.shouldTranslate());
        assertEquals(original.isCancelled(), decoded.isCancelled());
        assertEquals(original.isShown(), decoded.isShown());
        assertEquals(original.formatPapi(), decoded.formatPapi());
        assertEquals(original.sleepMillis(), decoded.sleepMillis());

        assertNull(decoded.origin(), "origin is reconstructed by the edge, never encoded");
        assertEquals(OutputPlan.inherit(), decoded.outputPlan(),
            "output plan belongs to the local pipeline, never encoded");
    }

    @Test
    void preservesEmptyFormatsAndEmptyTooltips() {
        Actor sender = new Actor(null, "Console", Actor.ActorKind.CONSOLE, null, null);
        Message original = Message.builder()
            .sender(sender)
            .direction(Direction.console())
            .messages(new Formats(new String[]{"solo"}, new String[0]))
            .toolTips(Formats.empty())
            .build();

        Message decoded = MessageCodec.fromJson(MessageCodec.toJsonString(original));

        assertArrayEquals(new String[]{"solo"}, decoded.messages().texts());
        assertArrayEquals(new String[0], decoded.messages().formats());
        assertEquals(0, decoded.toolTips().texts().length);
        assertEquals(0, decoded.toolTips().formats().length);
        assertNull(decoded.sender().language());
        assertEquals(Channel.CONSOLE, decoded.direction().channel());
    }

    @Test
    void formatsWithDifferentLengthsRoundTripWithoutPadding() {
        Formats asymmetric = new Formats(
            new String[]{"a", "b", "c"},
            new String[]{"f"});
        Message original = Message.builder()
            .messages(asymmetric)
            .toolTips(new Formats(new String[0], new String[]{"tipfmt"}))
            .build();

        Message decoded = MessageCodec.fromJson(MessageCodec.toJsonString(original));

        assertArrayEquals(asymmetric.texts(), decoded.messages().texts());
        assertArrayEquals(asymmetric.formats(), decoded.messages().formats());
        assertArrayEquals(new String[0], decoded.toolTips().texts());
        assertArrayEquals(new String[]{"tipfmt"}, decoded.toolTips().formats());
        assertEquals(Arrays.asList("a", "b", "c"), decoded.messages().textList());
    }
}
