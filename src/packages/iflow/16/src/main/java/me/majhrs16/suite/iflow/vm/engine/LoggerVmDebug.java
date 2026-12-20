package me.majhrs16.suite.iflow.vm.engine;

import me.majhrs16.suite.iflow.vm.execution.VmDebug;
import me.majhrs16.suite.logger.DebugConfig;
import me.majhrs16.suite.logger.LoggerUtils;

/**
 * Suite adapter for the CPU trace port.
 *
 * <p>This class belongs to the integration layer: the execution block never
 * imports the suite logger.</p>
 */
final class LoggerVmDebug implements VmDebug {

    @Override
    public boolean enabled() {
        return DebugConfig.DEBUG;
    }

    @Override
    public void cycle(String line) {
        LoggerUtils.Module.debug("iflow", line);
    }
}
