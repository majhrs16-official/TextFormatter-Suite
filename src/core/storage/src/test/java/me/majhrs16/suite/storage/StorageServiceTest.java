package me.majhrs16.suite.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import me.majhrs16.suite.api.spi.PluginLogger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StorageServiceTest {

    @TempDir
    Path dir;

    @Test
    void writesAndReadsCanonicalModulePath() throws IOException {
        try (StorageService storage = StorageBootstrap.open(dir, logger())) {
            ConfigStorage module = storage.module("textformatter");
            ConfigDocument document = ConfigDocument.of(Map.of(
                    "name", "chat",
                    "enabled", true,
                    "rate", 3,
                    "messages", List.of("hola")));

            module.write("channels/chat.global", document);

            assertEquals(StorageFormat.YAML, storage.backend());
            assertTrue(Files.isRegularFile(dir.resolve(
                    "config/textformatter/channels/chat.global.yml")));
            assertEquals(document, module.read("channels/chat.global"));
            assertEquals(List.of("channels/chat.global"), module.keys("channels"));
            assertTrue(module.hasDirectory("channels"));
            assertFalse(module.hasDirectory("missing"));
        }
    }

    @Test
    void yamlAndJsonProduceTheSameCanonicalDocument() {
        try (StorageService storage = StorageBootstrap.open(dir, logger())) {
            ConfigStorage module = storage.module("textformatter");
            ConfigDocument document = ConfigDocument.of(Map.of(
                    "name", "chat",
                    "value", 7,
                    "ratio", 1.5,
                    "messages", List.of("uno", "dos")));
            module.write("channels/chat.global", document);

            module.exportTo(dir.resolve("export-json"), StorageFormat.JSON);

            DecodedDocument exported = new JsonConfigCodec().read(
                    dir.resolve("export-json/channels/chat.global.json"));
            assertTrue(exported.jsonPortable());
            assertEquals(document, exported.document());
        }
    }

    @Test
    void jsonBackendExportsToYaml() throws IOException {
        writeBootstrap(StorageFormat.JSON);
        try (StorageService storage = StorageBootstrap.open(dir, logger())) {
            ConfigStorage module = storage.module("iflow");
            ConfigDocument document = ConfigDocument.of(Map.of("enabled", true));
            module.write("config", document);

            module.exportTo(dir.resolve("export-yaml"), StorageFormat.YAML);

            DecodedDocument exported = new YamlConfigCodec().read(
                    dir.resolve("export-yaml/config.yml"));
            assertEquals(document, exported.document());
        }
    }

    @Test
    void jsonExportRejectsYamlCommentsAndLeavesNoPartialTarget() throws IOException {
        try (StorageService storage = StorageBootstrap.open(dir, logger())) {
            ConfigStorage module = storage.module("textformatter");
            Path file = dir.resolve("config/textformatter/channels/chat.yml");
            Files.createDirectories(file.getParent());
            Files.writeString(file, """
                    # comentario no representable en JSON
                    name: chat
                    config-version: 1.0
                    """);

            StorageException failure = assertThrows(StorageException.class,
                    () -> module.exportTo(dir.resolve("export-json"), StorageFormat.JSON));

            assertTrue(failure.getMessage().contains("comentarios"));
            assertFalse(Files.exists(dir.resolve("export-json")));
        }
    }

    @Test
    void mixedBackendLayoutIsRejectedAtOpen() throws IOException {
        Path foreign = dir.resolve("config/textformatter/config.yml");
        Files.createDirectories(foreign.getParent());
        Files.writeString(foreign, "config-version: 1.0\n");
        writeBootstrap(StorageFormat.JSON);

        StorageException failure = assertThrows(StorageException.class,
                () -> StorageBootstrap.open(dir, logger()));

        assertTrue(failure.getMessage().contains("layout anterior")
                || failure.getMessage().contains("exporta/importa"));
    }

    @Test
    void foreignFileCreatedAfterOpenIsNotReadSilently() throws IOException {
        try (StorageService storage = StorageBootstrap.open(dir, logger())) {
            ConfigStorage module = storage.module("textformatter");
            Path foreign = dir.resolve("config/textformatter/config.json");
            Files.createDirectories(foreign.getParent());
            Files.writeString(foreign, "{}");

            assertThrows(StorageException.class, () -> module.read("config"));
        }
    }

    @Test
    void importRequiresAnEmptyDestinationAndConvertsToActiveBackend() throws IOException {
        try (StorageService storage = StorageBootstrap.open(dir, logger())) {
            ConfigStorage module = storage.module("textformatter");
            Path source = dir.resolve("source-json");
            Files.createDirectories(source.resolve("channels"));
            new JsonConfigCodec().write(source.resolve("channels/chat.json"),
                    ConfigDocument.of(Map.of("name", "chat")));

            module.importFrom(source, StorageFormat.JSON);

            assertTrue(Files.isRegularFile(dir.resolve(
                    "config/textformatter/channels/chat.yml")));
            assertEquals("chat", module.read("channels/chat").get("name"));
        }
    }

    @Test
    void importNeverOverwritesExistingConfiguration() throws IOException {
        try (StorageService storage = StorageBootstrap.open(dir, logger())) {
            ConfigStorage module = storage.module("textformatter");
            module.write("config", ConfigDocument.of(Map.of("value", "original")));
            Path source = dir.resolve("source-yaml");
            Files.createDirectories(source);
            Files.writeString(source.resolve("config.yml"), """
                    value: nuevo
                    config-version: 1.0
                    """);

            StorageException failure = assertThrows(StorageException.class,
                    () -> module.importFrom(source, StorageFormat.YAML));

            assertTrue(failure.getMessage().contains("no está vacío"));
            assertEquals("original", module.read("config").get("value"));
        }
    }

    @Test
    void reloadReplacesCacheOnlyAfterAValidDecode() throws IOException {
        try (StorageService storage = StorageBootstrap.open(dir, logger())) {
            ConfigStorage module = storage.module("textformatter");
            module.write("config", ConfigDocument.of(Map.of("value", "uno")));
            assertEquals("uno", module.read("config").get("value"));

            Path file = dir.resolve("config/textformatter/config.yml");
            Files.writeString(file, "value: [roto\n");
            assertThrows(StorageException.class, () -> module.reload("config"));

            Files.writeString(file, "value: dos\nconfig-version: 1.0\n");
            assertEquals("dos", module.reload("config").get("value"));
            assertEquals("dos", module.read("config").get("value"));
        }
    }

    @Test
    void bootstrapDefaultIsInstalledAndUnknownBackendFails() throws IOException {
        assertTrue(StorageBootstrap.ensureDefault(dir, logger()));
        assertEquals(StorageFormat.YAML, StorageBootstrap.readBackend(dir));
        assertFalse(StorageBootstrap.ensureDefault(dir, logger()));

        Files.writeString(StorageBootstrap.bootstrapFile(dir), """
                backend: xml
                config-version: 1.0
                """);
        StorageException failure = assertThrows(StorageException.class,
                () -> StorageBootstrap.readBackend(dir));
        assertTrue(failure.getMessage().contains("desconocido"));
    }

    @Test
    void duplicateKeysAreRejectedInBothFormats() throws IOException {
        try (StorageService storage = StorageBootstrap.open(dir, logger())) {
            ConfigStorage module = storage.module("textformatter");
            Path yaml = dir.resolve("config/textformatter/config.yml");
            Files.createDirectories(yaml.getParent());
            Files.writeString(yaml, """
                    value: uno
                    value: dos
                    config-version: 1.0
                    """);
            assertThrows(StorageException.class, () -> module.read("config"));
        }

        Path jsonDir = dir.resolve("json");
        Files.createDirectories(jsonDir.resolve("config/storage"));
        Files.writeString(jsonDir.resolve("config/storage/config.yml"), """
                backend: json
                config-version: 1.0
                """);
        try (StorageService storage = new DefaultStorageService(jsonDir, StorageFormat.JSON)) {
            ConfigStorage module = storage.module("textformatter");
            Path json = jsonDir.resolve("config/textformatter/config.json");
            Files.createDirectories(json.getParent());
            Files.writeString(json, "{\"value\":1,\"value\":2}");
            StorageException failure = assertThrows(StorageException.class,
                    () -> module.read("config"));
            assertTrue(failure.getMessage().contains("duplicada"));
        }
    }

    @Test
    void pathTraversalAndExtensionsAreRejected() {
        try (StorageService storage = StorageBootstrap.open(dir, logger())) {
            ConfigStorage module = storage.module("textformatter");

            assertThrows(StorageException.class, () -> module.read("../suite/config"));
            assertThrows(StorageException.class, () -> module.read("config.yml"));
            assertThrows(StorageException.class, () -> storage.module("storage"));
            StorageException missing = assertThrows(StorageException.class,
                    () -> module.read("config"));
            assertTrue(missing.getMessage().contains("no encontrado"));
        }
    }

    @Test
    void yamlAnchorsAliasesAndTagsAreRejectedWhenExportingToJson() throws IOException {
        try (StorageService storage = StorageBootstrap.open(dir, logger())) {
            ConfigStorage module = storage.module("textformatter");
            Path file = dir.resolve("config/textformatter/config.yml");
            Files.createDirectories(file.getParent());
            Files.writeString(file, """
                    base: &base value
                    copy: *base
                    config-version: 1.0
                    """);

            StorageException anchors = assertThrows(StorageException.class,
                    () -> module.exportTo(dir.resolve("anchors-json"), StorageFormat.JSON));
            assertTrue(anchors.getMessage().contains("anclas"));
            assertFalse(Files.exists(dir.resolve("anchors-json")));

            Files.writeString(file, """
                    value: !!str text
                    config-version: 1.0
                    """);
            StorageException tags = assertThrows(StorageException.class,
                    () -> module.exportTo(dir.resolve("tags-json"), StorageFormat.JSON));
            assertTrue(tags.getMessage().contains("etiquetas"));
            assertFalse(Files.exists(dir.resolve("tags-json")));
        }
    }

    private void writeBootstrap(StorageFormat backend) throws IOException {
        Path file = StorageBootstrap.bootstrapFile(dir);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "backend: " + backend.id()
                + "\nconfig-version: 1.0\n");
    }

    private static PluginLogger logger() {
        return new PluginLogger() {
            @Override public void info(String message, Object... args) { }
            @Override public void warn(String message, Object... args) { }
            @Override public void error(String message, Object... args) { }
            @Override public void error(String message, Throwable throwable) { }
            @Override public void debug(String message, Object... args) { }
        };
    }
}
