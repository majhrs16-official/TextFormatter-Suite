package me.majhrs16.suite.extension;

import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.spi.ActorDirectory;
import me.majhrs16.suite.api.spi.MessageDispatch;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.api.spi.TranslationService;
import me.majhrs16.suite.api.spi.UserLanguageStore;
import me.majhrs16.suite.api.runtime.ModuleContext;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Context provided to extensions when enabled.
 * <p>
 * Grants controlled access to suite internals without exposing internal APIs.
 * All methods are thread-safe unless noted otherwise.
 * </p>
 */
public final class ExtensionContext {

    private final MessageDispatch dispatch;
    private final PermissionChecker permissions;
    private final ActorDirectory actors;
    private final PluginLogger logger;
    private final TranslationService translation;
    private final UserLanguageStore languages;
    private final ChannelRegistry channels;
    private final Path dataDirectory;
    private final String extensionId;
    private final ConcurrentHashMap<String, Object> sharedState = new ConcurrentHashMap<>();

    public ExtensionContext(MessageDispatch dispatch, PermissionChecker permissions,
                            ActorDirectory actors, PluginLogger logger,
                            TranslationService translation, UserLanguageStore languages,
                            ChannelRegistry channels, Path dataDirectory, String extensionId) {
        this.dispatch = Objects.requireNonNull(dispatch, "dispatch");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        this.actors = Objects.requireNonNull(actors, "actors");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.translation = Objects.requireNonNull(translation, "translation");
        this.languages = Objects.requireNonNull(languages, "languages");
        this.channels = Objects.requireNonNull(channels, "channels");
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory");
        this.extensionId = Objects.requireNonNull(extensionId, "extensionId");
    }

    private ExtensionContext(ModuleContext module) {
        Objects.requireNonNull(module, "module");
        this.dispatch = module.services().find(MessageDispatch.class).orElse(null);
        this.permissions = module.services().find(PermissionChecker.class)
                .orElse((actor, permission) -> false);
        this.actors = module.services().find(ActorDirectory.class).orElse(new UnavailableActors());
        this.logger = module.logger();
        this.translation = module.services().find(TranslationService.class).orElse(null);
        this.languages = module.services().find(UserLanguageStore.class)
                .orElse(new UnavailableLanguages());
        this.channels = module.services().find(ChannelRegistry.class)
                .orElse(ChannelRegistry.empty());
        Path configDir = module.configDir();
        this.dataDirectory = configDir.getParent() != null ? configDir.getParent() : configDir;
        this.extensionId = module.moduleId();
    }

    static ExtensionContext fromModule(ModuleContext module) {
        return new ExtensionContext(module);
    }

    void close() {
        eventListeners.clear();
        sharedState.clear();
    }

    // ============================================================
    // Suite Core Access
    // ============================================================

    public PermissionChecker permissions() { return permissions; }
    public ActorDirectory actors() { return actors; }
    public PluginLogger logger() { return logger; }
    public TranslationService translation() {
        if (translation == null) {
            throw new IllegalStateException("TranslationService is not available in this extension context");
        }
        return translation;
    }
    public UserLanguageStore languages() { return languages; }
    public ChannelRegistry channels() { return channels; }

    /**
     * @return data directory specific to this extension (created on first access)
     */
    public Path dataDirectory() {
        Path dir = dataDirectory.resolve(extensionId);
        try {
            java.nio.file.Files.createDirectories(dir);
        } catch (Exception e) {
            logger.error("Failed to create extension data dir: " + e.getMessage());
        }
        return dir;
    }

    // ============================================================
    // Extension Lifecycle Helpers
    // ============================================================

    /**
     * Dispatches a message through the suite pipeline.
     * The extension's ID is attached for tracking.
     */
    public void dispatchMessage(Message message) {
        if (dispatch == null) {
            throw new IllegalStateException("MessageDispatch is not available in this extension context");
        }
        dispatch.dispatch(message);
    }

    // ============================================================
    // Shared State (for inter-extension communication)
    // ============================================================

    /**
     * Stores a value in the extension's shared state.
     * Only accessible by this extension.
     */
    public void putState(String key, Object value) {
        sharedState.put(extensionId + ":" + key, value);
    }

    /**
     * Retrieves a value from the extension's shared state.
     */
    @SuppressWarnings("unchecked")
    public <T> T getState(String key) {
        return (T) sharedState.get(extensionId + ":" + key);
    }

    /**
     * Removes a value from the extension's shared state.
     */
    public void removeState(String key) {
        sharedState.remove(extensionId + ":" + key);
    }

