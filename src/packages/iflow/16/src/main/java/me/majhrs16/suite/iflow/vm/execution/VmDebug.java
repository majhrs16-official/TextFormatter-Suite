package me.majhrs16.suite.iflow.vm.execution;

/**
 * Optional trace sink for the CPU block.
 *
 * <p>The interpreter has no dependency on the suite logger. The integration
 * layer injects an adapter when debug logging is configured; tests and raw
 * hardware executions use {@link #NONE}.</p>
 */
public interface VmDebug {

    /** No-op sink used when tracing is disabled. */
    VmDebug NONE = new VmDebug() {
        @Override
        public boolean enabled() {
            return false;
        }

        @Override
        public void cycle(String line) {
            // tracing disabled
        }
    };

    /** @return whether the caller should build trace payloads. */
    boolean enabled();

    /** Receives one complete cycle line. */
    void cycle(String line);
}
