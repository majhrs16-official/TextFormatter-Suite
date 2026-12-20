package me.majhrs16.suite.storage;

import java.util.Objects;
import java.util.Set;

/**
 * Result of decoding one configuration file.
 *
 * @param document            canonical document
 * @param yamlOnlyConstructs  comments, anchors/aliases or tags found in a YAML
 *                            source; empty for JSON. JSON cannot represent
 *                            these constructs and a conversion must fail.
 */
public record DecodedDocument(ConfigDocument document, Set<String> yamlOnlyConstructs) {

    public DecodedDocument {
        Objects.requireNonNull(document, "document");
        yamlOnlyConstructs = yamlOnlyConstructs == null
                ? Set.of()
                : Set.copyOf(yamlOnlyConstructs);
    }

    /** @return whether the document can be written as JSON without data loss. */
    public boolean jsonPortable() {
        return yamlOnlyConstructs.isEmpty();
    }
}
