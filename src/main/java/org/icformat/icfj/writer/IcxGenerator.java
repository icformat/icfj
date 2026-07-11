package org.icformat.icfj.writer;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.icformat.icfj.IcfDocument;
import org.icformat.icfj.IcfRecord;
import org.icformat.icfj.checksum.Checksums;
import org.icformat.icfj.model.IcfArray;
import org.icformat.icfj.model.IcfMasters;
import org.icformat.icfj.model.IcfMetadata;
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.model.IcfSchema;
import org.icformat.icfj.model.SchemaNode;

/**
 * Builds the ICX (Indent Comma Index) companion of an ICF document as another
 * {@link IcfDocument} so it can be serialized with the standard {@link IcfWriter}.
 *
 * <p>The output models ICX's two index regions:
 * <ul>
 *   <li><b>Master indexes</b> &mdash; one ICX master per source master type,
 *       with one row per source master entry.</li>
 *   <li><b>Record indexes</b> &mdash; source records grouped by record type
 *       (preferring the {@code type=} attribute, else the first top-level node
 *       name) become one top-level collection per type, each holding one index
 *       row per record.</li>
 * </ul>
 *
 * <p>Each index row carries the six fields from ICX specification section 5:
 * {@code [RecordID, UUID, Line, Offset, Size, Checksum]}. When the source text
 * is supplied to {@link #generate(IcfDocument, String, String)}, the parser
 * re-scans it to populate {@code Line}/{@code Offset}/{@code Size}/{@code Checksum}
 * for each record; the {@code Checksum} uses the document's {@code @hashmethod}
 * (default {@code sha256}). With no source text, those four fields are emitted as
 * empty strings (the spec describes them as advisory).
 *
 * <p>Generated ICX uses standard ICF row syntax ({@code = a, b, c}) rather than
 * the spec's bare-row example, so it round-trips through this library's parser
 * and remains valid ICF.
 */
public final class IcxGenerator {

    /** The ICX spec version declared on generated index documents (ICX spec §5/§14). */
    public static final String DEFAULT_ICX_VERSION = "1.2";

    /** The six core index fields each ICX row carries (ICX spec §6). */
    public static final List<String> INDEX_FIELDS = Collections.unmodifiableList(
            Arrays.asList("RecordID", "UUID", "Line", "Offset", "Size", "Checksum"));

    /** Optional ICX v1.2 index field: search keywords for the row (ICX spec §7). */
    public static final String TAGS_FIELD = "Tags";

    /** Optional ICX v1.2 index field: one-line synopsis of the record (ICX spec §8). */
    public static final String SUMMARY_FIELD = "Summary";

    /** Record attribute the generator reads summaries from (ICX spec §8). */
    public static final String SUMMARY_ATTRIBUTE = "summary";

    /** Reserved attribute on a source record that overrides the inferred record type. */
    public static final String RECORD_TYPE_ATTRIBUTE = "type";

    /** The new spec-defined attribute for selecting a schema; preferred for grouping. */
    public static final String SCHEMA_ATTRIBUTE = "schema";

    private static final String DEFAULT_RECORD_TYPE = "record";

    /** Same shape as the parser's reference candidate (ICF spec §44). */
    private static final Pattern REFERENCE_CANDIDATE =
            Pattern.compile("^[A-Za-z_][A-Za-z0-9_.\\-]*:\\S+$");

    public IcfDocument generate(IcfDocument source) {
        return generate(source, null, null, null);
    }

    public IcfDocument generate(IcfDocument source, String sourceFileName) {
        return generate(source, sourceFileName, null, null);
    }

    public IcfDocument generate(IcfDocument source, String sourceFileName, String sourceText) {
        return generate(source, sourceFileName, sourceText, null);
    }

