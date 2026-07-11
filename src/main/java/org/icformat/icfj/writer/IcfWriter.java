package org.icformat.icfj.writer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.icformat.icfj.IcfDocument;
import org.icformat.icfj.IcfRecord;
import org.icformat.icfj.checksum.Checksums;
import org.icformat.icfj.exception.IcfWriteException;
import org.icformat.icfj.model.IcfArray;
import org.icformat.icfj.model.IcfMasters;
import org.icformat.icfj.model.IcfMetadata;
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.model.IcfSchema;
import org.icformat.icfj.model.IcfSchemas;
import org.icformat.icfj.model.SchemaNode;
import org.icformat.icfj.parser.IcfEscaper;

/**
 * Serializes ICF data back to {@code .icf} text.
 *
 * <p>Two entry points:
 * <ul>
 *   <li>{@link #writeToString(IcfDocument)} &mdash; faithful: uses the document's
 *       own metadata and schema, so {@code parse} &rarr; {@code write} &rarr;
 *       {@code parse} round-trips;</li>
 *   <li>{@link #writeToString(IcfNode)} &mdash; convenience: infers a schema from a
 *       programmatically built node (see {@link SchemaInference}) and emits a
 *       default header.</li>
 * </ul>
 *
 * <p>Output is schema-driven: rows are written positionally in the schema's field
 * order, and values are escaped per the document's {@code @delimiter}/{@code @escape}.
 */
public final class IcfWriter {

    private final WriterOptions options;

    public IcfWriter() {
        this(WriterOptions.defaults());
    }

    public IcfWriter(WriterOptions options) {
        this.options = options;
    }

    // ---- public API -----------------------------------------------------

    public String writeToString(IcfDocument document) {
        StringBuilder sb = new StringBuilder();
        writeDocument(sb, document);
        return sb.toString();
    }

    public String writeToString(IcfNode data) {
        return writeToString(toDocument(data));
    }

    public void write(IcfDocument document, Appendable out) throws IOException {
        out.append(writeToString(document));
    }

    public void write(IcfNode data, Appendable out) throws IOException {
        out.append(writeToString(data));
    }

    // ---- node -> document -----------------------------------------------

    private IcfDocument toDocument(IcfNode data) {
        SchemaInference inference = new SchemaInference(options.getScalarArrayField());
        List<IcfRecord> records = new ArrayList<>();
        IcfSchema schema;

        if (data.isArray()) {
            List<IcfNode> elements = data.elements();
            schema = elements.isEmpty() ? new IcfSchema() : inference.infer(elements.get(0));
            for (IcfNode element : elements) {
                records.add(new IcfRecord(Collections.emptyMap(), asRecordObject(element)));
            }
        } else {
            schema = inference.infer(data);
            records.add(new IcfRecord(Collections.emptyMap(), asRecordObject(data)));
        }
        return new IcfDocument(defaultMetadata(), schema, records);
    }

    private static IcfObject asRecordObject(IcfNode node) {
        if (!node.isObject()) {
            throw new IcfWriteException("A record must be an object; found " + node.getType() + ".");
        }
        return (IcfObject) node;
    }

    private static IcfMetadata defaultMetadata() {
        IcfMetadata metadata = new IcfMetadata();
        metadata.put("version", "1.1");
        metadata.put("encoding", "utf-8");
        metadata.put("delimiter", "comma");
        metadata.put("escape", "backslash");
        return metadata;
    }

    // ---- document writing -----------------------------------------------

