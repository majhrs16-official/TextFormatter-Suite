package me.majhrs16.suite.iflow.wasm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import me.majhrs16.suite.api.SemVer;
import me.majhrs16.suite.api.channel.Channel;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.iflow.TlvCodec;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.spi.SyncBus;
import me.majhrs16.suite.api.sync.Principal;
import me.majhrs16.suite.api.sync.SyncBridgeCodec;
import me.majhrs16.suite.api.sync.SyncCall;
import me.majhrs16.suite.api.sync.SyncResult;
import me.majhrs16.suite.api.sync.SyncSurface;
import me.majhrs16.suite.iflow.vm.host.v3.HostAbi;
import me.majhrs16.suite.iflow.vm.host.v3.HostServiceId;
import me.majhrs16.suite.iflow.vm.host.v3.ProgramIdentity;
import me.majhrs16.suite.iflow.vm.host.v3.V3HostBridge;
import me.majhrs16.suite.iflow.vm.isa.v3.DataMemory;
import me.majhrs16.suite.iflow.vm.isa.v3.HostCall;
import me.majhrs16.suite.iflow.vm.isa.v3.HostResult;
import me.majhrs16.suite.iflow.vm.isa.v3.HostStatus;
import me.majhrs16.suite.iflow.vm.isa.v3.MemoryFault;
import me.majhrs16.suite.iflow.vm.isa.v3.MemorySize;
import me.majhrs16.suite.iflow.vm.isa.v3.Privilege;

/**
 * Suite cruzada VM v3/Wasm de {@code SYNC_SURFACE}/{@code SYNC_INVOKE}.
 *
 * <p>Ambos motores reciben los mismos bytes TLV de petición y comparten el
 * mismo {@link SyncBridgeCodec}; las respuestas deben ser idénticas byte a
 * byte y cada {@link SyncResult} debe proyectarse al estado documentado de
 * cada ABI. La numeración de estados es propia de cada motor; el nombre
 * canónico del payload no cambia.</p>
 */
class SyncBridgeParityTest {

    private static final String SHA256 = "a".repeat(64);
    private static final int PIDENT = 7;
    private static final int MIDENT = 11;
    private static final int ARGUMENTS = 0x0000_1000;
    private static final int RESULT = 0x0000_4000;
    private static final int CAPACITY = 4_096;
    private static final int WASM_IN = 0x200;
    private static final int WASM_OUT = 0x1000;
    private static final Actor EMITTER = Actor.unknown("Alice").withLanguage(Language.EN);
    private static final Actor RECIPIENT = Actor.unknown("Bob").withLanguage(Language.ES);
    private static final ChannelRegistry CHANNELS = ChannelRegistry.builder()
            .register(Channel.builder("chat").build())
            .build();
    private static final Set<String> CAPABILITIES = Set.of(
            HostAbi.CAP_SYNC_SURFACE,
            HostAbi.CAP_SYNC_INVOKE,
            "sync.discord.message.send");

