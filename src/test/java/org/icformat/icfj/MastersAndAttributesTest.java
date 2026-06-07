package org.icformat.icfj;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.icformat.icfj.model.IcfArray;
import org.icformat.icfj.model.IcfMasters;
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/**
 * Covers the v1 spec additions: record attributes (with escaped whitespace),
 * the {@code @masters} section, and master reference resolution.
 */
class MastersAndAttributesTest {

    private String sampleIcf() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/invoice_with_masters.icf")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // ---- @masters parsing -----------------------------------------------

    @Test
    void parsesMastersSection() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());
        IcfMasters masters = doc.getMasters();

        assertTrue(doc.hasMasters());
        assertEquals(2, masters.typeCount());
        assertEquals(3, masters.totalEntryCount());

        IcfArray vendors = masters.getType("Vendor");
        assertNotNull(vendors);
        assertEquals(2, vendors.size());
        assertEquals("ABC Traders", vendors.get(0).path("Name").asText());
        assertEquals("9988776655", vendors.get(1).path("Phone").asText());

        IcfArray projects = masters.getType("Project");
        assertEquals(1, projects.size());
        assertEquals("Coimbatore", projects.get(0).path("Location").asText());
    }

    @Test
    void findsMasterByPrimaryKey() throws IOException {
        IcfMasters masters = Icf.parse(sampleIcf()).getMasters();

        IcfObject vendor = masters.find("Vendor", "VEN001");
        assertNotNull(vendor);
        assertEquals("ABC Traders", vendor.path("Name").asText());

        assertNull(masters.find("Vendor", "VEN999"));
        assertNull(masters.find("Unknown", "X"));
    }

    @Test
    void resolvesMasterReferences() throws IOException {
        IcfMasters masters = Icf.parse(sampleIcf()).getMasters();

        IcfObject vendor = masters.resolveReference("Vendor:VEN002");
        assertNotNull(vendor);
        assertEquals("XYZ Suppliers", vendor.path("Name").asText());

        assertNull(masters.resolveReference("Vendor:nope"));
        assertNull(masters.resolveReference("malformed"));
        assertNull(masters.resolveReference(null));
    }

    @Test
    void rejectsMasterTypeNotDeclaredInSchema() {
        String icf = String.join("\n",
                "@schema",
                "masters:",
                "  Vendor:",
                "    [VendorID, Name]",
                "@masters",
                "Mystery:",
                "  = X1, ???",
                "@data");

        ValidationResult result = Icf.validate(icf);
        assertFalse(result.isValid());
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "UNKNOWN_MASTER_TYPE".equals(m.getCode())),
                () -> result.toString());
    }

    @Test
    void rejectsMasterRowWithoutType() {
        String icf = String.join("\n",
                "@schema",
                "masters:",
                "  Vendor:",
                "    [VendorID, Name]",
                "@masters",
                "= VEN001, Acme",
                "@data");

        ValidationResult result = Icf.validate(icf);
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "ROW_WITHOUT_MASTER_TYPE".equals(m.getCode())));
    }

    // ---- record attributes ---------------------------------------------

    @Test
    void parsesEscapedWhitespaceInAttributeValues() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());

        IcfRecord first = doc.getRecord(0);
        assertEquals("INV001", first.getId());
        assertNull(first.getAttribute("note"));

        IcfRecord second = doc.getRecord(1);
        assertEquals("INV002", second.getId());
        assertEquals("South Zone", second.getAttribute("note"));
    }

    @Test
    void capturesAllReservedAttributes() {
        String icf = String.join("\n",
                "@schema",
                "doc:",
                "  [x]",
                "@data",
                "@record id=D001 uuid=550e8400-e29b-41d4-a716-446655440000"
                        + " created=2026-05-01T09:15:00Z modified=2026-05-28T18:42:15Z revision=3",
                "doc:",
                "  = ok");

        IcfRecord record = Icf.parse(icf).getRecord(0);
        assertEquals("D001", record.getId());
        assertEquals("550e8400-e29b-41d4-a716-446655440000", record.getUuid());
        assertEquals("2026-05-01T09:15:00Z", record.getCreated());
        assertEquals("2026-05-28T18:42:15Z", record.getModified());
        assertEquals("3", record.getRevision());
    }

    @Test
    void warnsOnAttributeWithoutValue() {
        String icf = String.join("\n",
                "@schema",
                "doc:",
                "  [x]",
                "@data",
                "@record bareToken id=D001",
                "doc:",
                "  = ok");

        ValidationResult result = Icf.validate(icf);
        assertTrue(result.getWarnings().stream()
                .anyMatch(m -> "ATTRIBUTE_WITHOUT_VALUE".equals(m.getCode())));
    }

    // ---- round-trip with masters and escaped attribute ------------------

    @Test
    void roundTripsMastersAndAttributesThroughTheWriter() throws IOException {
        IcfDocument original = Icf.parse(sampleIcf());
        String written = Icf.write(original);

        assertTrue(Icf.isValid(written), () -> "written ICF must be valid:\n" + written);
        // The escaped-whitespace attribute should be re-escaped on write.
        assertTrue(written.contains("note=South\\ Zone"), () -> written);
        // The @masters section must be emitted between @schema and @data.
        int schemaIdx  = written.indexOf("@schema");
        int mastersIdx = written.indexOf("@masters");
        int dataIdx    = written.indexOf("@data");
        assertTrue(schemaIdx < mastersIdx && mastersIdx < dataIdx,
                () -> "Section ordering wrong:\n" + written);

        IcfDocument reparsed = Icf.parse(written);
        assertEquals(original.getMasters().totalEntryCount(),
                reparsed.getMasters().totalEntryCount());
        assertEquals(original.toIcfNode(), reparsed.toIcfNode());
        assertEquals("South Zone", reparsed.getRecord(1).getAttribute("note"));
    }

    // ---- value escaping shape (spec-flavored) ---------------------------

    @Test
    void doesNotOverEscapeColonsAndAtSignsInValues() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());
        String written = Icf.write(doc);

        // Master references and emails stay legible: no `\:` or `\@` in row values.
        assertTrue(written.contains("Vendor:VEN001"), () -> written);
        assertFalse(written.contains("Vendor\\:VEN001"), () -> written);
    }

    // ---- builder path for masters --------------------------------------

    @Test
    void buildsMastersProgrammaticallyAndLooksThemUp() {
        IcfMasters masters = new IcfMasters();
        IcfObject v = masters.addEntry("Vendor");
        v.put("VendorID", "VEN500").put("Name", "Built Vendor");
        masters.addEntry("Vendor").put("VendorID", "VEN501").put("Name", "Second");

        assertEquals(2, masters.getType("Vendor").size());
        assertEquals("Built Vendor", masters.find("Vendor", "VEN500").path("Name").asText());

        // putType is idempotent
        IcfArray same = masters.putType("Vendor");
        assertEquals(2, same.size());

        // IcfNode equality survives building
        IcfObject lookup = masters.resolveReference("Vendor:VEN501");
        assertEquals("Second", lookup.path("Name").asText());
    }
}
