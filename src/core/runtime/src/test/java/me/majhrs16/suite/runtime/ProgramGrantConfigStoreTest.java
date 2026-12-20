package me.majhrs16.suite.runtime;

import me.majhrs16.suite.api.sync.ProgramGrant;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import me.majhrs16.suite.storage.ConfigDocument;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProgramGrantConfigStoreTest {

    private static final String SHA = "a".repeat(64);
    private static final String OTHER = "b".repeat(64);

    @TempDir
    Path dir;

    private Path grantsFile() {
        return dir.resolve("config/iflow/grants.yml");
    }

    private ProgramGrantConfigStore openStore() {
        StorageService storage = StorageBootstrap.open(dir, FixtureModules.logger());
        return ProgramGrantConfigStore.load(storage.module("iflow"), FixtureModules.logger());
    }

    private ProgramGrantConfigStore load(String yaml) throws Exception {
        Files.createDirectories(grantsFile().getParent());
        Files.writeString(grantsFile(), yaml);
        return openStore();
    }

    @Test
    void missingFileIsAValidEmptyStore() {
        ProgramGrantConfigStore store = openStore();

        assertTrue(store.find(SHA).isEmpty());
    }

    @Test
    void loadsGrantsFromJsonBackend() throws Exception {
        Path bootstrap = dir.resolve("config/storage/config.yml");
        Files.createDirectories(bootstrap.getParent());
        Files.writeString(bootstrap, "backend: json\nconfig-version: 1.0\n");
        try (StorageService storage = StorageBootstrap.open(dir, FixtureModules.logger())) {
            storage.module("iflow").write("grants", ConfigDocument.of(Map.of(
                    "grants", Map.of(SHA, Map.of(
                            "capabilities", List.of("sync.discord.*"))),
                    "config-version", "1.0")));
            ProgramGrantConfigStore store = ProgramGrantConfigStore.load(
                    storage.module("iflow"), FixtureModules.logger());

            assertTrue(store.find(SHA).orElseThrow().allows("sync.discord.channel.create"));
        }
    }

    @Test
    void loadsCapabilitiesAndPerGrantQuotas() throws Exception {
        ProgramGrantConfigStore store = load("""
                defaults:
                  calls-per-minute: 10
                  max-payload-bytes: 2048
                grants:
                  "%s":
                    capabilities:
                      - sync.discord.channel.create
                      - module.textformatter.*
                    allow-destructive: true
                    calls-per-minute: 30
                  "%s":
                    capabilities:
                      - sync.discord.*
                config-version: 1.0
                """.formatted(SHA, OTHER));

        ProgramGrant first = store.find(SHA).orElseThrow();
        assertEquals(30, first.callsPerMinute());
        assertEquals(2048, first.maxPayloadBytes());
        assertTrue(first.allowDestructive());
        assertTrue(first.allows("sync.discord.channel.create"));
        assertTrue(first.allows("module.textformatter.channel.set"));

        ProgramGrant second = store.find(OTHER).orElseThrow();
        assertEquals(10, second.callsPerMinute(),
                "a grant without quotas inherits the defaults");
        assertFalse(second.allowDestructive());
        assertTrue(second.allows("sync.discord.channel.delete"));
    }

    @Test
    void unknownKeysDisableTheWholeStore() throws Exception {
        ProgramGrantConfigStore store = load("""
                grants:
                  "%s":
                    capabilities:
                      - sync.discord.channel.create
                    unknown: true
                config-version: 1.0
                """.formatted(SHA));

        assertTrue(store.find(SHA).isEmpty(),
                "an ambiguous grant file must not partially apply");
    }

    @Test
    void duplicateGrantKeysAreRejected() throws Exception {
        ProgramGrantConfigStore store = load("""
                grants:
                  "%s":
                    capabilities:
                      - sync.discord.channel.create
                  "%s":
                    capabilities:
                      - sync.discord.channel.delete
                config-version: 1.0
                """.formatted(SHA, SHA));

        assertTrue(store.find(SHA).isEmpty());
    }

    @Test
    void invalidCapabilityPatternDisablesTheStore() throws Exception {
        ProgramGrantConfigStore store = load("""
                grants:
                  "%s":
                    capabilities:
                      - sync.*.create
                config-version: 1.0
                """.formatted(SHA));

        assertTrue(store.find(SHA).isEmpty());
    }

    @Test
    void uppercaseOrMalformedHashIsRejected() throws Exception {
        ProgramGrantConfigStore store = load("""
                grants:
                  "%s":
                    capabilities:
                      - sync.discord.channel.create
                config-version: 1.0
                """.formatted(SHA.toUpperCase()));

        assertTrue(store.find(SHA).isEmpty());
    }

    @Test
    void wrongConfigVersionDisablesTheStore() throws Exception {
        ProgramGrantConfigStore store = load("""
                grants:
                  "%s":
                    capabilities:
                      - sync.discord.channel.create
                config-version: 9.9
                """.formatted(SHA));

        assertTrue(store.find(SHA).isEmpty());
    }

    @Test
    void malformedYamlDisablesTheStore() throws Exception {
        ProgramGrantConfigStore store = load("grants: [unclosed\n");

        assertTrue(store.find(SHA).isEmpty());
    }

    @Test
    void reloadReadsDiskEvenWhenTimestampAndSizeStayTheSame() throws Exception {
        ProgramGrantConfigStore store = load("""
                grants:
                  "%s":
                    capabilities:
                      - sync.discord.channel.create
                config-version: 1.0
                """.formatted(SHA));
        java.nio.file.attribute.FileTime original = Files.getLastModifiedTime(grantsFile());
        long size = Files.size(grantsFile());

        Files.writeString(grantsFile(), """
                grants:
                  "%s":
                    capabilities:
                      - sync.discord.channel.delete
                config-version: 1.0
                """.formatted(OTHER));
        Files.setLastModifiedTime(grantsFile(), original);
        assertEquals(size, Files.size(grantsFile()));

        store.reload();

        assertTrue(store.find(SHA).isEmpty());
        assertTrue(store.find(OTHER).isPresent());
    }

    @Test
    void reloadReplacesTheSnapshotAndAnAbsentFileClearsIt() throws Exception {
        ProgramGrantConfigStore store = load("""
                grants:
                  "%s":
                    capabilities:
                      - sync.discord.channel.create
                config-version: 1.0
                """.formatted(SHA));
        assertTrue(store.find(SHA).isPresent());

        Files.writeString(grantsFile(), """
                grants:
                  "%s":
                    capabilities:
                      - sync.discord.channel.delete
                config-version: 1.0
                """.formatted(OTHER));
        store.reload();

        Optional<ProgramGrant> previous = store.find(SHA);
        assertTrue(previous.isEmpty(), "the old grant must disappear on reload");
        assertTrue(store.find(OTHER).isPresent());

        Files.delete(grantsFile());
        store.reload();
        assertTrue(store.find(OTHER).isEmpty(),
                "a deleted file clears the store instead of keeping stale grants");
    }
}