    @Test
    void surfaceResponseIsByteIdenticalAcrossEngines() {
        SyncSurface discord = SyncSurface.lcm("discord", SemVer.of(1, 0, 0));
        SyncSurface telegram = SyncSurface.lcm("telegram", SemVer.of(1, 0, 0));
        Set<SyncSurface> surfaces = new LinkedHashSet<>(List.of(telegram, discord));
        SyncBus bus = parityBus(surfaces, () -> new SyncResult.Ok(null), new ArrayList<>());

        VmHarness vm = vmHarness(bus);
        VmCallResult vmResult = callVm(vm.abi(), vm.memory(),
                HostServiceId.SYNC_SURFACE, new byte[0], CAPACITY);
        PolicyHost wasm = wasmHost(() -> bus);
        WasmCallResult wasmResult = callWasm(wasm, PolicyAbiV3.SYNC_SURFACE,
                SyncBridgeCodec.encodeSurfaceRequest(""), CAPACITY);

        byte[] expected = SyncBridgeCodec.encodeSurfaceResponseBytes(List.of(discord, telegram));
        assertEquals(HostStatus.OK, vmResult.status());
        assertEquals(PolicyAbiV3.STATUS_OK, wasmResult.status());
        assertEquals(expected.length, vmResult.resultLength());
        assertArrayEquals(expected, vmResult.output());
        assertArrayEquals(expected, Arrays.copyOf(wasmResult.output(), expected.length));
        assertUnchanged(wasmResult.output(), expected.length);

        List<SyncSurface> decodedVm = SyncBridgeCodec.decodeSurfaceResponse(vmResult.output());
        List<SyncSurface> decodedWasm = SyncBridgeCodec.decodeSurfaceResponse(
                wasmResult.output());
        assertEquals(decodedVm, decodedWasm);
        assertEquals(List.of("discord", "telegram"),
                decodedVm.stream().map(SyncSurface::backend).toList());
        assertTrue(decodedVm.stream().allMatch(surface ->
                surface.action(SyncSurface.BACKEND_INFO).isPresent()
                        && surface.action(SyncSurface.MESSAGE_SEND).isPresent()
                        && surface.action(SyncSurface.MESSAGE_DELIVER).isPresent()));
    }

    @Test
    void everySyncResultUsesTheSameWirePayloadAndMappedStatus() {
        Set<SyncSurface> surfaces = Set.of(SyncSurface.lcm("discord", SemVer.of(1, 0, 0)));
        AtomicReference<SyncResult> current = new AtomicReference<>(new SyncResult.Ok(null));
        List<SyncCall> calls = new ArrayList<>();
        SyncBus bus = parityBus(surfaces, current::get, calls);
        VmHarness vm = vmHarness(bus);
        PolicyHost wasm = wasmHost(() -> bus);

        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("message", "hola ñandú 😀");
        arguments.put("meta", Map.of("count", 7L, "ok", true));
        SyncBridgeCodec.InvokeRequest request = new SyncBridgeCodec.InvokeRequest(
                "discord", "message.send", arguments);
        byte[] requestBytes = SyncBridgeCodec.encodeInvokeRequest(request);

        for (ResultCase testCase : resultCases()) {
            current.set(testCase.result());
            calls.clear();

            VmCallResult vmResult = callVm(vm.abi(), vm.memory(),
                    HostServiceId.SYNC_INVOKE, requestBytes, CAPACITY);
            assertEquals(testCase.vmStatus(), vmResult.status(),
                    "estado VM para " + testCase.result());
            assertEquals(1, calls.size());
            assertCall(calls.get(0), request);

            WasmCallResult wasmResult = callWasm(wasm, PolicyAbiV3.SYNC_INVOKE,
                    requestBytes, CAPACITY);
            assertEquals(testCase.wasmStatus(), wasmResult.status(),
                    "estado Wasm para " + testCase.result());
            assertEquals(2, calls.size());
            assertCall(calls.get(1), request);

            byte[] expected = SyncBridgeCodec.encodeResultBytes(testCase.result());
            assertEquals(expected.length, vmResult.resultLength());
            assertArrayEquals(expected, vmResult.output());
            assertArrayEquals(expected, Arrays.copyOf(wasmResult.output(), expected.length));
            assertUnchanged(wasmResult.output(), expected.length);

            assertEquals(testCase.result(), SyncBridgeCodec.decodeResult(vmResult.output()));
            assertEquals(testCase.result(), SyncBridgeCodec.decodeResult(maxTlv(
                    wasmResult.output())));
            assertEquals(canonicalStatus(vmResult.output()),
                    canonicalStatus(wasmResult.output()));
        }
    }

