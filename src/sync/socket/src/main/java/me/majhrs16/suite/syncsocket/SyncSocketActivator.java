package me.majhrs16.suite.syncsocket;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.SemVer;
import me.majhrs16.suite.api.runtime.ModuleActivator;
import me.majhrs16.suite.api.runtime.ModuleContext;
import me.majhrs16.suite.api.spi.SyncBus;
import me.majhrs16.suite.api.spi.SyncConnector;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.storage.StorageService;

import java.util.ArrayList;
import java.util.List;

/**
 * Runtime activator of the {@code sync-socket} package.
 *
 * <p>Reads {@code tcp.yml} and {@code udp.yml} from the module config directory
 * and publishes each usable sink as a {@link SyncConnector}. A sink that is not
 * configured is skipped with a log line; the package still activates so the
 * rest of the suite is not blocked by an optional edge. The {@code sync-bus}
 * discovers the published sinks, so this package does not require the bus.</p>
 */
public final class SyncSocketActivator implements ModuleActivator {

    private SyncBus bus;
    private final List<SyncConnector> sinks = new ArrayList<>();

    @Override
    public ModuleDescriptor descriptor() {
        return ModuleDescriptor.builder("sync-socket")
                .version(SemVer.of(1, 0, 0))
                .contractVersion(SemVer.of(1, 0, 0))
                .jvmRange(17, 0)
                .provide(Capability.of("sync-connector", SemVer.of(1, 0, 0)))
                .build();
    }

    @Override
    public void start(ModuleContext context) {
        this.bus = context.services().find(SyncBus.class).orElse(null);
        ConfigStorage storage = context.services().find(StorageService.class)
                .orElseThrow(() -> new IllegalStateException(
                        "sync-socket requires the storage service"))
                .module("sync-socket");
        SocketConfig tcpConfig = SocketConfig.loadTcp(storage);
        SocketConfig udpConfig = SocketConfig.loadUdp(storage);

        if (tcpConfig.usable()) {
            TcpSink tcp = new TcpSink(
                    tcpConfig.remoteHost(), tcpConfig.remotePort(), tcpConfig.localPort());
            context.services().register(SyncConnector.class, tcp);
            sinks.add(tcp);
            context.logger().info("TCP sync sink published for "
                    + tcpConfig.remoteHost() + ":" + tcpConfig.remotePort());
        } else {
            context.logger().info("TCP sync sink is not configured");
        }

        if (udpConfig.usable()) {
            UdpSink udp = new UdpSink(
                    udpConfig.remoteHost(), udpConfig.remotePort(), udpConfig.localPort());
            context.services().register(SyncConnector.class, udp);
            sinks.add(udp);
            context.logger().info("UDP sync sink published for "
                    + udpConfig.remoteHost() + ":" + udpConfig.remotePort());
        } else {
            context.logger().info("UDP sync sink is not configured");
        }
    }

    @Override
    public void stop() {
        // The module owns its inbound sockets and threads; release them before
        // ModuleHost checks the module thread group. The bus also stops the
        // sinks on ModuleDeactivatedEvent; both stops are idempotent.
        if (bus != null) {
            for (SyncConnector sink : sinks) {
                bus.unregister(sink.name());
            }
        }
        for (SyncConnector sink : sinks) {
            sink.stop();
        }
        sinks.clear();
        bus = null;
    }
}
