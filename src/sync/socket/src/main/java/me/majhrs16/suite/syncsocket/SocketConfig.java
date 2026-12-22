package me.majhrs16.suite.syncsocket;

import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.synccommon.SyncConfig;

import java.util.Map;

/**
 * Configuración de los sinks TCP y UDP.
 *
 * <p>Ambos comparten esquema y defaults; solo cambia la clave del storage del
 * módulo ({@code tcp} y {@code udp}).</p>
 *
 * @param enabled    si el sink debe arrancar
 * @param remoteHost host remoto
 * @param remotePort puerto remoto (1-65535)
 * @param localPort  puerto local de escucha; {@code 0} desactiva el servidor local
 */
public record SocketConfig(boolean enabled, String remoteHost, int remotePort, int localPort) {

    public SocketConfig {
        remoteHost = remoteHost == null ? "" : remoteHost.trim();
        if (remotePort < 0 || remotePort > 65535) {
            remotePort = 0;
        }
        if (localPort < 0 || localPort > 65535) {
            localPort = 0;
        }
    }

    /** @param storage storage del módulo {@code sync-socket} @return configuración TCP. */
    public static SocketConfig loadTcp(ConfigStorage storage) {
        return load(storage, "tcp");
    }

    /** @param storage storage del módulo {@code sync-socket} @return configuración UDP. */
    public static SocketConfig loadUdp(ConfigStorage storage) {
        return load(storage, "udp");
    }

    private static SocketConfig load(ConfigStorage storage, String key) {
        Map<String, Object> map = SyncConfig.read(storage, key);
        return new SocketConfig(
            SyncConfig.bool(map, "enabled", false),
            SyncConfig.string(map, "remoteHost", ""),
            SyncConfig.integer(map, "remotePort", 0),
            SyncConfig.integer(map, "localPort", 0)
        );
    }

    /** @return {@code true} si hay destino remoto válido y el sink está habilitado. */
    public boolean usable() {
        return enabled && !remoteHost.isBlank() && remotePort > 0;
    }
}
