package me.majhrs16.suite.synccommon;

import me.majhrs16.suite.api.config.ConfigVersion;
import me.majhrs16.suite.storage.ConfigDocument;
import me.majhrs16.suite.storage.ConfigStorage;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Lectura de valores de configuración de los submódulos sync.
 *
 * <p>Un documento ausente devuelve un mapa vacío para que el submódulo aplique
 * sus defaults. Un documento inválido o sin {@code config-version: 1.0} falla
 * de forma explícita; nunca se lee un formato fuera del storage activo.</p>
 */
public final class SyncConfig {

    public static final String DEFAULT_KEY = "config";

    private SyncConfig() {
    }

    /**
     * @param storage storage del módulo
     * @return raíz del documento {@code config}, o vacío si no existe
     */
    public static Map<String, Object> read(ConfigStorage storage) {
        return read(storage, DEFAULT_KEY);
    }

    /**
     * @param storage storage del módulo
     * @param key     clave lógica
     * @return raíz del documento, o vacío si no existe
     */
    public static Map<String, Object> read(ConfigStorage storage, String key) {
        Optional<ConfigDocument> document = storage.readIfPresent(key);
        if (document.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> map = document.get().asMap();
        ConfigVersion.require(map, storage.moduleId() + "/" + key);
        return map;
    }

    public static String string(Map<String, Object> map, String key, String fallback) {
        Object value = map.get(key);
        return value == null ? fallback : String.valueOf(value).trim();
    }

    public static boolean bool(Map<String, Object> map, String key, boolean fallback) {
        Object value = map.get(key);
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String s) {
            return Boolean.parseBoolean(s.trim());
        }
        return fallback;
    }

    public static int integer(Map<String, Object> map, String key, int fallback) {
        Object value = map.get(key);
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    public static long longValue(Map<String, Object> map, String key, long fallback) {
        Object value = map.get(key);
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    public static double doubleValue(Map<String, Object> map, String key, double fallback) {
        Object value = map.get(key);
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    public static List<String> stringList(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (Object item : list) {
            if (item != null) {
                values.add(String.valueOf(item).trim());
            }
        }
        return List.copyOf(values);
    }

    /**
     * Parses an ISO-8601 duration ({@code PT5S}, {@code PT5M}) or a plain
     * millisecond number.
     */
    public static Duration duration(Map<String, Object> map, String key, Duration fallback) {
        Object value = map.get(key);
        if (value instanceof Number n) {
            return Duration.ofMillis(n.longValue());
        }
        if (value instanceof String s) {
            String text = s.trim();
            try {
                return Duration.parse(text);
            } catch (RuntimeException ignored) {
                try {
                    return Duration.ofMillis(Long.parseLong(text));
                } catch (NumberFormatException alsoIgnored) {
                    return fallback;
                }
            }
        }
        return fallback;
    }
}