    @Test
    void malformedRequestsMapToInvalidArgumentInBothEngines() {
        SyncSurface surface = SyncSurface.lcm("discord", SemVer.of(1, 0, 0));
        SyncBus bus = parityBus(Set.of(surface), () -> new SyncResult.Ok(null), new ArrayList<>());
        VmHarness vm = vmHarness(bus);
        PolicyHost wasm = wasmHost(() -> bus);
        byte[] truncated = new byte[]{TlvCodec.TYPE_MAP, 0x05, 0x00};

        VmCallResult vmSurface = callVm(vm.abi(), vm.memory(),
                HostServiceId.SYNC_SURFACE, truncated, CAPACITY);
        WasmCallResult wasmSurface = callWasm(wasm, PolicyAbiV3.SYNC_SURFACE,
                truncated, CAPACITY);
        assertEquals(HostStatus.INVALID_ARGUMENT, vmSurface.status());
        assertEquals(PolicyAbiV3.STATUS_INVALID_ARGUMENT, wasmSurface.status());
        assertEquals(0, vmSurface.resultLength());
        assertUnchanged(wasmSurface.output(), 0);

        VmCallResult vmInvoke = callVm(vm.abi(), vm.memory(),
                HostServiceId.SYNC_INVOKE, truncated, CAPACITY);
        WasmCallResult wasmInvoke = callWasm(wasm, PolicyAbiV3.SYNC_INVOKE,
                truncated, CAPACITY);
        assertEquals(HostStatus.INVALID_ARGUMENT, vmInvoke.status());
        assertEquals(PolicyAbiV3.STATUS_INVALID_ARGUMENT, wasmInvoke.status());
        assertEquals(0, vmInvoke.resultLength());
        assertUnchanged(wasmInvoke.output(), 0);
    }

    @Test
    void withoutBridgeBothEnginesReturnUnsupported() {
        VmHarness vm = vmHarness(null);
        PolicyHost wasm = wasmHost(() -> null);

        VmCallResult vmSurface = callVm(vm.abi(), vm.memory(),
                HostServiceId.SYNC_SURFACE, new byte[0], CAPACITY);
        WasmCallResult wasmSurface = callWasm(wasm, PolicyAbiV3.SYNC_SURFACE,
                SyncBridgeCodec.encodeSurfaceRequest(""), CAPACITY);
        assertEquals(HostStatus.UNSUPPORTED, vmSurface.status());
        assertEquals(PolicyAbiV3.STATUS_UNSUPPORTED, wasmSurface.status());
        assertEquals(0, vmSurface.resultLength());
        assertUnchanged(wasmSurface.output(), 0);

        byte[] request = SyncBridgeCodec.encodeInvokeRequest(
                new SyncBridgeCodec.InvokeRequest(
                        "discord", "message.send", Map.of("message", "hola")));
        VmCallResult vmInvoke = callVm(vm.abi(), vm.memory(),
                HostServiceId.SYNC_INVOKE, request, CAPACITY);
        WasmCallResult wasmInvoke = callWasm(wasm, PolicyAbiV3.SYNC_INVOKE,
                request, CAPACITY);
        assertEquals(HostStatus.UNSUPPORTED, vmInvoke.status());
        assertEquals(PolicyAbiV3.STATUS_UNSUPPORTED, wasmInvoke.status());
        assertEquals(SyncBridgeCodec.STATUS_UNSUPPORTED,
                canonicalStatus(vmInvoke.output()));
        assertEquals(SyncBridgeCodec.STATUS_UNSUPPORTED,
                canonicalStatus(wasmInvoke.output()));
        assertInstanceOf(SyncResult.Unsupported.class,
                SyncBridgeCodec.decodeResult(vmInvoke.output()));
        assertInstanceOf(SyncResult.Unsupported.class,
                SyncBridgeCodec.decodeResult(maxTlv(wasmInvoke.output())));
    }

