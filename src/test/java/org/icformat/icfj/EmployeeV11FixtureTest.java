package org.icformat.icfj;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.model.SchemaNode;
import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/**
 * ICF 1.1 kitchen-sink fixture ({@code employee_v11.icf}): {@code @kind icf},
 * {@code @version 1.1}, {@code @metadata}, two {@code @schema id=} blocks, all
 * four standard schema annotations, masters (incl. a master&rarr;master FK), a
 * record with {@code primary=} and a primary reference, {@code !overrides} on a
 * collection row, compact singleton syntax, a multiline value row, and a text
 * block — plus the parse &rarr; write &rarr; parse round-trip guarantee.
 */
class EmployeeV11FixtureTest {

    private String fixture() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/employee_v11.icf")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void parsesWithoutErrorsOrWarnings() throws IOException {
        ValidationResult result = Icf.validate(fixture());
        assertTrue(result.isValid(), () -> result.toString());
        assertTrue(result.getMessages().isEmpty(), () -> result.toString());
    }

    @Test
    void exposesAllFourStandardSchemaAnnotations() throws IOException {
        IcfDocument doc = Icf.parse(fixture());
        SchemaNode employee = doc.getSchemas().get("Employee").getTopLevelNode("employee");
        assertTrue(employee.hasAnnotations());
        assertEquals(Arrays.asList("empid"), employee.getIndexes());
        assertEquals("employed", employee.getDefaults().get("empstatus"));
        assertEquals(Arrays.asList("unique"), employee.getConstraints().get("empid"));
        assertEquals(Arrays.asList("required"), employee.getConstraints().get("empemail"));
        assertEquals("empid*100", employee.getExpressions().get("empcode"));

        SchemaNode salary = doc.getSchemas().get("Employee").getTopLevelNode("salary");
        assertEquals("issued", salary.getDefaults().get("idstatus"));
    }

    @Test
    void bindsOverridesToTheImmediatelyPrecedingRowOnly() throws IOException {
        IcfDocument doc = Icf.parse(fixture());
        IcfObject row0 = (IcfObject) doc.getRecord(0).getData().get("salary").get(0);
        IcfObject row1 = (IcfObject) doc.getRecord(0).getData().get("salary").get(1);

        assertTrue(row0.hasRowAnnotations());
        Map<String, String> overrides = row0.getOverrides();
        assertEquals("tobeissued", overrides.get("idstatus"));
        assertEquals("notreceived", overrides.get("certificates"));

        assertTrue(!row1.hasRowAnnotations());
        assertTrue(row1.getOverrides().isEmpty());
    }

    @Test
    void exposesPrimaryAndChecksumRecordAttributes() throws IOException {
        IcfDocument doc = Icf.parse(fixture());
        assertEquals(Arrays.asList("employee"), doc.getRecord(0).getPrimary());
        assertTrue(doc.getRecord(1).getPrimary().isEmpty());
        assertEquals("sha256:abc123", doc.getRecord(1).getChecksum());
    }

    @Test
    void parsesMultilineCompactAndTextBlockForms() throws IOException {
        IcfDocument doc = Icf.parse(fixture());
        IcfObject record = doc.getRecord(0).getData();
        // Multiline singleton row (spec §59).
        assertEquals("Anand", record.path("employee").path("empname").asText());
        assertEquals("", record.path("employee").path("empstatus").asText());
        // Compact singleton syntax (spec §43).
        assertEquals("Website Revamp", record.path("project").path("projname").asText());
        // Text block (spec §57).
        assertTrue(record.path("notes").path("text").asText().contains("campus placement"));
    }

    @Test
    void resolvesMasterToMasterForeignKey() throws IOException {
        IcfDocument doc = Icf.parse(fixture());
        IcfObject engineering = doc.getMasters().find("department", "D001");
        assertNotNull(engineering);
        IcfObject head = doc.getMasters().resolveReference(engineering.path("headref").asText());
        assertNotNull(head);
        assertEquals("Manager", head.path("designame").asText());
    }

    @Test
    void roundTripsToAnIdenticalModelIncludingAnnotations() throws IOException {
        IcfDocument original = Icf.parse(fixture());
        String written = Icf.write(original);
        IcfDocument reparsed = Icf.parse(written);

        // Data model identical (IcfObject equality covers row annotations too).
        assertEquals(original.getRecordCount(), reparsed.getRecordCount());
        for (int i = 0; i < original.getRecordCount(); i++) {
            assertEquals(original.getRecord(i).getData(), reparsed.getRecord(i).getData(),
                    "record " + i + " differs:\n" + written);
            assertEquals(original.getRecord(i).getAttributes(), reparsed.getRecord(i).getAttributes());
        }

        // Masters identical.
        assertEquals(original.getMasters().asMap(), reparsed.getMasters().asMap());

        // Schema annotations identical on every node of every schema.
        for (String id : original.getSchemas().ids()) {
            assertSchemaAnnotationsEqual(original.getSchemas().get(id).getRoot(),
                    reparsed.getSchemas().get(id).getRoot());
        }

        // The reparsed document is as clean as the original.
        ValidationResult result = Icf.validate(written);
        assertTrue(result.isValid(), () -> result.toString());
        assertTrue(result.getMessages().isEmpty(), () -> result + "\n" + written);
    }

    private static void assertSchemaAnnotationsEqual(SchemaNode expected, SchemaNode actual) {
        assertNotNull(actual, "missing node " + expected.getName());
        assertEquals(expected.getAnnotations(), actual.getAnnotations(),
                "annotations differ on node " + expected.getName());
        assertEquals(expected.getFields(), actual.getFields());
        for (SchemaNode child : expected.getChildren().values()) {
            assertSchemaAnnotationsEqual(child, actual.getChild(child.getName()));
        }
    }
}
