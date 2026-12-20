package me.majhrs16.suite.syncfabric;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import me.majhrs16.suite.api.velocity.VelocityBackendTransport;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

/**
 * Fabric custom-payload adapter for the neutral backend transport.
 *
 * <p>The payload type uses the shared Velocity channel and carries one opaque
 * frame body. Incoming payload bodies are copied; outgoing bodies are carried
 * by the first online player and never interpreted by the adapter.</p>
 */
public final class FabricVelocityTransport implements VelocityBackendTransport {

    public static final String CHANNEL = "textformatter:velocity-sync";
    public static final int MAX_PLUGIN_MESSAGE_BYTES = 1_048_576;

    private static final Identifier CHANNEL_ID = Identifier.of("textformatter", "velocity-sync");
    private static final CustomPayload.Id<Payload> ID = new CustomPayload.Id<>(CHANNEL_ID);
    private static final PacketCodec<RegistryByteBuf, Payload> CODEC = PacketCodec.of(
        (payload, buffer) -> buffer.writeBytes(payload.bytes),
        buffer -> {
            byte[] bytes = new byte[buffer.readableBytes()];
            buffer.readBytes(bytes);
            return new Payload(bytes);
        });
    private static final Object REGISTRATION_LOCK = new Object();
    private static final AtomicBoolean PAYLOAD_TYPES_REGISTERED = new AtomicBoolean();
    private static final AtomicReference<FabricVelocityTransport> ACTIVE =
        new AtomicReference<>();
    private static boolean receiverRegistered;

    private final MinecraftServer server;
    private final Object lock = new Object();

    private Consumer<byte[]> listener;
    private boolean started;

    public FabricVelocityTransport(MinecraftServer server) {
        this.server = Objects.requireNonNull(server, "server");
    }

    @Override
    public void start(Consumer<byte[]> listener) {
        Objects.requireNonNull(listener, "listener");
        synchronized (lock) {
            if (started) {
                throw new IllegalStateException("Fabric velocity transport already started");
            }
            ensurePayloadTypes();
            synchronized (REGISTRATION_LOCK) {
                if (ACTIVE.get() != null) {
                    throw new IllegalStateException("Fabric velocity transport already active");
                }
                if (!receiverRegistered) {
                    boolean registered = ServerPlayNetworking.registerGlobalReceiver(ID,
                        (payload, context) -> {
                            if (context.player() == null) {
                                return;
                            }
                            FabricVelocityTransport current = ACTIVE.get();
                            if (current != null) {
                                current.receive(payload);
                            }
                        });
                    if (!registered) {
                        throw new IllegalStateException(
                            "Fabric velocity channel is already registered");
                    }
                    receiverRegistered = true;
                }
                ACTIVE.set(this);
            }
            this.listener = listener;
            started = true;
        }
    }

    private static void ensurePayloadTypes() {
        if (PAYLOAD_TYPES_REGISTERED.get()) {
            return;
        }
        synchronized (REGISTRATION_LOCK) {
            if (PAYLOAD_TYPES_REGISTERED.get()) {
                return;
            }
            PayloadTypeRegistry.playC2S().register(ID, CODEC);
            PayloadTypeRegistry.playS2C().register(ID, CODEC);
            PAYLOAD_TYPES_REGISTERED.set(true);
        }
    }

    private void receive(Payload payload) {
        Consumer<byte[]> current;
        synchronized (lock) {
            if (!started) {
                return;
            }
            current = listener;
        }
        if (current != null) {
            current.accept(payload.bytes());
        }
    }

    @Override
    public SendStatus send(byte[] frame) {
        Objects.requireNonNull(frame, "frame");
        if (frame.length > MAX_PLUGIN_MESSAGE_BYTES) {
            return SendStatus.TOO_LARGE;
        }
        synchronized (lock) {
            if (!started) {
                throw new IllegalStateException("Fabric velocity transport is not started");
            }
        }
        ServerPlayerEntity carrier = carrier();
        if (carrier == null) {
            return SendStatus.NO_CARRIER;
        }
        ServerPlayNetworking.send(carrier, new Payload(frame));
        return SendStatus.OK;
    }

    @Override
    public boolean hasCarrier() {
        synchronized (lock) {
            if (!started) {
                return false;
            }
        }
        return carrier() != null;
    }

    private ServerPlayerEntity carrier() {
        if (server.getPlayerManager() == null) {
            return null;
        }
        var players = server.getPlayerManager().getPlayerList();
        if (players == null) {
            return null;
        }
        for (ServerPlayerEntity player : players) {
            if (player != null) {
                return player;
            }
        }
        return null;
    }

    @Override
    public void close() {
        Consumer<byte[]> ignored;
        synchronized (lock) {
            if (!started) {
                return;
            }
            started = false;
            ignored = listener;
            listener = null;
        }
        synchronized (REGISTRATION_LOCK) {
            ACTIVE.compareAndSet(this, null);
            if (receiverRegistered) {
                ServerPlayNetworking.unregisterGlobalReceiver(CHANNEL_ID);
                receiverRegistered = false;
            }
        }
        if (ignored != null) {
            listener = null;
        }
    }

    /** Typed opaque payload carried on the shared Velocity channel. */
    public record Payload(byte[] bytes) implements CustomPayload {

        public Payload {
            Objects.requireNonNull(bytes, "bytes");
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }

        @Override
        public CustomPayload.Id<? extends CustomPayload> getId() {
            return ID;
        }
    }
}
