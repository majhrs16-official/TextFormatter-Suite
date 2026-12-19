package me.majhrs16.suite.performance.regression;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PerformanceBaselineStoreTest {

    private final PerformanceBaselineStore store = new PerformanceBaselineStore();

    @Test
    void savesAndLoadsSnapshotRoundTrip(@TempDir Path tempDir) throws IOException {
        Path baseline = tempDir.resolve("nested/performance-baseline.properties");
        PerformanceSnapshot snapshot = new PerformanceSnapshot(2_500.5d, 42.25d, 123_456L);

        store.save(baseline, snapshot);
        Optional<PerformanceSnapshot> loaded = store.load(baseline);

        assertTrue(loaded.isPresent());
        assertEquals(snapshot, loaded.orElseThrow());
    }

    @Test
    void reportsMissingBaselineAsEmpty(@TempDir Path tempDir) throws IOException {
        assertTrue(store.load(tempDir.resolve("missing.properties")).isEmpty());
    }

    @Test
    void rejectsUnsupportedVersion(@TempDir Path tempDir) throws IOException {
        Path baseline = tempDir.resolve("bad-version.properties");
        Files.writeString(baseline, "version=2.0\n");

        IOException error = assertThrows(IOException.class, () -> store.load(baseline));
        assertTrue(error.getMessage().contains("Unsupported performance baseline version"));
    }

    @Test
    void rejectsMissingOrMalformedValues(@TempDir Path tempDir) throws IOException {
        Path missingKey = tempDir.resolve("missing-key.properties");
        Files.writeString(missingKey, "version=1.0\np99.nanos=1.0\n");
        assertThrows(IOException.class, () -> store.load(missingKey));

        Path malformed = tempDir.resolve("malformed.properties");
        Files.writeString(malformed, """
                version=1.0
                p99.nanos=not-a-number
                throughput.ops-per-second=10.0
                heap.used-bytes=100
                """);
        assertThrows(IOException.class, () -> store.load(malformed));
    }
}
