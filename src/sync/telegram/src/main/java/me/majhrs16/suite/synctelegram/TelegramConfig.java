package me.majhrs16.suite.synctelegram;

import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.synccommon.SyncConfig;

import java.util.Map;

/**
 * Configuración propia del submódulo {@code sync-telegram}.
 *
 * <p>Un sink habilitado necesita token y {@code chatId} distinto de cero; en
 * caso contrario el adapter no lo crea (degradación a no-op).</p>
 *
 * @param enabled si el sink debe arrancar
 * @param token   token del bot
 * @param chatId  chat de destino/origen
 */
public record TelegramConfig(boolean enabled, String token, long chatId) {

    public TelegramConfig {
        token = token == null ? "" : token.trim();
    }

    /**
     * @param storage storage del módulo {@code sync-telegram}
     * @return configuración con defaults si la clave no existe
     */
    public static TelegramConfig load(ConfigStorage storage) {
        Map<String, Object> map = SyncConfig.read(storage);
        return new TelegramConfig(
            SyncConfig.bool(map, "enabled", false),
            SyncConfig.string(map, "token", ""),
            SyncConfig.longValue(map, "chatId", 0L)
        );
    }

    /** @return {@code true} si hay token y chat configurados. */
    public boolean usable() {
        return enabled && !token.isBlank() && chatId != 0;
    }
}