    private void writeDocument(StringBuilder sb, IcfDocument document) {
        char delimiter = document.getMetadata().getDelimiterChar();
        char escape = document.getMetadata().getEscapeChar();
        String nl = options.getNewline();
        IcfMetadata md = document.getMetadata();

        // When checksum injection is on and the @hashmethod is computable, the stored
        // @checksum (if any) is dropped from the generic loop and a fresh one is emitted.
        String hashMethod = md.getHashMethod();
        if (hashMethod == null || hashMethod.isEmpty()) {
            hashMethod = IcfMetadata.DEFAULT_HASH_METHOD;
        }
        boolean injectChecksum = options.isComputeChecksumEnabled() && Checksums.isSupported(hashMethod);

        // @kind is emitted first; default to "icf" when the document carries no kind.
        String kind = md.getKind();
        sb.append("@kind ").append(kind == null || kind.isEmpty() ? "icf" : kind).append(nl);

        for (Map.Entry<String, String> entry : md.asMap().entrySet()) {
            String key = entry.getKey();
            // @kind already emitted above; @records is emitted below with the live count.
            if ("kind".equals(key) || "records".equals(key)) {
                continue;
            }
            // A recomputed @checksum is emitted below, so skip any stored one here.
            if (injectChecksum && "checksum".equals(key)) {
                continue;
            }
            sb.append('@').append(key);
            if (entry.getValue() != null && !entry.getValue().isEmpty()) {
                sb.append(' ').append(entry.getValue());
            }
            sb.append(nl);
        }

        // @records: honor an explicit metadata value (used by IcxGenerator to declare total
        // index entries, since records.size() doesn't capture that). Otherwise compute from
        // the actual record list so the count is always correct.
        String declaredRecords = md.get("records");
        String recordsValue = declaredRecords != null && !declaredRecords.isEmpty()
                ? declaredRecords
                : Integer.toString(document.getRecords().size());
        sb.append("@records ").append(recordsValue).append(nl);

        // @checksum (ICF spec §19): hash of the canonical content sections, excluding all
        // metadata. Computed from a default-options serialization so the value is canonical
        // and matches the ICX @sourcechecksum of the same document.
        if (injectChecksum) {
            byte[] content = canonicalContentBytes(document);
            if (content != null) {
                sb.append("@checksum ").append(Checksums.compute(hashMethod, content)).append(nl);
            }
        }

        if (document.getMetadata().hasUserMetadata()) {
            sb.append(nl).append("@metadata").append(nl).append(nl);
            for (Map.Entry<String, String> entry :
                    document.getMetadata().userMetadataAsMap().entrySet()) {
                sb.append(entry.getKey()).append(": ").append(entry.getValue()).append(nl);
            }
        }

        writeSchemas(sb, document.getSchemas(), delimiter, escape);

        if (document.hasMasters()) {
            sb.append(nl).append("@masters").append(nl);
            writeMastersSection(sb, document, delimiter, escape);
        }

        sb.append(nl).append("@data").append(nl);
        for (IcfRecord record : document.getRecords()) {
            sb.append(nl).append("@record");
            appendRecordAttributes(sb, record.getAttributes(), escape);
            sb.append(nl);
            IcfSchema recordSchema = pickSchemaFor(record, document.getSchemas());
            writeRecordData(sb, recordSchema, record.getData(), delimiter, escape);
        }
    }

    /** Emits every {@code @schema}/{@code @schema id=X} block in order. */
    private void writeSchemas(StringBuilder sb, IcfSchemas schemas, char delimiter, char escape) {
        String nl = options.getNewline();
        // When the only schema is the anonymous one, write a bare `@schema` directive.
        if (schemas.isEmpty()) {
            sb.append(nl).append("@schema").append(nl);
            return;
        }
        for (Map.Entry<String, IcfSchema> entry : schemas.asMap().entrySet()) {
            String id = entry.getKey();
            sb.append(nl).append("@schema");
            if (id != null && !id.isEmpty()) {
                sb.append(" id=").append(id);
            }
            sb.append(nl);
            for (SchemaNode node : entry.getValue().getTopLevelNodes().values()) {
                sb.append(nl);
                writeSchemaNode(sb, node, 0, delimiter, escape);
            }
        }
    }

    /** Looks up the schema a record's data should be written against. */
    private IcfSchema pickSchemaFor(IcfRecord record, IcfSchemas schemas) {
        String id = record.getSchemaId();
        if (id != null && !id.isEmpty()) {
            IcfSchema chosen = schemas.get(id);
            if (chosen != null) {
                return chosen;
            }
        }
        IcfSchema def = schemas.getDefault();
        return def == null ? new IcfSchema() : def;
    }

    private void appendRecordAttributes(StringBuilder sb, Map<String, String> attributes, char escape) {
        for (Map.Entry<String, String> attr : attributes.entrySet()) {
            sb.append(' ').append(attr.getKey()).append('=')
              .append(IcfEscaper.escapeAttribute(attr.getValue(), escape));
        }
    }

    // ---- masters section -----------------------------------------------

