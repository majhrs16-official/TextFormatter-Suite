package me.majhrs16.suite.storage;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Detects YAML constructs that JSON cannot represent.
 *
 * <p>Comments, anchors/aliases and tags are not part of the canonical data
 * model. The detector works on the source text because SnakeYAML resolves
 * aliases and discards comments before returning a map.</p>
 */
final class YamlOnlyConstructs {

    private static final Pattern BLOCK_HEADER = Pattern.compile(
            "(?:^|:\\s+|^-\\s+)[|>][+-]?[0-9]?\\s*$");

    private YamlOnlyConstructs() {
    }

    static Set<String> detect(String text) {
        LinkedHashSet<String> found = new LinkedHashSet<>();
        boolean comment = false;
        boolean anchorOrAlias = false;
        boolean tag = false;
        int blockIndent = -1;

        for (String rawLine : text.split("\\R", -1)) {
            String line = rawLine.endsWith("\r")
                    ? rawLine.substring(0, rawLine.length() - 1)
                    : rawLine;
            int indent = 0;
            while (indent < line.length()
                    && (line.charAt(indent) == ' ' || line.charAt(indent) == '\t')) {
                indent++;
            }
            String trimmed = line.trim();
            if (blockIndent >= 0) {
                if (trimmed.isEmpty() || indent > blockIndent) {
                    continue;
                }
                blockIndent = -1;
            }

            LineScan scan = scanLine(line);
            comment |= scan.comment();
            anchorOrAlias |= scan.anchorOrAlias();
            tag |= scan.tag();

            String withoutComment = scan.code().trim();
            if (BLOCK_HEADER.matcher(withoutComment).matches()) {
                blockIndent = indent;
            }
        }

        if (comment) {
            found.add("comentarios YAML");
        }
        if (anchorOrAlias) {
            found.add("anclas/alias YAML");
        }
        if (tag) {
            found.add("etiquetas YAML");
        }
        return Set.copyOf(found);
    }

    private static LineScan scanLine(String line) {
        boolean singleQuoted = false;
        boolean doubleQuoted = false;
        boolean comment = false;
        boolean anchorOrAlias = false;
        boolean tag = false;
        int commentAt = line.length();

        for (int index = 0; index < line.length(); index++) {
            char current = line.charAt(index);
            if (doubleQuoted) {
                if (current == '\\') {
                    index++;
                } else if (current == '"') {
                    doubleQuoted = false;
                }
                continue;
            }
            if (singleQuoted) {
                if (current == '\'') {
                    if (index + 1 < line.length() && line.charAt(index + 1) == '\'') {
                        index++;
                    } else {
                        singleQuoted = false;
                    }
                }
                continue;
            }
            if (current == '"') {
                doubleQuoted = true;
                continue;
            }
            if (current == '\'') {
                singleQuoted = true;
                continue;
            }
            if (current == '#' && (index == 0
                    || Character.isWhitespace(line.charAt(index - 1)))) {
                comment = true;
                commentAt = index;
                break;
            }

            char previous = index == 0 ? ' ' : line.charAt(index - 1);
            boolean tokenStart = index == 0
                    || Character.isWhitespace(previous)
                    || previous == '['
                    || previous == '{'
                    || previous == ','
                    || previous == ':';
            if (!tokenStart) {
                continue;
            }
            if (current == '&' || current == '*') {
                if (index + 1 < line.length()) {
                    char next = line.charAt(index + 1);
                    if (Character.isLetterOrDigit(next) || next == '_' || next == '-') {
                        anchorOrAlias = true;
                    }
                }
            } else if (current == '!') {
                tag = true;
            }
        }

        return new LineScan(line.substring(0, commentAt), comment, anchorOrAlias, tag);
    }

    private record LineScan(String code, boolean comment, boolean anchorOrAlias, boolean tag) {
    }
}
