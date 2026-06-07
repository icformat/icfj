package org.icformat.icfj.parser;

import java.util.ArrayList;
import java.util.List;

/**
 * Escaping helpers for ICF values, implementing the rules of specification
 * section 13. The escape character (backslash by default) introduces:
 * {@code \n \t \r} (control characters) and a literal copy of any other
 * following character (covers {@code , \\ [ ] : = @ #} and the delimiter).
 */
public final class IcfEscaper {

    private IcfEscaper() {
    }

    /**
     * Splits a raw row/field-list body on unescaped delimiters and returns the
     * fully {@linkplain #unescape unescaped}, surrounding-whitespace-trimmed cells.
     */
    public static List<String> splitAndUnescape(String raw, char delimiter, char escape) {
        List<String> cells = new ArrayList<>();
        for (String rawCell : splitRaw(raw, delimiter, escape)) {
            cells.add(unescape(rawCell.trim(), escape));
        }
        return cells;
    }

    /**
     * Splits on unescaped delimiters, preserving escape sequences in each cell.
     * A trailing delimiter yields a trailing empty cell.
     */
    public static List<String> splitRaw(String raw, char delimiter, char escape) {
        List<String> cells = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int i = 0;
        int n = raw.length();
        while (i < n) {
            char c = raw.charAt(i);
            if (c == escape && i + 1 < n) {
                current.append(c).append(raw.charAt(i + 1));
                i += 2;
            } else if (c == delimiter) {
                cells.add(current.toString());
                current.setLength(0);
                i++;
            } else {
                current.append(c);
                i++;
            }
        }
        cells.add(current.toString());
        return cells;
    }

    /** Resolves escape sequences in a single field value. */
    public static String unescape(String field, char escape) {
        if (field.indexOf(escape) < 0) {
            return field;
        }
        StringBuilder sb = new StringBuilder(field.length());
        int i = 0;
        int n = field.length();
        while (i < n) {
            char c = field.charAt(i);
            if (c == escape && i + 1 < n) {
                char next = field.charAt(i + 1);
                switch (next) {
                    case 'n':
                        sb.append('\n');
                        break;
                    case 't':
                        sb.append('\t');
                        break;
                    case 'r':
                        sb.append('\r');
                        break;
                    default:
                        sb.append(next);
                        break;
                }
                i += 2;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    /**
     * Conservative escape suitable for declaration names and field-list entries:
     * escapes the delimiter, the escape character, control characters, and the
     * structural markers {@code [ ] : = @ #}.
     */
    public static String escape(String value, char delimiter, char escape) {
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == escape) {
                sb.append(escape).append(escape);
            } else if (c == delimiter) {
                sb.append(escape).append(c);
            } else if (c == '\n') {
                sb.append(escape).append('n');
            } else if (c == '\t') {
                sb.append(escape).append('t');
            } else if (c == '\r') {
                sb.append(escape).append('r');
            } else if (c == '[' || c == ']' || c == ':' || c == '=' || c == '@' || c == '#') {
                sb.append(escape).append(c);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Minimal escape suitable for row values: only the delimiter, the escape
     * character, and control characters need escaping &mdash; structural markers
     * like {@code :} {@code @} carry no meaning inside a value cell. This
     * matches the spec's master-reference style ({@code Vendor:VEN001}) and
     * keeps emails ({@code vendor@example.com}) human-readable.
     */
    public static String escapeValue(String value, char delimiter, char escape) {
        StringBuilder sb = new StringBuilder(value.length() + 4);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == escape) {
                sb.append(escape).append(escape);
            } else if (c == delimiter) {
                sb.append(escape).append(c);
            } else if (c == '\n') {
                sb.append(escape).append('n');
            } else if (c == '\t') {
                sb.append(escape).append('t');
            } else if (c == '\r') {
                sb.append(escape).append('r');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Escape suitable for {@code @record} attribute values: escapes the escape
     * character, all whitespace (since spaces separate attributes), and control
     * characters. The {@code =} sign is intentionally not escaped; the parser
     * splits on the first {@code =} so any subsequent ones are part of the value.
     */
    public static String escapeAttribute(String value, char escape) {
        StringBuilder sb = new StringBuilder(value.length() + 4);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == escape) {
                sb.append(escape).append(escape);
            } else if (c == ' ') {
                sb.append(escape).append(' ');
            } else if (c == '\t') {
                sb.append(escape).append('t');
            } else if (c == '\n') {
                sb.append(escape).append('n');
            } else if (c == '\r') {
                sb.append(escape).append('r');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
