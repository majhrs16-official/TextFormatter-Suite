package me.majhrs16.suite.syncvelocity;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strict JSON codec for protocol envelopes.
 *
 * <p>Rejects duplicate keys, non-integer numbers, negative numbers, trailing
 * data, excessive nesting (depth max 16) and invalid UTF-8. Objects preserve
 * insertion order so golden encoding is deterministic.</p>
 */
public final class VelocityJson {

    public static final int MAX_DEPTH = 16;

    private VelocityJson() {
    }

    public sealed interface Value permits Obj, Arr, Str, Num, Bool, Null {
    }

    public record Obj(Map<String, Value> fields) implements Value {
        public Obj {
            fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        }

        public Value get(String key) {
            return fields.get(key);
        }

        public boolean has(String key) {
            return fields.containsKey(key);
        }
    }

    public record Arr(List<Value> values) implements Value {
        public Arr {
            values = List.copyOf(values);
        }
    }

    public record Str(String value) implements Value {
    }

    /** Unsigned 64-bit integer represented by its raw long bits. */
    public record Num(long bits) implements Value {
    }

    public record Bool(boolean value) implements Value {
    }

    public enum Null implements Value {
        INSTANCE
    }

    public static final class JsonException extends Exception {
        public JsonException(String message) {
            super(message);
        }
    }

    public static Obj parseObject(byte[] utf8) throws JsonException {
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(utf8))
                .toString();
            return parseObject(text);
        } catch (CharacterCodingException invalid) {
            throw new JsonException("invalid UTF-8");
        }
    }

    public static Obj parseObject(String text) throws JsonException {
        Value value = parse(text);
        if (!(value instanceof Obj object)) {
            throw new JsonException("root must be an object");
        }
        return object;
    }

    public static Value parse(String text) throws JsonException {
        if (text == null) {
            throw new JsonException("null JSON");
        }
        Parser parser = new Parser(text);
        Value value = parser.parseValue(1);
        parser.skipWhitespace();
        if (!parser.atEnd()) {
            throw new JsonException("trailing data");
        }
        return value;
    }

    public static String stringify(Value value) {
        StringBuilder out = new StringBuilder();
        write(out, value);
        return out.toString();
    }

    public static byte[] bytes(Value value) {
        return stringify(value).getBytes(StandardCharsets.UTF_8);
    }

    public static Obj object(Object... keyValues) {
        if (keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("key/value pairs required");
        }
        Map<String, Value> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], (Value) keyValues[i + 1]);
        }
        return new Obj(map);
    }

    public static Arr array(List<Value> values) {
        return new Arr(new ArrayList<>(values));
    }

    public static Arr strings(List<String> values) {
        List<Value> list = new ArrayList<>(values.size());
        for (String value : values) {
            list.add(new Str(value));
        }
        return new Arr(list);
    }

    public static Str str(String value) {
        return new Str(value);
    }

    public static Num num(long value) {
        return new Num(value);
    }

    public static Bool bool(boolean value) {
        return new Bool(value);
    }

    private static void write(StringBuilder out, Value value) {
        if (value instanceof Obj object) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, Value> entry : object.fields().entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                writeString(out, entry.getKey());
                out.append(':');
                write(out, entry.getValue());
            }
            out.append('}');
        } else if (value instanceof Arr array) {
            out.append('[');
            for (int i = 0; i < array.values().size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                write(out, array.values().get(i));
            }
            out.append(']');
        } else if (value instanceof Str string) {
            writeString(out, string.value());
        } else if (value instanceof Num number) {
            out.append(Long.toUnsignedString(number.bits()));
        } else if (value instanceof Bool bool) {
            out.append(bool.value() ? "true" : "false");
        } else if (value == Null.INSTANCE) {
            out.append("null");
        } else {
            throw new IllegalStateException("unsupported JSON value");
        }
    }

    private static void writeString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    private static final class Parser {
        private final String text;
        private int pos;

        Parser(String text) {
            this.text = text;
        }

        boolean atEnd() {
            return pos >= text.length();
        }

        void skipWhitespace() {
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        Value parseValue(int depth) throws JsonException {
            if (depth > MAX_DEPTH) {
                throw new JsonException("maximum depth exceeded");
            }
            skipWhitespace();
            if (pos >= text.length()) {
                throw new JsonException("unexpected end");
            }
            char c = text.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth);
                case '[' -> parseArray(depth);
                case '"' -> new Str(parseString());
                case 't' -> parseLiteral("true", new Bool(true));
                case 'f' -> parseLiteral("false", new Bool(false));
                case 'n' -> parseLiteral("null", Null.INSTANCE);
                default -> {
                    if (c >= '0' && c <= '9') {
                        yield parseNumber();
                    }
                    throw new JsonException("unexpected token");
                }
            };
        }

        private Value parseLiteral(String literal, Value value) throws JsonException {
            if (!text.startsWith(literal, pos)) {
                throw new JsonException("invalid literal");
            }
            pos += literal.length();
            return value;
        }

        private Obj parseObject(int depth) throws JsonException {
            pos++;
            Map<String, Value> fields = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return new Obj(fields);
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw new JsonException("object key must be a string");
                }
                String key = parseString();
                if (fields.containsKey(key)) {
                    throw new JsonException("duplicate key: " + key);
                }
                skipWhitespace();
                expect(':');
                Value value = parseValue(depth + 1);
                fields.put(key, value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                expect('}');
                return new Obj(fields);
            }
        }

        private Arr parseArray(int depth) throws JsonException {
            pos++;
            List<Value> values = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return new Arr(values);
            }
            while (true) {
                values.add(parseValue(depth + 1));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                expect(']');
                return new Arr(values);
            }
        }

        private String parseString() throws JsonException {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < text.length()) {
                char c = text.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c < 0x20) {
                    throw new JsonException("unescaped control character");
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (pos >= text.length()) {
                    throw new JsonException("unterminated escape");
                }
                char esc = text.charAt(pos++);
                switch (esc) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case '/' -> out.append('/');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (pos + 4 > text.length()) {
                            throw new JsonException("short unicode escape");
                        }
                        String hex = text.substring(pos, pos + 4);
                        pos += 4;
                        try {
                            out.append((char) Integer.parseInt(hex, 16));
                        } catch (NumberFormatException invalid) {
                            throw new JsonException("invalid unicode escape");
                        }
                    }
                    default -> throw new JsonException("invalid escape");
                }
            }
            throw new JsonException("unterminated string");
        }

        private Num parseNumber() throws JsonException {
            int start = pos;
            if (text.charAt(pos) == '0') {
                pos++;
                if (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                    throw new JsonException("leading zero");
                }
            } else {
                while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            }
            if (pos < text.length()) {
                char next = text.charAt(pos);
                if (next == '.' || next == 'e' || next == 'E' || next == '-' || next == '+') {
                    throw new JsonException("non-integer number");
                }
            }
            String raw = text.substring(start, pos);
            try {
                return new Num(Long.parseUnsignedLong(raw));
            } catch (NumberFormatException invalid) {
                throw new JsonException("number out of range");
            }
        }

        private boolean peek(char expected) {
            return pos < text.length() && text.charAt(pos) == expected;
        }

        private void expect(char expected) throws JsonException {
            if (!peek(expected)) {
                throw new JsonException("expected '" + expected + "'");
            }
            pos++;
        }
    }
}
