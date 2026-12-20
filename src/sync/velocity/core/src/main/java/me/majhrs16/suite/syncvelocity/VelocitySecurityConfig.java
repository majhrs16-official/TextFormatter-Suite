package me.majhrs16.suite.syncvelocity;

import me.majhrs16.suite.api.security.Secret;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Shared secret source of a Velocity role.
 *
 * <p>The material is read only when the engine starts, converted to
 * {@link Secret}, and never logged. File paths are relative to the module
 * configuration directory and cannot escape it.</p>
 */
public record VelocitySecurityConfig(Source source, java.time.Duration clockSkew) {

    public static final int MIN_SECRET_BYTES = 32;
    private static final long MAX_SECRET_FILE_BYTES = 64 * 1024L;

    public sealed interface Source permits Environment, File {
    }

    public record Environment(String name) implements Source {
        public Environment {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("secret-env must not be blank");
            }
        }
    }

    public record File(String path) implements Source {
        public File {
            if (path == null || path.isBlank()) {
                throw new IllegalArgumentException("secret-file must not be blank");
            }
        }
    }

    public VelocitySecurityConfig {
        Objects.requireNonNull(source, "source");
        if (clockSkew == null || clockSkew.isZero() || clockSkew.isNegative()) {
            throw new IllegalArgumentException("clock-skew must be positive");
        }
    }

    static VelocitySecurityConfig parse(Object raw, String path)
            throws VelocityConfigException {
        Map<String, Object> map = VelocityConfigSupport.fields(raw,
            Set.of("secret-env", "secret-file", "clock-skew"),
            Set.of("clock-skew"), path);
        String env = present(map, "secret-env", path);
        String file = present(map, "secret-file", path);
        if ((env == null) == (file == null)) {
            throw new VelocityConfigException(
                path + " must set exactly one of secret-env or secret-file");
        }
        java.time.Duration skew = VelocityConfigSupport.duration(map, "clock-skew", path);
        long skewMillis = VelocityConfigSupport.positiveMillis(skew, path + ".clock-skew");
        if (env != null) {
            return new VelocitySecurityConfig(
                new Environment(env), java.time.Duration.ofMillis(skewMillis));
        }
        return new VelocitySecurityConfig(
            new File(file), java.time.Duration.ofMillis(skewMillis));
    }

    private static String present(Map<String, Object> map, String key, String path)
            throws VelocityConfigException {
        if (!map.containsKey(key)) {
            return null;
        }
        String value = VelocityConfigSupport.string(map, key, path);
        if (value.isBlank()) {
            throw new VelocityConfigException(path + "." + key + " must not be blank");
        }
        return value;
    }

    /** Loads the configured source using the process environment. */
    public Secret loadSecret(Path configDir) throws VelocityConfigException {
        return loadSecret(configDir, System::getenv);
    }

    /** Loads the configured source using an explicit environment lookup. */
    public Secret loadSecret(Path configDir, Function<String, String> environment)
            throws VelocityConfigException {
        Objects.requireNonNull(environment, "environment");
        String material;
        if (source instanceof Environment env) {
            material = environment.apply(env.name());
            if (material == null || material.isEmpty()) {
                throw new VelocityConfigException(
                    "secret environment variable is missing or empty");
            }
        } else if (source instanceof File file) {
            if (configDir == null) {
                throw new VelocityConfigException("config directory is required for secret-file");
            }
            Path base = configDir.toAbsolutePath().normalize();
            Path resolved = base.resolve(file.path()).normalize();
            if (!resolved.startsWith(base)) {
                throw new VelocityConfigException(
                    "secret-file must stay inside the module config directory");
            }
            try {
                if (!Files.isRegularFile(resolved)) {
                    throw new VelocityConfigException("secret-file not found: " + file.path());
                }
                Path realBase = base.toRealPath();
                Path realFile = resolved.toRealPath();
                if (!realFile.startsWith(realBase)) {
                    throw new VelocityConfigException(
                        "secret-file must stay inside the module config directory");
                }
                long size = Files.size(realFile);
                if (size > MAX_SECRET_FILE_BYTES) {
                    throw new VelocityConfigException("secret-file is too large");
                }
                material = strictUtf8(Files.readAllBytes(realFile));
                material = stripTrailingLineEnding(material);
            } catch (IOException failure) {
                throw new VelocityConfigException("cannot read secret-file: " + file.path());
            }
        } else {
            throw new VelocityConfigException("unsupported secret source");
        }
        byte[] bytes = material.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new VelocityConfigException(
                "secret material must be at least " + MIN_SECRET_BYTES + " UTF-8 bytes");
        }
        return new Secret(material);
    }

    private static String strictUtf8(byte[] bytes) throws VelocityConfigException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException failure) {
            throw new VelocityConfigException("secret-file is not valid UTF-8");
        }
    }

    private static String stripTrailingLineEnding(String value) {
        int end = value.length();
        while (end > 0) {
            char last = value.charAt(end - 1);
            if (last == '\n' || last == '\r') {
                end--;
            } else {
                break;
            }
        }
        return value.substring(0, end);
    }

    @Override
    public String toString() {
        return "VelocitySecurityConfig[source=" + (source instanceof Environment env
            ? "env:" + env.name() : "file") + ", clockSkew=" + clockSkew + "]";
    }
}