    /**
     * @param source         the ICF document to index.
     * @param sourceFileName written as {@code @source} in the ICX metadata; pass {@code null} to omit.
     * @param sourceText     the raw ICF text. When supplied, the generator scans it to populate
     *                       per-record {@code Line}, {@code Offset}, {@code Size} and
     *                       {@code Checksum} (using the document's {@code @hashmethod}), and
     *                       computes {@code @sourcefilechecksum} and {@code @sourcebytes}. Pass
     *                       {@code null} to leave the per-record positional fields empty.
     * @param options        tag/summary options (ICX v1.2 §7–§8); {@code null} for defaults.
     */
    public IcfDocument generate(IcfDocument source, String sourceFileName, String sourceText,
                                IcxOptions options) {
        IcxOptions opts = options == null ? IcxOptions.defaults() : options;
        IcfMetadata metadata = buildMetadata(source.getMetadata(), sourceFileName);
        String hashMethod = metadata.get("hashmethod");
        IcfSchema schema = new IcfSchema();
        IcfMasters masters = new IcfMasters();
        List<IcfRecord> records = new ArrayList<>();
        List<IndexedRow> indexedRows = new ArrayList<>();

        SourceScan scan = sourceText == null ? null : SourceScan.scan(sourceText, hashMethod);

        buildMasterIndexes(source, schema, masters, opts, indexedRows);
        buildRecordIndexes(source, schema, records, scan, opts, indexedRows);
        applyOptionalColumns(schema, indexedRows);

        // Total index entries: every master row + every source record.
        int totalEntries = masters.totalEntryCount() + source.getRecords().size();
        metadata.put("records", Integer.toString(totalEntries));

        addComputedChecksums(metadata, source, sourceText, hashMethod);

        return new IcfDocument(metadata, schema, masters, records);
    }

    // ---- tags & summaries (ICX v1.2 §7–§8) --------------------------------

    /**
     * Joins tags into a {@code Tags} cell value (ICX v1.2 §7): tags are joined
     * with {@code +}; a literal {@code +} or the escape character inside a tag
     * is escaped with the escape character. Default escape is {@code \}.
     */
    public static String joinTags(List<String> tags) {
        return joinTags(tags, '\\');
    }

