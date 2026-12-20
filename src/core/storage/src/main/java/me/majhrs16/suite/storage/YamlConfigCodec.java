package me.majhrs16.suite.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Safe SnakeYAML codec for the canonical configuration model. */
final class YamlConfigCodec implements StorageCodec {

    private final Yaml reader;
    private final Yaml writer;

    YamlConfigCodec() {
        LoaderOptions loader = new LoaderOptions();
        loader.setAllowDuplicateKeys(false);
        loader.setMaxAliasesForCollections(50);
        this.reader = new Yaml(new SafeConstructor(loader));

        DumperOptions dumper = new DumperOptions();
        dumper.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        dumper.setPrettyFlow(false);
        dumper.setIndent(2);
        dumper.setWidth(120);
        dumper.setSplitLines(false);
        this.writer = new Yaml(dumper);
    }

    @Override
    public StorageFormat format() {
        return StorageFormat.YAML;
    }

    @Override
    public DecodedDocument read(Path source) {
        String text;
        try {
            text = Files.readString(source, StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new StorageException(source, "no se pudo leer el YAML", failure);
        }
        return readText(text, source);
    }

    DecodedDocument readText(String text, Path source) {
        Set<String> yamlOnly = YamlOnlyConstructs.detect(text);
        Object root;
        try {
            synchronized (reader) {
                root = reader.load(text);
            }
        } catch (RuntimeException failure) {
            throw new StorageException(source, "YAML inválido: " + failure.getMessage(), failure);
        }
        if (!(root instanceof java.util.Map<?, ?>)) {
            throw new StorageException(source, "la raíz configuracion debe ser un mapa");
        }
        return new DecodedDocument(ConfigDocument.from(root), yamlOnly);
    }

    @Override
    public void write(Path target, ConfigDocument document) {
        String serialized;
        try {
            synchronized (writer) {
                serialized = writer.dump(document.asMap());
            }
        } catch (RuntimeException failure) {
            throw new StorageException(target, "no se pudo serializar el YAML", failure);
        }
        try {
            Files.writeString(target, serialized, StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new StorageException(target, "no se pudo escribir el YAML", failure);
        }
    }
}
