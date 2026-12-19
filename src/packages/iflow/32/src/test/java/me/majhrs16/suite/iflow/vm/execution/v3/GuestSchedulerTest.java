package me.majhrs16.suite.iflow.vm.execution.v3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;

import org.junit.jupiter.api.Test;

import me.majhrs16.suite.iflow.vm.isa.v3.CsrFile;
import me.majhrs16.suite.iflow.vm.isa.v3.VirtualClock;
import me.majhrs16.suite.iflow.vm.memory.v3.MachineFixture;
import me.majhrs16.suite.iflow.vm.memory.v3.MachineMemory;
import me.majhrs16.suite.iflow.vm.rom.RomImage;
import me.majhrs16.suite.iflow.vm.rom.RomParser;

/**
 * Boots the guest scheduler fixture and checks timer-driven round-robin.
 *
 * <p>The fixture creates three processes with independent stacks and register
 * contexts, arms timer IRQ 0, and switches processes from the timer handler.
 * The host only runs the core slice; it does not choose the next process. The
 * guard registers prove that GPRs survive each context switch, and the
 * per-process counters prove that all three processes ran.</p>
 */
class GuestSchedulerTest {

    private static final int SCRATCH = 0x0200_E000;
    private static final int BOOT_MARKER = SCRATCH + 0x30;
    private static final int TRAP_MARKER = SCRATCH + 0x34;
    private static final int COUNTS = SCRATCH + 0x100;
    private static final int TICKS = SCRATCH + 0x110;
    private static final int DONE = SCRATCH + 0x114;
    private static final int CURRENT = SCRATCH + 0x118;
    private static final int SWITCHES = SCRATCH + 0x11C;
    private static final int GUARDS = SCRATCH + 0x130;

    private static final int PROCESS_COUNT = 3;
    private static final int MAX_TICKS = 9;
    private static final int MAX_ROUNDS = 20_000;
    private static final int BOOT_MARKER_VALUE = 0x600D_0001;

    @Test
    void schedulesThreeProcessesRoundRobinWithTimerPreemption() {
        MachineRuntime runtime = boot(1);

        runScheduler(runtime);

        assertSchedulerResult(runtime);
        assertTrue(runtime.core(0).cpu().halted(), "core 0 did not halt");
    }

    @Test
    void schedulesWithSecondaryCoreParked() {
        MachineRuntime runtime = boot(2);
        runtime.runCore(1, new ExecutionQuantum(200, 50_000_000L));
        assertTrue(runtime.core(1).cpu().halted(), "secondary core did not park");

        runScheduler(runtime);

        assertSchedulerResult(runtime);
        assertTrue(runtime.core(0).cpu().halted(), "core 0 did not halt");
        assertTrue(runtime.core(1).cpu().halted(), "secondary core left its park loop");
    }

    private static void runScheduler(MachineRuntime runtime) {
        for (int round = 0; round < MAX_ROUNDS; round++) {
            ExecutionReport report = runtime.runCore(0, runtime.quantum());
            if (report.status() == ExecutionStatus.WATCHDOG) {
                fail("core 0 hit the watchdog");
            }
            if (word(runtime, DONE) != 0) {
                return;
            }
            if (report.status() == ExecutionStatus.HALTED) {
                fail("scheduler halted without setting done");
            }
        }
        fail("scheduler did not finish within " + MAX_ROUNDS + " rounds");
    }

    private static void assertSchedulerResult(MachineRuntime runtime) {
        assertEquals(BOOT_MARKER_VALUE, word(runtime, BOOT_MARKER),
                "kernel did not boot through BIOS/BOOT");
        assertEquals(0, word(runtime, TRAP_MARKER),
                "unexpected trap: cause " + word(runtime, TRAP_MARKER));
        assertEquals(1, word(runtime, DONE), "scheduler did not set done");
        assertEquals(MAX_TICKS, word(runtime, TICKS), "unexpected timer tick count");
        assertEquals(MAX_TICKS - 1, word(runtime, SWITCHES),
                "unexpected context-switch count");
        assertEquals(PROCESS_COUNT - 1, word(runtime, CURRENT),
                "unexpected final process index");

        for (int process = 0; process < PROCESS_COUNT; process++) {
            int count = word(runtime, COUNTS + process * Integer.BYTES);
            assertTrue(count > 0,
                    "process " + process + " never ran: count=" + count);
            int guard = word(runtime, GUARDS + process * Integer.BYTES);
            assertTrue(guard > 0x1000 + process,
                    "process " + process + " lost its guard register: " + guard);
        }
    }

    private static MachineRuntime boot(int coreCount) {
        RomImage image = RomParser.parse(fixture());
        VirtualClock clock = new VirtualClock();
        MachineMemory memory = MachineMemory.fromRom(
                new CsrFile(0), image, MachineFixture.RAM_SIZE, clock, false, coreCount);
        return new MachineRuntime(
                memory,
                clock,
                image.header().resetVector(),
                new ExecutionQuantum(200, 50_000_000L),
                new WatchdogConfig(false));
    }

    private static int word(MachineRuntime runtime, int address) {
        return runtime.memory().physical().readWord(address);
    }

    private static byte[] fixture() {
        try (InputStream input = GuestSchedulerTest.class
                .getResourceAsStream("/rom/v3/scheduler.rom")) {
            assertNotNull(input, "scheduler fixture is missing");
            return input.readAllBytes();
        } catch (IOException exception) {
            throw new IllegalStateException("cannot read scheduler fixture", exception);
        }
    }
}
