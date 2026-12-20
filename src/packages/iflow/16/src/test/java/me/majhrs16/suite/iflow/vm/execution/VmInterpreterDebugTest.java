package me.majhrs16.suite.iflow.vm.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import me.majhrs16.suite.iflow.vm.isa.Opcode;
import me.majhrs16.suite.iflow.vm.isa.ProgramImage;
import me.majhrs16.suite.iflow.vm.memory.PageEntry;
import me.majhrs16.suite.iflow.vm.memory.SoftMMU;
import me.majhrs16.suite.iflow.vm.memory.VmBus;
import me.majhrs16.suite.iflow.vm.memory.VmMemoryMap;
import me.majhrs16.suite.iflow.vm.service.ServiceResult;
import org.junit.jupiter.api.Test;

class VmInterpreterDebugTest {

    @Test
    void injectedTraceSinkReceivesCycleAndMemoryLines() {
        SoftMMU mmu = new SoftMMU();
        for (int page = 0; page < VmMemoryMap.CODE_PAGES; page++) {
            mmu.getPageTable().mapPage(VmMemoryMap.pageOf(VmMemoryMap.CODE_BASE) + page,
                VmMemoryMap.CODE_BASE + page * VmMemoryMap.PAGE,
                PageEntry.PERM_READ | PageEntry.PERM_WRITE | PageEntry.PERM_EXECUTE);
        }
        for (int page = 0; page < VmMemoryMap.DATA_PAGES; page++) {
            mmu.getPageTable().mapPage(VmMemoryMap.pageOf(VmMemoryMap.DATA_BASE) + page,
                VmMemoryMap.DATA_BASE + page * VmMemoryMap.PAGE,
                PageEntry.PERM_READ | PageEntry.PERM_WRITE);
        }
        for (int page = 0; page < VmMemoryMap.STACK_PAGES; page++) {
            mmu.getPageTable().mapPage(VmMemoryMap.pageOf(VmMemoryMap.STACK_BASE) + page,
                VmMemoryMap.STACK_BASE + page * VmMemoryMap.PAGE,
                PageEntry.PERM_READ | PageEntry.PERM_WRITE);
        }
        mmu.getPageTable().mapPage(VmMemoryMap.pageOf(VmMemoryMap.INPUT_BASE),
            VmMemoryMap.INPUT_BASE, PageEntry.PERM_READ | PageEntry.PERM_WRITE);
        mmu.getPageTable().mapPage(VmMemoryMap.pageOf(VmMemoryMap.OUTPUT_BASE),
            VmMemoryMap.OUTPUT_BASE, PageEntry.PERM_READ | PageEntry.PERM_WRITE);
        byte[] code = {
            Opcode.LI, 0, 0x05, 0x00,
            Opcode.LI, 1, 0x42, 0x00,
            Opcode.STW, 1, 0x00, 0x30,
            Opcode.HALT
        };
        VmBus.supervisor(mmu).writeBlock(VmMemoryMap.CODE_BASE, code, 0, code.length);
        mmu.getPageTable().protect(VmMemoryMap.pageOf(VmMemoryMap.CODE_BASE),
            PageEntry.PERM_READ | PageEntry.PERM_EXECUTE);
        ProgramImage program = ProgramImage.builder()
            .entryPoint(VmMemoryMap.CODE_BASE)
            .code(code)
            .build();

        List<String> lines = new ArrayList<>();
        VmDebug debug = new VmDebug() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public void cycle(String line) {
                lines.add(line);
            }
        };
        HostCallPort noHost = (ctx, id, base, length, options) -> ServiceResult.unsupported();
        ExecutionContext context = new ExecutionContext()
            .fuelBudget(1000)
            .softMMU(mmu)
            .hostCalls(noHost);
        context.initialize();

        new VmInterpreter(program, noHost, debug).execute(context);

        assertEquals(5, lines.size(), lines.toString());
        assertTrue(lines.get(0).startsWith("VM_CYCLE IP=0x0000"), lines.get(0));
        assertTrue(lines.stream().anyMatch(line -> line.contains("MEM WR16")), lines.toString());
    }
}
