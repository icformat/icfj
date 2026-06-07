package org.icformat.icfj.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A node in the ICF schema tree.
 *
 * <p>A node is one of:
 * <ul>
 *   <li>a <b>container</b> &mdash; it has {@linkplain #getChildren() child nodes}
 *       and maps to a nested JSON object; its {@linkplain #getFields() field list}
 *       (if any) simply enumerates the child names;</li>
 *   <li>a <b>leaf object</b> &mdash; no children, declared scalar
 *       {@linkplain #getFields() fields}, filled by a single {@code = row};</li>
 *   <li>a <b>leaf collection</b> ({@code Name[]:}) &mdash; no children, declared
 *       scalar fields, filled by zero or more {@code = rows} and mapped to a JSON array.</li>
 * </ul>
 */
public final class SchemaNode {

    private String name;
    private boolean collection;
    private final List<String> fields = new ArrayList<>();
    private final Map<String, SchemaNode> children = new LinkedHashMap<>();

    public SchemaNode(String name, boolean collection) {
        this.name = name;
        this.collection = collection;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    /** Whether this node was declared as a collection ({@code Name[]:}). */
    public boolean isCollection() {
        return collection;
    }

    public void setCollection(boolean collection) {
        this.collection = collection;
    }

    /** A node with no children is a leaf whose {@link #getFields()} are scalar values. */
    public boolean isLeaf() {
        return children.isEmpty();
    }

    /** Declared field names, in order. Mutable. */
    public List<String> getFields() {
        return fields;
    }

    public void setFields(List<String> newFields) {
        fields.clear();
        if (newFields != null) {
            fields.addAll(newFields);
        }
    }

    public Map<String, SchemaNode> getChildren() {
        return Collections.unmodifiableMap(children);
    }

    public SchemaNode getChild(String childName) {
        return children.get(childName);
    }

    public boolean hasChild(String childName) {
        return children.containsKey(childName);
    }

    public void addChild(SchemaNode child) {
        children.put(child.getName(), child);
    }

    @Override
    public String toString() {
        return "SchemaNode{" + name + (collection ? "[]" : "")
                + ", fields=" + fields + ", children=" + children.keySet() + '}';
    }
}
