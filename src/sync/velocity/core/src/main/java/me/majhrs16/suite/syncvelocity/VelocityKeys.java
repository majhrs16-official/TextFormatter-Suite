package me.majhrs16.suite.syncvelocity;

import java.util.Objects;
import java.util.UUID;

/** Deduplication keys that preserve world identity, including absent world. */
public final class VelocityKeys {

    private VelocityKeys() {
    }

    public record ProxyRouteKey(String originServer, UUID messageId) {
        public ProxyRouteKey {
            Objects.requireNonNull(originServer, "originServer");
            Objects.requireNonNull(messageId, "messageId");
        }
    }

    public record BackendDedupKey(String origin, UUID messageId, String targetWorld) {
        public BackendDedupKey {
            Objects.requireNonNull(origin, "origin");
            Objects.requireNonNull(messageId, "messageId");
        }
    }

    public record DeliveryKey(String origin, UUID messageId,
                              String targetServer, String targetWorld) {
        public DeliveryKey {
            Objects.requireNonNull(origin, "origin");
            Objects.requireNonNull(messageId, "messageId");
            Objects.requireNonNull(targetServer, "targetServer");
        }
    }

    public record ResultKey(UUID messageId, String targetServer, String targetWorld) {
        public ResultKey {
            Objects.requireNonNull(messageId, "messageId");
            Objects.requireNonNull(targetServer, "targetServer");
        }
    }
}
