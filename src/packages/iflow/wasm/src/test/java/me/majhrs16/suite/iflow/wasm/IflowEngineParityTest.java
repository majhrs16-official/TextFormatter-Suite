package me.majhrs16.suite.iflow.wasm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import me.majhrs16.suite.api.channel.Channel;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.iflow.PolicyTarget;
import me.majhrs16.suite.api.iflow.RouteOutcome;
import me.majhrs16.suite.api.iflow.TlvCodec;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.ColorMode;
import me.majhrs16.suite.api.message.Direction;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.iflow.vm.engine.v3.Iflow32Router;
import me.majhrs16.suite.iflow.vm.host.v3.ProgramIdentity;
import me.majhrs16.suite.iflow.vm.host.v3.V3HostBridge;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageService;

/**
 * W3.5 executable parity matrix: the reference v3 engine and the Wasm engine
 * evaluate the same message corpus and must produce the same decision and the
 * same observable message.
 *
 * <p>The reference side boots the real {@code policy-bus.rom} fixture. The Wasm
 * side is a minimal policy that reads {@code MESSAGE_CONTENT} through the v3
 * TLV ABI and emits the same decisions. The {@code double decision} case also
 * fixes the contract that a second {@code ROUTE_DECISION} returns
 * {@code DECISION_CONFLICT}, invalidates the unit and delivers nothing.</p>
 */
class IflowEngineParityTest {

    private static final Actor EMITTER = Actor.unknown("Alice").withLanguage(Language.EN);
    private static final Actor RECIPIENT = Actor.unknown("Bob").withLanguage(Language.ES);
    private static final ChannelRegistry CHANNELS = ChannelRegistry.builder()
            .register(Channel.builder("chat").build())
            .build();

    @TempDir
    Path dir;

    @Test
    void contentDecisionsMatchTheReferenceEngine() throws Exception {
        Path vmDir = Files.createDirectories(dir.resolve("iflow-32"));
        copyRom(vmDir.resolve(Iflow32Router.POLICY_FILE));

        Path wasmDir = Files.createDirectories(dir.resolve("iflow-wasm"));
        byte[] wasm = contentPolicyModule();
        Files.write(wasmDir.resolve("policy.wasm"), wasm);
        Files.writeString(wasmDir.resolve("policy.sha256"),
                sha256(wasm) + "  policy.wasm\n");

        StorageService storage = StorageBootstrap.open(vmDir, noopLogger());
        try (storage;
             Iflow32Router reference = new Iflow32Router(
                vmDir, storage.module("iflow-32"), CHANNELS,
                PermissionChecker.ALLOW_ALL, noopLogger());
             WasmPolicyRouter candidate = new WasmPolicyRouter(
                wasmDir, CHANNELS, PermissionChecker.ALLOW_ALL, null, null, noopLogger())) {
            assertTrue(candidate.isAvailable(), candidate.lastError());

            for (Case testCase : cases()) {
                RouteOutcome expected = reference.route(message(testCase.text()), RECIPIENT);
                RouteOutcome actual = candidate.route(message(testCase.text()), RECIPIENT);

                assertEquals(testCase.target(), expected.decision().target(),
                        "reference target: " + testCase.text());
                if (testCase.reason() != null) {
                    assertEquals(testCase.reason(), expected.decision().reason(),
                            "reference reason: " + testCase.text());
                }
                assertEquals(expected.decision().target(), actual.decision().target(),
                        "target: " + testCase.text());
                if (testCase.reason() != null) {
                    assertEquals(expected.decision().reason(), actual.decision().reason(),
                            "reason: " + testCase.text());
                }
                assertEquals(expected.message().text(), actual.message().text(),
                        "message text: " + testCase.text());
                assertEquals(expected.message().channel(), actual.message().channel(),
                        "channel: " + testCase.text());
                assertEquals(expected.message().langSource(), actual.message().langSource(),
                        "langSource: " + testCase.text());
                assertEquals(expected.message().langTarget(), actual.message().langTarget(),
                        "langTarget: " + testCase.text());
                assertEquals(expected.message().shouldTranslate(),
                        actual.message().shouldTranslate(),
                        "translate: " + testCase.text());
            }
        }
    }

