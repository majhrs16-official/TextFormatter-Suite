package me.majhrs16.suite.iflow.config;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import me.majhrs16.suite.api.config.ConfigVersion;
import me.majhrs16.suite.api.config.ConfigVersionException;
import me.majhrs16.suite.iflow.vm.execution.v3.CoreCountConfig;
import me.majhrs16.suite.iflow.vm.execution.v3.WatchdogConfig;
import me.majhrs16.suite.storage.ConfigDocument;
import me.majhrs16.suite.storage.ConfigStorage;

/**
 * Adaptador de integración de la configuración de {@code iflow-32}.
 *
 * <p>Vive fuera de los bloques VM para que el núcleo permanezca aislado de los
 * tipos de runtime de la suite. Lee la clave {@code config} del almacenamiento
 * del módulo y devuelve los valores neutrales de watchdog y núcleos. Un archivo
 * ausente usa los valores por defecto; un documento presente pero inválido falla
 * de forma explícita para no desactivar el watchdog por accidente.</p>
 */
public record Iflow32Config(CoreCountConfig coreCount, WatchdogConfig watchdog) {

    public static Iflow32Config defaults() {
        return new Iflow32Config(CoreCountConfig.defaults(), WatchdogConfig.defaults());
    }

    /**
     * Carga {@code config} desde el módulo {@code iflow-32}.
     *
     * @param storage almacenamiento del módulo
     * @param warning sink opcional para avisar de un watchdog desactivado
     */
    public static Iflow32Config load(ConfigStorage storage, Consumer<String> warning) {
        Objects.requireNonNull(storage, "storage");
        String source = storage.moduleId() + "/config";
        Optional<ConfigDocument> document = storage.readIfPresent("config");
        if (document.isEmpty()) {
            return defaults();
        }
        Map<String, Object> root = document.get().asMap();
        try {
            ConfigVersion.require(root, source);
        } catch (ConfigVersionException exception) {
            throw new IllegalArgumentException(exception.getMessage(), exception);
        }
        CoreCountConfig coreCount = parseCoreCount(root, source);
        WatchdogConfig watchdog = parseWatchdog(root, source, warning);
        return new Iflow32Config(coreCount, watchdog);
    }

    private static CoreCountConfig parseCoreCount(Map<String, Object> root, String source) {
        Object raw = root.get(CoreCountConfig.KEY);
        if (raw == null) {
            return CoreCountConfig.defaults();
        }
        if (!(raw instanceof Number number)) {
            throw new IllegalArgumentException(
                    "core-count must be an integer in " + source + ": " + raw);
        }
        long parsed = number.longValue();
        if (number.doubleValue() != parsed) {
            throw new IllegalArgumentException(
                    "core-count must be an integer in " + source + ": " + raw);
        }
        if (parsed < CoreCountConfig.MIN_CORE_COUNT || parsed > CoreCountConfig.MAX_CORE_COUNT) {
            throw new IllegalArgumentException(
                    "core-count must be " + CoreCountConfig.MIN_CORE_COUNT + ".."
                            + CoreCountConfig.MAX_CORE_COUNT + ": " + raw);
        }
        return new CoreCountConfig((int) parsed);
    }

    private static WatchdogConfig parseWatchdog(Map<String, Object> root, String source,
                                                Consumer<String> warning) {
        Object raw = root.get("watchdog");
        if (raw == null) {
            return WatchdogConfig.defaults();
        }
        if (!(raw instanceof Map<?, ?> watchdog)) {
            throw new IllegalArgumentException(
                    "watchdog must be a map with 'enabled': " + source);
        }
        Object rawEnabled = watchdog.get("enabled");
        boolean enabled;
        if (rawEnabled == null) {
            enabled = WatchdogConfig.DEFAULT_ENABLED;
        } else if (rawEnabled instanceof Boolean value) {
            enabled = value;
        } else {
            throw new IllegalArgumentException(
                    "watchdog.enabled must be a boolean in " + source + ": " + rawEnabled);
        }
        if (!enabled && warning != null) {
            warning.accept("iflow-32: watchdog disabled by " + source
                    + "; a guest step that never returns cannot be recovered");
        }
        return new WatchdogConfig(enabled);
    }
}
