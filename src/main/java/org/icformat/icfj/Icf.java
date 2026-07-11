package org.icformat.icfj;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.icformat.icfj.parser.IcfParser;
import org.icformat.icfj.parser.ParseResult;
import org.icformat.icfj.exception.IcfParseException;
import org.icformat.icfj.model.IcfArray;
import org.icformat.icfj.model.IcfMasters;
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.model.IcfSchema;
import org.icformat.icfj.model.IcfSchemas;
import org.icformat.icfj.model.SchemaNode;
import org.icformat.icfj.validation.IcfValidator;
import org.icformat.icfj.validation.ValidationResult;
import org.icformat.icfj.writer.IcfWriter;
import org.icformat.icfj.writer.IcxGenerator;
import org.icformat.icfj.writer.IcxOptions;
import org.icformat.icfj.writer.WriterOptions;

/**
 * Entry point for the icfj library.
 *
 * <pre>{@code
 * IcfDocument doc = Icf.parse(Paths.get("invoice_archive.icf"));
 * IcfNode data = doc.toIcfNode();
 *
 * ValidationResult result = Icf.validate(icfText);
 * if (!result.isValid()) {
 *     result.getErrors().forEach(System.out::println);
 * }
 *
 * String icf = Icf.write(myBuiltNode); // serialize back to .icf text
 * }</pre>
 *
 * <p>All input is read as UTF-8 (the ICF default encoding).
 */
public final class Icf {

    private static final IcfParser PARSER = new IcfParser();
    private static final IcfValidator VALIDATOR = new IcfValidator();
    private static final IcfWriter WRITER = new IcfWriter();
    private static final IcfWriter CHECKSUM_WRITER =
            new IcfWriter(WriterOptions.defaults().computeChecksum(true));
    private static final IcxGenerator ICX_GENERATOR = new IcxGenerator();

    private Icf() {
    }

    // ---- parse ----------------------------------------------------------

    /**
     * Parses ICF text into a document.
     *
     * @throws IcfParseException if the document contains error-level problems
     */
    public static IcfDocument parse(String text) {
        ParseResult result = PARSER.parse(text);
        boolean hasError = result.getMessages().stream()
                .anyMatch(m -> m.getSeverity() == org.icformat.icfj.validation.Severity.ERROR);
        if (hasError) {
            throw new IcfParseException(result.getMessages());
        }
        return result.getDocument();
    }

    public static IcfDocument parse(Reader reader) throws IOException {
        return parse(readAll(reader));
    }

    public static IcfDocument parse(InputStream in) throws IOException {
        return parse(new String(readBytes(in), StandardCharsets.UTF_8));
    }

