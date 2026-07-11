package org.icformat.icfj.writer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.icformat.icfj.Icf;
import org.icformat.icfj.IcfDocument;
import org.icformat.icfj.IcfRecord;
import org.icformat.icfj.model.IcfArray;
import org.icformat.icfj.model.IcfMasters;
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.model.IcfSchema;
import org.icformat.icfj.model.SchemaNode;
import org.junit.jupiter.api.Test;

class IcxGeneratorTest {

    private String sampleIcfText() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/invoice_with_masters.icf")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // ---- structure of the generated IcxDocument -------------------------

    @Test
    void buildsIndexDocumentFromSource() throws IOException {
        String icfText = sampleIcfText();
        IcfDocument source = Icf.parse(icfText);

        IcfDocument icx = Icf.generateIcx(source);

        // Metadata: ICX version present (spec v1.2 since icfj 1.2.0), no @source when not supplied.
        assertEquals("1.2", icx.getMetadata().getVersion());
        assertNull(icx.getMetadata().get("source"));

        // Master indexes mirror the source masters.
        IcfMasters masters = icx.getMasters();
        assertTrue(masters.hasType("Vendor"));
        assertEquals(2, masters.getType("Vendor").size());
        assertEquals("VEN001", masters.getType("Vendor").get(0).path("RecordID").asText());
        assertEquals("VEN002", masters.getType("Vendor").get(1).path("RecordID").asText());
        assertEquals("PRJ001", masters.getType("Project").get(0).path("RecordID").asText());

        // Schema declares every type (masters AND record types) as top-level collections
        // sharing the same six index fields — matches the new ICX style in spec §20.
        IcfSchema schema = icx.getSchema();
        assertNull(schema.getTopLevelNode(IcfMasters.MASTERS_NODE_NAME));

        // The fixture's Invoice records carry Vendor:/Project: references, so the
        // optional ICX v1.2 Tags column is harvested and appended to EVERY type.
        java.util.List<String> expectedFields = new java.util.ArrayList<>(IcxGenerator.INDEX_FIELDS);
        expectedFields.add(IcxGenerator.TAGS_FIELD);

        SchemaNode vendorType = schema.getTopLevelNode("Vendor");
        assertNotNull(vendorType);
        assertTrue(vendorType.isCollection());
        assertEquals(expectedFields, vendorType.getFields());

        SchemaNode invoiceType = schema.getTopLevelNode("Invoice");
        assertNotNull(invoiceType);
        assertTrue(invoiceType.isCollection());
        assertEquals(expectedFields, invoiceType.getFields());

        // Records: a single synthetic record grouping index rows by type.
        assertEquals(1, icx.getRecordCount());
        IcfRecord recordIndex = icx.getRecord(0);
        IcfArray invoiceIndex = (IcfArray) recordIndex.getData().get("Invoice");
        assertEquals(2, invoiceIndex.size());
        assertEquals("INV001", invoiceIndex.get(0).path("RecordID").asText());
        assertEquals("INV002", invoiceIndex.get(1).path("RecordID").asText());

        // Positional fields are empty when no source text is provided.
        assertEquals("", invoiceIndex.get(0).path("Line").asText());
        assertEquals("", invoiceIndex.get(0).path("Checksum").asText());
    }

    // ---- @source directive ---------------------------------------------

    @Test
    void emitsSourceDirectiveWhenFilenameProvided() throws IOException {
        IcfDocument source = Icf.parse(sampleIcfText());
        IcfDocument icx = Icf.generateIcx(source, "invoice_with_masters.icf");

        assertEquals("invoice_with_masters.icf", icx.getMetadata().get("source"));
        String text = Icf.write(icx);
        assertTrue(text.contains("@source invoice_with_masters.icf"), () -> text);
    }

    // ---- positional fields populated from source text -------------------

    @Test
    void populatesLineOffsetSizeAndChecksumFromSourceText() throws IOException {
        String icfText = sampleIcfText();
        IcfDocument source = Icf.parse(icfText);

        IcfDocument icx = Icf.generateIcx(source, "invoice_with_masters.icf", icfText);

        IcfArray invoiceIndex = (IcfArray) icx.getRecord(0).getData().get("Invoice");
        IcfObject inv001 = (IcfObject) invoiceIndex.get(0);

        int line = Integer.parseInt(inv001.path("Line").asText());
        int offset = Integer.parseInt(inv001.path("Offset").asText());
        int size = Integer.parseInt(inv001.path("Size").asText());
        String checksum = inv001.path("Checksum").asText();

        // The first @record id=INV001 line, located precisely in the source text.
        String[] lines = icfText.split("\r\n|\r|\n", -1);
        assertTrue(line >= 1 && line <= lines.length);
        assertTrue(lines[line - 1].trim().startsWith("@record id=INV001"),
                () -> "expected @record line, got: " + lines[line - 1]);
        assertTrue(offset >= 0 && offset < icfText.getBytes(StandardCharsets.UTF_8).length);
        assertTrue(size > 0, "record body size should be positive");
        assertTrue(checksum.startsWith("sha256:") && checksum.length() == "sha256:".length() + 64,
                () -> "unexpected checksum: " + checksum);
    }

