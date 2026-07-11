package org.icformat.icfj;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/**
 * Library 1.2.0 behaviors outside the generator (upgrade checklist §12c):
 * the ICX version-gate exemption, the {@code writeResolved} facade, and the
 * {@code tagindex[]} / {@code summaryindex[]} inverted index structures.
 */
class SpecV12ComplianceTest {

    private static String doc(String... lines) {
        return String.join("\n", lines);
    }

    private static boolean hasCode(ValidationResult result, String code) {
        return result.getMessages().stream().anyMatch(m -> code.equals(m.getCode()));
    }

    // ---- ICF version gate skipped for @kind icx (ICX 1.2 §14) --------------

    @Test
    void versionGateIsSkippedForIcxDocuments() {
        String body = "\n@schema\nDoc:\n  [x]\n@data\n@record\nDoc:\n  = 1";

        // The ICX @version is the ICX spec version — 1.2 must not warn.
        ValidationResult icx = Icf.validate("@kind icx\n@version 1.2" + body);
        assertTrue(icx.isValid(), () -> icx.toString());
        assertFalse(hasCode(icx, "HIGHER_MINOR_VERSION"), () -> icx.toString());

        // Even a would-be major bump is not the ICF gate's business in ICX.
        ValidationResult icx2 = Icf.validate("@kind icx\n@version 2.0" + body);
        assertFalse(hasCode(icx2, "UNSUPPORTED_MAJOR_VERSION"), () -> icx2.toString());

        // @kind icf behavior is unchanged: 1.2 still warns.
        ValidationResult icf = Icf.validate("@kind icf\n@version 1.2" + body);
        assertTrue(hasCode(icf, "HIGHER_MINOR_VERSION"), () -> icf.toString());

        // The exemption applies regardless of directive order.
        ValidationResult reversed = Icf.validate("@version 1.2\n@kind icx" + body);
        assertFalse(hasCode(reversed, "HIGHER_MINOR_VERSION"), () -> reversed.toString());
    }

    // ---- writeResolved (resolved export) ------------------------------------

    private static final String RESOLVED_SOURCE = doc(
            "@kind icf",
            "@version 1.1",
            "@schema",
            "employee:",
            "  [empid, empname]",
            "  !defaults:",
            "    = empstatus=employed",
            "  !indexes:",
            "    = empid",
            "salary[]:",
            "  [month, amount]",
            "  !defaults:",
            "    = idstatus=issued",
            "@data",
            "@record id=1",
            "employee:",
            "  = 1, Anand",
            "salary:",
            "  - Jan, 12000",
            "  !overrides:",
            "    = idstatus=tobeissued",
            "  - Feb, 12500");

    @Test
    void writeResolvedBakesDefaultsAndOverridesIntoPlainFields() {
        IcfDocument document = Icf.parse(RESOLVED_SOURCE);
        String resolved = Icf.writeResolved(document);

        // No annotation lines anywhere in the output.
        assertFalse(resolved.contains("!"), () -> resolved);

        // Field lists extended with the defaults keys (declared first, extras after).
        assertTrue(resolved.contains("[empid, empname, empstatus]"), () -> resolved);
        assertTrue(resolved.contains("[month, amount, idstatus]"), () -> resolved);

        // Values baked in: default, override, and per-row independence.
        assertTrue(resolved.contains("= 1, Anand, employed"), () -> resolved);
        assertTrue(resolved.contains("- Jan, 12000, tobeissued"), () -> resolved);
        assertTrue(resolved.contains("- Feb, 12500, issued"), () -> resolved);

        // The resolved output parses cleanly and needs no further resolution.
        IcfDocument reparsed = Icf.parse(resolved);
        assertEquals("employed",
                reparsed.getRecord(0).getData().path("employee").path("empstatus").asText());
        assertTrue(reparsed.getSchema().getTopLevelNode("employee").getAnnotations().isEmpty());
    }

    @Test
    void writeResolvedNeverMutatesTheInputDocument() {
        IcfDocument document = Icf.parse(RESOLVED_SOURCE);
        String before = Icf.write(document);
        Icf.writeResolved(document);
        // Raw model, schema annotations and field lists are untouched.
        assertEquals(before, Icf.write(document));
        assertEquals(Arrays.asList("empid", "empname"),
                document.getSchema().getTopLevelNode("employee").getFields());
        assertFalse(document.getSchema().getTopLevelNode("employee").getAnnotations().isEmpty());
        assertFalse(document.getRecord(0).getData().path("employee").has("empstatus"));
        org.icformat.icfj.model.IcfObject row0 =
                (org.icformat.icfj.model.IcfObject) document.getRecord(0).getData().get("salary").get(0);
        assertTrue(row0.hasRowAnnotations());
    }