    @Test
    void bufferLimitsFollowEachAbiWithoutPartialWrites() {
        SyncSurface discord = SyncSurface.lcm("discord", SemVer.of(1, 0, 0));
        SyncSurface telegram = SyncSurface.lcm("telegram", SemVer.of(1, 0, 0));
        SyncSurface[] ordered = {discord, telegram};
        SyncResult result = new SyncResult.Ok(Map.of(
                "message", "entregado ñ", "count", 2L, "ok", true));
        SyncBus bus = parityBus(new LinkedHashSet<>(List.of(telegram, discord)),
                () -> result, new ArrayList<>());
        VmHarness vm = vmHarness(bus);
        PolicyHost wasm = wasmHost(() -> bus);

        byte[] surfaceBytes = SyncBridgeCodec.encodeSurfaceResponseBytes(
                List.of(ordered[0], ordered[1]));
        byte[] invokeRequest = SyncBridgeCodec.encodeInvokeRequest(
                new SyncBridgeCodec.InvokeRequest(
                        "discord", "message.send", Map.of("message", "hola")));

        assertVmLimit(vm, HostServiceId.SYNC_SURFACE, new byte[0], surfaceBytes);
        assertVmLimit(vm, HostServiceId.SYNC_INVOKE, invokeRequest,
                SyncBridgeCodec.encodeResultBytes(result));

        assertWasmLimit(wasm, PolicyAbiV3.SYNC_SURFACE,
                SyncBridgeCodec.encodeSurfaceRequest(""), surfaceBytes);
        assertWasmLimit(wasm, PolicyAbiV3.SYNC_INVOKE, invokeRequest,
                SyncBridgeCodec.encodeResultBytes(result));
    }

    private static void assertVmLimit(VmHarness vm, int serviceId, byte[] request,
                                      byte[] expected) {
        fill(vm.memory(), RESULT, 8, (byte) 0x55);
        VmCallResult result = callVm(vm.abi(), vm.memory(), serviceId, request, 4);

        assertEquals(HostStatus.LIMIT, result.status());
        assertEquals(expected.length, result.resultLength());
        assertArrayEquals(new byte[]{0x55, 0x55, 0x55, 0x55},
                vm.memory().readBytes(RESULT, 4));
    }

    private static void assertWasmLimit(PolicyHost host, String importName, byte[] request,
                                        byte[] expected) {
        WasmCallResult tooSmall = callWasm(host, importName, request, 4);
        assertEquals(PolicyAbiV3.STATUS_BUFFER_TOO_SMALL, tooSmall.status());
        assertArrayEquals(littleEndian(expected.length), tooSmall.output());

        int capacity = expected.length + 8;
        WasmCallResult retry = callWasm(host, importName, request, capacity);
        assertEquals(PolicyAbiV3.STATUS_OK, retry.status());
        assertArrayEquals(expected, Arrays.copyOf(retry.output(), expected.length));
        assertUnchanged(retry.output(), expected.length);
    }

    private static void assertCall(SyncCall call, SyncBridgeCodec.InvokeRequest request) {
        assertEquals(request.backend(), call.backend());
        assertEquals(request.action(), call.action());
        assertEquals(request.args(), call.args());
        assertEquals(new Principal.Program(SHA256), call.principal());
    }

    private static List<ResultCase> resultCases() {
        return List.of(
                new ResultCase(new SyncResult.Ok(null),
                        HostStatus.OK, PolicyAbiV3.STATUS_OK),
                new ResultCase(new SyncResult.Ok("entregado"),
                        HostStatus.OK, PolicyAbiV3.STATUS_OK),
                new ResultCase(new SyncResult.Ok(Map.of(
                        "text", "entregado ñ", "count", 2L, "ok", true,
                        "items", List.of("a", 1L, Map.of("nested", "v")))),
                        HostStatus.OK, PolicyAbiV3.STATUS_OK),
                new ResultCase(new SyncResult.Denied("sin permiso"),
                        HostStatus.DENIED, PolicyAbiV3.STATUS_DENIED),
                new ResultCase(new SyncResult.Unsupported("no publicada"),
                        HostStatus.UNSUPPORTED, PolicyAbiV3.STATUS_UNSUPPORTED),
                new ResultCase(new SyncResult.InvalidArgument("argumento inválido"),
                        HostStatus.INVALID_ARGUMENT, PolicyAbiV3.STATUS_INVALID_ARGUMENT),
                new ResultCase(new SyncResult.NotFound("destino inexistente"),
                        HostStatus.NOT_FOUND, PolicyAbiV3.STATUS_NOT_FOUND),
                new ResultCase(new SyncResult.Conflict("canal ya mutado"),
                        HostStatus.CONFLICT, PolicyAbiV3.STATUS_CONFLICT),
                new ResultCase(new SyncResult.RateLimited(1_250L),
                        HostStatus.RATE_LIMITED, PolicyAbiV3.STATUS_RATE_LIMITED),
                new ResultCase(new SyncResult.Timeout("plazo agotado"),
                        HostStatus.TIMEOUT, PolicyAbiV3.STATUS_TIMEOUT),
                new ResultCase(new SyncResult.HostFailure("fallo del backend"),
                        HostStatus.INTERNAL, PolicyAbiV3.STATUS_HOST_FAILURE));
    }