    public static IcfDocument parse(Path path) throws IOException {
        return parse(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
    }

    /**
     * Parses ICF text, tolerating errors: returns a best-effort document and
     * never throws on content problems. Use {@link #validate(String)} to inspect
     * the diagnostics.
     */
    public static IcfDocument parseLenient(String text) {
        return PARSER.parse(text).getDocument();
    }

    // ---- validate -------------------------------------------------------

    public static ValidationResult validate(String text) {
        return VALIDATOR.validate(text);
    }

    public static ValidationResult validate(Reader reader) throws IOException {
        return validate(readAll(reader));
    }

    public static ValidationResult validate(InputStream in) throws IOException {
        return validate(new String(readBytes(in), StandardCharsets.UTF_8));
    }

    public static ValidationResult validate(Path path) throws IOException {
        return validate(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
    }

    /** Convenience: {@code true} when the text parses with no error-level problems. */
    public static boolean isValid(String text) {
        return validate(text).isValid();
    }

    // ---- write ----------------------------------------------------------

    /**
     * Serializes a document to ICF text using its own metadata and schema (round-trip faithful).
     *
     * @throws org.icformat.icfj.exception.IcfWriteException when a record's shape doesn't
     *         match the schema's declared kind &mdash; a collection node receives non-array
     *         data, a container node receives non-object data, or a row value resolves to
     *         a non-scalar.
     */
    public static String write(IcfDocument document) {
        return WRITER.writeToString(document);
    }

    /**
     * Serializes a programmatically built node to ICF text, inferring a schema
     * from its structure. An object is written as one record; an array as many.
     *
     * @throws org.icformat.icfj.exception.IcfWriteException if the structure cannot be represented in ICF
     */
    public static String write(IcfNode data) {
        return WRITER.writeToString(data);
    }

    public static void write(IcfDocument document, Path path) throws IOException {
        Files.write(path, write(document).getBytes(StandardCharsets.UTF_8));
    }

    public static void write(IcfNode data, Path path) throws IOException {
        Files.write(path, write(data).getBytes(StandardCharsets.UTF_8));
    }

    // ---- resolved export (ICF processing model Phase 5, since 1.2.0) -----

    /**
     * Serializes the document with Phase-5 resolution <b>baked in</b>:
     * <ul>
     *   <li>every record's data is replaced by its resolved deep copy
     *       ({@link IcfDocument#resolveRecordData} &mdash; {@code !defaults}
     *       filled into missing fields, {@code !overrides} applied per row);</li>
     *   <li>master rows are resolved the same way against their type's schema
     *       node;</li>
     *   <li>each schema node's field list is extended with the {@code !defaults}
     *       keys not already declared (declared fields first, then extras in
     *       declaration order);</li>
     *   <li><b>all annotations are dropped</b> from the output (schema and row)
     *       &mdash; their effect is now plain field data.</li>
     * </ul>
     * The input document is never mutated.
     */
    public static String writeResolved(IcfDocument document) {
        return WRITER.writeToString(resolvedCopy(document));
    }

    /** Like {@link #writeResolved(IcfDocument)}, writing UTF-8 to a file. */
    public static void writeResolved(IcfDocument document, Path path) throws IOException {
        Files.write(path, writeResolved(document).getBytes(StandardCharsets.UTF_8));
    }

    /** Builds the resolved, annotation-free copy that {@code writeResolved} serializes. */
    private static IcfDocument resolvedCopy(IcfDocument document) {
        // Observed override keys per schema node (checklist §12d.3): keys that row
        // !overrides add beyond the declared fields, from records AND master rows.
        Map<SchemaNode, List<String>> overrideKeys = collectOverrideKeys(document);
        // Schemas: copied without annotations, field lists extended with the
        // !defaults keys and the observed override keys (declared fields first,
        // then defaults-only keys, then override-only keys).
        IcfSchemas schemas = new IcfSchemas();
        for (Map.Entry<String, IcfSchema> entry : document.getSchemas().asMap().entrySet()) {
            IcfSchema schemaCopy = new IcfSchema();
            for (SchemaNode child : entry.getValue().getTopLevelNodes().values()) {
                schemaCopy.getRoot().addChild(copyResolvedSchemaNode(child, overrideKeys));
            }
            schemas.add(entry.getKey(), schemaCopy);
        }
        // Masters: deep copies with defaults + overrides baked in, annotations stripped.
        IcfMasters masters = new IcfMasters();
        for (Map.Entry<String, IcfArray> entry : document.getMasters().asMap().entrySet()) {
            SchemaNode typeSchema = findMasterTypeSchema(document.getSchemas(), entry.getKey());
            IcfArray rows = masters.putType(entry.getKey());
            for (IcfNode element : entry.getValue().elements()) {
                IcfNode copy = element.deepCopy();
                if (copy.isObject()) {
                    if (typeSchema != null) {
                        applyDefaultsAndOverrides(typeSchema, (IcfObject) copy);
                    }
                    stripRowAnnotations(copy);
                }
                rows.add(copy);
            }
        }
        // Records: resolved deep copies, annotations stripped.
        List<IcfRecord> records = new ArrayList<>();
        for (IcfRecord record : document.getRecords()) {
            IcfObject resolved = document.resolveRecordData(record);
            stripRowAnnotations(resolved);
            records.add(new IcfRecord(record.getAttributes(), resolved));
        }
        return new IcfDocument(document.getMetadata(), schemas, masters, records);
    }

    /**
     * Copies a schema node without annotations, extending its field list with
     * the {@code !defaults} keys and then the observed override keys not already
     * present (checklist §12d.3 order: declared, defaults-only, override-only).
     */
    private static SchemaNode copyResolvedSchemaNode(SchemaNode node,
                                                     Map<SchemaNode, List<String>> overrideKeys) {
        SchemaNode copy = new SchemaNode(node.getName(), node.isCollection());
        List<String> fields = new ArrayList<>(node.getFields());
        for (String key : node.getDefaults().keySet()) {
            if (!fields.contains(key)) {
                fields.add(key);
            }
        }
        List<String> observed = overrideKeys.get(node);
        if (observed != null) {
            for (String key : observed) {
                if (!fields.contains(key)) {
                    fields.add(key);
                }
            }
        }
        copy.setFields(fields);
        for (SchemaNode child : node.getChildren().values()) {
            copy.addChild(copyResolvedSchemaNode(child, overrideKeys));
        }
        return copy;
    }

    /**
     * Collects, per schema node (identity-keyed), the {@code !overrides} keys
     * observed on every record row and master row bound to that node, in
     * first-seen order.
     */
    private static Map<SchemaNode, List<String>> collectOverrideKeys(IcfDocument document) {
        Map<SchemaNode, List<String>> byNode = new java.util.IdentityHashMap<>();
        for (IcfRecord record : document.getRecords()) {
            IcfSchema schema = schemaFor(document, record);
            for (SchemaNode node : schema.getTopLevelNodes().values()) {
                IcfNode data = record.getData().get(node.getName());
                if (data != null) {
                    collectOverrideKeysInto(node, data, byNode);
                }
            }
        }
        for (Map.Entry<String, IcfArray> entry : document.getMasters().asMap().entrySet()) {
            SchemaNode typeSchema = findMasterTypeSchema(document.getSchemas(), entry.getKey());
            if (typeSchema == null) {
                continue;
            }
            for (IcfNode element : entry.getValue().elements()) {
                if (element.isObject()) {
                    addOverrideKeys(typeSchema, (IcfObject) element, byNode);
                }
            }
        }
        return byNode;
    }

    private static void collectOverrideKeysInto(SchemaNode node, IcfNode data,
                                                Map<SchemaNode, List<String>> byNode) {
        if (node.isCollection()) {
            if (data.isArray()) {
                for (IcfNode element : data.elements()) {
                    if (element.isObject()) {
                        addOverrideKeys(node, (IcfObject) element, byNode);
                    }
                }
            }
        } else if (node.isLeaf()) {
            if (data.isObject()) {
                addOverrideKeys(node, (IcfObject) data, byNode);
            }
        } else if (data.isObject()) {
            for (SchemaNode child : node.getChildren().values()) {
                IcfNode childData = data.get(child.getName());
                if (childData != null) {
                    collectOverrideKeysInto(child, childData, byNode);
                }
            }
        }
    }

    private static void addOverrideKeys(SchemaNode node, IcfObject row,
                                        Map<SchemaNode, List<String>> byNode) {
        for (String key : row.getOverrides().keySet()) {
            List<String> keys = byNode.computeIfAbsent(node, k -> new ArrayList<>());
            if (!keys.contains(key)) {
                keys.add(key);
            }
        }
    }

    /** The schema a record binds to: its {@code schema=} attribute, else the default. */
    private static IcfSchema schemaFor(IcfDocument document, IcfRecord record) {
        String id = record.getSchemaId();
        if (id != null && !id.isEmpty()) {
            IcfSchema chosen = document.getSchemas().get(id);
            if (chosen != null) {
                return chosen;
            }
        }
        return document.getSchema();
    }

    /** Same semantics as {@link IcfDocument#resolveRecordData}'s per-row step. */
    private static void applyDefaultsAndOverrides(SchemaNode node, IcfObject row) {
        for (Map.Entry<String, String> def : node.getDefaults().entrySet()) {
            if (!row.has(def.getKey())) {
                row.put(def.getKey(), def.getValue());
            }
        }
        for (Map.Entry<String, String> override : row.getOverrides().entrySet()) {
            row.put(override.getKey(), override.getValue());
        }
    }

    /** Recursively removes row annotations (they are baked into plain values now). */
    private static void stripRowAnnotations(IcfNode node) {
        if (node.isObject()) {
            ((IcfObject) node).clearRowAnnotations();
            for (IcfNode child : node.fields().values()) {
                stripRowAnnotations(child);
            }
        } else if (node.isArray()) {
            for (IcfNode element : node.elements()) {
                stripRowAnnotations(element);
            }
        }
    }

    /**
     * Mirrors the parser/writer master-type lookup order: legacy {@code masters:}
     * container child, then top-level nodes, then a depth-first descendant search.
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

    // ---- write with checksum -------------------------------------------

    /**
     * Like {@link #write(IcfDocument)}, but computes and emits a fresh
     * {@code @checksum} over the canonical content (spec §19) using the document's
     * {@code @hashmethod} (default {@code sha256}), replacing any stored value.
     * If the {@code @hashmethod} is not registered with
     * {@link org.icformat.icfj.checksum.Checksums}, no checksum is emitted.
     */
    public static String writeWithChecksum(IcfDocument document) {
        return CHECKSUM_WRITER.writeToString(document);
    }

    /** Like {@link #write(IcfNode)}, but also emits a computed {@code @checksum} (spec §19). */
    public static String writeWithChecksum(IcfNode data) {
        return CHECKSUM_WRITER.writeToString(data);
    }

    public static void writeWithChecksum(IcfDocument document, Path path) throws IOException {
        Files.write(path, writeWithChecksum(document).getBytes(StandardCharsets.UTF_8));
    }

    public static void writeWithChecksum(IcfNode data, Path path) throws IOException {
        Files.write(path, writeWithChecksum(data).getBytes(StandardCharsets.UTF_8));
    }

    // ---- ICX (companion index) -----------------------------------------

    /**
     * Builds an {@link IcfDocument} that represents the ICX index of {@code source}.
     * Serialize it with {@link #write(IcfDocument)} (or one of its overloads) to
     * produce the {@code .icx} text.
     *
     * <p>The {@code Line}, {@code Offset}, {@code Size} and {@code Checksum} index
     * fields are emitted as empty strings; supply the source text via
     * {@link #generateIcx(IcfDocument, String, String)} to populate them.
     */
    public static IcfDocument generateIcx(IcfDocument source) {
        return ICX_GENERATOR.generate(source);
    }

    /** Same as {@link #generateIcx(IcfDocument)} but also writes an {@code @source} directive. */
    public static IcfDocument generateIcx(IcfDocument source, String sourceFileName) {
        return ICX_GENERATOR.generate(source, sourceFileName);
    }

    /**
     * Builds the ICX index and populates positional fields (line, byte offset, size,
     * SHA-256 checksum) for each record by re-scanning {@code sourceText}. Also emits
     * {@code @sourcebytes} (ICX v1.2 §5).
     */
    public static IcfDocument generateIcx(IcfDocument source, String sourceFileName, String sourceText) {
        return ICX_GENERATOR.generate(source, sourceFileName, sourceText);
    }

    /**
     * Like {@link #generateIcx(IcfDocument, String, String)} with explicit
     * {@link IcxOptions} for the ICX v1.2 {@code Tags} / {@code Summary}
     * features (tag harvesting toggle, tag provider, summary provider).
     */
    public static IcfDocument generateIcx(IcfDocument source, String sourceFileName, String sourceText,
                                          IcxOptions options) {
        return ICX_GENERATOR.generate(source, sourceFileName, sourceText, options);
    }

    // ---- io helpers -----------------------------------------------------

    private static String readAll(Reader reader) throws IOException {
        StringBuilder sb = new StringBuilder();
        char[] buffer = new char[8192];
        int read;
        while ((read = reader.read(buffer)) != -1) {
            sb.append(buffer, 0, read);
        }
        return sb.toString();
    }

    private static byte[] readBytes(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}
