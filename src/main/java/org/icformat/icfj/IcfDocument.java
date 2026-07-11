package org.icformat.icfj;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import java.util.Map;

import org.icformat.icfj.model.IcfArray;
import org.icformat.icfj.model.IcfMasters;
import org.icformat.icfj.model.IcfMetadata;
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.model.IcfSchema;
import org.icformat.icfj.model.IcfSchemas;
import org.icformat.icfj.model.SchemaNode;

/**
 * A fully parsed ICF document: its {@linkplain #getMetadata() metadata},
 * {@linkplain #getSchema() schema} and {@linkplain #getRecords() records}.
 *
 * <p>The whole document is held in the library's native, dependency-free model
 * ({@link IcfSchema} / {@link IcfNode}). {@link #toIcfNode()} returns the data
 * only: a single object when the document holds exactly one record, or an array
 * of objects otherwise. Convert to a JSON string with {@link #toJsonString()}.
 */
public final class IcfDocument {

    private final IcfMetadata metadata;
    private final IcfSchemas schemas;
    private final IcfMasters masters;
    private final List<IcfRecord> records;

    public IcfDocument(IcfMetadata metadata, IcfSchema schema, List<IcfRecord> records) {
        this(metadata, wrap(schema), new IcfMasters(), records);
    }

    public IcfDocument(IcfMetadata metadata, IcfSchema schema, IcfMasters masters, List<IcfRecord> records) {
        this(metadata, wrap(schema), masters, records);
    }

    public IcfDocument(IcfMetadata metadata, IcfSchemas schemas, IcfMasters masters, List<IcfRecord> records) {
        this.metadata = metadata;
        this.schemas = schemas == null ? new IcfSchemas() : schemas;
        this.masters = masters == null ? new IcfMasters() : masters;
        this.records = Collections.unmodifiableList(new ArrayList<>(records));
    }

    private static IcfSchemas wrap(IcfSchema schema) {
        IcfSchemas s = new IcfSchemas();
        if (schema != null) {
            s.add(IcfSchemas.DEFAULT_ID, schema);
        }
        return s;
    }

    public IcfMetadata getMetadata() {
        return metadata;
    }

    /** Returns the default schema (or empty schema if none). Backward-compatible accessor. */
    public IcfSchema getSchema() {
        IcfSchema def = schemas.getDefault();
        return def == null ? new IcfSchema() : def;
    }

    /** All schemas in the document, keyed by id (empty string for anonymous). */
    public IcfSchemas getSchemas() {
        return schemas;
    }

    public IcfMasters getMasters() {
        return masters;
    }

    public boolean hasMasters() {
        return !masters.isEmpty();
    }

    public List<IcfRecord> getRecords() {
        return records;
    }

    public int getRecordCount() {
        return records.size();
    }

    public IcfRecord getRecord(int index) {
        return records.get(index);
    }

    // ---- defaults + overrides resolution (spec §71 Phase 5, since ICF 1.1) --

    /**
     * Returns a resolved <b>deep copy</b> of the record at {@code index}:
     * see {@link #resolveRecordData(IcfRecord)}.
     */
    public IcfObject getResolvedRecordData(int index) {
        return resolveRecordData(records.get(index));
    }

    /**
     * Returns a resolved <b>deep copy</b> of the record's data (the parsed model
     * is never mutated) where, for every object/row bound to a schema node:
     * <ol>
     *   <li>the node's {@code !defaults} supply values for fields <b>absent</b>
     *       from the row &mdash; including fields not in the field list at all
     *       (defaults may add supplementary keys, spec §28);</li>
     *   <li>the row's {@code !overrides} assignments then replace or add values
     *       on that row only (spec §47).</li>
     * </ol>
     *
     * <p>An empty string ({@code ,,}) and the {@code null} literal are <b>present</b>
     * values &mdash; defaults never replace them; they only fill missing fields.
     * {@code !expressions} are preserved but never evaluated (spec §66: evaluation
     * is optional and application-side).
     */
    public IcfObject resolveRecordData(IcfRecord record) {
        IcfObject copy = record.getData().deepCopy();
        IcfSchema schema = schemaFor(record);
        for (SchemaNode node : schema.getTopLevelNodes().values()) {
            IcfNode data = copy.get(node.getName());
            if (data != null) {
                resolveInto(node, data);
            }
        }
        return copy;
    }

    /** Picks the schema a record binds to: its {@code schema=} attribute, else the default. */
    private IcfSchema schemaFor(IcfRecord record) {
        String id = record.getSchemaId();
        if (id != null && !id.isEmpty()) {
            IcfSchema chosen = schemas.get(id);
            if (chosen != null) {
                return chosen;
            }
        }
        return getSchema();
    }

