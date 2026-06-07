package org.icformat.icfj.writer;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.icformat.icfj.exception.IcfWriteException;
import org.icformat.icfj.model.IcfArray;
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.model.IcfSchema;
import org.icformat.icfj.model.SchemaNode;

/**
 * Derives an {@link IcfSchema} from a data tree so that programmatically built
 * {@link IcfNode}s can be written without a hand-authored schema.
 *
 * <p>The data must follow the "clean" ICF shape:
 * <ul>
 *   <li>the record root is an object whose children are the top-level objects/collections;</li>
 *   <li>an object is either a <b>leaf</b> (only scalar fields) or a <b>container</b>
 *       (only object/array children) &mdash; never a mix, which ICF cannot represent;</li>
 *   <li>a collection's elements are all objects (becoming rows) or all scalars
 *       (each becoming a single-field row using {@link WriterOptions#getScalarArrayField()}).</li>
 * </ul>
 * Violations raise {@link IcfWriteException} with a message identifying the node.
 */
public final class SchemaInference {

    private final String scalarArrayField;

    public SchemaInference(String scalarArrayField) {
        this.scalarArrayField = scalarArrayField;
    }

    public IcfSchema infer(IcfNode recordRoot) {
        if (!recordRoot.isObject()) {
            throw new IcfWriteException("A record must be an object; found " + recordRoot.getType() + ".");
        }
        IcfSchema schema = new IcfSchema();
        inferInto(schema.getRoot(), (IcfObject) recordRoot);
        return schema;
    }

    private void inferInto(SchemaNode parent, IcfObject object) {
        for (Map.Entry<String, IcfNode> entry : object.fields().entrySet()) {
            parent.addChild(inferNode(entry.getKey(), entry.getValue()));
        }
    }

    private SchemaNode inferNode(String name, IcfNode value) {
        if (value.isObject()) {
            return inferObject(name, (IcfObject) value);
        }
        if (value.isArray()) {
            SchemaNode node = new SchemaNode(name, true);
            node.setFields(inferCollectionFields(name, (IcfArray) value));
            return node;
        }
        throw new IcfWriteException("Node '" + name
                + "' is a scalar, but a top-level/child node must be an object or collection."
                + " Wrap scalar fields inside an object.");
    }

    private SchemaNode inferObject(String name, IcfObject object) {
        boolean hasContainer = false;
        boolean hasScalar = false;
        for (IcfNode child : object.fields().values()) {
            if (child.isContainer()) {
                hasContainer = true;
            } else if (child.isValue()) {
                hasScalar = true;
            }
        }
        if (hasContainer && hasScalar) {
            throw new IcfWriteException("Object '" + name
                    + "' mixes scalar fields with child objects/arrays; ICF cannot represent this."
                    + " Move the scalar fields into their own child object.");
        }
        if (hasContainer) {
            SchemaNode node = new SchemaNode(name, false);
            inferInto(node, object);
            return node;
        }
        // Leaf object: every field is a scalar.
        SchemaNode node = new SchemaNode(name, false);
        node.setFields(new ArrayList<>(object.fieldNames()));
        return node;
    }

    private List<String> inferCollectionFields(String name, IcfArray array) {
        if (array.size() == 0) {
            return new ArrayList<>();
        }
        boolean anyObject = false;
        boolean anyScalar = false;
        for (IcfNode element : array.elements()) {
            if (element.isObject()) {
                anyObject = true;
            } else if (element.isValue()) {
                anyScalar = true;
            } else {
                throw new IcfWriteException("Collection '" + name
                        + "' contains a nested array element, which ICF cannot represent.");
            }
        }
        if (anyObject && anyScalar) {
            throw new IcfWriteException("Collection '" + name
                    + "' mixes object and scalar elements; all rows must have the same shape.");
        }
        if (anyObject) {
            Set<String> fields = new LinkedHashSet<>();
            for (IcfNode element : array.elements()) {
                IcfObject row = (IcfObject) element;
                for (Map.Entry<String, IcfNode> field : row.fields().entrySet()) {
                    if (field.getValue().isContainer()) {
                        throw new IcfWriteException("Collection '" + name + "' element field '"
                                + field.getKey() + "' is an object/array; row values must be scalar.");
                    }
                    fields.add(field.getKey());
                }
            }
            return new ArrayList<>(fields);
        }
        // All elements are scalars: synthesize a single field.
        List<String> single = new ArrayList<>(1);
        single.add(scalarArrayField);
        return single;
    }
}