    private void writeMastersSection(StringBuilder sb, IcfDocument document, char delimiter, char escape) {
        String nl = options.getNewline();
        for (Map.Entry<String, IcfArray> entry : document.getMasters().asMap().entrySet()) {
            sb.append(nl);
            SchemaNode typeSchema = findMasterTypeSchema(document.getSchemas(), entry.getKey());
            writeMasterType(sb, entry.getKey(), entry.getValue(), typeSchema, delimiter, escape);
        }
    }

    /**
     * Mirrors {@code IcfParser.findMasterTypeSchema}: look under {@code masters:}
     * first, then top-level nodes, then any nested descendant (so master types
     * grouped under a parent container resolve to the right schema node).
     */
    private static SchemaNode findMasterTypeSchema(IcfSchemas schemas, String typeName) {
        for (IcfSchema s : schemas.asMap().values()) {
            SchemaNode container = s.getTopLevelNode(IcfMasters.MASTERS_NODE_NAME);
            if (container != null) {
                SchemaNode child = container.getChild(typeName);
                if (child != null) {
                    return child;
                }
            }
        }
        for (IcfSchema s : schemas.asMap().values()) {
            SchemaNode node = s.getTopLevelNode(typeName);
            if (node != null) {
                return node;
            }
        }
        for (IcfSchema s : schemas.asMap().values()) {
            SchemaNode found = findDescendantNode(s.getRoot(), typeName);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** Depth-first search for a descendant schema node by name, in declaration order. */
    private static SchemaNode findDescendantNode(SchemaNode node, String name) {
        for (SchemaNode child : node.getChildren().values()) {
            if (child.getName().equals(name)) {
                return child;
            }
            SchemaNode deeper = findDescendantNode(child, name);
            if (deeper != null) {
                return deeper;
            }
        }
        return null;
    }

    private void writeMasterType(StringBuilder sb, String typeName, IcfArray entries,
                                 SchemaNode typeSchema, char delimiter, char escape) {
        String nl = options.getNewline();
        // Spec §13: master types declared with `[]` use '-' rows; single-object masters use '='.
        // When the schema is missing (unknown type), default to '-' as the safer collection form.
        String marker = (typeSchema != null && !typeSchema.isCollection()) ? "= " : "- ";
        sb.append(escapeToken(typeName, delimiter, escape)).append(':').append(nl);
        for (IcfNode element : entries.elements()) {
            indent(sb, 1);
            sb.append(marker);
            List<String> values = new ArrayList<>();
            if (element.isObject()) {
                if (typeSchema != null && !typeSchema.getFields().isEmpty()) {
                    for (String field : typeSchema.getFields()) {
                        values.add(valueText(element.get(field), delimiter, escape));
                    }
                } else {
                    for (IcfNode v : ((IcfObject) element).fields().values()) {
                        values.add(valueText(v, delimiter, escape));
                    }
                }
            } else {
                values.add(valueText(element, delimiter, escape));
            }
            joinValues(sb, values, delimiter);
            sb.append(nl);
            writeRowAnnotations(sb, element, 1, delimiter, escape);
        }
    }

    private void joinValues(StringBuilder sb, List<String> values, char delimiter) {
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(delimiter).append(' ');
            }
            sb.append(values.get(i));
        }
    }

    // ---- schema section -------------------------------------------------

    private void writeSchemaNode(StringBuilder sb, SchemaNode node, int depth, char delimiter, char escape) {
        String nl = options.getNewline();
        indent(sb, depth);
        sb.append(escapeToken(node.getName(), delimiter, escape));
        if (node.isCollection()) {
            sb.append("[]");
        }
        sb.append(':').append(nl);

        if (!node.getFields().isEmpty()) {
            indent(sb, depth + 1);
            sb.append('[').append(joinFields(node.getFields(), delimiter, escape)).append(']').append(nl);
        }

        // Schema annotations (spec §22 order: field list, then annotations, then children).
        writeAnnotations(sb, node.getAnnotations(), depth + 1, delimiter, escape);

        for (SchemaNode child : node.getChildren().values()) {
            sb.append(nl);
            writeSchemaNode(sb, child, depth + 1, delimiter, escape);
        }
    }

