package me.majhrs16.suite.syncvelocity;

import me.majhrs16.suite.api.security.Secret;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityConfigTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final PluginLogger LOGGER = new PluginLogger() {
        @Override public void info(String message, Object... args) { }
        @Override public void warn(String message, Object... args) { }
        @Override public void error(String message, Object... args) { }
        @Override public void error(String message, Throwable throwable) { }
        @Override public void debug(String message, Object... args) { }
    };

    @TempDir
    Path temp;

    private interface ConfigLoader<T> {
        T load(ConfigStorage storage) throws VelocityConfigException;
    }

    private <T> T load(String module, String yaml, ConfigLoader<T> loader) throws Exception {
        Path root = Files.createTempDirectory(temp, "cfg-");
        StorageService storage = StorageBootstrap.open(root, LOGGER);
        try {
            Path file = root.resolve("config").resolve(module).resolve("config.yml");
            Files.createDirectories(file.getParent());
            Files.writeString(file, yaml, StandardCharsets.UTF_8);
            return loader.load(storage.module(module));
        } finally {
            storage.close();
        }
    }

    private VelocityProxyConfig loadProxy(String yaml) throws Exception {
        return load("sync-velocity-proxy", yaml, VelocityProxyConfig::load);
    }

    private VelocityClientConfig loadClient(String yaml) throws Exception {
        return load("sync-velocity-client", yaml, VelocityClientConfig::load);
    }

    @Test
    void parsesStrictProxyAndClientConfiguration() throws Exception {
        VelocityProxyConfig proxy = loadProxy(proxyYaml("secret-env: TEST_VELOCITY_SECRET",
            "chat.global:\n    - server: survival\n      world: world_nether\n    - server: creative"));
        assertEquals(Duration.ofMillis(750), proxy.worldQueryTimeout());
        assertEquals(Duration.ofSeconds(5), proxy.handshakeTimeout());
        assertEquals(2, proxy.routes().resolve("chat.global").size());
        assertEquals("world_nether",
            proxy.routes().resolve("chat.global").get(0).world());
        assertEquals(30_000, proxy.retry().windowMillis());
        assertEquals(4096, proxy.inboundCapacity());

        VelocityClientConfig client = loadClient(clientYaml());
        assertEquals(1, client.protocolMinVersion());
        assertEquals(1, client.protocolMaxVersion());
        assertEquals(2, client.deliveryWorkers());
        assertEquals(4096, client.deliveryCapacity());
        assertEquals(Duration.ofMinutes(10), client.dedupWindow());
    }

    @Test
    void rejectsVersionUnknownKeysAndInvalidDurations() throws Exception {
        assertConfigError("version de configuracion", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET", "chat.global:\n    - server: survival")
            .replace("config-version: 1.0\n", ""));
        assertConfigError("no soportada", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET", "chat.global:\n    - server: survival")
            .replace("config-version: 1.0", "config-version: 2.0"));
        assertConfigError("unknown", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET", "chat.global:\n    - server: survival")
            + "extra: true\n");
        assertConfigError("invalid duration", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET", "chat.global:\n    - server: survival")
            .replace("world-query-timeout: 750ms", "world-query-timeout: 1d"));
        assertConfigError("invalid duration", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET", "chat.global:\n    - server: survival")
            .replace("world-query-timeout: 750ms", "world-query-timeout: 750 ms"));
        assertConfigError("must be positive", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET", "chat.global:\n    - server: survival")
            .replace("handshake-timeout: 5s", "handshake-timeout: 0ms"));
        assertConfigError("retry.window + 60s", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET", "chat.global:\n    - server: survival")
            .replace("window: 10m", "window: 30s"));
    }

    @Test
    void rejectsWildcardRoutesExtraFieldsAndOutOfRangeNames() throws Exception {
        for (String channel : List.of("*", "default", "ALL", "chat.*", "chat?")) {
            assertConfigError("invalid route", proxyYaml(
                "secret-env: TEST_VELOCITY_SECRET",
                "'" + channel + "':\n    - server: survival"));
        }
        assertConfigError("unknown field", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET",
            "chat.global:\n    - server: survival\n      extra: value"));
        assertConfigError("missing server", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET",
            "chat.global:\n    - world: world"));
        assertConfigError("duplicate destination", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET",
            "chat.global:\n    - server: survival\n    - server: survival"));
        assertConfigError("invalid world", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET",
            "chat.global:\n    - server: survival\n      world: \"world\\u0001\""));
        String tooLong = "world".repeat(30);
        assertConfigError("invalid world", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET",
            "chat.global:\n    - server: survival\n      world: " + tooLong));
        assertConfigError("must be a mapping", proxyYaml(
            "secret-env: TEST_VELOCITY_SECRET", "[]"));
        assertConfigError("invalid configuration", "[]");
    }

    @Test
    void securityRequiresExactlyOneSourceAndRejectsPlaintextSecret() throws Exception {
        assertConfigError("exactly one", proxyYaml(
            "secret-env: A\n  secret-file: secret.key",
            "chat.global:\n    - server: survival"));
        assertConfigError("unknown config key", proxyYaml(
            "secret: plaintext", "chat.global:\n    - server: survival"));
        assertConfigError("blank", proxyYaml(
            "secret-env: \"\"", "chat.global:\n    - server: survival"));
    }

    @Test
    void loadsSecretFromEnvironmentAndFileAndZeroesOnClose() throws Exception {
        VelocitySecurityConfig env = new VelocitySecurityConfig(
            new VelocitySecurityConfig.Environment("VELOCITY_SECRET"),
            Duration.ofSeconds(60));
        VelocityConfigException missing = assertThrows(VelocityConfigException.class,
            () -> env.loadSecret(temp, key -> null));
        assertTrue(missing.getMessage().contains("missing"));
        assertThrows(VelocityConfigException.class,
            () -> env.loadSecret(temp, key -> "x".repeat(31)));
        Secret loaded = env.loadSecret(temp, key -> SECRET);
        try {
            assertFalse(loaded.toString().contains(SECRET));
        } finally {
            loaded.close();
        }
        assertThrows(IllegalStateException.class, () -> loaded.applyBytes(bytes -> bytes.length));

        Files.writeString(temp.resolve("secret.key"), SECRET + "\n", StandardCharsets.UTF_8);
        VelocitySecurityConfig file = new VelocitySecurityConfig(
            new VelocitySecurityConfig.File("secret.key"), Duration.ofSeconds(60));
        try (Secret fromFile = file.loadSecret(temp)) {
            int length = fromFile.applyBytes(bytes -> bytes.length);
            assertEquals(32, length);
        }
        assertFalse(file.toString().contains("secret.key"));

        Files.writeString(temp.resolve("short.key"), "short", StandardCharsets.UTF_8);
        assertConfigError("at least 32", () -> new VelocitySecurityConfig(
            new VelocitySecurityConfig.File("short.key"), Duration.ofSeconds(60))
            .loadSecret(temp));
        assertConfigError("stay inside", () -> new VelocitySecurityConfig(
            new VelocitySecurityConfig.File("../outside.key"), Duration.ofSeconds(60))
            .loadSecret(temp));
        Files.write(temp.resolve("binary.key"), new byte[]{(byte) 0xff, (byte) 0xfe});
        assertConfigError("UTF-8", () -> new VelocitySecurityConfig(
            new VelocitySecurityConfig.File("binary.key"), Duration.ofSeconds(60))
            .loadSecret(temp));
    }

    @Test
    void rejectsSecretFileSymlinkEscapingConfigDirectory() throws Exception {
        Path config = Files.createDirectory(temp.resolve("module"));
        Path outside = temp.resolve("outside.key");
        Files.writeString(outside, SECRET, StandardCharsets.UTF_8);
        Files.createSymbolicLink(config.resolve("link.key"), outside);
        VelocitySecurityConfig security = new VelocitySecurityConfig(
            new VelocitySecurityConfig.File("link.key"), Duration.ofSeconds(60));
        assertConfigError("stay inside", () -> security.loadSecret(config));
    }

    @Test
    void validatesProtocolRangeWorkerAndQueueBounds() throws Exception {
        assertClientConfigError("must be <=",
            clientYaml().replace("min-version: 1", "min-version: 2"));
        assertClientConfigError("must be >= 1",
            clientYaml().replace("delivery-workers: 2", "delivery-workers: 0"));
        assertClientConfigError("must be >= 1",
            clientYaml().replace("multiplier: 2.0", "multiplier: 0.5"));
    }

    private Path write(String name, String content) throws Exception {
        Path file = temp.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private void assertConfigError(String expected, String yaml) {
        VelocityConfigException error = assertThrows(VelocityConfigException.class,
            () -> loadProxy(yaml));
        assertTrue(error.getMessage().contains(expected),
            "expected message containing '" + expected + "' but was: "
                + error.getMessage());
    }

    private void assertClientConfigError(String expected, String yaml) {
        VelocityConfigException error = assertThrows(VelocityConfigException.class,
            () -> loadClient(yaml));
        assertTrue(error.getMessage().contains(expected),
            "expected message containing '" + expected + "' but was: "
                + error.getMessage());
    }

    private interface SecretAction {
        Secret get() throws Exception;
    }

    private static void assertConfigError(String expected, SecretAction action) {
        VelocityConfigException error = assertThrows(VelocityConfigException.class,
            () -> {
                try {
                    action.get();
                } catch (VelocityConfigException failure) {
                    throw failure;
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            });
        assertTrue(error.getMessage().contains(expected),
            "expected message containing '" + expected + "' but was: "
                + error.getMessage());
    }

    private static String proxyYaml(String securityLines, String routesBody) {
        return "config-version: 1.0\n"
            + "security:\n  " + securityLines + "\n  clock-skew: 2m\n"
            + "handshake-timeout: 5s\n"
            + "world-query-timeout: 750ms\n"
            + "routes:\n  " + routesBody + "\n"
            + "retry:\n  window: 30s\n  max-attempts: 6\n  initial-delay: 250ms\n"
            + "  max-delay: 4s\n  multiplier: 2.0\n"
            + "dedup:\n  window: 10m\n  max-entries: 100000\n"
            + "results:\n  window: 10m\n  max-entries: 100000\n"
            + "queues:\n  inbound-capacity: 4096\n  outbound-capacity: 10000\n"
            + "  reservation-timeout: 2s\n";
    }

    private static String clientYaml() {
        return "config-version: 1.0\n"
            + "security:\n  secret-env: TEXTFORMATTERSUITE_VELOCITY_SECRET\n  clock-skew: 2m\n"
            + "protocol:\n  min-version: 1\n  max-version: 1\n"
            + "retry:\n  window: 30s\n  max-attempts: 6\n  initial-delay: 250ms\n"
            + "  max-delay: 4s\n  multiplier: 2.0\n"
            + "dedup:\n  window: 10m\n  max-entries: 100000\n"
            + "results:\n  window: 10m\n  max-entries: 100000\n"
            + "queues:\n  inbound-capacity: 4096\n  outbound-capacity: 10000\n"
            + "  delivery-capacity: 4096\n  delivery-workers: 2\n";
    }
}