    // ---- writes via the standard writer --------------------------------

    @Test
    void icxRoundTripsThroughStandardIcfParser() throws IOException {
        IcfDocument source = Icf.parse(sampleIcfText());
        IcfDocument icx = Icf.generateIcx(source, "invoice_with_masters.icf");

        String icxText = Icf.write(icx);
        assertTrue(Icf.isValid(icxText), () -> "generated ICX must be valid ICF:\n" + icxText);

        // Section ordering: @schema → @masters → @data
        int schemaIdx  = icxText.indexOf("@schema");
        int mastersIdx = icxText.indexOf("@masters");
        int dataIdx    = icxText.indexOf("@data");
        assertTrue(schemaIdx < mastersIdx && mastersIdx < dataIdx, () -> icxText);

        IcfDocument reparsed = Icf.parse(icxText);
        assertEquals(2, reparsed.getMasters().getType("Vendor").size());
        IcfArray invoiceIndex = (IcfArray) reparsed.getRecord(0).getData().get("Invoice");
        assertEquals(2, invoiceIndex.size());
        assertEquals("INV001", invoiceIndex.get(0).path("RecordID").asText());
    }

    @Test
    void generatedIcxDeclaresVersion12AndRoundTripsDiagnosticFree() throws IOException {
        // ICX spec v1.2 (checklist §12c): the generator declares @version 1.2 and,
        // because it emits per-type collections (never the reserved index[] name),
        // its output parses back with zero diagnostics — no RESERVED_OBJECT_NAME,
        // and no version-gate warning (the ICF gate is skipped for @kind icx).
        IcfDocument icx = Icf.generateIcx(Icf.parse(sampleIcfText()), "invoice_with_masters.icf");
        assertEquals("1.2", icx.getMetadata().getVersion());
        assertEquals(IcxGenerator.DEFAULT_ICX_VERSION, icx.getMetadata().getVersion());

        String icxText = Icf.write(icx);
        assertTrue(icxText.contains("@version 1.2"), () -> icxText);

        org.icformat.icfj.validation.ValidationResult result = Icf.validate(icxText);
        assertTrue(result.getErrors().isEmpty(), () -> result.toString());
        assertFalse(result.getMessages().stream()
                .anyMatch(m -> "RESERVED_OBJECT_NAME".equals(m.getCode())),
                () -> result.toString());
    }

    // ---- record-type override via attribute ----------------------------

    @Test
    void recordTypeAttributeOverridesInferredType() {
        // Records have no payload top-level node; rely on `type=` attribute.
        String icf = String.join("\n",
                "@schema",
                "Doc:",
                "  [id]",
                "@data",
                "@record id=A1 type=Invoice",
                "Doc:",
                "  = A1",
                "@record id=B1 type=Receipt",
                "Doc:",
                "  = B1");

        IcfDocument icx = Icf.generateIcx(Icf.parse(icf));
        IcfObject root = icx.getRecord(0).getData();
        assertTrue(root.has("Invoice"));
        assertTrue(root.has("Receipt"));
        assertEquals(1, ((IcfArray) root.get("Invoice")).size());
        assertEquals(1, ((IcfArray) root.get("Receipt")).size());
    }

    // ---- @hashmethod and checksum plumbing (ICX spec §4) ----------------

    @Test
    void declaresSha256HashMethodByDefault() throws IOException {
        IcfDocument icx = Icf.generateIcx(Icf.parse(sampleIcfText()));
        assertEquals("sha256", icx.getMetadata().getHashMethod());
        // The fixture declares no @checksum, so @sourcechecksum is computed from the
        // canonical content with the default method.
        String sourceChecksum = icx.getMetadata().getSourceChecksum();
        assertNotNull(sourceChecksum);
        assertTrue(sourceChecksum.startsWith("sha256:"), () -> sourceChecksum);
        // No literal source text was supplied → no full-file checksum.
        assertNull(icx.getMetadata().getSourceFileChecksum());
    }

    @Test
    void inheritsHashMethodAndCopiesSourceChecksum() {
        String icf = String.join("\n",
                "@kind icf",
                "@hashmethod md5",
                "@checksum md5:0123456789abcdef0123456789abcdef",
                "@schema",
                "Doc:",
                "  [id]",
                "@data",
                "@record id=A1",
                "Doc:",
                "  = A1");

        IcfDocument icx = Icf.generateIcx(Icf.parse(icf));
        // @hashmethod is reused from the source ICF.
        assertEquals("md5", icx.getMetadata().getHashMethod());
        // The source ICF's @checksum becomes the ICX's @sourcechecksum.
        assertEquals("md5:0123456789abcdef0123456789abcdef",
                icx.getMetadata().getSourceChecksum());

        // Both survive a round-trip through the standard writer/parser.
        IcfDocument reparsed = Icf.parse(Icf.write(icx));
        assertEquals("md5", reparsed.getMetadata().getHashMethod());
        assertEquals("md5:0123456789abcdef0123456789abcdef",
                reparsed.getMetadata().getSourceChecksum());
    }

