package me.majhrs16.suite.observability;

import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.synccommon.SyncConfig;

import java.util.Map;

/**
 * Configuración del paquete {@code observability}.
 *
 * @param enabled     si el endpoint de métricas debe arrancar
 * @param metricsPort puerto Prometheus ({@code 0} = efímero)
 * @param metricsBind dirección de escucha
 */
public record ObservabilityConfig(boolean enabled, int metricsPort, String metricsBind) {

    public static final int DEFAULT_PORT = 9090;
    public static final String DEFAULT_BIND = "127.0.0.1";

    public ObservabilityConfig {
        metricsBind = metricsBind == null || metricsBind.isBlank() ? DEFAULT_BIND : metricsBind.trim();
    }

    /**
     * @param storage storage del módulo {@code observability}
     * @return configuración con defaults si la clave no existe
     */
    public static ObservabilityConfig load(ConfigStorage storage) {
        Map<String, Object> map = SyncConfig.read(storage);
        return new ObservabilityConfig(
            SyncConfig.bool(map, "enabled", true),
            SyncConfig.integer(map, "metricsPort", DEFAULT_PORT),
            SyncConfig.string(map, "metricsBind", DEFAULT_BIND)
        );
    }

    /** @return {@code true} si el endpoint puede arrancar con esta configuración. */
    public boolean usable() {
        return enabled && metricsPort >= 0 && metricsPort <= 65535;
    }
}