    @Test
    void metadataAndTlvMatchTheWasmSession() throws Exception {
        ChannelRegistry channels = ChannelRegistry.builder()
                .register(Channel.builder("chat")
                        .permission("chat.use")
                        .rateLimitPerSecond(5)
                        .build())
                .build();
        Actor emitter = new Actor(null, "Alice", Actor.ActorKind.PLAYER, Language.EN, null);
        Actor recipient = new Actor(UUID.fromString("33333333-3333-3333-3333-333333333333"),
                "Bob", Actor.ActorKind.PLAYER, Language.ES, null);
        Message message = Message.builder()
                .text("hola ñandú 😀")
                .sender(emitter)
                .direction(Direction.others())
                .channel("chat")
                .langSource(Language.ES)
                .langTarget(Language.FR)
                .colorMode(ColorMode.FORCE)
                .formatPapi(true)
                .translate(false)
                .build();

        V3HostBridge bridge = new V3HostBridge(channels, PermissionChecker.ALLOW_ALL,
                () -> null,
                Map.of(1, new ProgramIdentity("a".repeat(64), Set.of())));
        bridge.open(7, message, emitter, recipient);
        PolicySession session = new PolicySession(
                PolicyRequest.of(message, emitter, recipient, channels));

        for (PropertyCase property : properties()) {
            TlvCodec.TlvValue reference = bridge.propertyRead(
                    1, 7, property.scope(), property.name(), Map.of()).orElseThrow();
            TlvCodec.TlvValue wasm = session.readProperty(property.scopeId(), property.id());
            assertEquals(reference, wasm,
                    property.scope() + "." + property.name());
        }

        assertTrue(bridge.propertyRead(1, 7, "message", "unknown", Map.of()).isEmpty());
        PolicyException unknown = org.junit.jupiter.api.Assertions.assertThrows(
                PolicyException.class,
                () -> session.readProperty(PolicyAbiV3.SCOPE_MESSAGE, 0x7F));
        assertEquals(PolicyAbiV3.STATUS_NOT_FOUND, unknown.status());

        Message noChannel = Message.builder().sender(emitter).text("sin canal").build();
        bridge.open(8, noChannel, emitter, recipient);
        PolicySession nullSession = new PolicySession(
                PolicyRequest.of(noChannel, emitter, recipient, channels));
        assertEquals(TlvCodec.nullValue(), bridge.propertyRead(
                1, 8, "message", "channel", Map.of()).orElseThrow());
        assertEquals(TlvCodec.nullValue(), nullSession.readProperty(
                PolicyAbiV3.SCOPE_MESSAGE, PolicyAbiV3.MESSAGE_CHANNEL));
        assertTrue(bridge.propertyExists(1, 8, "message", "channel"));

        Message nested = Message.builder()
                .sender(emitter)
                .text("canal anidado")
                .channel("chat.global")
                .build();
        bridge.open(9, nested, emitter, recipient);
        PolicySession nestedSession = new PolicySession(
                PolicyRequest.of(nested, emitter, recipient, channels));
        TlvCodec.TlvValue nestedChannel = bridge.propertyRead(
                1, 9, "channel", "name", Map.of()).orElseThrow();
        assertEquals(TlvCodec.stringValue("chat"), nestedChannel);
        assertEquals(nestedChannel, nestedSession.readProperty(
                PolicyAbiV3.SCOPE_CHANNEL, PolicyAbiV3.CHANNEL_NAME));
    }

