package me.majhrs16.suite.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

import me.majhrs16.suite.api.spi.PluginLogger;

/**
 * Installs suite-owned default resources through the active backend.
 *
 * <p>Default resources are authored as YAML because they are bundled
 * documentation plus seed data. Their comments are not user configuration:
 * they are dropped when the active backend is JSON. Anchors, aliases and tags
 * are still rejected explicitly because they change the decoded data.</p>
 */
public final class StorageDefaults {

    private StorageDefaults() {
    }

    /**
     * Writes a YAML resource as a module's default when the key is absent.
     *
     * @param storage    active storage service
     * @param moduleId   target module id
     * @param key        logical module key without extension
     * @param yamlSource bundled YAML resource
     * @param sourceName diagnostic source label
     * @param logger     diagnostic sink
     * @return whether the default was written
     */
    public static boolean installYaml(StorageService storage, String moduleId, String key,
                                      InputStream yamlSource, String sourceName,
                                      PluginLogger logger) {
        ConfigStorage module = storage.module(moduleId);
        if (module.exists(key)) {
            return false;
        }
        String text;
        try (InputStream input = yamlSource) {
            text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new StorageException("no se pudo leer el default " + sourceName, failure);
        }
        Path label = Path.of(sourceName);
        DecodedDocument decoded = new YamlConfigCodec().readText(text, label);
        Set<String> nonComment = new LinkedHashSet<>(decoded.yamlOnlyConstructs());
        nonComment.removeIf(feature -> feature.startsWith("comentarios"));
        if (!nonComment.isEmpty()) {
            throw new StorageException(label,
                    "default YAML no representable en el backend activo: "
                            + String.join(", ", nonComment));
        }
        module.write(key, decoded.document());
        logger.info("Default file created: " + moduleId + "/" + key
                + storage.backend().extension());
        return true;
    }
}
