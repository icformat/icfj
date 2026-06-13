package org.icformat.icfj.writer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

import org.icformat.icfj.Icf;
import org.icformat.icfj.IcfDocument;
import org.icformat.icfj.IcfRecord;
import org.icformat.icfj.checksum.Checksums;
import org.icformat.icfj.exception.IcfWriteException;
import org.icformat.icfj.model.IcfArray;
import org.icformat.icfj.model.IcfMetadata;
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.model.IcfSchema;
import org.icformat.icfj.model.SchemaNode;
import org.junit.jupiter.api.Test;

class IcfWriterTest {

    private String sampleIcf() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/invoice.icf")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void roundTripsParsedDocumentSemantically() throws IOException {
        IcfDocument original = Icf.parse(sampleIcf());

        String written = Icf.write(original);
        assertTrue(Icf.isValid(written), () -> "written ICF should be valid:\n" + written);

        IcfDocument reparsed = Icf.parse(written);
        // The data tree must survive the parse -> write -> parse cycle unchanged.
        assertEquals(original.toIcfNode(), reparsed.toIcfNode());
    }

    @Test
    void writesAndReparsesABuiltNode() {
        IcfObject root = IcfNode.object();
        root.putObject("vendor")
            .put("VendorID", "VEN001")
            .putNull("Phone")
            .put("Email", "vendor@example.com");

        IcfArray lines = root.putArray("items");
        lines.addObject().put("sku", "A1").put("qty", 100);
        lines.addObject().put("sku", "A2").put("qty", 50);

        String icf = Icf.write(root);

        // Sanity-check the emitted text shape.
        assertTrue(icf.contains("@schema"));
        assertTrue(icf.contains("items[]:"), () -> icf);
        // Spec §9: collection rows use '-', single-row objects use '='.
        assertTrue(icf.contains("- A1, 100"), () -> icf);

        // And it parses back to the same data.
        IcfNode reparsed = Icf.parse(icf).toIcfNode();
        assertEquals(root, reparsed);
    }

    @Test
    void escapesSpecialCharactersInValues() {
        IcfObject root = IcfNode.object();
        root.putObject("vendor")
            .put("name", "ABC Traders, South Zone")  // comma must be escaped
            .put("path", "C:\\Invoices");            // backslash + colon

        String icf = Icf.write(root);
        assertTrue(icf.contains("ABC Traders\\, South Zone"), () -> icf);

        // Round-trips to the original (unescaped) values.
        IcfNode vendor = Icf.parse(icf).toIcfNode().path("vendor");
        assertEquals("ABC Traders, South Zone", vendor.path("name").asText());
        assertEquals("C:\\Invoices", vendor.path("path").asText());
    }

    @Test
    void preservesNullVersusEmpty() {
        IcfObject root = IcfNode.object();
        root.putObject("v").putNull("a").put("b", "");

        IcfNode v = Icf.parse(Icf.write(root)).toIcfNode().path("v");
        assertTrue(v.path("a").isNull());
        assertTrue(v.path("b").isString());
        assertEquals("", v.path("b").asText());
    }

    @Test
    void scalarArrayBecomesSingleFieldRows() {
        IcfObject root = IcfNode.object();
        root.putArray("tags").add("urgent").add("q2");

        String icf = Icf.write(root);
        IcfNode tags = Icf.parse(icf).toIcfNode().path("tags");

        assertTrue(tags.isArray());
        assertEquals(2, tags.size());
        // Scalars round-trip into single-field objects (ICF has no scalar arrays).
        assertEquals("urgent", tags.get(0).path("value").asText());
        assertEquals("q2", tags.get(1).path("value").asText());
    }

    @Test
    void writesMultipleRecordsFromArray() {
        IcfArray records = IcfNode.array();
        records.addObject().putObject("doc").put("id", "D1").put("title", "First");
        records.addObject().putObject("doc").put("id", "D2").put("title", "Second");

        String icf = Icf.write(records);
        IcfDocument doc = Icf.parse(icf);

        assertEquals(2, doc.getRecordCount());
        assertEquals("First", doc.getRecord(0).getData().path("doc").path("title").asText());
        assertEquals("D2", doc.getRecord(1).getData().path("doc").path("id").asText());
    }

    // ---- write-time @checksum injection (spec §19) ----------------------

    @Test
    void doesNotEmitChecksumByDefault() throws IOException {
        // invoice.icf declares no @checksum; the default writer must not invent one.
        String written = Icf.write(Icf.parse(sampleIcf()));
        assertTrue(!written.contains("@checksum"), () -> written);
    }

    @Test
    void injectsComputedChecksumWhenEnabled() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());

        String written = new IcfWriter(WriterOptions.defaults().computeChecksum(true))
                .writeToString(doc);

        String expected = Checksums.compute("sha256", IcfWriter.canonicalContentBytes(doc));
        assertTrue(written.contains("@checksum " + expected), () -> written);
        // Still valid ICF and the data is unchanged.
        assertTrue(Icf.isValid(written), () -> written);
        assertEquals(doc.toIcfNode(), Icf.parse(written).toIcfNode());
    }

    @Test
    void writtenIcfChecksumMatchesIcxSourceChecksum() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());

        String written = new IcfWriter(WriterOptions.defaults().computeChecksum(true))
                .writeToString(doc);
        String icfChecksum = Checksums.compute("sha256", IcfWriter.canonicalContentBytes(doc));
        assertTrue(written.contains("@checksum " + icfChecksum));

        // The ICX's @sourcechecksum is defined as "the same value as @checksum in the ICF file".
        IcfDocument icx = Icf.generateIcx(doc);
        assertEquals(icfChecksum, icx.getMetadata().getSourceChecksum());
    }

    @Test
    void recomputedChecksumReplacesStoredValueExactlyOnce() {
        String icf = String.join("\n",
                "@kind icf",
                "@checksum sha256:staleplaceholdervalue",
                "@schema",
                "Doc:",
                "  [id]",
                "@data",
                "@record id=A1",
                "Doc:",
                "  = A1");

        IcfDocument doc = Icf.parse(icf);
        String written = new IcfWriter(WriterOptions.defaults().computeChecksum(true))
                .writeToString(doc);

        String expected = Checksums.compute("sha256", IcfWriter.canonicalContentBytes(doc));
        assertTrue(written.contains("@checksum " + expected), () -> written);
        assertTrue(!written.contains("staleplaceholdervalue"), () -> written);
        assertEquals(1, countOccurrences(written, "@checksum "), () -> written);
    }

    @Test
    void honorsHashMethodForWrittenChecksum() {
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

        IcfDocument doc = Icf.parse(icf);
        String written = new IcfWriter(WriterOptions.defaults().computeChecksum(true))
                .writeToString(doc);

        String expected = Checksums.compute("md5", IcfWriter.canonicalContentBytes(doc));
        assertTrue(written.contains("@checksum " + expected), () -> written);
        assertTrue(expected.startsWith("md5:"), () -> expected);
    }

    @Test
    void facadeWriteWithChecksumMatchesOptionsPath() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());

        String viaFacade = Icf.writeWithChecksum(doc);
        String viaOptions = new IcfWriter(WriterOptions.defaults().computeChecksum(true))
                .writeToString(doc);
        assertEquals(viaOptions, viaFacade);

        String expected = Checksums.compute("sha256", IcfWriter.canonicalContentBytes(doc));
        assertTrue(viaFacade.contains("@checksum " + expected), () -> viaFacade);
        // Plain Icf.write stays checksum-free.
        assertTrue(!Icf.write(doc).contains("@checksum"));
    }

    @Test
    void facadeWriteWithChecksumWorksForBuiltNode() {
        IcfObject root = IcfNode.object();
        root.putObject("doc").put("id", "D1").put("title", "First");

        String icf = Icf.writeWithChecksum(root);
        assertTrue(icf.contains("@checksum sha256:"), () -> icf);
        assertTrue(Icf.isValid(icf), () -> icf);
        assertEquals(root, Icf.parse(icf).toIcfNode());
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    @Test
    void rejectsObjectMixingScalarsAndContainers() {
        IcfObject root = IcfNode.object();
        // 'invoiceNo' (scalar) sits beside 'vendor' (object) at the same level.
        root.put("invoiceNo", "INV-001");
        root.putObject("vendor").put("name", "Acme");

        IcfWriteException ex = assertThrows(IcfWriteException.class, () -> Icf.write(root));
        assertTrue(ex.getMessage().contains("invoiceNo") || ex.getMessage().contains("scalar"),
                () -> ex.getMessage());
    }

    // ---- shape-mismatch checks on the IcfDocument write path -----------

    @Test
    void rejectsCollectionSchemaWhenRecordProvidesAnObject() {
        // Schema says items[] (a collection of {name, qty} rows), but the
        // record provides an IcfObject under "items" instead of an IcfArray.
        // Pre-fix this silently emitted "items:\n" with zero rows; now it
        // raises so the drift surfaces immediately.
        IcfSchema schema = new IcfSchema();
        SchemaNode items = new SchemaNode("items", true);
        items.setFields(Arrays.asList("name", "qty"));
        schema.getRoot().addChild(items);

        IcfObject record = IcfNode.object();
        record.putObject("items").put("name", "Widget").put("qty", "10");

        IcfDocument doc = new IcfDocument(new IcfMetadata(), schema,
                Collections.singletonList(new IcfRecord(Collections.emptyMap(), record)));

        IcfWriteException ex = assertThrows(IcfWriteException.class, () -> Icf.write(doc));
        String msg = ex.getMessage();
        assertTrue(msg.contains("'items'"), () -> msg);
        assertTrue(msg.contains("collection"), () -> msg);
        assertTrue(msg.contains("object"), () -> msg);
    }

    @Test
    void rejectsContainerSchemaWhenRecordProvidesAnArray() {
        // Schema says indexdata: is a container with masterindex / documentindex
        // children; the record drops an IcfArray there. Pre-fix every child got
        // silently skipped.
        IcfSchema schema = new IcfSchema();
        SchemaNode indexdata = new SchemaNode("indexdata", false);
        SchemaNode masterindex = new SchemaNode("masterindex", false);
        masterindex.setFields(Arrays.asList("ProjectID"));
        indexdata.addChild(masterindex);
        schema.getRoot().addChild(indexdata);

        IcfObject record = IcfNode.object();
        record.putArray("indexdata").addObject().put("ProjectID", "PRJ001");

        IcfDocument doc = new IcfDocument(new IcfMetadata(), schema,
                Collections.singletonList(new IcfRecord(Collections.emptyMap(), record)));

        IcfWriteException ex = assertThrows(IcfWriteException.class, () -> Icf.write(doc));
        String msg = ex.getMessage();
        assertTrue(msg.contains("'indexdata'"), () -> msg);
        assertTrue(msg.contains("container"), () -> msg);
        assertTrue(msg.contains("array"), () -> msg);
    }

    @Test
    void rejectsContainerSchemaWhenRecordProvidesAScalar() {
        // Same container mismatch but with a scalar value — exercise the
        // "describe the shape" branch for IcfString.
        IcfSchema schema = new IcfSchema();
        SchemaNode indexdata = new SchemaNode("indexdata", false);
        SchemaNode masterindex = new SchemaNode("masterindex", false);
        masterindex.setFields(Arrays.asList("ProjectID"));
        indexdata.addChild(masterindex);
        schema.getRoot().addChild(indexdata);

        IcfObject record = IcfNode.object();
        record.put("indexdata", "oops");

        IcfDocument doc = new IcfDocument(new IcfMetadata(), schema,
                Collections.singletonList(new IcfRecord(Collections.emptyMap(), record)));

        IcfWriteException ex = assertThrows(IcfWriteException.class, () -> Icf.write(doc));
        String msg = ex.getMessage();
        assertTrue(msg.contains("'indexdata'"), () -> msg);
        assertTrue(msg.contains("container"), () -> msg);
        assertTrue(msg.contains("scalar"), () -> msg);
    }
}
