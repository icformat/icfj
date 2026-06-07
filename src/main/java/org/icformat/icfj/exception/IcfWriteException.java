package org.icformat.icfj.exception;

/**
 * Thrown when an {@link org.icformat.icfj.model.IcfNode} tree cannot be written
 * as ICF &mdash; for example when an object mixes scalar fields with child
 * objects/arrays, or a row would contain a nested container, neither of which
 * the schema-driven ICF format can represent.
 */
public class IcfWriteException extends IcfException {

    private static final long serialVersionUID = 1L;

    public IcfWriteException(String message) {
        super(message);
    }
}
