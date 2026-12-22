package me.majhrs16.suite.iflow.vm.execution.v3;

/**
 * Configuración neutral del watchdog de paso de {@code iflow-32}.
 *
 * <p>El watchdog está activo por defecto. El operador puede desactivarlo
 * mediante el adaptador de configuración de la capa de integración; desactivarlo
 * es una decisión explícita y no cambia el quantum de preempción.</p>
 *
 * @param enabled si el watchdog de paso debe dispararse
 */
public record WatchdogConfig(boolean enabled) {

    public static final boolean DEFAULT_ENABLED = true;

    public static WatchdogConfig defaults() {
        return new WatchdogConfig(DEFAULT_ENABLED);
    }
}
