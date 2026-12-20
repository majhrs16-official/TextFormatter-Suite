package me.majhrs16.suite.syncvelocity;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Proxy-owned route table: exact channel keys only, no wildcards or defaults.
 *
 * <p>Invalid configuration is rejected on construction. Resolution returns an
 * explicit immutable destination list or throws NO_ROUTE/AMBIGUOUS_ROUTE.</p>
 */
public final class VelocityRoutes {

    public record Destination(String server, String world) {
        public Destination {
            validateName(server, "server");
            if (world != null) {
                validateWorld(world);
            }
        }

        public String worldOrNull() {
            return world;
        }

        private static void validateName(String value, String field) {
            if (value == null || value.isBlank() || utf8(value) > 64
                    || !value.equals(value.trim()) || hasControl(value)) {
                throw new IllegalArgumentException("invalid " + field);
            }
        }

        private static void validateWorld(String value) {
            if (value.isEmpty() || utf8(value) > 128
                    || !value.equals(value.trim()) || hasControl(value)) {
                throw new IllegalArgumentException("invalid world");
            }
        }

        private static int utf8(String value) {
            return value.getBytes(StandardCharsets.UTF_8).length;
        }

        private static boolean hasControl(String value) {
            for (int i = 0; i < value.length(); i++) {
                if (Character.isISOControl(value.charAt(i))) {
                    return true;
                }
            }
            return false;
        }
    }

    private final Map<String, List<Destination>> routes;

    public VelocityRoutes(Map<String, List<Destination>> routes) {
        Objects.requireNonNull(routes, "routes");
        if (routes.isEmpty()) {
            throw new IllegalArgumentException("routes must not be empty");
        }
        Map<String, List<Destination>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, List<Destination>> entry : routes.entrySet()) {
            String channel = entry.getKey();
            validateChannel(channel);
            List<Destination> destinations = entry.getValue();
            if (destinations == null || destinations.isEmpty()) {
                throw new IllegalArgumentException("route must not be empty: " + channel);
            }
            Set<Destination> unique = new HashSet<>();
            List<Destination> normalized = new ArrayList<>();
            for (Destination destination : destinations) {
                if (destination == null || !unique.add(destination)) {
                    throw new IllegalArgumentException(
                        "null or duplicate destination in route: " + channel);
                }
                normalized.add(destination);
            }
            copy.put(channel, List.copyOf(normalized));
        }
        this.routes = copy;
    }

    public List<Destination> resolve(String channel)
            throws VelocityPayloadException {
        if (channel == null || channel.isBlank()) {
            throw new VelocityPayloadException(VelocityErrorCode.NO_ROUTE,
                "missing route channel");
        }
        List<Destination> destinations = routes.get(channel);
        if (destinations == null) {
            throw new VelocityPayloadException(VelocityErrorCode.NO_ROUTE,
                "no route for channel");
        }
        Set<Destination> unique = new HashSet<>();
        for (Destination destination : destinations) {
            if (!unique.add(destination)) {
                throw new VelocityPayloadException(VelocityErrorCode.AMBIGUOUS_ROUTE,
                    "duplicate destination in route");
            }
        }
        return destinations;
    }

    public Set<String> channels() {
        return Set.copyOf(routes.keySet());
    }

    private static void validateChannel(String channel) {
        if (channel == null || channel.isBlank()
                || "default".equalsIgnoreCase(channel)
                || "all".equalsIgnoreCase(channel)
                || channel.getBytes(StandardCharsets.UTF_8).length > 128
                || channel.indexOf('*') >= 0 || channel.indexOf('?') >= 0
                || hasControl(channel)) {
            throw new IllegalArgumentException("invalid route channel");
        }
    }

    private static boolean hasControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }
}
