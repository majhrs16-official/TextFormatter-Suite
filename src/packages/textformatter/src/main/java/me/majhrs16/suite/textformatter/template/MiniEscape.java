package me.majhrs16.suite.textformatter.template;

/**
 * Deterministic escaping of user/placeholder text so it is never interpreted
 * as MiniMessage markup.
 * <p>Escapes every character with syntactic meaning in MiniMessage:</p>
 * <ul>
 *   <li>{@code <} — starts a tag</li>
 *   <li>{@code \} — escape character</li>
 * </ul>
 * <p>Escaping any other character would leave a visible backslash because
 * MiniMessage only consumes escapes before {@code <} and {@code \}.</p>
 */
public final class MiniEscape {

    private MiniEscape() {
    }

    /**
     * @param value raw dynamic text, never null.
     * @return a string safe to embed inside a MiniMessage template.
     */
    public static String escape(String value) {
        if (value == null) return "";
        StringBuilder escaped = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '<':
                case '\\':
                    escaped.append('\\').append(c);
                    break;
                default:
                    escaped.append(c);
            }
        }
        return escaped.toString();
    }
}