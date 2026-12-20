package me.majhrs16.suite.storage;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import com.google.gson.stream.MalformedJsonException;

/** Strict JSON codec with duplicate-key and non-finite-number rejection. */
final class JsonConfigCodec implements StorageCodec {

    private static final int MAX_DEPTH = 200;

    @Override
    public StorageFormat format() {
        return StorageFormat.JSON;
    }

    @Override
    public DecodedDocument read(Path source) {
        String text;
        try {
            text = Files.readString(source, StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new StorageException(source, "no se pudo leer el JSON", failure);
        }
        Object root;
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            if (reader.peek() == JsonToken.END_DOCUMENT) {
                throw new StorageException(source, "JSON vacío");
            }
            root = readValue(reader, source, 0);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new StorageException(source, "contenido JSON después de la raíz");
            }
        } catch (StorageException failure) {
            throw failure;
        } catch (MalformedJsonException failure) {
            throw new StorageException(source, "JSON inválido: " + failure.getMessage(), failure);
        } catch (IOException | RuntimeException failure) {
            throw new StorageException(source, "JSON inválido: " + failure.getMessage(), failure);
        }
        if (!(root instanceof Map<?, ?>)) {
            throw new StorageException(source, "la raíz configuracion debe ser un mapa");
        }
        return new DecodedDocument(ConfigDocument.from(root), java.util.Set.of());
    }

    private static Object readValue(JsonReader reader, Path source, int depth)
            throws IOException {
        if (depth > MAX_DEPTH) {
            throw new StorageException(source, "JSON excede la profundidad máxima");
        }
        JsonToken token = reader.peek();
        switch (token) {
            case BEGIN_OBJECT -> {
                Map<String, Object> map = new LinkedHashMap<>();
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (map.containsKey(name)) {
                        throw new StorageException(source, "clave JSON duplicada: " + name);
                    }
                    map.put(name, readValue(reader, source, depth + 1));
                }
                reader.endObject();
                return map;
            }
            case BEGIN_ARRAY -> {
                List<Object> list = new ArrayList<>();
                reader.beginArray();
                while (reader.hasNext()) {
                    list.add(readValue(reader, source, depth + 1));
                }
                reader.endArray();
                return list;
            }
            case STRING -> {
                return reader.nextString();
            }
            case NUMBER -> {
                return parseNumber(reader.nextString(), source);
            }
            case BOOLEAN -> {
                return reader.nextBoolean();
            }
            case NULL -> {
                reader.nextNull();
                return null;
            }
            default -> throw new StorageException(source,
                    "token JSON no permitido: " + token);
        }
    }

    private static Number parseNumber(String raw, Path source) {
        if (raw.matches("-?(?:0|[1-9][0-9]*)")) {
            try {
                return Long.parseLong(raw);
            } catch (NumberFormatException failure) {
                throw new StorageException(source,
                        "entero JSON fuera del rango de 64 bits: " + raw);
            }
        }
        double value = Double.parseDouble(raw);
        if (!Double.isFinite(value)) {
            throw new StorageException(source, "número JSON no finito: " + raw);
        }
        return value;
    }

    @Override
    public void write(Path target, ConfigDocument document) {
        StringWriter buffer = new StringWriter();
        try (JsonWriter writer = new JsonWriter(buffer)) {
            writer.setIndent("  ");
            writer.setSerializeNulls(true);
            writer.setHtmlSafe(false);
            writeValue(writer, document.asMap());
        } catch (IOException | RuntimeException failure) {
            throw new StorageException(target, "no se pudo serializar el JSON", failure);
        }
        try {
            Files.writeString(target, buffer + System.lineSeparator(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new StorageException(target, "no se pudo escribir el JSON", failure);
        }
    }

    private static void writeValue(JsonWriter writer, Object value) throws IOException {
        if (value == null) {
            writer.nullValue();
        } else if (value instanceof String text) {
            writer.value(text);
        } else if (value instanceof Boolean bool) {
            writer.value(bool);
        } else if (value instanceof Long number) {
            writer.value(number.longValue());
        } else if (value instanceof Double number) {
            if (!Double.isFinite(number)) {
                throw new StorageException("número no finito no representable en JSON");
            }
            writer.value(number.doubleValue());
        } else if (value instanceof Map<?, ?> map) {
            writer.beginObject();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                writer.name(String.valueOf(entry.getKey()));
                writeValue(writer, entry.getValue());
            }
            writer.endObject();
        } else if (value instanceof List<?> list) {
            writer.beginArray();
            for (Object element : list) {
                writeValue(writer, element);
            }
            writer.endArray();
        } else {
            throw new StorageException("tipo no representable en JSON: "
                    + value.getClass().getName());
        }
    }
}