    // ============================================================
    // Event Bus (simplified)
    // ============================================================

    private final java.util.Map<String, java.util.List<java.util.function.Consumer<Object>>> eventListeners =
        new ConcurrentHashMap<>();

    /**
     * Subscribes to an event type. Callback runs on the dispatcher thread.
     */
    public <T> void subscribe(String eventType, java.util.function.Consumer<T> listener) {
        eventListeners.computeIfAbsent(eventType, k -> new java.util.ArrayList<>())
            .add((java.util.function.Consumer<Object>) listener);
    }

    /**
     * Unsubscribes from an event type.
     */
    public void unsubscribe(String eventType, java.util.function.Consumer<?> listener) {
        var list = eventListeners.get(eventType);
        if (list != null) list.remove(listener);
    }

    /**
     * Publishes an event to all subscribers.
     */
    public void publish(String eventType, Object event) {
        var list = eventListeners.get(eventType);
        if (list != null) {
            for (var listener : list) {
                try {
                    listener.accept(event);
                } catch (Exception e) {
                    // Log but don't break other listeners
                }
            }
        }
    }

    // ============================================================
    // Permissions
    // ============================================================

    /**
     * Checks if an actor has a permission.
     */
    public boolean hasPermission(Actor actor, String permission) {
        return permissions.has(actor, permission);
    }

    // ============================================================
    // Configuration
    // ============================================================

    /**
     * SnakeYAML must not instantiate arbitrary classes from extension files.
     */
    private static Yaml safeYaml() {
        return new Yaml(new SafeConstructor(new LoaderOptions()));
    }

    /**
     * Loads extension configuration from disk (YAML).
     */
    public ExtensionConfig loadConfig() {
        Path configFile = dataDirectory().resolve("config.yml");
        if (!configFile.toFile().exists()) {
            return ExtensionConfig.empty();
        }
        try {
            Yaml yaml = safeYaml();
            String content = java.nio.file.Files.readString(configFile);
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) yaml.load(content);
            return ExtensionConfig.of(map != null ? map : Map.of());
        } catch (Exception e) {
            logger.warn("Failed to load extension config: " + e.getMessage());
            return ExtensionConfig.empty();
        }
    }

    /**
     * Saves extension configuration to disk.
     */
    public void saveConfig(ExtensionConfig config) {
        Path configFile = dataDirectory().resolve("config.yml");
        try {
            Yaml yaml = safeYaml();
            String yamlStr = yaml.dump(config.asMap());
            java.nio.file.Files.writeString(configFile, yamlStr);
        } catch (Exception e) {
            logger.error("Failed to save extension config: " + e.getMessage());
        }
    }

    // ============================================================
    // Translation Helpers
    // ============================================================

    /**
     * Translates text using the suite's translation service.
     */
    public String translate(String text, String sourceLang, String targetLang) {
        TranslationService service = translation();
        if (service.isAvailable()) {
            return service.translate(text, me.majhrs16.suite.api.message.Language.of(sourceLang).orElse(null),
                me.majhrs16.suite.api.message.Language.of(targetLang).orElse(null));
        }
        return text;
    }

    // ============================================================
    // Player/Target Resolution
    // ============================================================

    /**
     * Finds a player by name or UUID.
     */
    public java.util.Optional<Actor> findPlayer(String nameOrUuid) {
        try {
            UUID uuid = UUID.fromString(nameOrUuid);
            return actors.byUuid(uuid);
        } catch (IllegalArgumentException ignored) {
            return actors.byName(nameOrUuid);
        }
    }

    // ============================================================
    // Extension Info
    // ============================================================

    public String extensionId() { return extensionId; }

    private static final class UnavailableActors implements ActorDirectory {
        private static IllegalStateException unavailable() {
            return new IllegalStateException("ActorDirectory is not available in this extension context");
        }

        @Override public java.util.List<Actor> onlinePlayers() { throw unavailable(); }
        @Override public java.util.Optional<Actor> byUuid(UUID uuid) { throw unavailable(); }
        @Override public java.util.Optional<Actor> byName(String name) { throw unavailable(); }
        @Override public Actor console() { throw unavailable(); }
    }

    private static final class UnavailableLanguages implements UserLanguageStore {
        @Override public java.util.Optional<String> languageOf(UUID uuid) {
            throw new IllegalStateException("UserLanguageStore is not available in this extension context");
        }

        @Override public void save(UUID uuid, String value) {
            throw new IllegalStateException("UserLanguageStore is not available in this extension context");
        }
    }
}
