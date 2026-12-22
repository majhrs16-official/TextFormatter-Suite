package me.majhrs16.suite.iflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FirewallConfigTest {

    @TempDir
    Path dir;

    private StorageService storage;

    @AfterEach
    void closeStorage() {
        if (storage != null) {
            storage.close();
        }
    }

    private ConfigStorage module() {
        if (storage == null) {
            storage = StorageBootstrap.open(dir, new me.majhrs16.suite.api.spi.PluginLogger() {
                @Override public void info(String message, Object... args) { }
                @Override public void warn(String message, Object... args) { }
                @Override public void error(String message, Object... args) { }
                @Override public void error(String message, Throwable throwable) { }
                @Override public void debug(String message, Object... args) { }
            });
        }
        return storage.module("iflow-firewall");
    }

    private void useJsonBackend() throws Exception {
        Path bootstrap = dir.resolve("config/storage/config.yml");
        Files.createDirectories(bootstrap.getParent());
        Files.writeString(bootstrap, "backend: json\nconfig-version: 1.0\n");
    }

    private Path canonical() throws Exception {
        Path file = dir.resolve("config/iflow-firewall/rules.yml");
        Files.createDirectories(file.getParent());
        return file;
    }

    private Path legacy() {
        return dir.resolve("rules.yml");
    }

    private static boolean hasIssue(FirewallConfig config, FirewallIssue.Level level, String path) {
        return config.issues().stream()
            .anyMatch(issue -> issue.level() == level && issue.path().equals(path));
    }

    @Test
    void missingFileReportsInfoAndDefaults() {
        FirewallConfig config = FirewallConfig.load(module());

        assertTrue(config.valid());
        assertEquals(1, config.issues().size());
        assertEquals(FirewallIssue.Level.INFO, config.issues().get(0).level());
        assertEquals("rules.yml", config.issues().get(0).path());
        assertEquals(RuleGraph.empty(), config.graph());
        assertEquals("iflow-firewall/rules", config.source());
    }

    @Test
    void canonicalFileWinsOverLegacy() throws Exception {
        Files.writeString(canonical(), """
            guard:
              max-steps: 128
            filter:
              dedup-fanout: false
              priority: priority-first
            priority: ignored-root
            nodes:
              - id: in
                kind: input
              - id: out
                kind: output
            edges:
              - from: in
                to: out
            config-version: 1.0
            """);
        Files.writeString(legacy(), "guard:\n  max-steps: 1\n");

        FirewallConfig config = FirewallConfig.load(module());

        assertTrue(config.valid(), config.issues().toString());
        assertEquals("iflow-firewall/rules", config.source());
        assertEquals(128, config.graph().maxSteps());
        assertFalse(config.graph().dedupFanout());
        assertEquals("priority-first", config.graph().priority());
        assertEquals(2, config.graph().nodes().size());
        assertEquals(new RuleGraph.Edge("in", "out"), config.graph().edges().get(0));
    }

    @Test
    void legacyFlatFileIsIgnored() throws Exception {
        Files.writeString(legacy(), """
            guard:
              max-steps: 32
            nodes:
              - id: only
                kind: cond
            """);

        FirewallConfig config = FirewallConfig.load(module());

        assertEquals("iflow-firewall/rules", config.source());
        assertEquals(RuleGraph.empty(), config.graph());
    }

    @Test
    void missingConfigVersionIsAnError() throws Exception {
        Files.writeString(canonical(), "guard:\n  max-steps: 32\n");

        FirewallConfig config = FirewallConfig.load(module());

        assertFalse(config.valid());
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "rules.yml"));
        assertTrue(config.issues().stream()
            .anyMatch(issue -> issue.message().contains("version de configuracion no identificada")));
    }

    @Test
    void topLevelPriorityIsUsedWhenFilterHasNone() throws Exception {
        Files.writeString(canonical(), "priority: round-robin\nconfig-version: 1.0\n");

        assertEquals("round-robin", FirewallConfig.load(module()).graph().priority());
    }

    @Test
    void invalidGuardIsAnErrorAndFallsBackToDefault() throws Exception {
        Files.writeString(canonical(), "guard:\n  max-steps: 0\nconfig-version: 1.0\n");

        FirewallConfig config = FirewallConfig.load(module());

        assertFalse(config.valid());
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "guard.max-steps"), config.issues().toString());
        assertEquals(RuleGraph.DEFAULT_MAX_STEPS, config.graph().maxSteps());
    }

    @Test
    void nonNumericGuardIsAnError() throws Exception {
        Files.writeString(canonical(), "guard:\n  max-steps: muchos\nconfig-version: 1.0\n");

        FirewallConfig config = FirewallConfig.load(module());

        assertFalse(config.valid());
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "guard.max-steps"));
    }

    @Test
    void invalidFilterIsAWarningButNotFatal() throws Exception {
        Files.writeString(canonical(), "filter:\n  dedup-fanout: \"si\"\nconfig-version: 1.0\n");

        FirewallConfig config = FirewallConfig.load(module());

        assertTrue(config.valid());
        assertTrue(hasIssue(config, FirewallIssue.Level.WARNING, "filter.dedup-fanout"));
        assertTrue(config.graph().dedupFanout());
    }

    @Test
    void invalidNodesAreReportedAndDiscarded() throws Exception {
        Files.writeString(canonical(), """
            nodes:
              - "texto"
              - kind: input
              - id: dup
                kind: input
              - id: dup
                kind: output
              - id: sin-kind
              - id: malo
                kind: inventado
            config-version: 1.0
            """);

        FirewallConfig config = FirewallConfig.load(module());

        assertFalse(config.valid());
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "nodes[0]"));
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "nodes[1].id"));
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "nodes[3].id"));
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "nodes[4].kind"));
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "nodes[5].kind"));
        assertEquals(1, config.graph().nodes().size());
        assertEquals(new RuleGraph.Node("dup", "input"), config.graph().nodes().get(0));
    }

    @Test
    void invalidEdgesAreReportedAndDiscarded() throws Exception {
        Files.writeString(canonical(), """
            edges:
              - "texto"
              - to: out
              - from: in
              - from: in
                to: out
            config-version: 1.0
            """);

        FirewallConfig config = FirewallConfig.load(module());

        assertFalse(config.valid());
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "edges[0]"));
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "edges[1].from"));
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "edges[2].to"));
        assertEquals(1, config.graph().edges().size());
    }

    @Test
    void rootMustBeAMap() throws Exception {
        Files.writeString(canonical(), "solo texto");

        FirewallConfig config = FirewallConfig.load(module());

        assertFalse(config.valid());
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "rules.yml"));
        assertEquals(RuleGraph.empty(), config.graph());
    }

    @Test
    void rootListIsRejectedBecauseItCannotDeclareConfigVersion() throws Exception {
        Files.writeString(canonical(), """
            - id: drop-private
              target: DROP
              channel: private
            """);

        FirewallConfig config = FirewallConfig.load(module());

        assertFalse(config.valid());
        assertTrue(hasIssue(config, FirewallIssue.Level.ERROR, "rules.yml"));
        assertEquals(RuleGraph.empty(), config.graph());
    }

    @Test
    void ruleListIsAcceptedAsInfo() throws Exception {
        Files.writeString(canonical(), """
            rules:
              - id: drop-private
                target: DROP
            config-version: 1.0
            """);

        FirewallConfig config = FirewallConfig.load(module());

        assertTrue(config.valid());
        assertTrue(hasIssue(config, FirewallIssue.Level.INFO, "rules.yml"));
    }

    @Test
    void malformedYamlIsReported() throws Exception {
        Files.writeString(canonical(), "guard: [sin-cerrar\n");

        FirewallConfig config = FirewallConfig.load(module());

        assertFalse(config.valid());
        assertTrue(config.issues().get(0).message().startsWith("error parseando YAML:"),
            config.issues().toString());
    }

    @Test
    void emptyFileIsReportedAsNonMap() throws Exception {
        Files.writeString(canonical(), "");

        FirewallConfig config = FirewallConfig.load(module());

        assertFalse(config.valid());
        assertTrue(config.issues().get(0).message().contains("debe ser un mapa"),
            config.issues().toString());
    }

    @Test
    void loadsJsonBackendIndependently() throws Exception {
        useJsonBackend();
        Path file = dir.resolve("config/iflow-firewall/rules.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                {"guard":{"max-steps":77},"nodes":[{"id":"in","kind":"input"}],
                 "edges":[],"config-version":"1.0"}
                """);

        FirewallConfig config = FirewallConfig.load(module());

        assertTrue(config.valid(), config.issues().toString());
        assertEquals(77, config.graph().maxSteps());
        assertEquals(1, config.graph().nodes().size());
    }
}
