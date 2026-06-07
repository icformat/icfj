package org.icformat.icfj.model;

import java.util.Map;

/**
 * The schema declared in the {@code @schema} section of an ICF document.
 *
 * <p>Backed by a synthetic, unnamed {@linkplain #getRoot() root} node whose
 * children are the top-level objects/collections of the document.
 */
public final class IcfSchema {

    private final SchemaNode root = new SchemaNode("", false);

    public SchemaNode getRoot() {
        return root;
    }

    /** Top-level objects and collections, keyed by name, in declaration order. */
    public Map<String, SchemaNode> getTopLevelNodes() {
        return root.getChildren();
    }

    public SchemaNode getTopLevelNode(String name) {
        return root.getChild(name);
    }

    public boolean isEmpty() {
        return root.getChildren().isEmpty();
    }
}
