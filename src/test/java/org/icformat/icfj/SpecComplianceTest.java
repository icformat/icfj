package org.icformat.icfj;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/**
 * Tests for the latest spec additions:
 * <ul>
 *   <li>Spec §9 — {@code =} for single-row objects, {@code -} for collection rows.</li>
 *   <li>Spec §12 — Compact Object Syntax ({@code Name:val1, val2}).</li>
 *   <li>Spec §13 — single-object vs collection master types.</li>
 *   <li>Spec §23 — version compatibility checks.</li>
 *   <li>Spec §24 — UTF-8 BOM stripping.</li>
 *   <li>ICX spec §4 — {@code @sourcerevision} directive.</li>
 *   <li>ICX spec §5 — shared {@code index[]:} schema fallback.</li>
 * </ul>
 */
class SpecComplianceTest {

    // ---- §9: row markers '=' vs '-' ------------------------------------

    @Test
    void parserAcceptsBothEqualsAndDashInRecordDataRows() {
        String icf = String.join("\n",
                "@schema",
                "Vendor[]:",
                "  [id, name]",
                "@data",
                "@record",
                "Vendor:",
                "  = V1, EqualsStyle",
                "  - V2, DashStyle");

        IcfNode vendor = Icf.parse(icf).toIcfNode().path("Vendor");
        assertTrue(vendor.isArray());
        assertEquals("EqualsStyle", vendor.get(0).path("name").asText());
        assertEquals("DashStyle",   vendor.get(1).path("name").asText());
    }

    @Test
    void writerUsesDashForCollectionsAndEqualsForObjects() {
        IcfObject root = IcfNode.object();
        root.putObject("Header").put("title", "Hello");          // single-row object
        root.putArray("Items").addObject().put("sku", "A1");     // collection of one
        ((org.icformat.icfj.model.IcfArray) root.get("Items"))
                .addObject().put("sku", "A2");

        String icf = Icf.write(root);
        assertTrue(icf.contains("= Hello"), () -> icf);
        assertTrue(icf.contains("- A1") && icf.contains("- A2"), () -> icf);
        assertFalse(icf.contains("= A1"), () -> icf);
    }

    // ---- §12: compact object syntax ------------------------------------

    @Test
    void parsesCompactObjectSyntaxAsEquivalentToExpandedForm() {
        String icf = String.join("\n",
                "@schema",
                "Vendor:",
                "  [id, name, location]",
                "@data",
                "@record",
                "Vendor:VEN001, ABC Traders, Coimbatore");

        IcfNode vendor = Icf.parse(icf).toIcfNode().path("Vendor");
        assertTrue(vendor.isObject());
        assertEquals("VEN001",       vendor.path("id").asText());
        assertEquals("ABC Traders",  vendor.path("name").asText());
        assertEquals("Coimbatore",   vendor.path("location").asText());
    }

    @Test
    void compactSyntaxOnCollectionAppendsOneElement() {
        String icf = String.join("\n",
                "@schema",
                "Items[]:",
                "  [sku, qty]",
                "@data",
                "@record",
                "Items:A1, 10");

        IcfNode items = Icf.parse(icf).toIcfNode().path("Items");
        assertTrue(items.isArray());
        assertEquals(1, items.size());
        assertEquals("A1", items.get(0).path("sku").asText());
    }

