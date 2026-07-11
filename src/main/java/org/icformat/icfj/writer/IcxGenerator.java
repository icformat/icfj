package org.icformat.icfj.writer;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    /** The ICX spec version declared on generated index documents (ICX spec §5/§11). */
    public static final String DEFAULT_ICX_VERSION = "1.1";

    /** The six index fields each ICX row carries (ICX spec §6). */
    public static final List<String> INDEX_FIELDS = Collections.unmodifiableList(
            Arrays.asList("RecordID", "UUID", "Line", "Offset", "Size", "Checksum"));

    /** Reserved attribute on a source record that overrides the inferred record type. */
    public static final String RECORD_TYPE_ATTRIBUTE = "type";

    /** The new spec-defined attribute for selecting a schema; preferred for grouping. */
    public static final String SCHEMA_ATTRIBUTE = "schema";

    private static final String DEFAULT_RECORD_TYPE = "record";

    public IcfDocument generate(IcfDocument source) {
        return generate(source, null, null);
    }

    public IcfDocument generate(IcfDocument source, String sourceFileName) {
        return generate(source, sourceFileName, null);
    }

    /**
     * @param source         the ICF document to index.
     * @param sourceFileName written as {@code @source} in the ICX metadata; pass {@code null} to omit.
     * @param sourceText     the raw ICF text. When supplied, the generator scans it to populate
     *                       per-record {@code Line}, {@code Offset}, {@code Size} and
     *                       {@code Checksum} (using the document's {@code @hashmethod}), and
     *                       computes {@code @sourcefilechecksum}. Pass {@code null} to leave the
     *                       per-record positional fields empty.
     */
    public IcfDocument generate(IcfDocument source, String sourceFileName, String sourceText) {
        IcfMetadata metadata = buildMetadata(source.getMetadata(), sourceFileName);
        String hashMethod = metadata.get("hashmethod");
        IcfSchema schema = new IcfSchema();
        IcfMasters masters = new IcfMasters();
        List<IcfRecord> records = new ArrayList<>();

        SourceScan scan = sourceText == null ? null : SourceScan.scan(sourceText, hashMethod);

        buildMasterIndexes(source, schema, masters);
        buildRecordIndexes(source, schema, records, scan);

        // Total index entries: every master row + every source record.
        int totalEntries = masters.totalEntryCount() + source.getRecords().size();
        metadata.put("records", Integer.toString(totalEntries));

        addComputedChecksums(metadata, source, sourceText, hashMethod);

        return new IcfDocument(metadata, schema, masters, records);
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

    private void buildMasterIndexes(IcfDocument source, IcfSchema schema, IcfMasters masters) {
        if (source.getMasters().isEmpty()) {
            return;
        }
        // New ICX style (spec §20): master types are top-level collections with the shared
        // [RecordID, UUID, Line, Offset, Size, Checksum] fields, rather than children of a
        // legacy `masters:` container.
        for (Map.Entry<String, IcfArray> entry : source.getMasters().asMap().entrySet()) {
            String typeName = entry.getKey();
            SchemaNode typeSchema = new SchemaNode(typeName, true);
            typeSchema.setFields(new ArrayList<>(INDEX_FIELDS));
            schema.getRoot().addChild(typeSchema);

            IcfArray rows = masters.putType(typeName);
            for (IcfNode masterEntry : entry.getValue().elements()) {
                rows.add(buildIndexRow(primaryKeyOf(masterEntry), "", null));
            }
        }
    }

    // ---- records --------------------------------------------------------

    private void buildRecordIndexes(IcfDocument source, IcfSchema schema,
                                    List<IcfRecord> records, SourceScan scan) {
        List<IcfRecord> sourceRecords = source.getRecords();
        if (sourceRecords.isEmpty()) {
            return;
        }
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
                rows.add(buildIndexRow(nullToEmpty(record.getId()),
                        nullToEmpty(record.getUuid()), position));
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
