package org.icformat.icfj;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.validation.Severity;
import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

class IcfParserTest {

    private String sampleIcf() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/invoice.icf")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void parsesSpecExampleIntoExpectedNode() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());

        assertEquals(1, doc.getRecordCount());
        IcfNode json = doc.toIcfNode();
        assertTrue(json.isObject(), "single record should map to an object");

        assertEquals("F001", json.path("dmsdata").path("folderid").asText());
        assertEquals("DOC1001", json.path("dmsdata").path("documentid").asText());

        assertEquals("pdf", json.path("filedata").path("extension").asText());
        assertEquals("245120", json.path("filedata").path("filesize").asText());

        IcfNode master = json.path("indexdata").path("masterindex");
        assertEquals("PRJ001", master.path("Project").path("ProjectID").asText());
        assertEquals("Coimbatore", master.path("Project").path("Location").asText());
        assertEquals("vendor@example.com", master.path("Vendor").path("Email").asText());

        assertEquals("INV-2026-001",
                json.path("indexdata").path("documentindex").path("InvoiceNo").asText());

        IcfNode billItems = json.path("indexdata").path("lineindex").path("BillItems");
        assertTrue(billItems.isArray());
        assertEquals(2, billItems.size());
        assertEquals("Cement", billItems.get(0).path("Item").asText());
        assertEquals("Steel Rod", billItems.get(1).path("Item").asText());
        assertEquals("50", billItems.get(1).path("Quantity").asText());

        IcfNode gst = json.path("indexdata").path("lineindex").path("GSTDetails");
        assertEquals(2, gst.size());
        assertEquals("5040", gst.get(1).path("GSTAmount").asText());
    }

    @Test
    void specExampleValidatesCleanly() throws IOException {
        ValidationResult result = Icf.validate(sampleIcf());
        assertTrue(result.isValid(), () -> "expected valid, got: " + result);
    }

    @Test
    void readsMetadataDirectives() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());
        assertEquals("1.0", doc.getMetadata().getVersion());
        assertEquals("utf-8", doc.getMetadata().getEncoding());
        assertEquals(',', doc.getMetadata().getDelimiterChar());
        assertEquals('\\', doc.getMetadata().getEscapeChar());
    }

    @Test
    void handlesEscapingNullAndEmptyValues() {
        String icf = String.join("\n",
                "@version 1.0",
                "@schema",
                "vendor:",
                "  [VendorID, Name, Phone, Email]",
                "@data",
                "@record",
                "vendor:",
                "  = VEN001, ABC Traders\\, South Zone, , vendor@example.com");

        IcfDocument doc = Icf.parse(icf);
        IcfNode vendor = doc.toIcfNode().path("vendor");

        assertEquals("ABC Traders, South Zone", vendor.path("Name").asText());
        assertEquals("", vendor.path("Phone").asText());
        assertEquals("vendor@example.com", vendor.path("Email").asText());
    }

    @Test
    void nullLiteralBecomesNullNode() {
        String icf = String.join("\n",
                "@schema",
                "vendor:",
                "  [VendorID, Phone, Email]",
                "@data",
                "@record",
                "vendor:",
                "  = VEN001, null, vendor@example.com");

        IcfNode vendor = Icf.parse(icf).toIcfNode().path("vendor");
        assertTrue(vendor.path("Phone").isNull(), "literal 'null' should be a null node");
        assertEquals("vendor@example.com", vendor.path("Email").asText());
    }

    @Test
    void multipleRecordsBecomeArray() {
        String icf = String.join("\n",
                "@schema",
                "doc:",
                "  [id, title]",
                "@data",
                "@record",
                "doc:",
                "  = D1, First",
                "@record",
                "doc:",
                "  = D2, Second");

        IcfDocument doc = Icf.parse(icf);
        assertEquals(2, doc.getRecordCount());
        IcfNode json = doc.toIcfNode();
        assertTrue(json.isArray());
        assertEquals("First", json.get(0).path("doc").path("title").asText());
        assertEquals("D2", json.get(1).path("doc").path("id").asText());
    }

    @Test
    void detectsFieldCountMismatch() {
        String icf = String.join("\n",
                "@schema",
                "doc:",
                "  [id, title, author]",
                "@data",
                "@record",
                "doc:",
                "  = D1, OnlyTitle");

        ValidationResult result = Icf.validate(icf);
        assertFalse(result.isValid());
        assertTrue(result.getErrors().stream()
                        .anyMatch(m -> "FIELD_COUNT_MISMATCH".equals(m.getCode())),
                () -> "expected FIELD_COUNT_MISMATCH, got: " + result);
    }

    @Test
    void detectsMissingSchema() {
        String icf = String.join("\n",
                "@version 1.0",
                "@data",
                "@record",
                "doc:",
                "  = D1");

        ValidationResult result = Icf.validate(icf);
        assertFalse(result.isValid());
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "NO_SCHEMA".equals(m.getCode())));
    }

    @Test
    void recordAttributesAreCaptured() {
        String icf = String.join("\n",
                "@schema",
                "doc:",
                "  [id]",
                "@data",
                "@record id=D001 revision=3",
                "doc:",
                "  = D1");

        IcfDocument doc = Icf.parse(icf);
        IcfRecord record = doc.getRecord(0);
        assertEquals("D001", record.getId());
        assertEquals("3", record.getAttribute("revision"));
        // Attributes are metadata, not part of the data JSON.
        assertFalse(doc.toIcfNode().has("id"));
    }

    @Test
    void unknownNodeReportsErrorButKeepsData() {
        String icf = String.join("\n",
                "@schema",
                "doc:",
                "  [id]",
                "@data",
                "@record",
                "mystery:",
                "  = X1");

        ValidationResult result = Icf.validate(icf);
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "UNKNOWN_NODE".equals(m.getCode())));

        IcfNode json = Icf.parseLenient(icf).toIcfNode();
        assertEquals("X1", json.path("mystery").path("field1").asText());
    }

    @Test
    void warningsDoNotInvalidate() throws IOException {
        // A tab in indentation is a warning, not an error.
        String icf = "@schema\ndoc:\n\t[id]\n@data\n@record\ndoc:\n\t= D1";
        ValidationResult result = Icf.validate(icf);
        assertTrue(result.hasWarnings());
        assertTrue(result.getWarnings().stream()
                .anyMatch(m -> m.getSeverity() == Severity.WARNING));
    }
}
