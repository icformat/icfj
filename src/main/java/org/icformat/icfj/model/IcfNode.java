package org.icformat.icfj.model;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Native, dependency-free in-memory representation of ICF data &mdash; the
 * library's equivalent of a JSON DOM, built purely from Core Java.
 *
 * <p>ICF v1 is an untyped, text-only format, so the model has a small, closed
 * set of node kinds:
 * <ul>
 *   <li>{@link IcfObject} &mdash; an ordered map of name &rarr; node;</li>
 *   <li>{@link IcfArray} &mdash; an ordered list of nodes;</li>
 *   <li>{@link IcfString} &mdash; a scalar text value (the empty string is valid and
 *       distinct from null);</li>
 *   <li>{@link IcfNull} &mdash; an explicit {@code null} value;</li>
 *   <li>{@link IcfMissing} &mdash; a sentinel returned by {@code path(...)} navigation
 *       when a field or index is absent, so chains never throw.</li>
 * </ul>
 *
 * <p>Navigation mirrors common JSON-tree APIs: {@link #get} returns {@code null}
 * when absent, while {@link #path} returns {@link IcfMissing} so calls can be
 * chained safely. Nodes can be serialized to JSON text with no external library
 * via {@link #toJsonString()} / {@link #toPrettyString()}.
 */
public abstract class IcfNode {

    public enum Type {
        OBJECT, ARRAY, STRING, NULL, MISSING
    }

    public abstract Type getType();

    // ---- type checks ----------------------------------------------------

    public boolean isObject() {
        return false;
    }

    public boolean isArray() {
        return false;
    }

    public boolean isString() {
        return false;
    }

    public boolean isNull() {
        return false;
    }

    public boolean isMissing() {
        return false;
    }

    public boolean isContainer() {
        return isObject() || isArray();
    }

    /** A leaf value: either a string or an explicit null. */
    public boolean isValue() {
        return isString() || isNull();
    }

    // ---- navigation -----------------------------------------------------

    /** Object field by name, or {@code null} if this is not an object / has no such field. */
    public IcfNode get(String field) {
        return null;
    }

    /** Array element by index, or {@code null} if this is not an array / index is out of range. */
    public IcfNode get(int index) {
        return null;
    }

    /** Object field by name, or {@link IcfMissing} (never {@code null}) for safe chaining. */
    public IcfNode path(String field) {
        return IcfMissing.INSTANCE;
    }

    /** Array element by index, or {@link IcfMissing} (never {@code null}) for safe chaining. */
    public IcfNode path(int index) {
        return IcfMissing.INSTANCE;
    }

    public boolean has(String field) {
        return false;
    }

    /** Number of fields (object) or elements (array); {@code 0} otherwise. */
    public int size() {
        return 0;
    }

    public boolean isEmpty() {
        return size() == 0;
    }

    public List<String> fieldNames() {
        return Collections.emptyList();
    }

    public Map<String, IcfNode> fields() {
        return Collections.emptyMap();
    }

    public List<IcfNode> elements() {
        return Collections.emptyList();
    }

    // ---- value access ---------------------------------------------------

    /** Raw string for a {@link IcfString}; {@code null} for every other kind. */
    public String textValue() {
        return null;
    }

    /** Best-effort text: the value for strings, {@code ""} for null/missing/containers. */
    public String asText() {
        return asText("");
    }

    public String asText(String defaultValue) {
        return defaultValue;
    }

    // ---- copying ----------------------------------------------------------

    /**
     * Returns a deep copy of this node. Containers ({@link IcfObject},
     * {@link IcfArray}) copy their contents recursively (including row
     * annotations); immutable value nodes return themselves.
     */
    public IcfNode deepCopy() {
        return this;
    }

    // ---- factories ------------------------------------------------------

    public static IcfObject object() {
        return new IcfObject();
    }

    public static IcfArray array() {
        return new IcfArray();
    }

    public static IcfString text(String value) {
        return new IcfString(value);
    }

    public static IcfNode nullNode() {
        return IcfNull.INSTANCE;
    }

    public static IcfNode missing() {
        return IcfMissing.INSTANCE;
    }

    /** {@code null} input becomes an {@link IcfNull}; otherwise an {@link IcfString}. */
    public static IcfNode of(String value) {
        return value == null ? IcfNull.INSTANCE : new IcfString(value);
    }

    // ---- JSON serialization (no external libraries) ---------------------

    public final String toJsonString() {
        StringBuilder sb = new StringBuilder();
        writeJson(sb, false, 0);
        return sb.toString();
    }

    public final String toPrettyString() {
        StringBuilder sb = new StringBuilder();
        writeJson(sb, true, 0);
        return sb.toString();
    }

    protected abstract void writeJson(StringBuilder sb, boolean pretty, int depth);

    @Override
    public String toString() {
        return toJsonString();
    }

    // ---- shared helpers for subclasses ----------------------------------

    static void indent(StringBuilder sb, int depth) {
        for (int i = 0; i < depth; i++) {
            sb.append("  ");
        }
    }

    static void writeJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }
}
