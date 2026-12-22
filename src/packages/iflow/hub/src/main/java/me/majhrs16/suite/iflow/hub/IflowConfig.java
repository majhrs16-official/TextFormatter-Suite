package me.majhrs16.suite.iflow.hub;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import me.majhrs16.suite.api.config.ConfigVersion;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.storage.ConfigDocument;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.storage.StorageException;

/**
 * Configuración del hub iFlow.
 *
 * <p>Se lee de la clave {@code config} del almacenamiento del módulo
 * {@code iflow}; el backend activo decide si el archivo canónico es YAML o
 * JSON. El hub no conoce rutas ni formatos.</p>
 */
public final class IflowConfig {

    public static final String DEFAULT_BACKEND = "iflow-firewall";

    private final String engine;
    private final boolean fallback;

    public IflowConfig(String engine, boolean fallback) {
        this.engine = normalize(engine);
        this.fallback = fallback;
    }

    public static IflowConfig defaults() {
        return new IflowConfig(DEFAULT_BACKEND, true);
    }

    /**
     * Carga la clave {@code config} desde el almacenamiento del módulo. Un
     * documento ausente o ilegible produce los valores por defecto; el hub
     * nunca deja de arrancar por una configuración incompleta. Un documento
     * presente con versión ausente o incorrecta falla de forma explícita.
     */
    public static IflowConfig load(ConfigStorage storage, PluginLogger logger) {
        Objects.requireNonNull(storage, "storage");
        String source = storage.moduleId() + "/config";
        Optional<ConfigDocument> document;
        try {
            document = storage.readIfPresent("config");
        } catch (StorageException e) {
            warn(logger, "Cannot read iFlow config " + source + ": " + e.getMessage());
            return defaults();
        }
        if (document.isEmpty()) {
            return defaults();
        }
        Map<String, Object> map = document.get().asMap();
        ConfigVersion.require(map, source);
        String engine = string(map.get("engine"));
        boolean fallback = bool(map.get("fallback-on-unavailable"), true);
        return new IflowConfig(engine, fallback);
    }

    public String engine() {
        return engine;
    }

    public boolean fallback() {
        return fallback;
    }

    /**
     * Normaliza el nombre del paquete. Solo se aceptan los nombres canónicos
     * {@code iflow-firewall}, {@code iflow-16}, {@code iflow-32} e
     * {@code iflow-wasm}; un valor desconocido se conserva para que el hub falle
     * cerrado con un mensaje explícito.
     */
    public static String normalize(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT_BACKEND;
        }
        return value.trim().toLowerCase(Locale.ROOT);
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static boolean bool(Object value, boolean fallback) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        return switch (text) {
            case "true", "yes", "1", "on" -> true;
            case "false", "no", "0", "off" -> false;
            default -> fallback;
        };
    }

    private static void warn(PluginLogger logger, String message) {
        if (logger != null) {
            logger.warn(message);
        }
    }
}
