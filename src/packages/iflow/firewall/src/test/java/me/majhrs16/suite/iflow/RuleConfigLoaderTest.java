package me.majhrs16.suite.iflow;

import me.majhrs16.suite.iflow.rule.Rule;
import me.majhrs16.suite.iflow.rule.TransformOp;
import me.majhrs16.suite.api.iflow.PolicyTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageService;
import org.junit.jupiter.api.AfterEach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleConfigLoaderTest {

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

    private Path canonical() throws Exception {
        Path file = dir.resolve("config/iflow-firewall/rules.yml");
        Files.createDirectories(file.getParent());
        return file;
    }

    private Path legacy() {
        return dir.resolve("rules.yml");
    }

    @Test
    void missingFileYieldsEmptyRuleSet() {
        assertTrue(RuleConfigLoader.loadRules(module(), null).isEmpty());
    }

    @Test
    void canonicalRuleListIsLoadedWithConditionActionAndTransforms() throws Exception {
        Files.writeString(canonical(), """
            rules:
              - id: drop-private
                target: DROP
                channel: private
                priority: 5
                reason: staff only
                condition: "#content == 'hola'"
                action: "#surface.cancel()"
                transforms:
                  - op: rewrite
                    template: nuevo
                  - op: sleep
                    millis: 10
              - id: move
                target: CHANNEL_REDIRECT
                redirect-channel: staff
            config-version: 1.0
            """);

        List<Rule> rules = RuleConfigLoader.loadRules(module(), null);

        assertEquals(2, rules.size());
        Rule first = rules.get(0);
        assertEquals("drop-private", first.id());
        assertEquals(5, first.priority());
        assertEquals(PolicyTarget.DROP, first.target());
        assertEquals("private", first.channelPath());
        assertEquals("#content == 'hola'", first.condition());
        assertEquals("#surface.cancel()", first.action());
        assertEquals(2, first.transforms().size());
        assertInstanceOf(TransformOp.Rewrite.class, first.transforms().get(0));
        assertInstanceOf(TransformOp.Sleep.class, first.transforms().get(1));
        assertEquals("staff", rules.get(1).redirectChannel());
    }

    @Test
    void rulesKeyMapIsLoaded() throws Exception {
        Files.writeString(canonical(), """
            rules:
              - id: only
                target: REJECT
            config-version: 1.0
            """);

        List<Rule> rules = RuleConfigLoader.loadRules(module(), null);

        assertEquals(1, rules.size());
        assertEquals(PolicyTarget.REJECT, rules.get(0).target());
    }

    @Test
    void graphOnlyFileYieldsNoExecutableRules() throws Exception {
        Files.writeString(canonical(), """
            guard:
              max-steps: 512
            nodes:
              - id: in
                kind: input
            edges: []
            config-version: 1.0
            """);

        assertTrue(RuleConfigLoader.loadRules(module(), null).isEmpty());
    }

    @Test
    void canonicalWinsOverLegacy() throws Exception {
        Files.writeString(canonical(), """
            rules:
              - id: canonical
                target: DROP
            config-version: 1.0
            """);
        Files.writeString(legacy(), """
            rules:
              - id: legacy-a
                target: LOG
              - id: legacy-b
                target: LOG
            config-version: 1.0
            """);

        List<Rule> rules = RuleConfigLoader.loadRules(module(), null);

        assertEquals(1, rules.size());
        assertEquals("canonical", rules.get(0).id());
    }

    @Test
    void legacyFlatFileIsIgnored() throws Exception {
        Files.writeString(legacy(), """
            rules:
              - id: legacy
                target: DROP
            config-version: 1.0
            """);

        assertTrue(RuleConfigLoader.loadRules(module(), null).isEmpty());
    }

    @Test
    void missingConfigVersionYieldsNoExecutableRules() throws Exception {
        Files.writeString(canonical(), """
            rules:
              - id: only
                target: REJECT
            """);

        assertTrue(RuleConfigLoader.loadRules(module(), null).isEmpty());
    }

    @Test
    void invalidTargetIsSkippedButValidRulesSurvive() throws Exception {
        Files.writeString(canonical(), """
            rules:
              - id: malo
                target: EXPLODE
              - id: bueno
                target: LOG
            config-version: 1.0
            """);

        List<Rule> rules = RuleConfigLoader.loadRules(module(), null);

        assertEquals(1, rules.size());
        assertEquals("bueno", rules.get(0).id());
    }

    @Test
    void channelRedirectWithoutTargetIsSkipped() throws Exception {
        Files.writeString(canonical(), """
            rules:
              - id: sin-destino
                target: CHANNEL_REDIRECT
            config-version: 1.0
            """);

        assertTrue(RuleConfigLoader.loadRules(module(), null).isEmpty());
    }

    @Test
    void legacyTransformStringIsIgnored() throws Exception {
        Files.writeString(canonical(), """
            rules:
              - id: rewrite
                target: LOG
                transform: "<green>hola</green>"
            config-version: 1.0
            """);

        List<Rule> rules = RuleConfigLoader.loadRules(module(), null);

        assertEquals(1, rules.size());
        assertTrue(rules.get(0).transforms().isEmpty());
    }

    @Test
    void loadsJsonBackendIndependently() throws Exception {
        Path bootstrap = dir.resolve("config/storage/config.yml");
        Files.createDirectories(bootstrap.getParent());
        Files.writeString(bootstrap, "backend: json\nconfig-version: 1.0\n");
        Path file = dir.resolve("config/iflow-firewall/rules.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                {"rules":[{"id":"json-rule","target":"DROP"}],"config-version":"1.0"}
                """);

        List<Rule> rules = RuleConfigLoader.loadRules(module(), null);

        assertEquals(1, rules.size());
        assertEquals("json-rule", rules.get(0).id());
    }
}