    /** As {@link #joinTags(List)} with an explicit escape character. */
    public static String joinTags(List<String> tags, char escapeChar) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (String tag : tags) {
            if (!first) {
                sb.append('+');
            }
            first = false;
            for (int i = 0; i < tag.length(); i++) {
                char c = tag.charAt(i);
                if (c == escapeChar || c == '+') {
                    sb.append(escapeChar);
                }
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Splits a {@code Tags} cell value back into tags (inverse of {@link #joinTags(List)}). */
    public static List<String> splitTags(String cell) {
        return splitTags(cell, '\\');
    }

    /** As {@link #splitTags(String)} with an explicit escape character. */
    public static List<String> splitTags(String cell, char escapeChar) {
        if (cell == null || cell.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> tags = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < cell.length(); i++) {
            char c = cell.charAt(i);
            if (c == escapeChar && i + 1 < cell.length()) {
                current.append(cell.charAt(i + 1));
                i++;
                continue;
            }
            if (c == '+') {
                tags.add(current.toString());
                current.setLength(0);
                continue;
            }
            current.append(c);
        }
        tags.add(current.toString());
        return tags;
    }

    /** One built index row plus the optional-column values computed for it. */
    private static final class IndexedRow {
        final IcfObject row;
        final List<String> tags;
        final String summary;

        IndexedRow(IcfObject row, List<String> tags, String summary) {
            this.row = row;
            this.tags = tags;
            this.summary = summary;
        }
    }

    /**
     * Appends the optional {@code Tags} / {@code Summary} columns (ICX v1.2 §6):
     * each column is added to <b>every</b> index type's field list, but only when
     * at least one row in the whole document has content for it; all rows then
     * carry a (possibly empty) cell. A source with no harvested tags and no
     * summaries keeps the plain six-field layout.
     */
    private void applyOptionalColumns(IcfSchema schema, List<IndexedRow> rows) {
        boolean anyTags = false;
        boolean anySummary = false;
        for (IndexedRow r : rows) {
            anyTags |= !r.tags.isEmpty();
            anySummary |= !r.summary.isEmpty();
        }
        if (!anyTags && !anySummary) {
            return;
        }
        for (SchemaNode node : schema.getTopLevelNodes().values()) {
            if (anyTags) {
                node.getFields().add(TAGS_FIELD);
            }
            if (anySummary) {
                node.getFields().add(SUMMARY_FIELD);
            }
        }
        for (IndexedRow r : rows) {
            if (anyTags) {
                r.row.put(TAGS_FIELD, joinTags(r.tags));
            }
            if (anySummary) {
                r.row.put(SUMMARY_FIELD, r.summary);
            }
        }
    }

    /**
     * Harvests typed master references from a source node (ICX v1.2 §7): every
     * string value shaped {@code Type:Id} whose type is a declared master type
     * of the source document becomes a tag. De-duplicated, order preserving.
     */
    private static List<String> harvestTags(IcfNode node, Set<String> masterTypes) {
        LinkedHashSet<String> tags = new LinkedHashSet<>();
        collectTags(node, masterTypes, tags);
        return new ArrayList<>(tags);
    }

    private static void collectTags(IcfNode node, Set<String> masterTypes, LinkedHashSet<String> out) {
        if (node.isString()) {
            String value = node.textValue();
            if (value != null && REFERENCE_CANDIDATE.matcher(value).matches()
                    && masterTypes.contains(value.substring(0, value.indexOf(':')))) {
                out.add(value);
            }
        } else if (node.isObject()) {
            for (IcfNode child : node.fields().values()) {
                collectTags(child, masterTypes, out);
            }
        } else if (node.isArray()) {
            for (IcfNode element : node.elements()) {
                collectTags(element, masterTypes, out);
            }
        }
    }

    /** Record tags: harvested references plus application-provided extras, de-duplicated. */
    private List<String> recordTags(IcfRecord record, Set<String> masterTypes, IcxOptions opts) {
        LinkedHashSet<String> tags = new LinkedHashSet<>();
        if (opts.isHarvestTagsEnabled()) {
            collectTags(record.getData(), masterTypes, tags);
        }
        if (opts.getTagProvider() != null) {
            List<String> extra = opts.getTagProvider().apply(record);
            if (extra != null) {
                for (String tag : extra) {
                    if (tag != null && !tag.isEmpty()) {
                        tags.add(tag);
                    }
                }
            }
        }
        return new ArrayList<>(tags);
    }

    /** Record summary: provider result wins, else the {@code summary=} attribute, else empty. */
    private String recordSummary(IcfRecord record, IcxOptions opts) {
        if (opts.getSummaryProvider() != null) {
            String provided = opts.getSummaryProvider().apply(record);
            if (provided != null) {
                return provided;
            }
        }
        String attr = record.getAttribute(SUMMARY_ATTRIBUTE);
        return attr == null ? "" : attr;
    }

    /**
     * Fills in the file-level checksum directives (ICX spec §4) when the chosen
     * {@code @hashmethod} is computable:
     * <ul>
     *   <li>{@code @sourcechecksum} &mdash; the ICF content checksum (schema +
     *       masters + data, excluding metadata; ICF spec §19). Only computed when
     *       the source ICF did not declare a {@code @checksum} for us to copy.</li>
     *   <li>{@code @sourcefilechecksum} &mdash; the full source ICF file checksum,
     *       computed only when the literal {@code sourceText} is supplied.</li>
     * </ul>
     * The ICX's own {@code @checksum} is a self-referential file checksum and is
     * computed at serialization time, not here.
     */
    private void addComputedChecksums(IcfMetadata metadata, IcfDocument source,
                                      String sourceText, String hashMethod) {
        // @sourcebytes (ICX v1.2 §5): UTF-8 byte length of the literal source
        // text — a cheap staleness check for offsets. Independent of hash support.
        if (sourceText != null) {
            metadata.put("sourcebytes",
                    Integer.toString(sourceText.getBytes(StandardCharsets.UTF_8).length));
        }
        if (!Checksums.isSupported(hashMethod)) {
            return;
        }
        if (metadata.get("sourcechecksum") == null) {
            byte[] content = IcfWriter.canonicalContentBytes(source);
            if (content != null) {
                metadata.put("sourcechecksum", Checksums.compute(hashMethod, content));
            }
        }
        if (sourceText != null) {
            metadata.put("sourcefilechecksum",
                    Checksums.compute(hashMethod, sourceText.getBytes(StandardCharsets.UTF_8)));
        }
    }

    // ---- masters --------------------------------------------------------

    private void buildMasterIndexes(IcfDocument source, IcfSchema schema, IcfMasters masters,
                                    IcxOptions opts, List<IndexedRow> indexedRows) {
        if (source.getMasters().isEmpty()) {
            return;
        }
        Set<String> masterTypes = source.getMasters().getTypes();
        // Explicit per-type ICX style (ICX spec §6): master types are top-level collections
        // with the shared [RecordID, UUID, Line, Offset, Size, Checksum] fields, rather than
        // children of a legacy `masters:` container.
        for (Map.Entry<String, IcfArray> entry : source.getMasters().asMap().entrySet()) {
            String typeName = entry.getKey();
            SchemaNode typeSchema = new SchemaNode(typeName, true);
            typeSchema.setFields(new ArrayList<>(INDEX_FIELDS));
            schema.getRoot().addChild(typeSchema);

            IcfArray rows = masters.putType(typeName);
            for (IcfNode masterEntry : entry.getValue().elements()) {
                IcfObject row = buildIndexRow(primaryKeyOf(masterEntry), "", null);
                rows.add(row);
                // A master→master FK in the source row becomes a tag (ICX v1.2 §7).
                List<String> tags = opts.isHarvestTagsEnabled()
                        ? harvestTags(masterEntry, masterTypes)
                        : new ArrayList<>();
                // Master entries have no attributes: summary is provider/empty only,
                // and the record-typed provider cannot apply — always empty.
                indexedRows.add(new IndexedRow(row, tags, ""));
            }
        }
    }

    // ---- records --------------------------------------------------------

    private void buildRecordIndexes(IcfDocument source, IcfSchema schema,
                                    List<IcfRecord> records, SourceScan scan,
                                    IcxOptions opts, List<IndexedRow> indexedRows) {
        List<IcfRecord> sourceRecords = source.getRecords();
        if (sourceRecords.isEmpty()) {
            return;
        }
        Set<String> masterTypes = source.getMasters().getTypes();
        Map<String, List<Integer>> byType = groupRecordsByType(sourceRecords);
        IcfObject recordRoot = IcfNode.object();

        for (Map.Entry<String, List<Integer>> entry : byType.entrySet()) {
            String typeName = entry.getKey();
            SchemaNode typeSchema = new SchemaNode(typeName, true); // collection of index rows
            typeSchema.setFields(new ArrayList<>(INDEX_FIELDS));
            schema.getRoot().addChild(typeSchema);

            IcfArray rows = recordRoot.putArray(typeName);
            for (int globalIndex : entry.getValue()) {
                IcfRecord record = sourceRecords.get(globalIndex);
                Position position = scan == null ? null : scan.positionFor(globalIndex);
                IcfObject row = buildIndexRow(nullToEmpty(record.getId()),
                        nullToEmpty(record.getUuid()), position);
                rows.add(row);
                indexedRows.add(new IndexedRow(row,
                        recordTags(record, masterTypes, opts),
                        recordSummary(record, opts)));
            }
        }
        records.add(new IcfRecord(Collections.emptyMap(), recordRoot));
    }

    private Map<String, List<Integer>> groupRecordsByType(List<IcfRecord> records) {
        Map<String, List<Integer>> byType = new LinkedHashMap<>();
        for (int i = 0; i < records.size(); i++) {
            String type = recordTypeOf(records.get(i));
            byType.computeIfAbsent(type, k -> new ArrayList<>()).add(i);
        }
        return byType;
    }

    private String recordTypeOf(IcfRecord record) {
        // Prefer the new spec-defined `schema=` attribute (spec §11), then the legacy
        // `type=` attribute, then the record's first top-level node name.
        String schema = record.getAttribute(SCHEMA_ATTRIBUTE);
        if (schema != null && !schema.isEmpty()) {
            return schema;
        }
        String explicit = record.getAttribute(RECORD_TYPE_ATTRIBUTE);
        if (explicit != null && !explicit.isEmpty()) {
            return explicit;
        }
        List<String> topLevel = record.getData().fieldNames();
        return topLevel.isEmpty() ? DEFAULT_RECORD_TYPE : topLevel.get(0);
    }

    // ---- helpers --------------------------------------------------------

    private IcfMetadata buildMetadata(IcfMetadata sourceMetadata, String sourceFileName) {
        IcfMetadata md = new IcfMetadata();
        // Per the latest spec, every ICX file declares @kind icx as its first directive.
        md.put("kind", "icx");
        md.put("version", DEFAULT_ICX_VERSION);
        if (sourceFileName != null && !sourceFileName.isEmpty()) {
            md.put("source", sourceFileName);
        }
        copyIfPresent(sourceMetadata, md, "created");
        copyIfPresent(sourceMetadata, md, "modified");
        // ICX has its own @revision (the index's own version). The source ICF's revision goes
        // into the ICX-specific @sourcerevision directive (ICX spec §4).
        String sourceRev = sourceMetadata.get("revision");
        if (sourceRev != null && !sourceRev.isEmpty()) {
            md.put("sourcerevision", sourceRev);
        }
        // @hashmethod: reuse the source ICF's algorithm when it declares one (ICX spec §4),
        // otherwise declare the default the per-record checksums are actually computed with.
        String hashMethod = sourceMetadata.get("hashmethod");
        md.put("hashmethod", hashMethod != null && !hashMethod.isEmpty()
                ? hashMethod
                : IcfMetadata.DEFAULT_HASH_METHOD);
        // The source ICF's content checksum becomes @sourcechecksum (ICX spec §4). The ICX's
        // own @checksum and the full-file @sourcefilechecksum are computed checksums; they are
        // left to the checksum-computation pass and are not seeded here.
        String sourceChecksum = sourceMetadata.get("checksum");
        if (sourceChecksum != null && !sourceChecksum.isEmpty()) {
            md.put("sourcechecksum", sourceChecksum);
        }
        return md;
    }

    private void copyIfPresent(IcfMetadata source, IcfMetadata target, String name) {
        String value = source.get(name);
        if (value != null && !value.isEmpty()) {
            target.put(name, value);
        }
    }

    private IcfObject buildIndexRow(String recordId, String uuid, Position position) {
        IcfObject row = IcfNode.object();
        row.put("RecordID", recordId);
        row.put("UUID", uuid);
        row.put("Line",     position == null ? "" : Integer.toString(position.line));
        row.put("Offset",   position == null ? "" : Integer.toString(position.offset));
        row.put("Size",     position == null ? "" : Integer.toString(position.size));
        row.put("Checksum", position == null ? "" : position.checksum);
        return row;
    }

    private static String primaryKeyOf(IcfNode entry) {
        if (!entry.isObject()) {
            return "";
        }
        IcfObject object = (IcfObject) entry;
        List<String> names = object.fieldNames();
        if (names.isEmpty()) {
            return "";
        }
        return object.path(names.get(0)).asText();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    // ---- source text scanning ------------------------------------------

    /** Per-record positional info derived from a re-scan of the source ICF text. */
    private static final class Position {
        final int line;
        final int offset;
        final int size;
        final String checksum;

        Position(int line, int offset, int size, String checksum) {
            this.line = line;
            this.offset = offset;
            this.size = size;
            this.checksum = checksum;
        }
    }

    /**
     * Walks the source ICF text once to record where each {@code @record} starts
     * (line + byte offset), how many bytes its body occupies, and a checksum of
     * that body computed with the document's {@code @hashmethod}. Byte offsets
     * assume LF line endings (the ICF canonical form); CRLF sources will be off
     * by one byte per preceding line.
     */
    private static final class SourceScan {

        private final int[] lines;
        private final int[] offsets;
        private final int[] sizes;
        private final String[] checksums;

        private SourceScan(int[] lines, int[] offsets, int[] sizes, String[] checksums) {
            this.lines = lines;
            this.offsets = offsets;
            this.sizes = sizes;
            this.checksums = checksums;
        }

        static SourceScan scan(String text, String hashMethod) {
            boolean canHash = Checksums.isSupported(hashMethod);
            String[] textLines = text.split("\r\n|\r|\n", -1);
            int[] lineByteOffsets = new int[textLines.length];
            int offset = 0;
            for (int i = 0; i < textLines.length; i++) {
                lineByteOffsets[i] = offset;
                offset += textLines[i].getBytes(StandardCharsets.UTF_8).length;
                if (i < textLines.length - 1) {
                    offset += 1; // assume LF
                }
            }

            List<Integer> recordLineIndexes = new ArrayList<>();
            for (int i = 0; i < textLines.length; i++) {
                if (textLines[i].trim().startsWith("@record")) {
                    recordLineIndexes.add(i);
                }
            }

            int n = recordLineIndexes.size();
            int[] lines = new int[n];
            int[] offsets = new int[n];
            int[] sizes = new int[n];
            String[] checksums = new String[n];

            byte[] textBytes = text.getBytes(StandardCharsets.UTF_8);

            for (int r = 0; r < n; r++) {
                int recordLineIdx = recordLineIndexes.get(r);
                int bodyStartLine = recordLineIdx + 1;
                int bodyEndLineExclusive = (r + 1 < n)
                        ? recordLineIndexes.get(r + 1)
                        : textLines.length;

                int bodyStartByte = bodyStartLine < textLines.length
                        ? lineByteOffsets[bodyStartLine]
                        : textBytes.length;
                int bodyEndByte = bodyEndLineExclusive < textLines.length
                        ? lineByteOffsets[bodyEndLineExclusive]
                        : textBytes.length;

                lines[r] = recordLineIdx + 1; // 1-based
                offsets[r] = lineByteOffsets[recordLineIdx];
                sizes[r] = Math.max(0, bodyEndByte - bodyStartByte);
                checksums[r] = canHash
                        ? Checksums.compute(hashMethod, textBytes, bodyStartByte, sizes[r])
                        : "";
            }
            return new SourceScan(lines, offsets, sizes, checksums);
        }

        Position positionFor(int recordIndex) {
            if (recordIndex < 0 || recordIndex >= lines.length) {
                return null;
            }
            return new Position(lines[recordIndex], offsets[recordIndex],
                    sizes[recordIndex], checksums[recordIndex]);
        }
    }
}