    private static List<PropertyCase> properties() {
        return List.of(
                new PropertyCase("message", PolicyAbiV3.SCOPE_MESSAGE,
                        PolicyAbiV3.MESSAGE_CONTENT, "content"),
                new PropertyCase("message", PolicyAbiV3.SCOPE_MESSAGE,
                        PolicyAbiV3.MESSAGE_CHANNEL, "channel"),
                new PropertyCase("message", PolicyAbiV3.SCOPE_MESSAGE,
                        PolicyAbiV3.MESSAGE_DIRECTION, "direction"),
                new PropertyCase("message", PolicyAbiV3.SCOPE_MESSAGE,
                        PolicyAbiV3.MESSAGE_TYPE, "type"),
                new PropertyCase("message", PolicyAbiV3.SCOPE_MESSAGE,
                        PolicyAbiV3.MESSAGE_LANG_SOURCE, "langSource"),
                new PropertyCase("message", PolicyAbiV3.SCOPE_MESSAGE,
                        PolicyAbiV3.MESSAGE_LANG_TARGET, "langTarget"),
                new PropertyCase("message", PolicyAbiV3.SCOPE_MESSAGE,
                        PolicyAbiV3.MESSAGE_COLOR_MODE, "colorMode"),
                new PropertyCase("message", PolicyAbiV3.SCOPE_MESSAGE,
                        PolicyAbiV3.MESSAGE_FORMAT_PAPI, "formatPapi"),
                new PropertyCase("message", PolicyAbiV3.SCOPE_MESSAGE,
                        PolicyAbiV3.MESSAGE_TRANSLATE, "translate"),
                new PropertyCase("emitter", PolicyAbiV3.SCOPE_EMITTER,
                        PolicyAbiV3.ACTOR_NAME, "name"),
                new PropertyCase("emitter", PolicyAbiV3.SCOPE_EMITTER,
                        PolicyAbiV3.ACTOR_UUID, "uuid"),
                new PropertyCase("emitter", PolicyAbiV3.SCOPE_EMITTER,
                        PolicyAbiV3.ACTOR_LANGUAGE, "language"),
                new PropertyCase("recipient", PolicyAbiV3.SCOPE_RECIPIENT,
                        PolicyAbiV3.ACTOR_NAME, "name"),
                new PropertyCase("recipient", PolicyAbiV3.SCOPE_RECIPIENT,
                        PolicyAbiV3.ACTOR_UUID, "uuid"),
                new PropertyCase("recipient", PolicyAbiV3.SCOPE_RECIPIENT,
                        PolicyAbiV3.ACTOR_LANGUAGE, "language"),
                new PropertyCase("channel", PolicyAbiV3.SCOPE_CHANNEL,
                        PolicyAbiV3.CHANNEL_NAME, "name"),
                new PropertyCase("channel", PolicyAbiV3.SCOPE_CHANNEL,
                        PolicyAbiV3.CHANNEL_RATE, "rate"),
                new PropertyCase("channel", PolicyAbiV3.SCOPE_CHANNEL,
                        PolicyAbiV3.CHANNEL_SEND_POLICY, "sendPolicy"),
                new PropertyCase("channel", PolicyAbiV3.SCOPE_CHANNEL,
                        PolicyAbiV3.CHANNEL_RECEIVE_POLICY, "receivePolicy"));
    }

    private record PropertyCase(String scope, int scopeId, int id, String name) {
    }

    private static List<Case> cases() {
        return List.of(
                new Case("block me", PolicyTarget.DROP, "blocked"),
                new Case("allow me", PolicyTarget.LOG, "policy"),
                new Case("double decision", PolicyTarget.REJECT, null));
    }

    private static Message message(String text) {
        return Message.builder()
                .text(text)
                .sender(EMITTER)
                .channel("chat")
                .langSource(Language.EN)
                .langTarget(Language.ES)
                .build();
    }

    private static void copyRom(Path target) throws IOException {
        try (InputStream in = IflowEngineParityTest.class.getResourceAsStream(
                "/rom/v3/policy-bus.rom")) {
            if (in == null) {
                throw new IOException("missing test resource /rom/v3/policy-bus.rom");
            }
            Files.copy(in, target);
        }
    }