    @Test
    void writeResolvedAppliesToMasterRowsToo() {
        String source = doc(
                "@schema",
                "Vendor[]:",
                "  [id, name]",
                "  !defaults:",
                "    = status=active",
                "@masters",
                "Vendor:",
                "  - V1, Acme",
                "  !overrides:",
                "    = status=inactive,",
                "      tier=gold",
                "  - V2, Globex",
                "@data");
        String resolved = Icf.writeResolved(Icf.parseLenient(source));
        assertFalse(resolved.contains("!"), () -> resolved);
        // §12d.3 order: declared fields, then defaults-only keys, then
        // override-only keys — master-row overrides count as observed keys too.
        assertTrue(resolved.contains("[id, name, status, tier]"), () -> resolved);
        assertTrue(resolved.contains("- V1, Acme, inactive, gold"), () -> resolved);
        assertTrue(resolved.contains("- V2, Globex, active,"), () -> resolved);
    }

    @Test
    void writeResolvedExtendsFieldListsWithObservedOverrideKeys() throws java.io.IOException {
        // Checklist §12d.3 on the v1.1 kitchen-sink fixture: the salary row's
        // override-only key (certificates) must survive the resolved export —
        // the salary field list gains idstatus (defaults) then certificates
        // (observed override key), and the values reparse per row.
        String fixture;
        try (java.io.InputStream in = getClass().getResourceAsStream("/employee_v11.icf")) {
            fixture = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        IcfDocument document = Icf.parse(fixture);
        String resolved = Icf.writeResolved(document);

        assertFalse(resolved.contains("!"), () -> resolved);
        assertTrue(resolved.contains("[empref, month, year, amount, idstatus, certificates]"),
                () -> resolved);
        assertTrue(resolved.contains("tobeissued, notreceived"), () -> resolved);

        IcfDocument reparsed = Icf.parse(resolved);
        org.icformat.icfj.model.IcfNode salary = reparsed.getRecord(0).getData().path("salary");
        assertEquals("tobeissued", salary.path(0).path("idstatus").asText());
        assertEquals("notreceived", salary.path(0).path("certificates").asText());
        // The second row was never overridden: default idstatus, empty certificates.
        assertEquals("issued", salary.path(1).path("idstatus").asText());
        assertEquals("", salary.path(1).path("certificates").asText());

        // The input fixture document is untouched.
        assertEquals(Arrays.asList("empref", "month", "year", "amount"),
                document.getSchemas().get("Employee").getTopLevelNode("salary").getFields());
    }

    // ---- §12d.1: whole-first / split-fallback tag validation -----------------

    @Test
    void splitFallbackAppliesEvenWhenWholePrefixIsNotADeclaredType() {
        // "X:1+Vendor:V9": the whole value's prefix X is not a declared master
        // type, but it contains an unescaped '+', so each joined part that is a
        // typed reference is validated — Vendor:V9 dangles and warns.
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "Vendor[]:",
                "  [id, name]",
                "Doc:",
                "  [ref]",
                "@masters",
                "Vendor:",
                "  - V1, Acme",
                "@data",
                "@record",
                "Doc:",
                "  = X:1+Vendor:V9"));
        assertTrue(result.isValid(), () -> result.toString());
        assertTrue(result.getWarnings().stream()
                .anyMatch(m -> "UNRESOLVED_MASTER_REFERENCE".equals(m.getCode())
                        && m.getMessage().contains("Vendor:V9")),
                () -> result.toString());

        // Whole-first: a master ID that itself contains '+' still resolves whole.
        ValidationResult plusId = Icf.validate(doc(
                "@schema",
                "Vendor[]:",
                "  [id, name]",
                "Doc:",
                "  [ref]",
                "@masters",
                "Vendor:",
                "  - V\\+1, Acme",
                "@data",
                "@record",
                "Doc:",
                "  = Vendor:V\\+1"));
        assertFalse(plusId.getMessages().stream()
                .anyMatch(m -> m.getCode().startsWith("UNRESOLVED")),
                () -> plusId.toString());
    }

    // ---- tagindex[] / summaryindex[] (ICX 1.2 §9) ---------------------------

    @Test
    void invertedIndexStructuresParseAndRoundTrip() {
        String icx = doc(
                "@kind icx",
                "@version 1.2",
                "@schema",
                "recordindex[]:",
                "  [RecordID, UUID, Line, Offset, Size, Checksum, Tags, Summary]",
                "tagindex[]:",
                "  [Tag, RecordIDs]",
                "summaryindex[]:",
                "  [RecordID, Summary]",
                "@data",
                "@record",
                "tagindex:",
                "  - Project:ICF, Prompt1+Prompt3",
                "  - Project:Struo, Prompt2",
                "summaryindex:",
                "  - Prompt1, Setup notes for the ICF workspace",
                "  - Prompt2, Struo build pipeline discussion");

        ValidationResult result = Icf.validate(icx);
        assertTrue(result.isValid(), () -> result.toString());

        IcfDocument parsed = Icf.parse(icx);
        assertEquals("Prompt1+Prompt3",
                parsed.getRecord(0).getData().path("tagindex").path(0).path("RecordIDs").asText());
        assertEquals(Arrays.asList("Prompt1", "Prompt3"),
                org.icformat.icfj.writer.IcxGenerator.splitTags(
                        parsed.getRecord(0).getData().path("tagindex").path(0).path("RecordIDs").asText()));

        // Ordinary collections: round-trips through the standard writer/parser.
        IcfDocument reparsed = Icf.parse(Icf.write(parsed));
        assertEquals(parsed.getRecord(0).getData(), reparsed.getRecord(0).getData());
    }
}
