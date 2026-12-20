package me.majhrs16.suite.iflow.vm.execution;

import me.majhrs16.suite.iflow.vm.service.ServiceResult;

/**
 * Port through which the CPU block invokes the {@code HOST} ABI.
 *
 * <p>The execution block knows only this narrow contract. The suite-facing
 * {@code HostServiceRegistry} lives in the integration layer and implements the
 * port, so the hardware does not depend on a suite runtime or on message
 * types.</p>
 */
@FunctionalInterface
public interface HostCallPort {

    /**
     * Executes one {@code HOST} service call.
     *
     * @param context   execution that owns the argument/result buffers
     * @param serviceId service identifier from {@code R0}
     * @param argVAddr  buffer virtual address from {@code R2}
     * @param argLength requested length from {@code R3}
     * @param options   service parameter from {@code R1}
     * @return ABI result installed in {@code R0}/{@code R3}/{@code R4}
     */
    ServiceResult invoke(ExecutionContext context, int serviceId,
                         int argVAddr, int argLength, int options);
}
