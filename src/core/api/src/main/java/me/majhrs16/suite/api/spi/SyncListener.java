package me.majhrs16.suite.api.spi;

import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.sync.SyncResult;

/**
 * Callback that receives inbound traffic from an external platform and events
 * about the connector state. The engine wires this to the iFlow router so
 * remote messages enter the same filtering/formatting pipeline.
 */
public interface SyncListener {

    /**
     * An inbound message arrived from the remote platform.
     *
     * <p>The return value is the explicit ingress outcome the connector uses
     * for its ACK/NACK. {@link SyncResult.Ok} acknowledges the ingress; every
     * failure is reported with an explicit non-ok result and must never be
     * replaced by a fabricated success.</p>
     *
     * @param sink    connector that received the event
     * @param message inbound message including its {@link Message#origin()}
     * @return explicit ingress outcome, never {@code null}
     */
    SyncResult onMessage(SyncConnector sink, Message message);

    /** The remote connection dropped; {@code reason} may be null. */
    void onDisconnect(SyncConnector sink, String reason);
}
