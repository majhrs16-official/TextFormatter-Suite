package me.majhrs16.suite.api.velocity;

import java.util.Set;

/**
 * Neutral proxy-side transport to Velocity.
 *
 * <p>Implemented only by {@code host-velocity}. The adapter owns Velocity API
 * registration, source authentication and raw frame transfer; it never
 * interprets frames, resolves routes or decides worlds.</p>
 */
public interface VelocityProxyTransport extends AutoCloseable {

    /** Plugin-message channel shared by proxy and backends. */
    String CHANNEL = "textformatter:velocity-sync";

    /**
     * Registers the channel and event listener. Must not block network/tick
     * threads.
     *
     * @param listener receiver for frames from server connections only
     */
    void start(Listener listener);

    /**
     * Sends one raw frame to a server connection.
     *
     * @param server Velocity server name
     * @param frame  complete authenticated frame
     * @throws TransportException if the adapter cannot send the frame
     */
    void send(String server, byte[] frame) throws TransportException;

    /** @return snapshot of server names known to Velocity, connected or not. */
    Set<String> registeredServers();

    /** @return whether the named server currently has a connection. */
    boolean isConnected(String server);

    @Override
    void close();

    /** Callbacks invoked by the host adapter from a safe off-tick context. */
    interface Listener {

        /**
         * Receives a frame whose real source is a Velocity server connection.
         *
         * @param sourceServer name obtained from the connection, never payload
         * @param frame        raw frame bytes on {@link #CHANNEL}
         */
        void onFrame(String sourceServer, byte[] frame);

        /** A server connection became available. */
        void onServerConnected(String server);

        /** A server connection was removed. */
        void onServerDisconnected(String server);
    }
}
