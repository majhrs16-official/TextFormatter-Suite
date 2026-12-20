package me.majhrs16.suite.velocityhost;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.spi.ActorDirectory;
import me.majhrs16.suite.api.spi.UserLanguageStore;

/**
 * Proxy-local actor population exposed through the neutral directory.
 *
 * <p>It lists only players currently connected to the proxy. Those actors are
 * not delivery backends: world queries stay empty and the proxy never invents
 * remote players or worlds.</p>
 */
public final class VelocityActorDirectory implements ActorDirectory {

    private final ProxyServer proxy;
    private final UserLanguageStore languages;

    public VelocityActorDirectory(ProxyServer proxy) {
        this(proxy, null);
    }

    public VelocityActorDirectory(ProxyServer proxy, UserLanguageStore languages) {
        this.proxy = Objects.requireNonNull(proxy, "proxy");
        this.languages = languages;
    }

    @Override
    public List<Actor> onlinePlayers() {
        List<Actor> actors = new ArrayList<>();
        Iterable<? extends Player> players = proxy.getAllPlayers();
        if (players == null) {
            return actors;
        }
        for (Player player : players) {
            if (player != null) {
                actors.add(actorOf(player));
            }
        }
        return actors;
    }

    @Override
    public Optional<Actor> byUuid(UUID uuid) {
        if (uuid == null) {
            return Optional.empty();
        }
        return proxy.getPlayer(uuid).map(this::actorOf);
    }

    @Override
    public Optional<Actor> byName(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return proxy.getPlayer(name).map(this::actorOf);
    }

    @Override
    public Actor console() {
        Object source = proxy.getConsoleCommandSource();
        return new Actor(null, "Velocity", Actor.ActorKind.CONSOLE, null, source);
    }

    @Override
    public List<Actor> playersInWorld(String world) {
        return List.of();
    }

    @Override
    public List<Actor> playersNear(Actor center, double radiusBlocks) {
        return List.of();
    }

    public Actor actorOf(Player player) {
        Objects.requireNonNull(player, "player");
        return new Actor(player.getUniqueId(), player.getUsername(),
            Actor.ActorKind.PLAYER, languageOf(player), player);
    }

    private Language languageOf(Player player) {
        String stored = languages == null ? null
            : languages.languageOf(player.getUniqueId()).orElse(null);
        if (stored != null && !stored.isBlank()) {
            if ("off".equalsIgnoreCase(stored)) {
                return Language.AUTO;
            }
            Language parsed = Language.of(stored).orElse(null);
            if (parsed != null) {
                return parsed;
            }
        }
        Locale locale = player.getEffectiveLocale();
        if (locale != null) {
            Language byLocale = Language.of(locale.getLanguage()).orElse(null);
            if (byLocale != null) {
                return byLocale;
            }
        }
        return Language.AUTO;
    }
}
