package me.majhrs16.suite.iflow.vm.execution.v3;

/**
 * Configuración neutral de {@code CORE_COUNT} de {@code iflow-32}.
 *
 * <p>El valor canónico vive en {@code config/iflow-32/config.yml} bajo la clave
 * {@code core-count}; el adaptador de la capa de integración lo carga a través
 * del almacenamiento activo. Un valor ausente usa un único core. El rango
 * arquitectónico es 1..64; todos los valores del rango están soportados por la
 * VM.</p>
 *
 * @param coreCount número de vCPU de la misma VM
 */
public record CoreCountConfig(int coreCount) {

    public static final String KEY = "core-count";
    public static final int MIN_CORE_COUNT = 1;
    public static final int MAX_CORE_COUNT = 64;

    public CoreCountConfig {
        if (coreCount < MIN_CORE_COUNT || coreCount > MAX_CORE_COUNT) {
            throw new IllegalArgumentException(
                    "core-count must be " + MIN_CORE_COUNT + ".." + MAX_CORE_COUNT
                            + ": " + coreCount);
        }
    }

    public static CoreCountConfig defaults() {
        return new CoreCountConfig(MIN_CORE_COUNT);
    }

    /** @return {@code true} si la configuración pide más de un core. */
    public boolean multicore() {
        return coreCount > 1;
    }
}
