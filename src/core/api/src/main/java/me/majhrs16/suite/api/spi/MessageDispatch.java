package me.majhrs16.suite.api.spi;

import me.majhrs16.suite.api.message.Message;

/**
 * Neutral entry point for injecting a message into the suite pipeline.
 *
 * <p>The runtime publishes this port and binds it to its pipeline engine.
 * Extensions and packages use it instead of depending on a host type.</p>
 *
 * <p><strong>Threading contract:</strong> both methods are synchronous. They
 * return only after the pipeline has finished routing, formatting and
 * delivering, and they may block on translation providers. The
 * {@code iflow.engine.parallel} setting only fans recipient work out to the
 * engine workers; it does not make the call asynchronous. Adapters running on
 * a server tick or event thread must offload the call to their scheduler so
 * translation and rendering cannot block the tick.</p>
 */
public interface MessageDispatch {

    /** Routes and delivers {@code message} synchronously on the calling thread. */
    void dispatch(Message message);

    /**
     * Routes and delivers {@code message} synchronously on the calling thread,
     * returning the observed status and counters.
     *
     * <p>Implementations that cannot report must say so explicitly instead of
     * returning a fabricated success.</p>
     */
    DispatchOutcome dispatchAndReport(Message message);
}