    private void resolveInto(SchemaNode node, IcfNode data) {
        if (node.isCollection()) {
            if (data.isArray()) {
                for (IcfNode element : data.elements()) {
                    if (element.isObject()) {
                        applyDefaultsAndOverrides(node, (IcfObject) element);
                    }
                }
            }
        } else if (node.isLeaf()) {
            if (data.isObject()) {
                applyDefaultsAndOverrides(node, (IcfObject) data);
            }
        } else if (data.isObject()) {
            for (SchemaNode child : node.getChildren().values()) {
                IcfNode childData = data.get(child.getName());
                if (childData != null) {
                    resolveInto(child, childData);
                }
            }
        }
    }

    private void applyDefaultsAndOverrides(SchemaNode node, IcfObject row) {
        for (Map.Entry<String, String> def : node.getDefaults().entrySet()) {
            if (!row.has(def.getKey())) {
                row.put(def.getKey(), def.getValue());
            }
        }
        for (Map.Entry<String, String> override : row.getOverrides().entrySet()) {
            row.put(override.getKey(), override.getValue());
        }
    }

    // ---- reference resolution (spec §45, since ICF 1.1) --------------------

    /**
     * Resolves a {@code "Type:Id"} reference in the context of {@code record},
     * honoring the spec §45 resolution order:
     * <ol>
     *   <li>record-local <b>primary objects</b> (named in the record's
     *       {@code primary=} attribute) &mdash; for a collection, the row whose
     *       first field equals the id; for a singleton, its single row when the
     *       first field matches;</li>
     *   <li>global {@code @masters} via {@link IcfMasters#resolveReference(String)}.</li>
     * </ol>
     * Returns the matching object, or {@code null} when the reference is malformed
     * or unresolved (application-defined external resolution is out of scope).
     */
    public IcfObject resolveReference(IcfRecord record, String reference) {
        if (record != null) {
            IcfObject viaPrimary = resolvePrimaryReference(record.getData(), record.getPrimary(), reference);
            if (viaPrimary != null) {
                return viaPrimary;
            }
        }
        return masters.resolveReference(reference);
    }

    /**
     * Resolves a {@code "Type:Id"} reference against the record-local primary
     * objects only (spec §39/§45 step 1): when {@code Type} is one of
     * {@code primaryNames}, the record body is searched for the object(s) of that
     * name and the row whose <b>first field</b> equals {@code Id} is returned.
     * Returns {@code null} when the type is not a primary name, the reference is
     * malformed, or no row matches. Never consults masters.
     */
    public static IcfObject resolvePrimaryReference(IcfObject recordData, List<String> primaryNames,
                                                    String reference) {
        if (recordData == null || primaryNames == null || primaryNames.isEmpty() || reference == null) {
            return null;
        }
        int colon = reference.indexOf(':');
        if (colon <= 0 || colon == reference.length() - 1) {
            return null;
        }
        String type = reference.substring(0, colon);
        String id = reference.substring(colon + 1);
        if (!primaryNames.contains(type)) {
            return null;
        }
        IcfNode node = findNamedNode(recordData, type);
        if (node == null) {
            return null;
        }
        if (node.isArray()) {
            for (IcfNode element : node.elements()) {
                if (element.isObject() && firstFieldMatches((IcfObject) element, id)) {
                    return (IcfObject) element;
                }
            }
            return null;
        }
        if (node.isObject() && firstFieldMatches((IcfObject) node, id)) {
            return (IcfObject) node;
        }
        return null;
    }

    /** Depth-first search of the record body for a field named {@code name}. */
    private static IcfNode findNamedNode(IcfObject data, String name) {
        IcfNode direct = data.get(name);
        if (direct != null) {
            return direct;
        }
        for (IcfNode child : data.fields().values()) {
            if (child.isObject()) {
                IcfNode found = findNamedNode((IcfObject) child, name);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static boolean firstFieldMatches(IcfObject row, String id) {
        List<String> names = row.fieldNames();
        return !names.isEmpty() && id.equals(row.path(names.get(0)).asText());
    }

    /**
     * The document's data as a native node:
     * <ul>
     *   <li>exactly one record &rarr; that record's object;</li>
     *   <li>otherwise &rarr; an array containing every record's object (possibly empty).</li>
     * </ul>
     */
    public IcfNode toIcfNode() {
        if (records.size() == 1) {
            return records.get(0).getData();
        }
        return getRecordsAsArray();
    }

    /** Every record's data as a native array, regardless of record count. */
    public IcfArray getRecordsAsArray() {
        IcfArray array = IcfNode.array();
        for (IcfRecord record : records) {
            array.add(record.getData());
        }
        return array;
    }

    /** Serializes the document's data ({@link #toIcfNode()}) to compact JSON, no external library. */
    public String toJsonString() {
        return toIcfNode().toJsonString();
    }

    /** Serializes the document's data ({@link #toIcfNode()}) to indented JSON, no external library. */
    public String toPrettyString() {
        return toIcfNode().toPrettyString();
    }

    @Override
    public String toString() {
        return "IcfDocument{records=" + records.size() + ", metadata=" + metadata + '}';
    }
}