    @Test
    void computesFullFileChecksumFromSourceText() throws IOException {
        String icfText = sampleIcfText();
        IcfDocument icx = Icf.generateIcx(Icf.parse(icfText), "invoice_with_masters.icf", icfText);

        String fileChecksum = icx.getMetadata().getSourceFileChecksum();
        // @sourcefilechecksum is the hash of the whole literal ICF file.
        assertEquals(
                org.icformat.icfj.checksum.Checksums.compute(
                        "sha256", icfText.getBytes(StandardCharsets.UTF_8)),
                fileChecksum);
    }

    @Test
    void honorsHashMethodForAllChecksums() {
        String icf = String.join("\n",
                "@kind icf",
                "@hashmethod md5",
                "@schema",
                "Doc:",
                "  [id]",
                "@data",
                "@record id=A1",
                "Doc:",
                "  = A1");

        IcfDocument icx = Icf.generateIcx(Icf.parse(icf), "doc.icf", icf);

        assertEquals("md5", icx.getMetadata().getHashMethod());
        assertTrue(icx.getMetadata().getSourceChecksum().startsWith("md5:"),
                () -> icx.getMetadata().getSourceChecksum());
        assertTrue(icx.getMetadata().getSourceFileChecksum().startsWith("md5:"),
                () -> icx.getMetadata().getSourceFileChecksum());

        // Per-record checksum also uses md5.
        IcfArray docIndex = (IcfArray) icx.getRecord(0).getData().get("Doc");
        assertTrue(docIndex.get(0).path("Checksum").asText().startsWith("md5:"),
                () -> docIndex.get(0).path("Checksum").asText());
    }

    @Test
    void leavesChecksumsEmptyForReservedHashMethod() {
        String icf = String.join("\n",
                "@kind icf",
                "@hashmethod xxh3",
                "@schema",
                "Doc:",
                "  [id]",
                "@data",
                "@record id=A1",
                "Doc:",
                "  = A1");

        IcfDocument icx = Icf.generateIcx(Icf.parse(icf), "doc.icf", icf);

        // Reserved (not-yet-computable) method: declared, but no values computed.
        assertEquals("xxh3", icx.getMetadata().getHashMethod());
        assertNull(icx.getMetadata().getSourceChecksum());
        assertNull(icx.getMetadata().getSourceFileChecksum());
        IcfArray docIndex = (IcfArray) icx.getRecord(0).getData().get("Doc");
        assertEquals("", docIndex.get(0).path("Checksum").asText());
    }

    @Test
    void registeredCustomHashMethodFlowsThroughGeneration() {
        String icf = String.join("\n",
                "@kind icf",
                "@hashmethod crc32c",
                "@schema",
                "Doc:",
                "  [id]",
                "@data",
                "@record id=A1",
                "Doc:",
                "  = A1");

        try {
            // Register a stand-in crc32c provider; the generator should now use it.
            org.icformat.icfj.checksum.Checksums.register(
                    "crc32c", (data, off, len) -> new byte[] {0x00, 0x11, 0x22, 0x33});

            IcfDocument icx = Icf.generateIcx(Icf.parse(icf), "doc.icf", icf);

            assertEquals("crc32c", icx.getMetadata().getHashMethod());
            assertEquals("crc32c:00112233", icx.getMetadata().getSourceFileChecksum());
            assertEquals("crc32c:00112233", icx.getMetadata().getSourceChecksum());
            IcfArray docIndex = (IcfArray) icx.getRecord(0).getData().get("Doc");
            assertEquals("crc32c:00112233", docIndex.get(0).path("Checksum").asText());
        } finally {
            org.icformat.icfj.checksum.Checksums.unregister("crc32c");
        }
    }

    // ---- documents with no records / no masters ------------------------

    @Test
    void handlesDocumentWithNoMasters() {
        String icf = String.join("\n",
                "@schema",
                "doc:",
                "  [id]",
                "@data",
                "@record id=X1",
                "doc:",
                "  = X1");

        IcfDocument icx = Icf.generateIcx(Icf.parse(icf));
        // No @masters in source → no masters container in ICX schema, no ICX masters.
        assertFalse(icx.hasMasters());
        assertNull(icx.getSchema().getTopLevelNode(IcfMasters.MASTERS_NODE_NAME));
        // doc records grouped under the type "doc" (the first top-level node name).
        assertTrue(icx.getRecord(0).getData().has("doc"));
    }
}