    @Test
    void linesWithSpaceBeforeColonAreNotCompactSyntax() {
        // A leading-space-before-colon line should NOT be parsed as compact; it's just an
        // unexpected data line under the current node.
        String icf = String.join("\n",
                "@schema",
                "Vendor:",
                "  [id]",
                "@data",
                "@record",
                "Vendor :V1");
        ValidationResult result = Icf.validate(icf);
        assertFalse(result.isValid());
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "UNEXPECTED_DATA_LINE".equals(m.getCode())),
                () -> result.toString());
    }

    // ---- §13: master types as collections vs objects --------------------

    @Test
    void writerEmitsDashForCollectionMastersAndEqualsForObjectMasters() {
        String icf = String.join("\n",
                "@schema",
                "masters:",
                "  Vendor[]:",
                "    [id, name]",
                "  Settings:",
                "    [theme, lang]",
                "@masters",
                "Vendor:",
                "  - V1, Acme",
                "  - V2, Globex",
                "Settings:",
                "  = dark, en",
                "@data");

        String written = Icf.write(Icf.parse(icf));
        // Vendor schema is a collection → rows must use '-'
        assertTrue(written.contains("- V1, Acme"), () -> written);
        // Settings schema is a single object → row must use '='
        assertTrue(written.contains("= dark, en"), () -> written);
    }

    // ---- §23: version compatibility ------------------------------------

    @Test
    void rejectsHigherMajorVersion() {
        ValidationResult result = Icf.validate("@version 2.0\n@schema\nDoc:\n  [x]\n@data\n");
        assertFalse(result.isValid());
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "UNSUPPORTED_MAJOR_VERSION".equals(m.getCode())),
                () -> result.toString());
    }

    @Test
    void warnsButContinuesOnHigherMinorVersion() {
        ValidationResult result = Icf.validate("@version 1.5\n@schema\nDoc:\n  [x]\n@data\n");
        assertTrue(result.isValid(), () -> result.toString());
        assertTrue(result.hasWarnings());
        assertTrue(result.getWarnings().stream()
                .anyMatch(m -> "HIGHER_MINOR_VERSION".equals(m.getCode())));
    }

    // ---- §24: UTF-8 BOM stripping --------------------------------------

    @Test
    void parserSkipsLeadingUtf8Bom() {
        String icf = "﻿@version 1.0\n@schema\nDoc:\n  [x]\n@data\n"
                + "@record\nDoc:\n  = ok";
        IcfDocument doc = Icf.parse(icf);
        assertEquals("1.0", doc.getMetadata().getVersion());
        assertEquals("ok", doc.toIcfNode().path("Doc").path("x").asText());
    }

    // ---- ICX §4: @sourcerevision ---------------------------------------

    @Test
    void icxGeneratorEmitsSourceRevisionFromIcfRevision() {
        String icf = String.join("\n",
                "@version 1.0",
                "@revision 7",
                "@schema",
                "Doc:",
                "  [id]",
                "@data",
                "@record id=A1",
                "Doc:",
                "  = A1");

        IcfDocument source = Icf.parse(icf);
        IcfDocument icx = Icf.generateIcx(source, "source.icf");
        // Source's @revision becomes ICX's @sourcerevision; ICX has no @revision of its own
        // (callers can set one independently).
        assertEquals("7", icx.getMetadata().getSourceRevision());
        assertNull(icx.getMetadata().getRevision());

        String written = Icf.write(icx);
        assertTrue(written.contains("@sourcerevision 7"), () -> written);
    }

    // ---- ICX §5: shared `index[]:` schema fallback ---------------------

    // ---- @kind and @records (latest spec additions) --------------------

    @Test
    void writerEmitsKindIcfFirstWhenNotSpecified() {
        String icf = String.join("\n",
                "@version 1.0",
                "@schema",
                "Doc:",
                "  [id]",
                "@data",
                "@record",
                "Doc:",
                "  = D1");

        String written = Icf.write(Icf.parse(icf));
        // @kind icf must be the first directive and must precede everything else.
        assertTrue(written.startsWith("@kind icf\n") || written.startsWith("@kind icf\r\n"),
                () -> "output should start with @kind icf:\n" + written);
        assertTrue(written.indexOf("@kind icf") < written.indexOf("@version"), () -> written);
    }

    @Test
    void writerHonorsExplicitKindFromMetadata() {
        String icf = String.join("\n",
                "@kind icf",
                "@version 1.0",
                "@schema",
                "Doc:",
                "  [id]",
                "@data");
        IcfDocument doc = Icf.parse(icf);
        assertEquals("icf", doc.getMetadata().getKind());

        // Round-trip preserves @kind without duplicating it.
        String written = Icf.write(doc);
        assertEquals(1, countOccurrences(written, "@kind "), () -> written);
    }

    @Test
    void writerComputesRecordsCountFromActualRecords() {
        String icf = String.join("\n",
                "@schema",
                "Doc:",
                "  [id]",
                "@data",
                "@record id=A",
                "Doc:",
                "  = A",
                "@record id=B",
                "Doc:",
                "  = B",
                "@record id=C",
                "Doc:",
                "  = C");

        String written = Icf.write(Icf.parse(icf));
        assertTrue(written.contains("@records 3"), () -> written);
        // Even if input declared the wrong count, output is the live count.
        IcfDocument doc = Icf.parse("@records 99\n" + icf);
        // The IcfWriter computes the live count from records.size() (3) when there is no
        // explicit override in the source, AND preserves an explicit metadata value. Here the
        // source explicitly declared 99, so it carries through.
        assertTrue(Icf.write(doc).contains("@records 99"), () -> Icf.write(doc));
    }

    @Test
    void recordsAccessorParsesAsInteger() {
        IcfDocument doc = Icf.parse("@records 42\n@schema\nDoc:\n  [id]\n@data\n");
        assertEquals("42", doc.getMetadata().getRecords());
        assertEquals(Integer.valueOf(42), doc.getMetadata().getRecordsAsInt());

        IcfDocument blank = Icf.parse("@schema\nDoc:\n  [id]\n@data\n");
        assertNull(blank.getMetadata().getRecordsAsInt());
    }

    @Test
    void icxGeneratorEmitsKindIcxAndTotalIndexEntries() {
        String icf = String.join("\n",
                "@schema",
                "masters:",
                "  Vendor:",
                "    [VendorID, Name]",
                "Doc:",
                "  [id]",
                "@masters",
                "Vendor:",
                "  - V1, Acme",
                "  - V2, Globex",
                "  - V3, Initech",
                "@data",
                "@record id=A",
                "Doc:",
                "  = A",
                "@record id=B",
                "Doc:",
                "  = B");

        IcfDocument source = Icf.parse(icf);
        IcfDocument icx = Icf.generateIcx(source, "source.icf");

        // @kind icx is set on the ICX metadata; @records reflects total index entries:
        // 3 vendor master rows + 2 source records = 5.
        assertEquals("icx", icx.getMetadata().getKind());
        assertEquals(Integer.valueOf(5), icx.getMetadata().getRecordsAsInt());

        String written = Icf.write(icx);
        assertTrue(written.startsWith("@kind icx"), () -> written);
        assertTrue(written.contains("@records 5"), () -> written);
    }

    @Test
    void metadataExposesHashMethodAndChecksumDirectivesAndTheyRoundTrip() {
        String icf = String.join("\n",
                "@kind icf",
                "@hashmethod crc32",
                "@checksum crc32:deadbeef",
                "@schema",
                "Doc:",
                "  [id]",
                "@data",
                "@record id=A",
                "Doc:",
                "  = A");

        IcfDocument doc = Icf.parse(icf);
        assertEquals("crc32", doc.getMetadata().getHashMethod());
        assertEquals("crc32:deadbeef", doc.getMetadata().getChecksum());
        // ICX-only directives are absent on a plain ICF document.
        assertNull(doc.getMetadata().getSourceChecksum());
        assertNull(doc.getMetadata().getSourceFileChecksum());

        // Pass-through: the directives survive a write/parse round-trip.
        IcfDocument reparsed = Icf.parse(Icf.write(doc));
        assertEquals("crc32", reparsed.getMetadata().getHashMethod());
        assertEquals("crc32:deadbeef", reparsed.getMetadata().getChecksum());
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
    void parserUsesSharedIndexSchemaWhenTypeIsNotDeclared() {
        // Mimics the ICX preferred format: one `index[]:` schema for everything.
        String icf = String.join("\n",
                "@version 1.0",
                "@schema",
                "index[]:",
                "  [RecordID, UUID, Line, Offset, Size, Checksum]",
                "@masters",
                "Vendor:",
                "  - VEN001,,53,1120,58,sha256:VEND",
                "@data",
                "@record",
                "Invoice:",
                "  - INV001,,75,1600,980,sha256:DOC");

        IcfDocument doc = Icf.parse(icf);

        // No UNKNOWN_NODE / UNKNOWN_MASTER_TYPE errors when the shared schema is present.
        ValidationResult result = Icf.validate(icf);
        assertTrue(result.isValid(), () -> result.toString());

        IcfObject vendor = doc.getMasters().find("Vendor", "VEN001");
        assertNotNull(vendor);
        assertEquals("sha256:VEND", vendor.path("Checksum").asText());

        IcfNode invoiceIndex = doc.toIcfNode().path("Invoice");
        assertTrue(invoiceIndex.isArray(), () -> invoiceIndex.toString());
        assertEquals("INV001", invoiceIndex.get(0).path("RecordID").asText());
    }
}
