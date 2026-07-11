package org.icformat.icfj;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/**
 * Multiline value rows (spec §59–§60, upgrade checklist §8b): a row whose
 * content ends with a trailing unescaped delimiter continues on the following
 * lines that are (a) indented strictly deeper than the row-start line and
 * (b) not structural; the multiline and single-line forms are semantically
 * identical. Applies to {@code @data}, {@code @masters}, compact objects and
 * annotation entry rows.
 */
class MultilineRowTest {

    private static String doc(String... lines) {
        return String.join("\n", lines);
    }

    @Test
    void sameIndentLineTerminatesAPendingRow() {
        // Combined §8b rule: a continuation segment must be indented STRICTLY
        // deeper than the row-start line. A bare-value line at the same indent
        // closes the row (which keeps its trailing empty cell) and is then
        // processed normally — here as an UNEXPECTED_DATA_LINE, exactly like v1.0.
        String text = doc(
                "@schema",
                "employee:",
                "  [empid, empname]",
                "@data",
                "@record",
                "employee:",
                "  = 1,",
                "  Anand");
        ValidationResult result = Icf.validate(text);
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "UNEXPECTED_DATA_LINE".equals(m.getCode())
                        && m.getMessage().contains("Anand")),
                () -> result.toString());

        IcfDocument parsed = Icf.parseLenient(text);
        IcfNode employee = parsed.getRecord(0).getData().path("employee");
        assertEquals("1", employee.path("empid").asText());
        assertEquals("", employee.path("empname").asText()); // trailing empty cell kept
    }

    @Test
    void shallowerIndentLineTerminatesAPendingRow() {
        // Same rule, shallower instead of equal indent.
        String text = doc(
                "@schema",
                "employee:",
                "  [empid, empname]",
                "@data",
                "@record",
                "employee:",
                "    = 1,",
                "  Anand");
        ValidationResult result = Icf.validate(text);
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "UNEXPECTED_DATA_LINE".equals(m.getCode())),
                () -> result.toString());
        IcfDocument parsed = Icf.parseLenient(text);
        assertEquals("", parsed.getRecord(0).getData().path("employee").path("empname").asText());
    }

    @Test
    void parsesMultilineSingletonRow() {
        IcfDocument parsed = Icf.parse(doc(
                "@schema",
                "employee:",
                "  [empid, empname, phone]",
                "@data",
                "@record",
                "employee:",
                "  = 1,",
                "    Anand,",
                "    9876543210"));
        IcfNode employee = parsed.toIcfNode().path("employee");
        assertEquals("1", employee.path("empid").asText());
        assertEquals("Anand", employee.path("empname").asText());
        assertEquals("9876543210", employee.path("phone").asText());
    }

    @Test
    void parsesMultilineCollectionRows() {
        IcfDocument parsed = Icf.parse(doc(
                "@schema",
                "salary[]:",
                "  [month, year, amount]",
                "@data",
                "@record",
                "salary:",
                "  - Jan,",
                "    2026,",
                "    12000",
                "  - Feb,",
                "    2026,",
                "    12500"));
        IcfNode salary = parsed.toIcfNode().path("salary");
        assertEquals(2, salary.size());
        assertEquals("12000", salary.get(0).path("amount").asText());
        assertEquals("Feb", salary.get(1).path("month").asText());
    }

    @Test
    void parsesMultilineMasterRow() {
        IcfDocument parsed = Icf.parse(doc(
                "@schema",
                "Project:",
                "  [id, city, office]",
                "@masters",
                "Project:",
                "  = PRJ001,",
                "    Chennai,",
                "    Corporate Office",
                "@data"));
        IcfObject project = parsed.getMasters().find("Project", "PRJ001");
        assertEquals("Corporate Office", project.path("office").asText());
    }

    @Test
    void parsesMultilineCompactObject() {
        IcfDocument parsed = Icf.parse(doc(
                "@schema",
                "Project:",
                "  [id, city, office]",
                "@data",
                "@record",
                "Project:PRJ001,",
                "        Chennai,",
                "        Corporate Office"));
        IcfNode project = parsed.toIcfNode().path("Project");
        assertEquals("Chennai", project.path("city").asText());
        assertEquals("Corporate Office", project.path("office").asText());
    }

    @Test
    void parsesMultilineAnnotationEntries() {
        IcfDocument parsed = Icf.parse(doc(
                "@schema",
                "employee:",
                "  [empid]",
                "  !defaults:",
                "    = empstatus=employed,",
                "      idstatus=issued",
                "@data",
                "@record",
                "employee:",
                "  = 1"));
        assertEquals("employed",
                parsed.getSchema().getTopLevelNode("employee").getDefaults().get("empstatus"));
        assertEquals("issued",
                parsed.getSchema().getTopLevelNode("employee").getDefaults().get("idstatus"));
    }

    @Test
    void multilineAndSingleLineFormsAreSemanticallyIdentical() {
        String multiline = doc(
                "@schema",
                "employee:",
                "  [empid, empname, phone, email]",
                "@data",
                "@record",
                "employee:",
                "  = 1,",
                "    Anand,",
                "    9876543210,",
                "    anand@example.com");
        String singleLine = doc(
                "@schema",
                "employee:",
                "  [empid, empname, phone, email]",
                "@data",
                "@record",
                "employee:",
                "  = 1, Anand, 9876543210, anand@example.com");
        assertEquals(Icf.parse(singleLine).getRecord(0).getData(),
                Icf.parse(multiline).getRecord(0).getData());
    }

    @Test
    void blankLinesInsideAPendingRowAreSkipped() {
        IcfDocument parsed = Icf.parse(doc(
                "@schema",
                "employee:",
                "  [empid, empname]",
                "@data",
                "@record",
                "employee:",
                "  = 1,",
                "",
                "    Anand"));
        assertEquals("Anand", parsed.toIcfNode().path("employee").path("empname").asText());
    }

    @Test
    void directiveTerminatesAPendingRowUnconditionally() {
        // The row closes with what it has (a trailing empty cell) — no diagnostic
        // beyond the field-count mismatch that the short row genuinely has.
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "employee:",
                "  [empid, empname]",
                "@data",
                "@record id=1",
                "employee:",
                "  = 1,",
                "@record id=2",
                "employee:",
                "  = 2, Bharat"));
        IcfDocument parsed = Icf.parseLenient(doc(
                "@schema",
                "employee:",
                "  [empid, empname]",
                "@data",
                "@record id=1",
                "employee:",
                "  = 1,",
                "@record id=2",
                "employee:",
                "  = 2, Bharat"));
        assertEquals(2, parsed.getRecordCount(), () -> result.toString());
        assertEquals("Bharat", parsed.getRecord(1).getData().path("employee").path("empname").asText());
    }

    @Test
    void trailingEmptyCellRowsKeepTheirV10MeaningBetweenConsecutiveRows() {
        // Backward compatibility: a row ending with a delimiter followed by another
        // structural line (row / declaration) is NOT merged — only bare value lines
        // are continuation segments.
        IcfDocument parsed = Icf.parse(doc(
                "@schema",
                "index[]:",
                "  [RecordID, Checksum]",
                "@data",
                "@record",
                "index:",
                "  - R1,",
                "  - R2,"));
        IcfNode index = parsed.toIcfNode().path("index");
        assertEquals(2, index.size());
        assertEquals("", index.get(0).path("Checksum").asText());
        assertEquals("R2", index.get(1).path("RecordID").asText());
    }

    @Test
    void escapedTrailingDelimiterDoesNotStartAContinuation() {
        IcfDocument parsed = Icf.parse(doc(
                "@schema",
                "Doc:",
                "  [text]",
                "@data",
                "@record",
                "Doc:",
                "  = ends with a comma\\,"));
        assertEquals("ends with a comma,", parsed.toIcfNode().path("Doc").path("text").asText());
    }

    @Test
    void multilineRowsRoundTripThroughTheWriter() {
        String multiline = doc(
                "@schema",
                "salary[]:",
                "  [month, amount]",
                "@data",
                "@record",
                "salary:",
                "  - Jan,",
                "    12000",
                "  - Feb,",
                "    12500");
        IcfDocument original = Icf.parse(multiline);
        // The writer normalizes to single-line rows (spec §61 permits this).
        IcfDocument reparsed = Icf.parse(Icf.write(original));
        assertEquals(original.getRecord(0).getData(), reparsed.getRecord(0).getData());
        assertTrue(Icf.write(original).contains("- Jan, 12000"));
    }
}
