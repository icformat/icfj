package org.icformat.icfj;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/** Covers preformatted text blocks ({@code <<TAG ... TAG>>}, spec §18). */
class TextBlockTest {

    private String sampleIcf() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/textblock.icf")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // ---- parsing -------------------------------------------------------

    @Test
    void preservesContentWithReservedCharactersUntouched() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());
        IcfNode data = doc.toIcfNode();
        String ocr = data.path("OCRText").path("Text").asText();

        // Lines beginning with @ and # and lines like 'Vendor:VEN100' must NOT be interpreted.
        assertTrue(ocr.contains("@record"), () -> ocr);
        assertTrue(ocr.contains("# Comment"), () -> ocr);
        assertTrue(ocr.contains("Vendor:VEN100"), () -> ocr);
        // Commas inside the block need no escaping.
        assertTrue(ocr.contains("Vendor: ABC Traders, South Zone"), () -> ocr);
        // Blank lines are preserved.
        assertTrue(ocr.contains("\n\n"), () -> ocr);
    }

    @Test
    void multipleTextBlocksOnSeparateNodes() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());
        IcfNode data = doc.toIcfNode();

        String json = data.path("Configuration").path("Body").asText();
        assertTrue(json.contains("\"host\": \"localhost\""), () -> json);
        assertTrue(json.contains("\"port\": 5432"), () -> json);

        String html = data.path("EmailBody").path("Body").asText();
        assertTrue(html.startsWith("<html>"), () -> html);
        assertTrue(html.contains("<h1>Invoice</h1>"), () -> html);
    }

    @Test
    void stripsOpeningTagIndentSoContentIsCleanlyRecovered() throws IOException {
        IcfDocument doc = Icf.parse(sampleIcf());
        String ocr = doc.toIcfNode().path("OCRText").path("Text").asText();

        // First line had 2 leading spaces in source (matching the <<TEXT indent);
        // those baseline spaces are stripped so the value reads naturally.
        assertTrue(ocr.startsWith("Invoice No: INV-2026-001"),
                () -> "got: " + ocr.substring(0, Math.min(60, ocr.length())));
    }

    @Test
    void unclosedTextBlockRaisesError() {
        String icf = String.join("\n",
                "@schema",
                "Note:",
                "  [Text]",
                "@data",
                "@record",
                "Note:",
                "  <<TEXT",
                "  Line 1",
                "  Line 2");
        ValidationResult result = Icf.validate(icf);
        assertFalse(result.isValid());
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "UNCLOSED_TEXT_BLOCK".equals(m.getCode())),
                () -> result.toString());
    }

    @Test
    void caseSensitiveClosingTagMismatchKeepsBlockOpen() {
        // Lower-case 'text>>' does NOT close an upper-case opening tag — the block
        // stays open through EOF and is flagged.
        String icf = String.join("\n",
                "@schema",
                "Note:",
                "  [Text]",
                "@data",
                "@record",
                "Note:",
                "  <<TEXT",
                "  Line 1",
                "  text>>");
        ValidationResult result = Icf.validate(icf);
        assertFalse(result.isValid());
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "UNCLOSED_TEXT_BLOCK".equals(m.getCode())),
                () -> result.toString());
    }

    @Test
    void textBlockOnContainerNodeIsRejected() {
        String icf = String.join("\n",
                "@schema",
                "wrapper:",
                "  child:",
                "    [x]",
                "@data",
                "@record",
                "wrapper:",
                "  <<TEXT",
                "  no good",
                "  TEXT>>");
        ValidationResult result = Icf.validate(icf);
        assertFalse(result.isValid());
        assertTrue(result.getErrors().stream()
                .anyMatch(m -> "ROW_ON_CONTAINER".equals(m.getCode())),
                () -> result.toString());
    }

    // ---- writing & round-trip ------------------------------------------

    @Test
    void writerEmitsTextBlockForMultilineValueAndRoundTrips() {
        IcfObject root = IcfNode.object();
        IcfObject note = root.putObject("Note");
        note.put("Text", "Line 1\nLine 2\n\nLine 4 with, comma and : colon");

        String icf = Icf.write(root);

        // Text-block syntax replaces '= ...' for the multiline value.
        assertTrue(icf.contains("<<TEXT"), () -> icf);
        assertTrue(icf.contains("TEXT>>"), () -> icf);
        assertFalse(icf.contains("\\nLine 2"), () -> "value should NOT be \\n-escaped:\n" + icf);

        // And it round-trips to the same data.
        assertEquals(root, Icf.parse(icf).toIcfNode());
    }

    @Test
    void multiValueRowFallsBackToEscapedNewlines() {
        // A row with multiple fields can't use a text block; the writer falls back
        // to '= a, b' with the newline escaped to \n inside the value.
        IcfObject root = IcfNode.object();
        IcfObject doc = root.putObject("doc");
        doc.put("title", "Has\nNewline");
        doc.put("author", "Alice");

        String icf = Icf.write(root);
        assertFalse(icf.contains("<<TEXT"), () -> icf);
        assertTrue(icf.contains("\\n"), () -> icf);

        // Still round-trippable through escape unescape.
        assertEquals("Has\nNewline",
                Icf.parse(icf).toIcfNode().path("doc").path("title").asText());
    }

    @Test
    void disablingTextBlocksFallsBackToEscapedNewlines() {
        IcfObject root = IcfNode.object();
        root.putObject("Note").put("Text", "a\nb");

        org.icformat.icfj.writer.IcfWriter writer = new org.icformat.icfj.writer.IcfWriter(
                org.icformat.icfj.writer.WriterOptions.defaults().textBlocksEnabled(false));
        String icf = writer.writeToString(root);
        assertFalse(icf.contains("<<TEXT"), () -> icf);
        assertTrue(icf.contains("a\\nb"), () -> icf);
    }

    @Test
    void roundTripsFullTextBlockFixture() throws IOException {
        IcfDocument original = Icf.parse(sampleIcf());
        String written = Icf.write(original);
        assertTrue(Icf.isValid(written), () -> "written ICF must be valid:\n" + written);

        IcfDocument reparsed = Icf.parse(written);
        assertEquals(original.toIcfNode(), reparsed.toIcfNode());
    }
}
