package org.icformat.icfj.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * An ordered list of {@link IcfNode}s &mdash; the data form of an ICF collection
 * ({@code Name[]:}). Element order is preserved.
 */
public final class IcfArray extends IcfNode {

    private final List<IcfNode> elements = new ArrayList<>();

    @Override
    public Type getType() {
        return Type.ARRAY;
    }

    @Override
    public boolean isArray() {
        return true;
    }

    @Override
    public int size() {
        return elements.size();
    }

    @Override
    public IcfNode get(int index) {
        return index >= 0 && index < elements.size() ? elements.get(index) : null;
    }

    @Override
    public IcfNode path(int index) {
        return index >= 0 && index < elements.size() ? elements.get(index) : IcfMissing.INSTANCE;
    }

    @Override
    public List<IcfNode> elements() {
        return Collections.unmodifiableList(elements);
    }

    // ---- mutation -------------------------------------------------------

    /** Appends a node (a {@code null} node argument becomes {@link IcfNull}). Returns {@code this}. */
    public IcfArray add(IcfNode value) {
        elements.add(value == null ? IcfNull.INSTANCE : value);
        return this;
    }

    /** A {@code null} string becomes {@link IcfNull}; otherwise an {@link IcfString}. Returns {@code this}. */
    public IcfArray add(String value) {
        return add(IcfNode.of(value));
    }

    /** Convenience; stored as text (ICF is untyped). Returns {@code this}. */
    public IcfArray add(long value) {
        return add(IcfNode.text(Long.toString(value)));
    }

    /** Convenience; stored as text (ICF is untyped). Returns {@code this}. */
    public IcfArray add(double value) {
        return add(IcfNode.text(Double.toString(value)));
    }

    /** Convenience; stored as text (ICF is untyped). Returns {@code this}. */
    public IcfArray add(boolean value) {
        return add(IcfNode.text(Boolean.toString(value)));
    }

    public IcfArray addNull() {
        return add(IcfNull.INSTANCE);
    }

    /** Appends a fresh object and returns it. */
    public IcfObject addObject() {
        IcfObject child = new IcfObject();
        elements.add(child);
        return child;
    }

    /** Appends a fresh array and returns it. */
    public IcfArray addArray() {
        IcfArray child = new IcfArray();
        elements.add(child);
        return child;
    }

    // ---- copying ----------------------------------------------------------

    /** Deep copy: every element is copied recursively. */
    @Override
    public IcfArray deepCopy() {
        IcfArray copy = new IcfArray();
        for (IcfNode element : elements) {
            copy.elements.add(element.deepCopy());
        }
        return copy;
    }

    // ---- serialization --------------------------------------------------

    @Override
    protected void writeJson(StringBuilder sb, boolean pretty, int depth) {
        if (elements.isEmpty()) {
            sb.append("[]");
            return;
        }
        sb.append('[');
        if (pretty) {
            sb.append('\n');
        }
        int n = elements.size();
        for (int i = 0; i < n; i++) {
            if (pretty) {
                indent(sb, depth + 1);
            }
            elements.get(i).writeJson(sb, pretty, depth + 1);
            if (i + 1 < n) {
                sb.append(',');
            }
            if (pretty) {
                sb.append('\n');
            }
        }
        if (pretty) {
            indent(sb, depth);
        }
        sb.append(']');
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o instanceof IcfArray && elements.equals(((IcfArray) o).elements);
    }

    @Override
    public int hashCode() {
        return elements.hashCode();
    }
}