    /**
     * Emits an annotation block ({@code !name:} + one {@code =} row with the
     * entries comma-joined) per annotation, at the given depth. Used for both
     * schema annotations (spec §25) and row annotations (spec §46).
     */
    private void writeAnnotations(StringBuilder sb, Map<String, List<String>> annotations,
                                  int depth, char delimiter, char escape) {
        if (annotations.isEmpty()) {
            return;
        }
        String nl = options.getNewline();
        for (Map.Entry<String, List<String>> annotation : annotations.entrySet()) {
            indent(sb, depth);
            sb.append('!').append(escapeToken(annotation.getKey(), delimiter, escape)).append(':').append(nl);
            if (!annotation.getValue().isEmpty()) {
                indent(sb, depth + 1);
                sb.append("= ");
                List<String> entries = new ArrayList<>();
                for (String entry : annotation.getValue()) {
                    entries.add(IcfEscaper.escapeValue(entry, delimiter, escape));
                }
                joinValues(sb, entries, delimiter);
                sb.append(nl);
            }
        }
    }

    /** Emits the row annotations attached to a row object right after its row (spec §46). */
    private void writeRowAnnotations(StringBuilder sb, IcfNode element, int depth,
                                     char delimiter, char escape) {
        if (element instanceof IcfObject && ((IcfObject) element).hasRowAnnotations()) {
            writeAnnotations(sb, ((IcfObject) element).getRowAnnotations(), depth, delimiter, escape);
        }
    }