    /**
     * Minimal Wasm policy equivalent to the reference policy for this corpus:
     * {@code b*} cancels, {@code d*} emits deliver then cancel (the second is a
     * conflict), anything else delivers.
     */
    private static byte[] contentPolicyModule() {
        WasmTestModule module = new WasmTestModule();
        int readType = module.functionType(
                new int[]{WasmTestModule.I32, WasmTestModule.I32,
                        WasmTestModule.I32, WasmTestModule.I32},
                new int[]{WasmTestModule.I32});
        module.importFunction(PolicyAbiV3.IMPORT_MODULE, PolicyAbiV3.READ_PROPERTY, readType);

        int decisionType = module.functionType(
                new int[]{WasmTestModule.I32, WasmTestModule.I32, WasmTestModule.I32,
                        WasmTestModule.I32, WasmTestModule.I32},
                new int[]{WasmTestModule.I32});
        module.importFunction(PolicyAbiV3.IMPORT_MODULE, PolicyAbiV3.DECISION, decisionType);

        int decideType = module.functionType(new int[0], new int[]{WasmTestModule.I32});
        int decide = module.function(decideType);
        module.exportFunction(PolicyAbiV3.EXPORT_DECIDE, decide);
        module.memory(1, 1);
        module.data(16, "blocked".getBytes(StandardCharsets.UTF_8));
        module.data(32, "policy".getBytes(StandardCharsets.UTF_8));

        Code code = new Code()
                .i32(PolicyAbiV3.SCOPE_MESSAGE)
                .i32(PolicyAbiV3.MESSAGE_CONTENT)
                .i32(0x100)
                .i32(64)
                .call(0)
                .eqz()
                .ifVoid()
                .i32(0x105)
                .load8u(0)
                .i32('b')
                .eq()
                .ifVoid()
                .i32(PolicyAbiV3.ACTION_CANCEL_EVENT)
                .i32(0).i32(0)
                .i32(16).i32(7)
                .call(1).drop()
                .i32(0).ret()
                .end()
                .i32(0x105)
                .load8u(0)
                .i32('d')
                .eq()
                .ifVoid()
                .i32(PolicyAbiV3.ACTION_DELIVER)
                .i32(0).i32(0)
                .i32(32).i32(6)
                .call(1).drop()
                .i32(PolicyAbiV3.ACTION_CANCEL_EVENT)
                .i32(0).i32(0)
                .i32(16).i32(7)
                .call(1).drop()
                .i32(0).ret()
                .end()
                .i32(PolicyAbiV3.ACTION_DELIVER)
                .i32(0).i32(0)
                .i32(32).i32(6)
                .call(1).drop()
                .i32(0).ret()
                .elseVoid()
                .i32(PolicyAbiV3.STATUS_HOST_FAILURE)
                .ret()
                .end()
                .i32(0);
        module.code(code.bytes());
        return module.build();
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static PluginLogger noopLogger() {
        return new PluginLogger() {
            @Override public void info(String message, Object... args) { }
            @Override public void warn(String message, Object... args) { }
            @Override public void error(String message, Object... args) { }
            @Override public void error(String message, Throwable throwable) { }
            @Override public void debug(String message, Object... args) { }
        };
    }

    private record Case(String text, PolicyTarget target, String reason) {
    }

    /** Small binary instruction builder for the test policy. */
    private static final class Code {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Code i32(int value) {
            out.write(0x41);
            write(WasmTestModule.sleb(value));
            return this;
        }

        Code call(int index) {
            out.write(0x10);
            write(WasmTestModule.sleb(index));
            return this;
        }

        Code drop() {
            out.write(0x1a);
            return this;
        }

        Code eqz() {
            out.write(0x45);
            return this;
        }

        Code eq() {
            out.write(0x46);
            return this;
        }

        Code load8u(int offset) {
            out.write(0x2d);
            out.write(0x00);
            write(WasmTestModule.sleb(offset));
            return this;
        }

        Code ifVoid() {
            out.write(0x04);
            out.write(0x40);
            return this;
        }

        Code elseVoid() {
            out.write(0x05);
            return this;
        }

        Code end() {
            out.write(0x0b);
            return this;
        }

        Code ret() {
            out.write(0x0f);
            return this;
        }

        byte[] bytes() {
            return out.toByteArray();
        }

        private void write(byte[] bytes) {
            out.writeBytes(bytes);
        }
    }
}
