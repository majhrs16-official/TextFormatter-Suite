package me.majhrs16.suite.velocityhost;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.SoundSpec;
import me.majhrs16.suite.api.render.ChatDelivery;

import net.kyori.adventure.text.Component;

/**
 * Proxy-side {@link ChatDelivery}: the Velocity proxy is not a player backend
 * and never owns local chat delivery. Every operation fails explicitly instead
 * of turning an absent capability into a silent success.
 */
public final class VelocityChatDelivery implements ChatDelivery {

    private static final String MESSAGE =
        "Velocity proxy host does not deliver local chat or sounds";

    @Override
    public void deliver(Actor recipient, Component rendered, Message original) {
        throw new UnsupportedOperationException(MESSAGE);
    }

    @Override
    public void deliverConsole(Component rendered) {
        throw new UnsupportedOperationException(MESSAGE);
    }

    @Override
    public void playSound(Actor recipient, SoundSpec sound) {
        throw new UnsupportedOperationException(MESSAGE);
    }

    @Override
    public boolean hasSound(String soundName) {
        return false;
    }
}