    private String joinFields(List<String> fields, char delimiter, char escape) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) {
                sb.append(delimiter).append(' ');
            }
            sb.append(escapeToken(fields.get(i), delimiter, escape));
        }
        return sb.toString();
    }

    // ---- data section ---------------------------------------------------

    private void writeRecordData(StringBuilder sb, IcfSchema schema, IcfObject recordData,
                                 char delimiter, char escape) {
        String nl = options.getNewline();
        for (SchemaNode node : schema.getTopLevelNodes().values()) {
            IcfNode data = recordData.get(node.getName());
            if (data == null) {
                continue;
            }
            sb.append(nl);
            writeDataNode(sb, node, data, 0, delimiter, escape);
        }
    }

    private void writeDataNode(StringBuilder sb, SchemaNode node, IcfNode data, int depth,
                               char delimiter, char escape) {
        String nl = options.getNewline();
        indent(sb, depth);
        sb.append(escapeToken(node.getName(), delimiter, escape)).append(':').append(nl);

        if (node.isCollection()) {
            // Schema declares this node as Name[]: — the record must provide an
            // IcfArray of rows. Silently skipping a mismatch would emit a bare
            // "Name:\n" header that's hard to debug; raise instead.
            if (!data.isArray()) {
                throw new IcfWriteException("Schema declares '" + node.getName()
                        + "' as a collection but the record provides "
                        + describeShape(data) + "; pass an IcfArray of rows.");
            }
            for (IcfNode element : data.elements()) {
                writeRow(sb, node, element, depth + 1, delimiter, escape);
            }
        } else if (node.isLeaf()) {
            writeRow(sb, node, data, depth + 1, delimiter, escape);
        } else {
            // Container — the record must provide an IcfObject so the child
            // node names can be looked up. A scalar or array here can never
            // round-trip; raise rather than dropping every child.
            if (!data.isObject()) {
                throw new IcfWriteException("Schema declares '" + node.getName()
                        + "' as a container but the record provides "
                        + describeShape(data)
                        + "; pass an IcfObject whose fields match the container's children.");
            }
            for (SchemaNode child : node.getChildren().values()) {
                IcfNode childData = data.get(child.getName());
                if (childData == null) {
                    continue;
                }
                sb.append(nl);
                writeDataNode(sb, child, childData, depth + 1, delimiter, escape);
            }
        }
    }

    /** Human-readable shape label for {@link IcfWriteException} messages. */
    private static String describeShape(IcfNode data) {
        if (data == null) {
            return "no value";
        }
        switch (data.getType()) {
            case OBJECT:  return "an object";
            case ARRAY:   return "an array";
            case STRING:  return "a scalar string";
            case NULL:    return "a null";
            case MISSING: return "no value";
            default:      return "a value of type " + data.getType();
        }
    }

    private void writeRow(StringBuilder sb, SchemaNode node, IcfNode element, int depth,
                          char delimiter, char escape) {
        // Try emitting as a preformatted text block when the row's single value spans
        // multiple lines (spec §18). Falls back to a normal row otherwise.
        if (options.isTextBlocksEnabled()) {
            String multiline = singleMultilineValue(node, element);
            if (multiline != null && !containsTextBlockCollision(multiline)) {
                writeTextBlock(sb, depth, multiline);
                writeRowAnnotations(sb, element, depth, delimiter, escape);
                return;
            }
        }

        indent(sb, depth);
        // Spec §9: collection rows use '-', single-row objects use '='.
        sb.append(node.isCollection() ? "- " : "= ");
        List<String> values = new ArrayList<>();
        if (element.isObject()) {
            for (String field : node.getFields()) {
                values.add(valueText(element.get(field), delimiter, escape));
            }
        } else {
            values.add(valueText(element, delimiter, escape));
        }
        joinValues(sb, values, delimiter);
        sb.append(options.getNewline());
        writeRowAnnotations(sb, element, depth, delimiter, escape);
    }

    private String valueText(IcfNode value, char delimiter, char escape) {
        if (value == null) {
            return "";
        }
        if (value.isNull()) {
            return "null";
        }
        if (value.isString()) {
            return IcfEscaper.escapeValue(value.textValue(), delimiter, escape);
        }
        throw new IcfWriteException("Row values must be scalar; found " + value.getType() + ".");
    }

    // ---- text blocks (spec §18) -----------------------------------------

    /**
     * Returns the multiline text iff the row has exactly one scalar value that
     * contains a newline; otherwise {@code null}. Such values are emitted as
     * preformatted text blocks for readability and to avoid {@code \n} clutter.
     */
    private String singleMultilineValue(SchemaNode node, IcfNode element) {
        IcfNode candidate;
        if (element.isObject()) {
            List<String> fields = node.getFields();
            if (fields.size() != 1) {
                return null;
            }
            candidate = element.get(fields.get(0));
        } else {
            candidate = element;
        }
        if (candidate == null || !candidate.isString()) {
            return null;
        }
        String text = candidate.textValue();
        return text != null && text.indexOf('\n') >= 0 ? text : null;
    }

    /** True when the value would clash with our text-block closing marker. */
    private boolean containsTextBlockCollision(String text) {
        String closing = options.getTextBlockTag() + ">>";
        for (String line : text.split("\n", -1)) {
            if (line.trim().equals(closing)) {
                return true;
            }
        }
        return false;
    }

    private void writeTextBlock(StringBuilder sb, int depth, String text) {
        String nl = options.getNewline();
        String tag = options.getTextBlockTag();
        indent(sb, depth);
        sb.append("<<").append(tag).append(nl);
        // Each line gets the same indent as the opening tag, so the parser's
        // baseline-indent strip recovers the original value byte-for-byte.
        for (String line : text.split("\n", -1)) {
            if (line.isEmpty()) {
                sb.append(nl);
            } else {
                indent(sb, depth);
                sb.append(line).append(nl);
            }
        }
        indent(sb, depth);
        sb.append(tag).append(">>").append(nl);
    }

    // ---- helpers --------------------------------------------------------

    private void indent(StringBuilder sb, int depth) {
        int spaces = depth * options.getIndentWidth();
        for (int i = 0; i < spaces; i++) {
            sb.append(' ');
        }
    }

    private static String escapeToken(String token, char delimiter, char escape) {
        return IcfEscaper.escape(token, delimiter, escape);
    }

    // ---- canonical content (for checksums, ICF spec §19) ----------------

    /**
     * Serializes {@code document} to its canonical ICF form (default 2-space
     * indent, LF endings) and returns the bytes of the content sections only
     * (from the {@code @schema} directive onward), excluding all leading metadata
     * directives. This is the ICF spec §19 content-checksum input, shared by the
     * writer's {@code @checksum} injection and {@code IcxGenerator}'s
     * {@code @sourcechecksum}, so the two yield identical values.
     */
    static byte[] canonicalContentBytes(IcfDocument document) {
        String full = new IcfWriter().writeToString(document);
        int start = contentStartIndex(full);
        if (start < 0) {
            return null;
        }
        return full.substring(start).getBytes(StandardCharsets.UTF_8);
    }

    /** Index of the line beginning the {@code @schema} section (not {@code @schema-url}). */
    static int contentStartIndex(String text) {
        int pos = 0;
        while (pos <= text.length()) {
            int nl = text.indexOf('\n', pos);
            int end = nl < 0 ? text.length() : nl;
            String line = text.substring(pos, end).trim();
            if (line.equals("@schema") || line.startsWith("@schema ")) {
                return pos;
            }
            if (nl < 0) {
                break;
            }
            pos = nl + 1;
        }
        return -1;
    }
}
