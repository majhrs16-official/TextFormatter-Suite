package me.majhrs16.suite.iflow.wasm;

import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.wasm.ChicoryException;
import com.dylibso.chicory.wasm.WasmModule;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WasmModuleLoaderPropertyTest {

    private final WasmModuleLoader loader = new WasmModuleLoader();

    @Property
    void generatedPolicyLoadsValidatesAndInvokes(
            @ForAll("decisionValues") int decision,
            @ForAll("memoryPages") int pages) {
        byte[] bytes = policyModule(decision, pages);

        WasmModule module = loader.load(bytes);
        assertTrue(loader.validate(module, WasmContract.policyV3()).valid());

        Instance instance = loader.instantiate(module, WasmContract.policyV3());
        assertArrayEquals(new long[]{decision},
            loader.invoke(instance, PolicyAbiV3.EXPORT_DECIDE));
    }

    @Property
    void memoryInitialAboveContractLimitIsRejected(
            @ForAll("pagesAboveOne") int pages) {
        WasmModule module = loader.load(policyModule(7, pages));
        WasmContract restricted = new WasmContract(
            Set.of(PolicyAbiV3.EXPORT_DECIDE),
            Map.of(),
            Set.of(),
            Map.of(),
            pages - 1,
            false);

        ValidationResult result = loader.validate(module, restricted);

        assertFalse(result.valid());
        assertTrue(result.errors().stream()
                .anyMatch(error -> error.contains("memoria inicial " + pages)),
            result.errors().toString());
    }

    @Property
    void nonWasmNoiseIsRejectedAsMalformed(
            @ForAll("nonWasmNoise") byte[] bytes) {
        assertThrows(ChicoryException.class, () -> loader.load(bytes));
    }

    @Provide
    Arbitrary<Integer> decisionValues() {
        return Arbitraries.integers().between(0, 1_000_000);
    }

    @Provide
    Arbitrary<Integer> memoryPages() {
        return Arbitraries.integers().between(1, 4);
    }

    @Provide
    Arbitrary<Integer> pagesAboveOne() {
        return Arbitraries.integers().between(2, 32);
    }

    @Provide
    Arbitrary<byte[]> nonWasmNoise() {
        return Arbitraries.bytes()
            .list()
            .ofMinSize(1)
            .ofMaxSize(64)
            .map(WasmModuleLoaderPropertyTest::toArray)
            .map(bytes -> {
                bytes[0] = 0x7F;
                return bytes;
            });
    }

    private static byte[] policyModule(int decision, int pages) {
        WasmTestModule module = new WasmTestModule();
        int decideType = module.functionType(new int[0], new int[]{WasmTestModule.I32});
        int decide = module.function(decideType);
        module.exportFunction(PolicyAbiV3.EXPORT_DECIDE, decide);
        module.memory(pages, pages);
        byte[] i32Const = concat(new byte[]{0x41}, WasmTestModule.sleb(decision));
        module.code(i32Const);
        return module.build();
    }

    private static byte[] toArray(java.util.List<Byte> bytes) {
        byte[] out = new byte[bytes.size()];
        for (int i = 0; i < bytes.size(); i++) {
            out[i] = bytes.get(i);
        }
        return out;
    }

    private static byte[] concat(byte[]... arrays) {
        int length = 0;
        for (byte[] array : arrays) {
            length += array.length;
        }
        byte[] out = new byte[length];
        int cursor = 0;
        for (byte[] array : arrays) {
            System.arraycopy(array, 0, out, cursor, array.length);
            cursor += array.length;
        }
        return out;
    }
}
