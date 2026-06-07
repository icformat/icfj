package org.icformat.icfj;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import org.icformat.icfj.model.IcfMasters;
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.model.IcfSchema;
import org.icformat.icfj.model.IcfSchemas;
import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/**
 * Covers the v1 ICF spec additions: the {@code @metadata} section, multiple
 * {@code @schema id=...} blocks, the {@code schema=} record attribute,
 * top-level master collections (new style), and {@code -} master row markers.
 */
class MultiSchemaTest {

    private String sampleIcf() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/multi_schema.icf")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // ---- @metadata section ----------------------------------------------

    @Test
    void parsesUserDefinedMetadata() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());

        assertTrue(doc.getMetadata().hasUserMetadata());
        assertEquals("DMS Export", doc.getMetadata().getUserMetadata("title"));
        assertEquals("Mixed document export from Docuventa DMS",
                doc.getMetadata().getUserMetadata("description"));
        assertEquals("Administrator", doc.getMetadata().getUserMetadata("creator"));
        assertEquals(3, doc.getMetadata().userMetadataAsMap().size());
    }

    @Test
    void rejectsMetadataLineWithoutColon() {
        String icf = String.join("\n",
                "@metadata",
                "title without colon",
                "@schema",
                "doc:",
                "  [x]",
                "@data");
        ValidationResult result = Icf.validate(icf);
        assertFalse(result.isValid());
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "UNEXPECTED_METADATA_LINE".equals(m.getCode())));
    }

    // ---- multiple schemas -----------------------------------------------

    @Test
    void parsesTwoSchemasKeyedById() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());
        IcfSchemas schemas = doc.getSchemas();

        assertEquals(2, schemas.size());
        Set<String> ids = schemas.ids();
        assertTrue(ids.contains("Masters"));
        assertTrue(ids.contains("Invoice"));

        IcfSchema masters = schemas.get("Masters");
        assertNotNull(masters);
        // Top-level collections in the Masters schema.
        assertTrue(masters.getTopLevelNode("Vendor").isCollection());
        assertEquals(3, masters.getTopLevelNode("Project").getFields().size());

        IcfSchema invoice = schemas.get("Invoice");
        assertNotNull(invoice);
        assertNotNull(invoice.getTopLevelNode("folderdata"));
        assertNotNull(invoice.getTopLevelNode("documentindex"));
    }

    @Test
    void defaultSchemaIsTheFirstWhenNoneAnonymous() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());
        // First defined was id=Masters.
        assertNotNull(doc.getSchemas().getDefault());
        assertTrue(doc.getSchemas().getDefault().getTopLevelNode("Vendor") != null);
    }

    @Test
    void unknownSchemaIdOnRecordRaisesError() {
        String icf = String.join("\n",
                "@schema id=One",
                "Foo:",
                "  [x]",
                "@data",
                "@record schema=Missing id=R1",
                "Foo:",
                "  = ok");
        ValidationResult result = Icf.validate(icf);
        assertFalse(result.isValid());
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "UNKNOWN_SCHEMA_ID".equals(m.getCode())),
                () -> result.toString());
    }

    // ---- record schema selection ---------------------------------------

    @Test
    void recordIsParsedAgainstItsDeclaredSchema() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());

        IcfRecord first = doc.getRecord(0);
        assertEquals("Invoice", first.getSchemaId());

        IcfNode data = first.getData();
        assertEquals("F001", data.path("folderdata").path("folderid").asText());
        assertEquals("INV-2026-001",
                data.path("documentindex").path("InvoiceNo").asText());
        // Master reference values survive intact (no over-escaping of `:`).
        assertEquals("Vendor:VEN100",
                data.path("documentindex").path("VendorRef").asText());
    }

    // ---- @masters with new "-" row markers and top-level collections ----

    @Test
    void mastersWithDashRowsResolveAgainstAnySchema() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());
        IcfMasters masters = doc.getMasters();

        assertEquals(2, masters.typeCount());
        assertEquals(2, masters.getType("Vendor").size());
        IcfObject vendor = masters.find("Vendor", "VEN100");
        assertNotNull(vendor);
        assertEquals("9876543210", vendor.path("Phone").asText());

        // Reference resolution still works against the new top-level masters schema.
        IcfObject project = masters.resolveReference("Project:PRJ005");
        assertNotNull(project);
        assertEquals("Delta Infra", project.path("Party").asText());
    }

    @Test
    void acceptsBothEqualsAndDashAsMasterRowMarker() {
        String icf = String.join("\n",
                "@schema",
                "Vendor[]:",
                "  [VendorID, Name]",
                "@masters",
                "Vendor:",
                "  = VEN001, OldStyle",
                "  - VEN002, NewStyle",
                "@data");
        IcfMasters masters = Icf.parse(icf).getMasters();
        assertEquals(2, masters.getType("Vendor").size());
        assertEquals("OldStyle", masters.find("Vendor", "VEN001").path("Name").asText());
        assertEquals("NewStyle", masters.find("Vendor", "VEN002").path("Name").asText());
    }

    // ---- round-trip ----------------------------------------------------

    @Test
    void roundTripsMultiSchemaDocument() throws IOException {
        IcfDocument original = Icf.parse(sampleIcf());

        String written = Icf.write(original);
        assertTrue(Icf.isValid(written), () -> "written must be valid:\n" + written);

        // Section order: header → @metadata → schemas → @masters → @data.
        int metaIdx     = written.indexOf("@metadata");
        int firstSchema = written.indexOf("@schema");
        int mastersIdx  = written.indexOf("@masters");
        int dataIdx     = written.indexOf("@data");
        assertTrue(metaIdx > 0 && metaIdx < firstSchema, () -> written);
        assertTrue(firstSchema < mastersIdx && mastersIdx < dataIdx, () -> written);

        // Schemas are emitted with ids.
        assertTrue(written.contains("@schema id=Masters"), () -> written);
        assertTrue(written.contains("@schema id=Invoice"), () -> written);
        // Records carry their schema attribute.
        assertTrue(written.contains("@record schema=Invoice id=DOC1001"), () -> written);
        // Masters are written with the new "-" prefix.
        assertTrue(written.contains("- VEN100"), () -> written);

        // And the data tree survives the round-trip.
        IcfDocument reparsed = Icf.parse(written);
        assertEquals(original.toIcfNode(), reparsed.toIcfNode());
        assertEquals(2, reparsed.getSchemas().size());
        assertEquals(2, reparsed.getMasters().typeCount());
    }

    // ---- built-from-scratch path ---------------------------------------

    @Test
    void builtDocumentWithUserMetadataIsRoundTrippable() {
        org.icformat.icfj.model.IcfMetadata md = new org.icformat.icfj.model.IcfMetadata();
        md.put("version", "1.0");
        md.put("delimiter", "comma");
        md.put("escape", "backslash");
        md.putUserMetadata("title", "Built doc");
        md.putUserMetadata("creator", "Test");

        IcfSchema schema = new IcfSchema();
        org.icformat.icfj.model.SchemaNode invoice =
                new org.icformat.icfj.model.SchemaNode("Invoice", false);
        invoice.setFields(java.util.Arrays.asList("id", "amount"));
        schema.getRoot().addChild(invoice);

        IcfObject data = IcfNode.object();
        data.putObject("Invoice").put("id", "INV-1").put("amount", 100L);

        IcfDocument doc = new IcfDocument(md, schema,
                java.util.Collections.singletonList(new IcfRecord(
                        java.util.Collections.emptyMap(), data)));

        String written = Icf.write(doc);
        assertTrue(written.contains("@metadata"), () -> written);
        assertTrue(written.contains("title: Built doc"), () -> written);

        IcfDocument reparsed = Icf.parse(written);
        assertEquals("Built doc", reparsed.getMetadata().getUserMetadata("title"));
        assertEquals("INV-1", reparsed.toIcfNode().path("Invoice").path("id").asText());
        // No @metadata user keys leak into the standard directive map.
        assertNull(reparsed.getMetadata().get("title"));
    }
}
