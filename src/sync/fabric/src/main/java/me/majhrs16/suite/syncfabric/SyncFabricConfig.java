package me.majhrs16.suite.syncfabric;

import java.util.Map;

import me.majhrs16.suite.api.config.ConfigVersion;
import me.majhrs16.suite.storage.ConfigDocument;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.synccommon.SyncConfig;

/**
 * Configuration of the Fabric event capture package.
 *
 * <p>Fabric API does not expose a cancellable chat event, so this package has
 * no claim mode: vanilla chat remains visible unless another Fabric mod
 * suppresses it. The suite still owns routing, formatting and delivery.</p>
 *
 * @param enabled          whether the package registers its callbacks
 * @param logChatToConsole whether the console receives an extra chat copy
 */
public record SyncFabricConfig(boolean enabled, boolean logChatToConsole) {

    public static SyncFabricConfig defaults() {
        return new SyncFabricConfig(true, true);
    }

    static ConfigDocument defaultDocument() {
        return ConfigDocument.of(Map.of(
                "enabled", true,
                "log-chat-to-console", true,
                ConfigVersion.KEY, ConfigVersion.EXPECTED));
    }

    public static SyncFabricConfig load(ConfigStorage storage) {
        Map<String, Object> map = SyncConfig.read(storage);
        return new SyncFabricConfig(
                SyncConfig.bool(map, "enabled", true),
                SyncConfig.bool(map, "log-chat-to-console", true));
    }
}
