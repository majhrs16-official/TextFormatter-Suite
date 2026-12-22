package me.majhrs16.suite.syncvelocity;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import me.majhrs16.suite.api.config.ConfigVersion;
import me.majhrs16.suite.storage.ConfigDocument;
import me.majhrs16.suite.storage.ConfigStorage;

/**
 * Strict configuration of the proxy role ({@code config/sync-velocity-proxy}).
 *
 * <p>Every key is required and unknown keys fail. No defaults are applied
 * silently; the defaults only exist in the installed resource file.</p>
 */
public record VelocityProxyConfig(
        VelocitySecurityConfig security,
        Duration handshakeTimeout,
        Duration worldQueryTimeout,
        VelocityRoutes routes,
        VelocityRetryPolicy retry,
        Duration dedupWindow,
        int dedupMaxEntries,
        Duration resultsWindow,
        int resultsMaxEntries,
        int inboundCapacity,
        int outboundCapacity,
        Duration reservationTimeout) {

    private static final long MIN_WINDOW_MARGIN_MILLIS = 60_000L;

    public static VelocityProxyConfig load(ConfigStorage storage)
            throws VelocityConfigException {
        Map<String, Object> root = VelocityConfigSupport.readRoot(storage);
        Map<String, Object> fields = VelocityConfigSupport.fields(root,
            Set.of("config-version", "security", "handshake-timeout",
                "world-query-timeout", "routes", "retry", "dedup", "results", "queues"),
            "root");

        VelocitySecurityConfig security = VelocitySecurityConfig.parse(
            VelocityConfigSupport.value(fields, "security", "root"), "security");
        Duration handshake = VelocityConfigSupport.duration(
            fields, "handshake-timeout", "root");
        VelocityConfigSupport.positiveMillis(handshake, "handshake-timeout");
        Duration worldQuery = VelocityConfigSupport.duration(
            fields, "world-query-timeout", "root");
        VelocityConfigSupport.positiveMillis(worldQuery, "world-query-timeout");
        VelocityRoutes routes = parseRoutes(VelocityConfigSupport.value(fields, "routes", "root"));
        VelocityRetryPolicy retry = parseRetry(
            VelocityConfigSupport.value(fields, "retry", "root"), "retry");

        Map<String, Object> dedup = VelocityConfigSupport.fields(
            VelocityConfigSupport.value(fields, "dedup", "root"),
            Set.of("window", "max-entries"), "dedup");
        Duration dedupWindow = VelocityConfigSupport.duration(dedup, "window", "dedup");
        int dedupMaxEntries = VelocityConfigSupport.positiveInt(
            dedup, "max-entries", "dedup");

        Map<String, Object> results = VelocityConfigSupport.fields(
            VelocityConfigSupport.value(fields, "results", "root"),
            Set.of("window", "max-entries"), "results");
        Duration resultsWindow = VelocityConfigSupport.duration(results, "window", "results");
        int resultsMaxEntries = VelocityConfigSupport.positiveInt(
            results, "max-entries", "results");

        Map<String, Object> queues = VelocityConfigSupport.fields(
            VelocityConfigSupport.value(fields, "queues", "root"),
            Set.of("inbound-capacity", "outbound-capacity", "reservation-timeout"),
            "queues");
        int inboundCapacity = VelocityConfigSupport.positiveInt(
            queues, "inbound-capacity", "queues");
        int outboundCapacity = VelocityConfigSupport.positiveInt(
            queues, "outbound-capacity", "queues");
        Duration reservationTimeout = VelocityConfigSupport.duration(
            queues, "reservation-timeout", "queues");
        VelocityConfigSupport.positiveMillis(reservationTimeout, "queues.reservation-timeout");

        long dedupMillis = VelocityConfigSupport.positiveMillis(dedupWindow, "dedup.window");
        long resultsMillis = VelocityConfigSupport.positiveMillis(resultsWindow, "results.window");
        requireWindowMargin(dedupMillis, retry.windowMillis(), "dedup.window");
        requireWindowMargin(resultsMillis, retry.windowMillis(), "results.window");

        return new VelocityProxyConfig(security, handshake, worldQuery, routes, retry,
            dedupWindow, dedupMaxEntries, resultsWindow, resultsMaxEntries,
            inboundCapacity, outboundCapacity, reservationTimeout);
    }

    public static ConfigDocument defaultDocument() {
        Map<String, Object> routes = new LinkedHashMap<>();
        routes.put("chat.global", List.of(
            Map.of("server", "survival", "world", "world_nether"),
            Map.of("server", "creative")));
        Map<String, Object> retry = new LinkedHashMap<>();
        retry.put("window", "30s");
        retry.put("max-attempts", 6);
        retry.put("initial-delay", "250ms");
        retry.put("max-delay", "4s");
        retry.put("multiplier", 2.0);
        Map<String, Object> queues = new LinkedHashMap<>();
        queues.put("inbound-capacity", 4096);
        queues.put("outbound-capacity", 10000);
        queues.put("reservation-timeout", "2s");
        Map<String, Object> document = new LinkedHashMap<>();
        document.put(ConfigVersion.KEY, ConfigVersion.EXPECTED);
        document.put("security", Map.of(
            "secret-env", "TEXTFORMATTERSUITE_VELOCITY_SECRET",
            "clock-skew", "2m"));
        document.put("handshake-timeout", "5s");
        document.put("world-query-timeout", "750ms");
        document.put("routes", routes);
        document.put("retry", retry);
        document.put("dedup", Map.of("window", "10m", "max-entries", 100000));
        document.put("results", Map.of("window", "10m", "max-entries", 100000));
        document.put("queues", queues);
        return ConfigDocument.of(document);
    }

    static VelocityRetryPolicy parseRetry(Object raw, String path)
            throws VelocityConfigException {
        Map<String, Object> retry = VelocityConfigSupport.fields(raw,
            Set.of("window", "max-attempts", "initial-delay", "max-delay", "multiplier"),
            path);
        Duration window = VelocityConfigSupport.duration(retry, "window", path);
        long windowMillis = VelocityConfigSupport.positiveMillis(window, path + ".window");
        long maxAttempts = VelocityConfigSupport.integer(retry, "max-attempts", path);
        if (maxAttempts < 1 || maxAttempts > Integer.MAX_VALUE) {
            throw new VelocityConfigException(path + ".max-attempts must be >= 1");
        }
        Duration initial = VelocityConfigSupport.duration(retry, "initial-delay", path);
        long initialMillis = VelocityConfigSupport.positiveMillis(
            initial, path + ".initial-delay");
        Duration max = VelocityConfigSupport.duration(retry, "max-delay", path);
        long maxMillis = VelocityConfigSupport.positiveMillis(max, path + ".max-delay");
        if (maxMillis < initialMillis) {
            throw new VelocityConfigException(
                path + ".max-delay must be >= " + path + ".initial-delay");
        }
        double multiplier = VelocityConfigSupport.number(retry, "multiplier", path);
        if (multiplier < 1.0) {
            throw new VelocityConfigException(path + ".multiplier must be >= 1");
        }
        try {
            return new VelocityRetryPolicy(windowMillis, (int) maxAttempts,
                initialMillis, maxMillis, multiplier);
        } catch (IllegalArgumentException invalid) {
            throw new VelocityConfigException(path + ": " + invalid.getMessage());
        }
    }

    static void requireWindowMargin(long windowMillis, long retryWindowMillis, String path)
            throws VelocityConfigException {
        long required;
        try {
            required = Math.addExact(retryWindowMillis, MIN_WINDOW_MARGIN_MILLIS);
        } catch (ArithmeticException overflow) {
            throw new VelocityConfigException(path + " retry window is out of range");
        }
        if (windowMillis < required) {
            throw new VelocityConfigException(
                path + " must be >= retry.window + 60s");
        }
    }

    private static VelocityRoutes parseRoutes(Object raw) throws VelocityConfigException {
        if (!(raw instanceof Map<?, ?> input)) {
            throw new VelocityConfigException("routes must be a mapping");
        }
        if (input.isEmpty()) {
            throw new VelocityConfigException("routes must not be empty");
        }
        Map<String, List<VelocityRoutes.Destination>> parsed = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : input.entrySet()) {
            if (!(entry.getKey() instanceof String channel)) {
                throw new VelocityConfigException("route channel must be a string");
            }
            if (!(entry.getValue() instanceof List<?> destinations)
                    || destinations.isEmpty()) {
                throw new VelocityConfigException(
                    "route '" + channel + "' must be a non-empty list");
            }
            List<VelocityRoutes.Destination> values = new ArrayList<>();
            for (Object item : destinations) {
                if (!(item instanceof Map<?, ?> rawDest)) {
                    throw new VelocityConfigException(
                        "route destination must be a mapping in '" + channel + "'");
                }
                Map<String, Object> dest = new LinkedHashMap<>();
                for (Map.Entry<?, ?> rawField : rawDest.entrySet()) {
                    if (!(rawField.getKey() instanceof String key)
                            || !(key.equals("server") || key.equals("world"))) {
                        throw new VelocityConfigException(
                            "route destination has an unknown field in '" + channel + "'");
                    }
                    dest.put(key, rawField.getValue());
                }
                if (!dest.containsKey("server")) {
                    throw new VelocityConfigException(
                        "route destination is missing server in '" + channel + "'");
                }
                String server = VelocityConfigSupport.string(dest, "server",
                    "routes." + channel);
                String world = dest.containsKey("world")
                    ? VelocityConfigSupport.string(dest, "world", "routes." + channel)
                    : null;
                try {
                    values.add(new VelocityRoutes.Destination(server, world));
                } catch (IllegalArgumentException invalid) {
                    throw new VelocityConfigException(
                        "invalid destination in route '" + channel + "': "
                            + invalid.getMessage());
                }
            }
            parsed.put(channel, values);
        }
        try {
            VelocityRoutes routes = new VelocityRoutes(parsed);
            for (String channel : parsed.keySet()) {
                routes.resolve(channel);
            }
            return routes;
        } catch (IllegalArgumentException | VelocityPayloadException invalid) {
            throw new VelocityConfigException("invalid routes: " + invalid.getMessage());
        }
    }
}
