package me.majhrs16.suite.velocityhost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.spi.UserLanguageStore;

import org.junit.jupiter.api.Test;

class VelocityActorDirectoryTest {

    @Test
    void exposesOnlyProxyLocalPlayersAndWorldQueriesStayEmpty() {
        ProxyServer proxy = mock(ProxyServer.class);
        Player alice = mock(Player.class);
        UUID aliceId = UUID.randomUUID();
        when(alice.getUniqueId()).thenReturn(aliceId);
        when(alice.getUsername()).thenReturn("Alice");
        when(alice.getEffectiveLocale()).thenReturn(Locale.FRENCH);
        when(proxy.getAllPlayers()).thenReturn(List.of(alice));
        when(proxy.getPlayer(aliceId)).thenReturn(Optional.of(alice));
        when(proxy.getPlayer("Alice")).thenReturn(Optional.of(alice));
        when(proxy.getPlayer("Bob")).thenReturn(Optional.empty());
        ConsoleCommandSource console = mock(ConsoleCommandSource.class);
        when(proxy.getConsoleCommandSource()).thenReturn(console);

        UserLanguageStore languages = mock(UserLanguageStore.class);
        when(languages.languageOf(aliceId)).thenReturn(Optional.of("de"));

        VelocityActorDirectory directory = new VelocityActorDirectory(proxy, languages);
        List<Actor> actors = directory.onlinePlayers();
        assertEquals(1, actors.size());
        Actor actor = actors.get(0);
        assertEquals(aliceId, actor.uuid());
        assertEquals("Alice", actor.name());
        assertTrue(actor.isPlayer());
        assertEquals(Language.DE, actor.language());
        assertSame(alice, actor.handle());
        assertEquals(Optional.of(actor), directory.byUuid(aliceId));
        assertEquals(Optional.of(actor), directory.byName("Alice"));
        assertEquals(Optional.empty(), directory.byName("Bob"));
        assertEquals(Optional.empty(), directory.byName(null));
        assertEquals(Optional.empty(), directory.byUuid(null));
        Actor consoleActor = directory.console();
        assertTrue(consoleActor.isConsole());
        assertSame(console, consoleActor.handle());
        assertTrue(directory.playersInWorld("world").isEmpty());
        assertTrue(directory.playersNear(actor, 10.0).isEmpty());
    }

    @Test
    void mapsOffAndClientLocaleAndHandlesNullCollections() {
        ProxyServer proxy = mock(ProxyServer.class);
        Player player = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.getUsername()).thenReturn("Bob");
        when(player.getEffectiveLocale()).thenReturn(Locale.ENGLISH);
        when(proxy.getAllPlayers()).thenReturn(null);
        UserLanguageStore languages = mock(UserLanguageStore.class);
        when(languages.languageOf(id)).thenReturn(Optional.of("off"));
        VelocityActorDirectory directory = new VelocityActorDirectory(proxy, languages);
        assertTrue(directory.onlinePlayers().isEmpty());
        assertEquals(Language.AUTO, directory.actorOf(player).language());

        when(languages.languageOf(id)).thenReturn(Optional.empty());
        assertEquals(Language.EN, directory.actorOf(player).language());
        when(player.getEffectiveLocale()).thenReturn(null);
        assertEquals(Language.AUTO, directory.actorOf(player).language());
    }
}
