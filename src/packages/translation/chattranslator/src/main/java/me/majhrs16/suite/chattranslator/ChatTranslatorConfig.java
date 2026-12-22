package me.majhrs16.suite.chattranslator;

import me.majhrs16.suite.api.config.ConfigVersion;
import me.majhrs16.suite.storage.ConfigDocument;
import me.majhrs16.suite.storage.ConfigStorage;

import java.util.Map;
import java.util.Optional;

/**
 * Carga la configuración específica del módulo {@code chattranslator} desde la
 * clave lógica {@code config} del storage activo ({@code config/chattranslator/}).
 * <p>
 * Este documento es independiente de {@code config/suite/} (global) y de las
 * claves {@code translators/*} (backends individuales).
 * </p>
 */
public final class ChatTranslatorConfig {

    private ChatTranslatorConfig() {
    }

    /**
     * Carga la configuración del módulo desde el storage activo.
     * No se leen rutas heredadas: el layout canónico es el único soportado.
     *
     * @param storage storage del módulo {@code chattranslator}
     * @return configuración cargada, o defaults si el documento no existe
     */
    public static Config load(ConfigStorage storage) {
        Optional<ConfigDocument> document = storage.readIfPresent("config");
        if (document.isEmpty()) {
            return Config.defaults();
        }
        Map<String, Object> map = document.get().asMap();
        ConfigVersion.require(map, storage.moduleId() + "/config");

        String defaultBackend = str(map.get("default-backend"), null);
        boolean contextOverrideEnabled = bool(map.get("context-override-enabled"), true);
        int cacheMaxSize = intOf(map.get("cache-max-size"), 10_000);
        int detectionCacheMaxSize = intOf(map.get("detection-cache-max-size"), 5_000);
        long translationTimeoutMs = longOf(map.get("translation-timeout-ms"), 30_000L);

        return new Config(defaultBackend, contextOverrideEnabled, cacheMaxSize,
                detectionCacheMaxSize, translationTimeoutMs);
    }

    private static String str(Object o, String def) {
        return o == null ? def : String.valueOf(o);
    }

    private static int intOf(Object o, int def) {
        if (o instanceof Number n) return n.intValue();
        if (o instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return def;
            }
        }
        return def;
    }

    private static long longOf(Object o, long def) {
        if (o instanceof Number n) return n.longValue();
        if (o instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return def;
            }
        }
        return def;
    }

    private static boolean bool(Object o, boolean def) {
        if (o instanceof Boolean b) return b;
        if (o instanceof String s) return Boolean.parseBoolean(s);
        return def;
    }

    /**
     * Configuración inmutable del ChatTranslator.
     *
     * @param defaultBackend           backend predeterminado (ej. "google", "libre"), null = auto
     * @param contextOverrideEnabled   si se permite override por contexto en runtime
     * @param cacheMaxSize             tamaño máximo de caché de traducciones
     * @param detectionCacheMaxSize    tamaño máximo de caché de detección
     * @param translationTimeoutMs     timeout para peticiones de traducción
     */
    public record Config(
            String defaultBackend,
            boolean contextOverrideEnabled,
            int cacheMaxSize,
            int detectionCacheMaxSize,
            long translationTimeoutMs
    ) {
        public static Config defaults() {
            return new Config("google", true, 10000, 5000, 30_000);
        }
    }
}