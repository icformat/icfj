package org.icformat.icfj.writer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import org.icformat.icfj.Icf;
import org.icformat.icfj.IcfDocument;
import org.icformat.icfj.model.IcfArray;
import org.icformat.icfj.model.SchemaNode;
import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/**
 * ICX spec v1.2 generator features (upgrade checklist §12c): Tags harvesting
 * (incl. master→master FK tags), Summary from attribute/provider, the
 * only-when-nonempty column rule, joinTags/splitTags, and @sourcebytes.
 */
class IcxV12Test {

    private static String doc(String... lines) {
        return String.join("\n", lines);
    }

    /** Source with masters (incl. a master→master FK), references and a summary attribute. */
    private static String taggedSource() {
        return doc(
                "@schema",
                "masters:",
                "  Vendor:",
                "    [VendorID, Name]",
                "  Project:",
                "    [ProjectID, Name, VendorRef]",
                "Invoice:",
                "  [InvoiceNo, VendorRef, ProjectRef]",
                "@masters",
                "Vendor:",
                "  = V001, ABC Traders",
                "Project:",
                "  = P001, XYZ Project, Vendor:V001",
                "@data",
                "@record id=INV001 summary=Cement\\ supply\\ invoice",
                "Invoice:",
                "  = INV-1, Vendor:V001, Project:P001");
    }

    @Test
    void harvestsTagsFromRecordsAndMasterRows() {
        IcfDocument icx = Icf.generateIcx(Icf.parse(taggedSource()));

        // Master→master FK becomes a tag on the Project master index row.
        IcfArray projectRows = icx.getMasters().getType("Project");
        assertEquals("Vendor:V001", projectRows.get(0).path(IcxGenerator.TAGS_FIELD).asText());

        // The Vendor master row has no references — empty (padded) Tags cell.
        assertEquals("", icx.getMasters().getType("Vendor").get(0)
                .path(IcxGenerator.TAGS_FIELD).asText());

        // The record's two references become a '+'-joined Tags cell, in order.
        IcfArray invoiceRows = (IcfArray) icx.getRecord(0).getData().get("Invoice");
        assertEquals("Vendor:V001+Project:P001",
                invoiceRows.get(0).path(IcxGenerator.TAGS_FIELD).asText());

        // Both optional columns are appended to EVERY type's field list.
        for (SchemaNode node : icx.getSchema().getTopLevelNodes().values()) {
            List<String> fields = node.getFields();
            assertTrue(fields.contains(IcxGenerator.TAGS_FIELD), node.getName());
            assertTrue(fields.contains(IcxGenerator.SUMMARY_FIELD), node.getName());
        }
    }

    @Test
    void summaryComesFromAttributeThenProviderWins() {
        // Attribute only.
        IcfDocument icx = Icf.generateIcx(Icf.parse(taggedSource()));
        IcfArray invoiceRows = (IcfArray) icx.getRecord(0).getData().get("Invoice");
        assertEquals("Cement supply invoice",
                invoiceRows.get(0).path(IcxGenerator.SUMMARY_FIELD).asText());
        // Master rows get an empty (padded) summary.
        assertEquals("", icx.getMasters().getType("Vendor").get(0)
                .path(IcxGenerator.SUMMARY_FIELD).asText());

        // Provider result wins over the attribute.
        IcxOptions options = IcxOptions.defaults()
                .summaryProvider(record -> "Provided for " + record.getId());
        IcfDocument icx2 = Icf.generateIcx(Icf.parse(taggedSource()), null, null, options);
        IcfArray rows2 = (IcfArray) icx2.getRecord(0).getData().get("Invoice");
        assertEquals("Provided for INV001", rows2.get(0).path(IcxGenerator.SUMMARY_FIELD).asText());

        // A null provider result falls back to the attribute.
        IcxOptions nullProvider = IcxOptions.defaults().summaryProvider(record -> null);
        IcfDocument icx3 = Icf.generateIcx(Icf.parse(taggedSource()), null, null, nullProvider);
        IcfArray rows3 = (IcfArray) icx3.getRecord(0).getData().get("Invoice");
        assertEquals("Cement supply invoice", rows3.get(0).path(IcxGenerator.SUMMARY_FIELD).asText());
    }

