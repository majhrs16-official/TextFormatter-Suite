package me.majhrs16.suite.performance.regression;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;

/**
 * Reads and writes reproducible baseline files for the regression gate.
 *
 * <p>Missing baseline files are represented as {@link Optional#empty()};
 * malformed or unsupported files fail explicitly.</p>
 */
public final class PerformanceBaselineStore {

    public static final String VERSION = "1.0";
    private static final String KEY_VERSION = "version";
    private static final String KEY_P99 = "p99.nanos";
    private static final String KEY_THROUGHPUT = "throughput.ops-per-second";
    private static final String KEY_HEAP = "heap.used-bytes";

    public void save(Path path, PerformanceSnapshot snapshot) throws IOException {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(snapshot, "snapshot");
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String content = "# performance baseline v" + VERSION + "\n"
                + KEY_VERSION + "=" + VERSION + "\n"
                + KEY_P99 + "=" + Double.toString(snapshot.p99Nanos()) + "\n"
                + KEY_THROUGHPUT + "=" + Double.toString(snapshot.throughputOpsPerSecond()) + "\n"
                + KEY_HEAP + "=" + Long.toString(snapshot.heapUsedBytes()) + "\n";
        Files.writeString(
                path,
                content,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
    }

    public Optional<PerformanceSnapshot> load(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        if (!Files.exists(path)) {
            return Optional.empty();
        }
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        String version = properties.getProperty(KEY_VERSION);
        if (!VERSION.equals(version)) {
            throw new IOException("Unsupported performance baseline version at " + path + ": " + version);
        }
        try {
            double p99 = Double.parseDouble(required(properties, path, KEY_P99));
            double throughput = Double.parseDouble(required(properties, path, KEY_THROUGHPUT));
            long heap = Long.parseLong(required(properties, path, KEY_HEAP));
            return Optional.of(new PerformanceSnapshot(p99, throughput, heap));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid performance baseline at " + path + ": "
                    + exception.getMessage(), exception);
        }
    }

    private static String required(Properties properties, Path path, String key) throws IOException {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IOException("Missing performance baseline key '" + key + "' at " + path);
        }
        return value.trim();
    }
}
