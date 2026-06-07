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
 */
public final class IcfObject extends IcfNode {

    private final Map<String, IcfNode> children = new LinkedHashMap<>();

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
        return o instanceof IcfObject && children.equals(((IcfObject) o).children);
    }

    @Override
    public int hashCode() {
        return children.hashCode();
    }
}
