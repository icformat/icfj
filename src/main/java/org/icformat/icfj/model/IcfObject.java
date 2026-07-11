package org.icformat.icfj.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An ordered map of field name to {@link IcfNode}. Insertion order is preserved,
 * which matters for faithful round-tripping of ICF documents.
 *
 * <p>Mutators come in two flavours: {@code set}/{@code put}/{@code putNull}
 * return {@code this} for fluent chaining, while {@code putObject}/{@code putArray}
 * return the newly created child so you can keep building into it.
 *
 * <p>Since ICF 1.1 an object that is a data <b>row</b> may carry <b>row
 * annotations</b> (spec §46&ndash;§47), e.g. {@code !overrides}. They are stored
 * lazily &mdash; rows without annotations pay no memory or API penalty
 * ({@link #getRowAnnotations()} returns an empty map).
 */
public final class IcfObject extends IcfNode {

    /** Standard row annotation name: per-row default overrides (spec §47). */
    public static final String ANNOTATION_OVERRIDES = "overrides";

    private final Map<String, IcfNode> children = new LinkedHashMap<>();
    // Lazily created; null for the (overwhelmingly common) annotation-free row.
    private Map<String, List<String>> rowAnnotations;

    @Override
    public Type getType() {
        return Type.OBJECT;
    }

    @Override
    public boolean isObject() {
        return true;
    }

    @Override
    public int size() {
        return children.size();
    }

    @Override
    public boolean has(String field) {
        return children.containsKey(field);
    }

    @Override
    public IcfNode get(String field) {
        return children.get(field);
    }

    @Override
    public IcfNode path(String field) {
        IcfNode node = children.get(field);
        return node == null ? IcfMissing.INSTANCE : node;
    }

    @Override
    public List<String> fieldNames() {
        return new ArrayList<>(children.keySet());
    }

    @Override
    public Map<String, IcfNode> fields() {
        return Collections.unmodifiableMap(children);
    }

    // ---- mutation -------------------------------------------------------

    /** Sets a field to a node (a {@code null} node argument becomes {@link IcfNull}). Returns {@code this}. */
    public IcfObject set(String name, IcfNode value) {
        children.put(name, value == null ? IcfNull.INSTANCE : value);
        return this;
    }

    /** Alias of {@link #set} so building can use {@code put} uniformly. Returns {@code this}. */
    public IcfObject put(String name, IcfNode value) {
        return set(name, value);
    }

    /** A {@code null} string becomes {@link IcfNull}; otherwise an {@link IcfString}. Returns {@code this}. */
    public IcfObject put(String name, String value) {
        return set(name, IcfNode.of(value));
    }

    /** Convenience; stored as text (ICF is untyped). Returns {@code this}. */
    public IcfObject put(String name, long value) {
        return set(name, IcfNode.text(Long.toString(value)));
    }

    /** Convenience; stored as text (ICF is untyped). Returns {@code this}. */
    public IcfObject put(String name, double value) {
        return set(name, IcfNode.text(Double.toString(value)));
    }

    /** Convenience; stored as text (ICF is untyped). Returns {@code this}. */
    public IcfObject put(String name, boolean value) {
        return set(name, IcfNode.text(Boolean.toString(value)));
    }

    public IcfObject putNull(String name) {
        return set(name, IcfNull.INSTANCE);
    }

    /** Adds a fresh child object under {@code name} and returns the child. */
    public IcfObject putObject(String name) {
        IcfObject child = new IcfObject();
        set(name, child);
        return child;
    }

    /** Adds a fresh child array under {@code name} and returns the child. */
    public IcfArray putArray(String name) {
        IcfArray child = new IcfArray();
        set(name, child);
        return child;
    }

    public IcfNode remove(String name) {
        return children.remove(name);
    }

    // ---- row annotations (spec §46–§47, since ICF 1.1) --------------------

    /** Whether this row carries at least one row annotation. */
    public boolean hasRowAnnotations() {
        return rowAnnotations != null && !rowAnnotations.isEmpty();
    }

    /**
     * All row annotations attached to this row, in declaration order:
     * annotation name (without the leading {@code !}) &rarr; raw entry strings.
     * Empty map when the row has none. Unmodifiable view; mutate through
     * {@link #addRowAnnotationEntry(String, String)}.
     */
    public Map<String, List<String>> getRowAnnotations() {
        if (rowAnnotations == null) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(rowAnnotations);
    }

    /** Appends one raw entry to the named row annotation, creating it if absent. */
    public void addRowAnnotationEntry(String annotationName, String entry) {
        declareRowAnnotation(annotationName).add(entry);
    }

    /**
     * Ensures the named row annotation exists (possibly with zero entries) and
     * returns its live entry list. Lets an entry-less {@code !name:} block
     * survive round-trips.
     */
    public List<String> declareRowAnnotation(String annotationName) {
        if (rowAnnotations == null) {
            rowAnnotations = new LinkedHashMap<>();
        }
        return rowAnnotations.computeIfAbsent(annotationName, k -> new ArrayList<>());
    }

    /**
     * Removes every row annotation from this object (used by the resolved
     * export, where annotations are baked into plain field values).
     */
    public void clearRowAnnotations() {
        rowAnnotations = null;
    }

    /**
     * The {@code !overrides} entries (spec §47) parsed as {@code field → value}
     * from their {@code k=v} form. Entries without {@code =} are skipped here
     * (but preserved raw in {@link #getRowAnnotations()}). Ordered; empty when absent.
     */
    public Map<String, String> getOverrides() {
        Map<String, String> overrides = new LinkedHashMap<>();
        if (rowAnnotations != null) {
            List<String> entries = rowAnnotations.get(ANNOTATION_OVERRIDES);
            if (entries != null) {
                for (String entry : entries) {
                    int eq = entry.indexOf('=');
                    if (eq > 0) {
                        overrides.put(entry.substring(0, eq).trim(), entry.substring(eq + 1).trim());
                    }
                }
            }
        }
        return overrides;
    }

    // ---- copying ----------------------------------------------------------

    /** Deep copy: children are copied recursively; row annotations are copied too. */
    @Override
    public IcfObject deepCopy() {
        IcfObject copy = new IcfObject();
        for (Map.Entry<String, IcfNode> entry : children.entrySet()) {
            copy.children.put(entry.getKey(), entry.getValue().deepCopy());
        }
        if (rowAnnotations != null && !rowAnnotations.isEmpty()) {
            copy.rowAnnotations = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> entry : rowAnnotations.entrySet()) {
                copy.rowAnnotations.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }
        }
        return copy;
    }

    // ---- serialization --------------------------------------------------

    @Override
    protected void writeJson(StringBuilder sb, boolean pretty, int depth) {
        if (children.isEmpty()) {
            sb.append("{}");
            return;
        }
        sb.append('{');
        if (pretty) {
            sb.append('\n');
        }
        int i = 0;
        int n = children.size();
        for (Map.Entry<String, IcfNode> entry : children.entrySet()) {
            if (pretty) {
                indent(sb, depth + 1);
            }
            writeJsonString(sb, entry.getKey());
            sb.append(pretty ? ": " : ":");
            entry.getValue().writeJson(sb, pretty, depth + 1);
            if (++i < n) {
                sb.append(',');
            }
            if (pretty) {
                sb.append('\n');
            }
        }
        if (pretty) {
            indent(sb, depth);
        }
        sb.append('}');
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof IcfObject)) {
            return false;
        }
        IcfObject other = (IcfObject) o;
        return children.equals(other.children)
                && getRowAnnotations().equals(other.getRowAnnotations());
    }

    @Override
    public int hashCode() {
        return children.hashCode() * 31 + getRowAnnotations().hashCode();
    }
}
