package me.majhrs16.suite.syncdiscord;

import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.synccommon.SyncConfig;

import java.util.Map;

/**
 * Configuración propia del submódulo {@code sync-discord}.
 *
 * <p>El token es obligatorio para conectar. El canal puede ser {@code 0}
 * mientras se termina de configurar: hay plataformas que conectan igualmente
 * (Spigot) y otras que necesitan el canal para construir el listener (Fabric).
 * La decisión queda en el adapter, que consulta {@link #hasChannel()}.</p>
 *
 * @param enabled   si el sink debe arrancar
 * @param token     token del bot
 * @param channelId canal de destino; {@code 0} = sin canal
 * @param format    plantilla de los mensajes que llegan desde Discord
 * @param transport adaptador de conexión ({@code jda}, {@code jdk})
 */
public record DiscordConfig(boolean enabled, String token, long channelId, String format,
                            String transport) {

    public static final String DEFAULT_FORMAT = "{sender}: {content}";
    public static final String DEFAULT_TRANSPORT = "jda";

    public DiscordConfig {
        token = token == null ? "" : token.trim();
        if (channelId < 0) {
            channelId = 0;
        }
        format = format == null || format.isBlank() ? DEFAULT_FORMAT : format;
        transport = transport == null || transport.isBlank() ? DEFAULT_TRANSPORT : transport.trim();
    }

    /**
     * @param storage storage del módulo {@code sync-discord}
     * @return configuración con defaults si la clave no existe
     */
    public static DiscordConfig load(ConfigStorage storage) {
        Map<String, Object> map = SyncConfig.read(storage);
        return new DiscordConfig(
            SyncConfig.bool(map, "enabled", false),
            SyncConfig.string(map, "token", ""),
            SyncConfig.longValue(map, "channel", 0L),
            SyncConfig.string(map, "format", DEFAULT_FORMAT),
            SyncConfig.string(map, "transport", DEFAULT_TRANSPORT)
        );
    }

    /** @return configuración deshabilitada con valores por defecto. */
    public static DiscordConfig defaults() {
        return new DiscordConfig(false, "", 0L, DEFAULT_FORMAT, DEFAULT_TRANSPORT);
    }

    /** @return {@code true} si el sink puede conectar. */
    public boolean usable() {
        return enabled && !token.isBlank();
    }

    /** @return {@code true} si hay un canal configurado para enviar. */
    public boolean hasChannel() {
        return channelId > 0;
    }
}