    private static SyncBus parityBus(Set<SyncSurface> surfaces,
                                     Supplier<SyncResult> result,
                                     List<SyncCall> calls) {
        Set<SyncSurface> published = Set.copyOf(surfaces);
        return (SyncBus) Proxy.newProxyInstance(
                SyncBus.class.getClassLoader(), new Class<?>[]{SyncBus.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "surfaces" -> published;
                    case "sinkNames" -> Set.of("discord");
                    case "invoke", "invokeHost" -> {
                        calls.add((SyncCall) args[0]);
                        yield result.get();
                    }
                    case "toString" -> "ParitySyncBus";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static VmHarness vmHarness(SyncBus bus) {
        ArrayMemory memory = new ArrayMemory();
        Message message = message();
        V3HostBridge bridge = new V3HostBridge(
                CHANNELS, PermissionChecker.ALLOW_ALL, () -> bus,
                Map.of(PIDENT, new ProgramIdentity(SHA256, CAPABILITIES)));
        bridge.open(MIDENT, message, EMITTER, RECIPIENT);
        HostAbi abi = new HostAbi(bridge);
        abi.beginExecution(MIDENT);
        return new VmHarness(abi, memory);
    }

    private static PolicyHost wasmHost(Supplier<SyncBus> bus) {
        PolicySession session = new PolicySession(
                PolicyRequest.of(message(), EMITTER, RECIPIENT, CHANNELS),
                new Principal.Program(SHA256), bus);
        return new PolicyHost(session);
    }

    private static Message message() {
        return Message.builder()
                .text("hola ñandú 😀")
                .sender(EMITTER)
                .channel("chat")
                .langSource(Language.ES)
                .langTarget(Language.EN)
                .build();
    }

    private static VmCallResult callVm(HostAbi abi, ArrayMemory memory, int serviceId,
                                      byte[] arguments, int capacity) {
        if (arguments.length > 0) {
            memory.writeBytes(ARGUMENTS, arguments);
        }
        HostCall call = new HostCall(0, Privilege.SUPERVISOR, serviceId, 0,
                arguments.length == 0 ? 0 : ARGUMENTS, arguments.length,
                RESULT, capacity, memory, PIDENT, MIDENT);
        HostResult result = abi.call(call);
        byte[] output = result.status() == HostStatus.LIMIT
                ? new byte[0]
                : memory.readBytes(RESULT, result.resultLength());
        return new VmCallResult(result.status(), result.resultLength(), output);
    }

    private static WasmCallResult callWasm(PolicyHost host, String importName,
                                           byte[] request, int outputCapacity) {
        WasmTestModule module = new WasmTestModule();
        int importType = module.functionType(
                new int[]{WasmTestModule.I32, WasmTestModule.I32,
                        WasmTestModule.I32, WasmTestModule.I32},
                new int[]{WasmTestModule.I32});
        module.importFunction(PolicyAbiV3.IMPORT_MODULE, importName, importType);
        int decideType = module.functionType(new int[0], new int[]{WasmTestModule.I32});
        int decide = module.function(decideType);
        module.exportFunction(PolicyAbiV3.EXPORT_DECIDE, decide);
        module.memory(1, 1);

        ByteArrayOutputStream code = new ByteArrayOutputStream();
        emitI32(code, WASM_IN);
        emitI32(code, request.length);
        emitI32(code, WASM_OUT);
        emitI32(code, outputCapacity);
        code.write(0x10);
        code.writeBytes(WasmTestModule.sleb(0));
        module.code(code.toByteArray());

        WasmModuleLoader loader = new WasmModuleLoader();
        com.dylibso.chicory.wasm.WasmModule parsed = loader.load(module.build());
        com.dylibso.chicory.runtime.Instance instance = loader.instantiate(
                parsed, WasmContract.policyV3(), host.importValues());
        if (request.length > 0) {
            instance.memory().write(WASM_IN, request);
        }
        instance.memory().write(WASM_OUT, filled(outputCapacity, (byte) 0x55));
        long[] status = loader.invoke(instance, PolicyAbiV3.EXPORT_DECIDE);
        byte[] output = instance.memory().readBytes(WASM_OUT, outputCapacity);
        return new WasmCallResult((int) status[0], output);
    }

    private static void emitI32(ByteArrayOutputStream out, int value) {
        out.write(0x41);
        out.writeBytes(WasmTestModule.sleb(value));
    }

    private static byte[] maxTlv(byte[] buffer) {
        TlvCodec.TlvValue value = TlvCodec.decodePrefix(buffer);
        return TlvCodec.encode(value.type(), value.payload());
    }

    private static String canonicalStatus(byte[] payload) {
        Map<String, TlvCodec.TlvValue> decoded = TlvCodec.decodePrefix(payload).asMap();
        return decoded.get(SyncBridgeCodec.KEY_STATUS).asString();
    }

    private static byte[] littleEndian(int value) {
        return ByteBuffer.allocate(Integer.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(value)
                .array();
    }

    private static void assertUnchanged(byte[] output, int offset) {
        for (int index = offset; index < output.length; index++) {
            assertEquals(0x55, output[index] & 0xff,
                    "byte de relleno modificado en " + index);
        }
    }

    private static void fill(ArrayMemory memory, int address, int length, byte value) {
        memory.writeBytes(address, filled(length, value));
    }

    private static byte[] filled(int length, byte value) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, value);
        return bytes;
    }

    private record VmHarness(HostAbi abi, ArrayMemory memory) {
    }

    private record VmCallResult(int status, int resultLength, byte[] output) {
    }

    private record WasmCallResult(int status, byte[] output) {
    }

    private record ResultCase(SyncResult result, int vmStatus, int wasmStatus) {
    }

    private static final class ArrayMemory implements DataMemory {

        private final byte[] bytes = new byte[0x0004_0000];

        void writeBytes(int address, byte[] source) {
            System.arraycopy(source, 0, bytes, address, source.length);
        }

        byte[] readBytes(int address, int length) {
            return Arrays.copyOfRange(bytes, address, address + length);
        }

        @Override
        public int read(int address, MemorySize size) {
            long unsigned = Integer.toUnsignedLong(address);
            int width = size.bytes();
            if (unsigned + width > bytes.length) {
                throw MemoryFault.load(address, "lectura fuera de la memoria de prueba");
            }
            int value = 0;
            for (int index = 0; index < width; index++) {
                value |= (bytes[(int) unsigned + index] & 0xff) << (8 * index);
            }
            return value;
        }

        @Override
        public void verifyWritable(int address, int length) {
            long unsigned = Integer.toUnsignedLong(address);
            if (length < 0 || unsigned + length > bytes.length) {
                throw MemoryFault.store(address, "escritura fuera de la memoria de prueba");
            }
        }

        @Override
        public void write(int address, MemorySize size, int value) {
            long unsigned = Integer.toUnsignedLong(address);
            int width = size.bytes();
            if (unsigned + width > bytes.length) {
                throw MemoryFault.store(address, "escritura fuera de la memoria de prueba");
            }
            for (int index = 0; index < width; index++) {
                bytes[(int) unsigned + index] = (byte) (value >>> (8 * index));
            }
        }

        @Override
        public void fence() {
        }

        @Override
        public void flushTlb() {
        }
    }
}
