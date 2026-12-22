package me.majhrs16.suite.synchttp;

import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.synccommon.SyncConfig;

import java.util.Map;

/**
 * Configuración propia del submódulo {@code sync-http}.
 *
 * <p>El sink necesita una URL de webhook para el tráfico saliente. El puerto de
 * entrada {@code 0} deja que el sistema elija uno efímero; el sink siempre
 * expone el endpoint local para recibir mensajes.</p>
 *
 * @param enabled      si el sink debe registrarse
 * @param outboundUrl  webhook de destino
 * @param inboundPort  puerto local de entrada ({@code 0} = efímero)
 * @param inboundPath  ruta del endpoint local
 * @param bind         dirección de escucha
 * @param authToken    token Bearer opcional
 * @param hmacSecret   secreto HMAC opcional
 */
public record HttpConfig(
        boolean enabled,
        String outboundUrl,
        int inboundPort,
        String inboundPath,
        String bind,
        String authToken,
        String hmacSecret) {

    public static final String DEFAULT_PATH = "/hook";
    public static final String DEFAULT_BIND = "127.0.0.1";

    public HttpConfig {
        outboundUrl = outboundUrl == null ? "" : outboundUrl.trim();
        inboundPath = inboundPath == null || inboundPath.isBlank() ? DEFAULT_PATH : inboundPath.trim();
        bind = bind == null || bind.isBlank() ? DEFAULT_BIND : bind.trim();
        authToken = authToken == null ? "" : authToken.trim();
        hmacSecret = hmacSecret == null ? "" : hmacSecret.trim();
    }

    /**
     * @param storage storage del módulo {@code sync-http}
     * @return configuración con defaults si la clave no existe
     */
    public static HttpConfig load(ConfigStorage storage) {
        Map<String, Object> map = SyncConfig.read(storage);
        return new HttpConfig(
            SyncConfig.bool(map, "enabled", false),
            SyncConfig.string(map, "outboundUrl", ""),
            SyncConfig.integer(map, "inboundPort", 0),
            SyncConfig.string(map, "inboundPath", DEFAULT_PATH),
            SyncConfig.string(map, "bind", DEFAULT_BIND),
            SyncConfig.string(map, "authToken", ""),
            SyncConfig.string(map, "hmacSecret", "")
        );
    }

    /** @return {@code true} si hay una URL saliente y el puerto es válido. */
    public boolean usable() {
        return enabled && !outboundUrl.isBlank() && inboundPort >= 0 && inboundPort <= 65535;
    }
}
