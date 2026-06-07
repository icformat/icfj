package org.icformat.icfj;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.icformat.icfj.model.IcfArray;
import org.icformat.icfj.model.IcfMasters;
import org.icformat.icfj.model.IcfMetadata;
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfSchema;
import org.icformat.icfj.model.IcfSchemas;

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