    @Test
    void applicationTagProviderAddsDedupedTags() {
        IcxOptions options = IcxOptions.defaults()
                .tagProvider(record -> Arrays.asList("Vendor:V001", "custom-keyword"));
        IcfDocument icx = Icf.generateIcx(Icf.parse(taggedSource()), null, null, options);
        IcfArray invoiceRows = (IcfArray) icx.getRecord(0).getData().get("Invoice");
        // Harvested Vendor:V001 deduped against the provider's copy; keyword appended.
        assertEquals("Vendor:V001+Project:P001+custom-keyword",
                invoiceRows.get(0).path(IcxGenerator.TAGS_FIELD).asText());
    }

    @Test
    void optionalColumnsAreOmittedWhenNoRowHasContent() {
        String plain = doc(
                "@schema",
                "Doc:",
                "  [id]",
                "@data",
                "@record id=A",
                "Doc:",
                "  = A");
        IcfDocument icx = Icf.generateIcx(Icf.parse(plain));
        SchemaNode docType = icx.getSchema().getTopLevelNode("Doc");
        assertEquals(IcxGenerator.INDEX_FIELDS, docType.getFields());
        assertFalse(icx.getRecord(0).getData().path("Doc").path(0).has(IcxGenerator.TAGS_FIELD));
        assertFalse(icx.getRecord(0).getData().path("Doc").path(0).has(IcxGenerator.SUMMARY_FIELD));
    }

    @Test
    void harvestingCanBeDisabled() {
        IcxOptions options = IcxOptions.defaults().harvestTags(false);
        IcfDocument icx = Icf.generateIcx(Icf.parse(taggedSource()), null, null, options);
        // No harvested tags; but Summary column still present (summary attribute).
        SchemaNode invoiceType = icx.getSchema().getTopLevelNode("Invoice");
        assertFalse(invoiceType.getFields().contains(IcxGenerator.TAGS_FIELD));
        assertTrue(invoiceType.getFields().contains(IcxGenerator.SUMMARY_FIELD));
    }

    @Test
    void joinAndSplitTagsRoundTripWithEscapes() {
        List<String> tags = Arrays.asList("a+b", "c\\d", "Vendor:V001", "plain");
        String cell = IcxGenerator.joinTags(tags);
        assertEquals("a\\+b+c\\\\d+Vendor:V001+plain", cell);
        assertEquals(tags, IcxGenerator.splitTags(cell));

        // Empty round trip.
        assertEquals("", IcxGenerator.joinTags(Arrays.asList()));
        assertTrue(IcxGenerator.splitTags("").isEmpty());

        // Custom escape character.
        String custom = IcxGenerator.joinTags(Arrays.asList("x+y"), '^');
        assertEquals("x^+y", custom);
        assertEquals(Arrays.asList("x+y"), IcxGenerator.splitTags(custom, '^'));
    }

    @Test
    void emitsSourceBytesWithSourceText() {
        String text = taggedSource();
        IcfDocument icx = Icf.generateIcx(Icf.parse(text), "tagged.icf", text);
        assertEquals(Integer.toString(text.getBytes(StandardCharsets.UTF_8).length),
                icx.getMetadata().getSourceBytes());
        assertTrue(Icf.write(icx).contains("@sourcebytes "), () -> Icf.write(icx));

        // Not emitted without source text.
        IcfDocument plain = Icf.generateIcx(Icf.parse(text));
        assertEquals(null, plain.getMetadata().getSourceBytes());
    }

    @Test
    void taggedIcxRoundTripsCompletelyDiagnosticFree() {
        // Multi-tag cells ("Vendor:V001+Project:P001") are validated per joined
        // tag (ICX v1.2 §7) against the ICX's own master index rows — the round
        // trip carries no diagnostics at all.
        IcfDocument icx = Icf.generateIcx(Icf.parse(taggedSource()), "tagged.icf");
        String icxText = Icf.write(icx);
        ValidationResult result = Icf.validate(icxText);
        assertTrue(result.getMessages().isEmpty(), () -> result + "\n" + icxText);

        // And the Tags survive the round trip.
        IcfDocument reparsed = Icf.parse(icxText);
        IcfArray invoiceRows = (IcfArray) reparsed.getRecord(0).getData().get("Invoice");
        assertEquals(Arrays.asList("Vendor:V001", "Project:P001"),
                IcxGenerator.splitTags(invoiceRows.get(0).path(IcxGenerator.TAGS_FIELD).asText()));
    }
}
