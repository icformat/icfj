package org.icformat.icfj;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/**
 * Comment lines (spec v1.1 §55, upgrade checklist §14): a line whose first
 * non-blank character is {@code #} is ignored everywhere outside preformatted
 * text blocks, exactly like a blank line. Tri-library parity with icf.js/icfpy.
 */
class CommentTest {

    private static String doc(String... lines) {
        return String.join("\n", lines);
    }

    @Test
    void ignoresCommentLinesInEverySectionWithNoDiagnostics() {
        String icf = doc(
                "# file-level comment before any directive",
                "@kind icf",
                "# between header directives",
                "@version 1.1",
                "@metadata",
                "# inside metadata",
                "department: Sales",
                "@schema",
                "",
                "# Employee Master Data",
                "Vendor:",
                "  # about the field list",
                "  [VendorID, Name, City]",
                "",
                "@masters",
                "# masters comment",
                "Vendor:",
                "  = V1, ABC, Pune",
                "",
                "@data",
                "",
                "# record follows",
                "@record",
                "",
                "Vendor:",
                "  # indented comment between rows",
                "  = V1, ABC, Pune",
                "");
        ValidationResult result = Icf.validate(icf);
        assertTrue(result.getMessages().isEmpty(),
                "expected no diagnostics, got: " + result.getMessages());
        IcfDocument document = Icf.parse(icf);
        assertEquals("Sales", document.getMetadata().userMetadataAsMap().get("department"));
        assertEquals("ABC",
                document.getRecords().get(0).getData().path("Vendor").path("Name").asText());
    }

    @Test
    void commentDoesNotTerminateAPendingMultilineRow() {
        IcfDocument document = Icf.parse(doc(
                "@kind icf",
                "@schema",
                "",
                "Vendor:",
                "  [VendorID, Name, City]",
                "",
                "@data",
                "",
                "@record",
                "",
                "Vendor:",
                "  = V1,",
                "  # comment amid a multiline row",
                "    ABC,",
                "    Pune",
                ""));
        assertEquals("ABC", document.getRecords().get(0).getData().path("Vendor").path("Name").asText());
        assertEquals("Pune", document.getRecords().get(0).getData().path("Vendor").path("City").asText());
    }

    @Test
    void hashInsideATextBlockIsOrdinaryText() {
        IcfDocument document = Icf.parse(doc(
                "@kind icf",
                "@schema",
                "",
                "Note:",
                "  [Text]",
                "",
                "@data",
                "",
                "@record",
                "",
                "Note:",
                "  <<TXT",
                "  # not a comment",
                "  TXT>>",
                ""));
        assertEquals("# not a comment",
                document.getRecords().get(0).getData().path("Note").path("Text").asText());
    }
}
