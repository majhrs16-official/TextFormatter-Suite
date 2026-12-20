package me.majhrs16.suite.api.velocity;

import java.util.function.Consumer;

/**
 * Neutral backend-side transport to the Velocity proxy.
 *
 * <p>Implemented by backend adapters ({@code sync-bukkit}, {@code sync-fabric}).
 * Frames cross the plugin-message carrier of an online player; the adapter
 * validates the channel and reports the carrier status without blocking.</p>
 */
public interface VelocityBackendTransport extends AutoCloseable {

    /** Result of handing a frame to the backend carrier. */
    enum SendStatus {
        /** Frame was accepted by the plugin-message carrier. */
        OK,
        /** No player is online to carry the plugin message. */
        NO_CARRIER,
        /** Frame exceeds the platform plugin-message size limit. */
        TOO_LARGE
    }

    /**
     * Registers the inbound frame listener.
     *
     * @param listener receiver of frames on the proxy channel
     */
    void start(Consumer<byte[]> listener);

    /**
     * Sends one raw frame toward the proxy.
     *
     * @param frame complete frame bytes
     * @return explicit carrier status
     */
    SendStatus send(byte[] frame);

    /** @return whether at least one player carrier is available. */
    boolean hasCarrier();

    @Override
    void close();
}
