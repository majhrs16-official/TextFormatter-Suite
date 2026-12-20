package me.majhrs16.suite.syncvelocity;

import me.majhrs16.suite.api.config.ConfigVersion;
import me.majhrs16.suite.api.config.ConfigVersionException;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Strict YAML field reader shared by proxy and backend configuration. */
final class VelocityConfigSupport {

    private static final Pattern DURATION = Pattern.compile("([0-9]+)(ms|s|m|h)");

    private VelocityConfigSupport() {
    }

    static Map<String, Object> readRoot(Path file) throws VelocityConfigException {
        if (file == null || !Files.isRegularFile(file)) {
            throw new VelocityConfigException("config file not found: " + file);
        }
        Object root;
        try {
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            root = new Yaml(new SafeConstructor(options)).load(Files.readString(file));
        } catch (IOException | RuntimeException failure) {
            // Never propagate parser messages verbatim: YAML diagnostics can
            // include surrounding secret lines.
            throw new VelocityConfigException("invalid YAML in " + file);
        }
        if (!(root instanceof Map<?, ?> map)) {
            throw new VelocityConfigException("config root must be a mapping: " + file);
        }
        try {
            ConfigVersion.require(map, file);
        } catch (ConfigVersionException failure) {
            throw new VelocityConfigException(failure.detail() + " [" + file + "]");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> parsedRoot = (Map<String, Object>) map;
        return parsedRoot;
    }

    static Map<String, Object> fields(Object value, Set<String> expected, String path)
            throws VelocityConfigException {
        return fields(value, expected, expected, path);
    }

    static Map<String, Object> fields(Object value, Set<String> allowed,
                                      Set<String> required, String path)
            throws VelocityConfigException {
        if (!(value instanceof Map<?, ?> input)) {
            throw new VelocityConfigException(path + " must be a mapping");
        }
        Set<String> keys = new LinkedHashSet<>();
        for (Object key : input.keySet()) {
            if (!(key instanceof String text)) {
                throw new VelocityConfigException(path + " has a non-string key");
            }
            keys.add(text);
        }
        Set<String> extra = new LinkedHashSet<>(keys);
        extra.removeAll(allowed);
        if (!extra.isEmpty()) {
            throw new VelocityConfigException(
                "unknown config key '" + extra.iterator().next() + "' at " + path);
        }
        Set<String> missing = new LinkedHashSet<>(required);
        missing.removeAll(keys);
        if (!missing.isEmpty()) {
            throw new VelocityConfigException(
                "missing config key '" + missing.iterator().next() + "' at " + path);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) input;
        return map;
    }

    static Object value(Map<String, Object> map, String key, String path)
            throws VelocityConfigException {
        if (!map.containsKey(key) || map.get(key) == null) {
            throw new VelocityConfigException("missing value at " + path + "." + key);
        }
        return map.get(key);
    }

    static String string(Map<String, Object> map, String key, String path)
            throws VelocityConfigException {
        Object value = value(map, key, path);
        if (!(value instanceof String text)) {
            throw new VelocityConfigException(path + "." + key + " must be a string");
        }
        return text;
    }

    static boolean bool(Map<String, Object> map, String key, String path)
            throws VelocityConfigException {
        Object value = value(map, key, path);
        if (!(value instanceof Boolean flag)) {
            throw new VelocityConfigException(path + "." + key + " must be a boolean");
        }
        return flag;
    }

    static long integer(Map<String, Object> map, String key, String path)
            throws VelocityConfigException {
        Object value = value(map, key, path);
        if (!(value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long)) {
            throw new VelocityConfigException(path + "." + key + " must be an integer");
        }
        return ((Number) value).longValue();
    }

    static int positiveInt(Map<String, Object> map, String key, String path)
            throws VelocityConfigException {
        long value = integer(map, key, path);
        if (value < 1 || value > Integer.MAX_VALUE) {
            throw new VelocityConfigException(path + "." + key + " must be >= 1");
        }
        return (int) value;
    }

    static double number(Map<String, Object> map, String key, String path)
            throws VelocityConfigException {
        Object value = value(map, key, path);
        if (!(value instanceof Number number)) {
            throw new VelocityConfigException(path + "." + key + " must be a number");
        }
        double result = number.doubleValue();
        if (!Double.isFinite(result)) {
            throw new VelocityConfigException(path + "." + key + " must be finite");
        }
        return result;
    }

    static Duration duration(Map<String, Object> map, String key, String path)
            throws VelocityConfigException {
        Object raw = value(map, key, path);
        if (!(raw instanceof String text)) {
            throw new VelocityConfigException(
                path + "." + key + " must be a duration such as 750ms, 5s or 2m");
        }
        Matcher matcher = DURATION.matcher(text);
        if (!matcher.matches()) {
            throw new VelocityConfigException(
                path + "." + key + " has an invalid duration format");
        }
        long amount;
        try {
            amount = Long.parseLong(matcher.group(1));
            long multiplier = switch (matcher.group(2)) {
                case "ms" -> 1L;
                case "s" -> 1_000L;
                case "m" -> 60_000L;
                case "h" -> 3_600_000L;
                default -> throw new VelocityConfigException(
                    path + "." + key + " has an unsupported duration unit");
            };
            Math.multiplyExact(amount, multiplier);
        } catch (NumberFormatException | ArithmeticException overflow) {
            throw new VelocityConfigException(path + "." + key + " duration is out of range");
        }
        try {
            return Duration.ofMillis(Math.multiplyExact(amount, switch (matcher.group(2)) {
                case "ms" -> 1L;
                case "s" -> 1_000L;
                case "m" -> 60_000L;
                case "h" -> 3_600_000L;
                default -> 0L;
            }));
        } catch (ArithmeticException overflow) {
            throw new VelocityConfigException(path + "." + key + " duration is out of range");
        }
    }

    static long positiveMillis(Duration duration, String path)
            throws VelocityConfigException {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new VelocityConfigException(path + " must be positive");
        }
        try {
            long millis = duration.toMillis();
            if (millis < 1) {
                throw new VelocityConfigException(path + " must be at least 1ms");
            }
            return millis;
        } catch (ArithmeticException overflow) {
            throw new VelocityConfigException(path + " duration is out of range");
        }
    }
}
