package me.majhrs16.suite.storage;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Canonical, immutable configuration document.
 *
 * <p>The model is neutral to YAML and JSON: the root is always a map with
 * string keys and the values are limited to {@code null}, {@link String},
 * {@link Boolean}, integral numbers ({@link Long}), finite floating numbers
 * ({@link Double}), lists and nested string-keyed maps. Anything else is
 * rejected explicitly instead of being converted or dropped.</p>
 */
public final class ConfigDocument {

    private final Map<String, Object> root;

    private ConfigDocument(Map<String, Object> root) {
        this.root = root;
    }

    /** @return an empty document. */
    public static ConfigDocument empty() {
        return new ConfigDocument(Map.of());
    }

    /**
     * Builds a canonical document from a map.
     *
     * @param values root map, not {@code null}
     * @return immutable canonical document
     * @throws StorageException when a value is not representable in both formats
     */
    public static ConfigDocument of(Map<String, ?> values) {
        Objects.requireNonNull(values, "values");
        @SuppressWarnings("unchecked")
        Map<String, Object> copy = (Map<String, Object>) normalize(values, "root");
        return new ConfigDocument(copy);
    }

    /**
     * Builds a document from an already parsed root object.
     *
     * @param root parsed root; it must be a map
     * @return immutable canonical document
     */
    public static ConfigDocument from(Object root) {
        if (!(root instanceof Map<?, ?> map)) {
            throw new StorageException("la raíz de configuración debe ser un mapa");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> copy = (Map<String, Object>) normalize(map, "root");
        return new ConfigDocument(copy);
    }

    /** @return read-only root map, preserving declaration order. */
    public Map<String, Object> asMap() {
        return root;
    }

    /** @return raw value for a top-level key, or {@code null}. */
    public Object get(String key) {
        return root.get(key);
    }

    /** @return whether the top-level key exists. */
    public boolean contains(String key) {
        return root.containsKey(key);
    }

    public boolean isEmpty() {
        return root.isEmpty();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ConfigDocument document && root.equals(document.root);
    }

    @Override
    public int hashCode() {
        return root.hashCode();
    }

    @Override
    public String toString() {
        return root.toString();
    }

    private static Object normalize(Object value, String path) {
        if (value == null) {
            return null;
        }
        if (value instanceof String || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Long) {
            return value;
        }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer) {
            return ((Number) value).longValue();
        }
        if (value instanceof BigInteger integer) {
            try {
                return integer.longValueExact();
            } catch (ArithmeticException failure) {
                throw new StorageException(path + ": entero fuera del rango de 64 bits");
            }
        }
        if (value instanceof Float || value instanceof Double) {
            double number = ((Number) value).doubleValue();
            if (!Double.isFinite(number)) {
                throw new StorageException(path + ": número no finito no representable");
            }
            return number;
        }
        if (value instanceof BigDecimal decimal) {
            double number = decimal.doubleValue();
            if (!Double.isFinite(number)) {
                throw new StorageException(path + ": número no finito no representable");
            }
            return number;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key) || key.isEmpty()) {
                    throw new StorageException(path
                            + ": las claves de configuración deben ser textos no vacíos");
                }
                String child = path + "." + key;
                if (copy.containsKey(key)) {
                    throw new StorageException(child + ": clave duplicada");
                }
                copy.put(key, normalize(entry.getValue(), child));
            }
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (int index = 0; index < list.size(); index++) {
                copy.add(normalize(list.get(index), path + "[" + index + "]"));
            }
            return Collections.unmodifiableList(copy);
        }
        if (value instanceof Object[] array) {
            List<Object> copy = new ArrayList<>(array.length);
            for (int index = 0; index < array.length; index++) {
                copy.add(normalize(array[index], path + "[" + index + "]"));
            }
            return Collections.unmodifiableList(copy);
        }
        throw new StorageException(path + ": tipo no representable en la configuración: "
                + value.getClass().getName());
    }
}
