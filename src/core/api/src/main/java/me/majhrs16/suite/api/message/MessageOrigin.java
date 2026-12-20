package me.majhrs16.suite.api.message;

import java.util.Objects;
import java.util.UUID;

/**
 * Neutral provenance of a message that entered from an external sync edge.
 *
 * <p>The metadata keeps the origin sink separate from the remote identity so
 * the terminal {@code sync} stage can exclude the source backend and suppress
 * echo loops. {@code sourceServer} is optional traceability for federated
 * deployments; it never decides which sink is excluded.</p>
 *
 * <p>Messages created locally have no origin ({@link Message#origin()} is
 * {@code null}). The origin is deliberately outside the wire message codec:
 * each receiving edge reconstructs it from the authenticated transport.</p>
 *
 * @param sinkBackend     sync sink backend to exclude, never blank
 * @param remoteMessageId identity assigned by the remote origin, never null
 * @param sourceServer    optional source server name used for traceability
 */
public record MessageOrigin(
        String sinkBackend,
        UUID remoteMessageId,
        String sourceServer
) {

    public MessageOrigin {
        if (sinkBackend == null || sinkBackend.isBlank()) {
            throw new IllegalArgumentException("sinkBackend must not be blank");
        }
        Objects.requireNonNull(remoteMessageId, "remoteMessageId");
        if (sourceServer != null && sourceServer.isBlank()) {
            throw new IllegalArgumentException("sourceServer must not be blank when present");
        }
    }
}
