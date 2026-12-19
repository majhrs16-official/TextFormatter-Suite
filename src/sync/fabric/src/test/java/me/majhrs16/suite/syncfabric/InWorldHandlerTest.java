package me.majhrs16.suite.syncfabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import me.majhrs16.suite.api.channel.Channel;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.inworld.InWorldPlatform;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageType;
import me.majhrs16.suite.api.spi.PluginLogger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InWorldHandlerTest {

    private InWorldHandler handler;
    private Actor actor;
    private FakePlatform platform;

    @BeforeEach
    void setUp() {
        ChannelRegistry channels = ChannelRegistry.builder()
            .register(Channel.builder("sign.global")
                .signLocation("0,64,0,world")
                .build())
            .register(Channel.builder("container.chest").build())
            .register(Channel.builder("book.read").build())
            .build();
        handler = new InWorldHandler(channels, noopLogger());
        actor = new Actor(UUID.randomUUID(), "Steve",
            Actor.ActorKind.PLAYER, Language.EN, null);
        platform = new FakePlatform();
    }

    @Test
    void resolvesConfiguredSignChannel() {
        assertEquals(Optional.of("sign.global"), handler.signChannel("world", 0, 64, 0));
        assertTrue(handler.signChannel("world", 1, 64, 0).isEmpty());
        assertTrue(handler.signChannel("other", 0, 64, 0).isEmpty());
    }

    @Test
    void buildsMessagesForNonBlankSignLines() {
        Optional<Message> message = handler.signMessage(actor, "sign.global", "Hello");

        assertTrue(message.isPresent());
        assertEquals(MessageType.SIGN, message.orElseThrow().type());
        assertEquals("sign.global", message.orElseThrow().channel());
        assertEquals("Hello", message.orElseThrow().text());
        assertSame(actor, message.orElseThrow().sender());

        assertTrue(handler.signMessage(actor, "sign.global", "  ").isEmpty());
        assertTrue(handler.signMessage(actor, "sign.global", null).isEmpty());
    }

    @Test
    void ignoresSignMessagesForUnknownChannels() {
        assertTrue(handler.signMessage(actor, "sign.missing", "Hello").isEmpty());
    }

    @Test
    void cachesSignsAndReportsThemAsSuiteSigns() {
        assertTrue(handler.isSuiteSign("world", 0, 64, 0));
        assertFalse(handler.isSuiteSign("world", 9, 64, 9));

        handler.cacheSign("world", 9, 64, 9, "sign.global",
            new String[]{"Line"});

        assertTrue(handler.isSuiteSign("world", 9, 64, 9));
    }

    @Test
    void buildsContainerMessages() {
        Optional<Message> message = handler.containerMessage(
            actor, "container.chest", "world", 1, 2, 3);

        assertTrue(message.isPresent());
        assertEquals(MessageType.CONTAINER, message.orElseThrow().type());
        assertEquals("Chest opened at 1, 2, 3", message.orElseThrow().text());
        assertEquals("container.chest", message.orElseThrow().channel());
    }

    @Test
    void buildsBookMessagesWithAllPages() {
        Optional<Message> message = handler.bookMessage(
            actor, "book.read", "A title", List.of("Page 1", "Page 2"));

        assertTrue(message.isPresent());
        assertEquals(MessageType.BOOK, message.orElseThrow().type());
        assertEquals("Book read: A title\nPage 1\nPage 2",
            message.orElseThrow().text());
    }

    @Test
    void delegatesWorldAndRadiusQueriesToThePlatform() {
        platform.worldActors = List.of(actor);
        platform.radiusActors = List.of(actor);

        assertEquals(List.of(actor), handler.getPlayersInWorld(platform, "world"));
        assertEquals(List.of(actor),
            handler.getPlayersInRadius(platform, "world", 0, 64, 0, 10));
        assertEquals("world", platform.lastWorld);
        assertEquals(10.0, platform.lastRadius);
    }

    @Test
    void delegatesKnownClickActionsToThePlatform() {
        handler.handleClick(platform, actor, "open_url", "https://example.test");
        handler.handleClick(platform, actor, "run_command", "/spawn");
        handler.handleClick(platform, actor, "suggest_command", "/msg");
        handler.handleClick(platform, actor, "change_page", "2");
        handler.handleClick(platform, actor, "copy_to_clipboard", "text");

        assertEquals(List.of(
            "openUrl:https://example.test",
            "runCommand:/spawn",
            "suggestCommand:/msg",
            "changePage:2",
            "copyToClipboard:text"), platform.calls);
    }

    @Test
    void unknownClickActionIsIgnored() {
        handler.handleClick(platform, actor, "unknown", "value");

        assertTrue(platform.calls.isEmpty());
    }

    @Test
    void managesGlossaryEntries() {
        handler.addGlossaryEntry("greeting", "Hello");

        assertEquals("Hello", handler.getHoverText(actor, "greeting"));
        assertEquals("Hello", handler.getGlossaryEntry("greeting"));
        assertEquals("", handler.getHoverText(actor, "missing"));

        handler.clearGlossary();
        assertNull(handler.getGlossaryEntry("greeting"));
    }

    @Test
    void managesRadiusCache() {
        UUID playerId = UUID.randomUUID();

        handler.updateRadiusCache(playerId, "world", 1, 64, 2, 16);

        InWorldHandler.RadiusData data = handler.getRadiusData(playerId).orElseThrow();
        assertEquals("world", data.world());
        assertEquals(1.0, data.x());
        assertEquals(64.0, data.y());
        assertEquals(2.0, data.z());
        assertEquals(16.0, data.radius());
        assertTrue(handler.getRadiusData(UUID.randomUUID()).isEmpty());
    }

    private static PluginLogger noopLogger() {
        return new PluginLogger() {
            @Override public void info(String message, Object... args) { }
            @Override public void warn(String message, Object... args) { }
            @Override public void error(String message, Object... args) { }
            @Override public void error(String message, Throwable throwable) { }
            @Override public void debug(String message, Object... args) { }
        };
    }

    private static final class FakePlatform implements InWorldPlatform {

        private List<Actor> worldActors = List.of();
        private List<Actor> radiusActors = List.of();
        private final List<String> calls = new ArrayList<>();
        private String lastWorld;
        private double lastRadius;

        @Override
        public String format(Message message, String content) {
            return content;
        }

        @Override
        public List<Actor> playersInWorld(String world) {
            lastWorld = world;
            return worldActors;
        }

        @Override
        public List<Actor> playersInRadius(String world, double x, double y,
                                           double z, double radius) {
            lastWorld = world;
            lastRadius = radius;
            return radiusActors;
        }

        @Override public void openUrl(Actor actor, String url) {
            calls.add("openUrl:" + url);
        }

        @Override public void runCommand(Actor actor, String command) {
            calls.add("runCommand:" + command);
        }

        @Override public void suggestCommand(Actor actor, String command) {
            calls.add("suggestCommand:" + command);
        }

        @Override public void changePage(Actor actor, String page) {
            calls.add("changePage:" + page);
        }

        @Override public void copyToClipboard(Actor actor, String text) {
            calls.add("copyToClipboard:" + text);
        }
    }
}
