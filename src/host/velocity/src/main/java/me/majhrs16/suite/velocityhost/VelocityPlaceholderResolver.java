package me.majhrs16.suite.velocityhost;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.spi.PlaceholderResolver;

/**
 * Velocity has no PlaceholderAPI service on the proxy. The neutral contract
 * returns the input unchanged and reports no external support.
 */
public final class VelocityPlaceholderResolver implements PlaceholderResolver {

    @Override
    public String resolve(Actor actor, String input) {
        return input;
    }

    @Override
    public boolean available() {
        return false;
    }
}
