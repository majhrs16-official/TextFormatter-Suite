package me.majhrs16.suite.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ConfigDocumentTest {

    @Test
    void canonicalizesIntegralNumbersAndNestedContainers() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("integer", 1);
        nested.put("long", 2L);
        nested.put("decimal", 1.5f);
        nested.put("list", List.of(1, true, "texto"));

        ConfigDocument document = ConfigDocument.of(nested);

        assertEquals(1L, document.get("integer"));
        assertEquals(2L, document.get("long"));
        assertEquals(1.5d, document.get("decimal"));
        assertEquals(List.of(1L, true, "texto"), document.get("list"));
    }

    @Test
    void immutableDocumentCannotBeMutatedThroughNestedMaps() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("value", "original");
        ConfigDocument document = ConfigDocument.of(Map.of("nested", nested));

        @SuppressWarnings("unchecked")
        Map<String, Object> copy = (Map<String, Object>) document.get("nested");
        assertThrows(UnsupportedOperationException.class, () -> copy.put("value", "mutado"));
        assertEquals("original", copy.get("value"));
    }

    @Test
    void rejectsTypesThatNeitherFormatCanRepresent() {
        assertThrows(StorageException.class,
                () -> ConfigDocument.of(Map.of("value", new Object())));
        assertThrows(StorageException.class,
                () -> ConfigDocument.of(Map.of("value", Double.NaN)));
        assertThrows(StorageException.class,
                () -> ConfigDocument.of(Map.of("value", java.util.Set.of("x"))));
    }

    @Test
    void rootMustBeAMap() {
        assertThrows(StorageException.class, () -> ConfigDocument.from(List.of("x")));
    }

    @Test
    void rejectsLargeIntegerOverflow() {
        assertThrows(StorageException.class, () -> ConfigDocument.of(Map.of(
                "value", new java.math.BigInteger("9223372036854775808"))));
    }
}
