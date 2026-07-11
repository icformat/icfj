package org.icformat.icfj;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/**
 * ICF 1.1 processing-model Phase 5 (upgrade checklist §6/§7): the
 * defaults-plus-overrides resolution API and record-aware (primary-first)
 * reference resolution.
 */
class ResolutionV11Test {

    private static String doc(String... lines) {
        return String.join("\n", lines);
    }

    private static final String RESOLUTION_DOC = doc(
            "@schema",
            "employee:",
            "  [empid, empname, empstatus]",
            "  !defaults:",
            "    = empstatus=employed,",
            "      grade=E1",
            "salary[]:",
            "  [month, amount]",
            "  !defaults:",
            "    = idstatus=issued",
            "@data",
            "@record id=1",
            "employee:",
            "  = 1, Anand, ",
            "salary:",
            "  - Jan, 12000",
            "  !overrides:",
            "    = idstatus=tobeissued,",
            "      certificates=notreceived",
            "  - Feb, 12500");

    @Test
    void resolvedCopyAppliesDefaultsThenOverrides() {
        IcfDocument document = Icf.parse(RESOLUTION_DOC);
        IcfObject resolved = document.getResolvedRecordData(0);

        // Defaults add supplementary keys absent from the row (spec §28).
        assertEquals("E1", resolved.path("employee").path("grade").asText());
        assertEquals("issued", resolved.path("salary").path(1).path("idstatus").asText());

        // Overrides replace/add on their own row only (spec §47).
        assertEquals("tobeissued", resolved.path("salary").path(0).path("idstatus").asText());
        assertEquals("notreceived", resolved.path("salary").path(0).path("certificates").asText());
        assertFalse(resolved.path("salary").path(1).has("certificates"));
    }

    @Test
    void emptyStringIsPresentAndNeverDefaulted() {
        IcfDocument document = Icf.parse(RESOLUTION_DOC);
        IcfObject resolved = document.getResolvedRecordData(0);
        // empstatus was written as an explicit empty cell — defaults must not fill it.
        assertEquals("", resolved.path("employee").path("empstatus").asText());
        assertTrue(resolved.path("employee").has("empstatus"));
    }

    @Test
    void resolutionNeverMutatesTheParsedModel() {
        IcfDocument document = Icf.parse(RESOLUTION_DOC);
        String before = document.getRecord(0).getData().toJsonString();
        document.getResolvedRecordData(0);
        assertEquals(before, document.getRecord(0).getData().toJsonString());
        // The raw row still has no default-injected keys.
        assertFalse(document.getRecord(0).getData().path("employee").has("grade"));
        assertFalse(document.getRecord(0).getData().path("salary").path(0).has("idstatus"));
    }

    // ---- primary-first reference resolution (spec §39/§45) -----------------

    private static final String PRIMARY_DOC = doc(
            "@schema",
            "masters:",
            "  employee:",
            "    [empid, empname]",
            "employee[]:",
            "  [empid, empname]",
            "salary[]:",
            "  [empref, month, amount]",
            "@masters",
            "employee:",
            "  = 2, GlobalMasterName",
            "@data",
            "@record id=1 primary=employee",
            "employee:",
            "  - 2, RecordLocalName",
            "salary:",
            "  - employee:2, Jan, 12000");

    @Test
    void primaryObjectsShadowSameNamedMasterTypes() {
        IcfDocument document = Icf.parseLenient(PRIMARY_DOC);
        IcfRecord record = document.getRecord(0);

        IcfObject resolved = document.resolveReference(record, "employee:2");
        assertNotNull(resolved);
        assertEquals("RecordLocalName", resolved.path("empname").asText());

        // Without record context, the global master wins.
        assertEquals("GlobalMasterName",
                document.getMasters().resolveReference("employee:2").path("empname").asText());
    }

    @Test
    void fallsBackToMastersWhenPrimaryDoesNotResolve() {
        IcfDocument document = Icf.parseLenient(PRIMARY_DOC);
        IcfRecord record = document.getRecord(0);
        // id 3 is not in the record-local employee rows and not in masters either.
        assertNull(document.resolveReference(record, "employee:3"));
        // A non-primary type goes straight to masters.
        assertNull(document.resolveReference(record, "vendor:1"));
    }

    @Test
    void unresolvedPrimaryReferenceWarns() {
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "employee[]:",
                "  [empid, empname]",
                "salary[]:",
                "  [empref, month]",
                "@data",
                "@record id=1 primary=employee",
                "employee:",
                "  - 2, Anand",
                "salary:",
                "  - employee:9, Jan"));
        assertTrue(result.isValid(), () -> result.toString());
        assertTrue(result.getWarnings().stream()
                .anyMatch(m -> "UNRESOLVED_PRIMARY_REFERENCE".equals(m.getCode())
                        && m.getMessage().contains("employee:9")),
                () -> result.toString());
    }

    @Test
    void resolvedPrimaryReferenceSuppressesMasterWarning() {
        ValidationResult result = Icf.validate(PRIMARY_DOC);
        assertFalse(result.getMessages().stream()
                .anyMatch(m -> "UNRESOLVED_MASTER_REFERENCE".equals(m.getCode())
                        || "UNRESOLVED_PRIMARY_REFERENCE".equals(m.getCode())),
                () -> result.toString());
    }

    @Test
    void warnsWhenPrimaryNamesAnObjectAbsentFromTheRecord() {
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "employee:",
                "  [empid]",
                "@data",
                "@record id=1 primary=designation",
                "employee:",
                "  = 1"));
        assertTrue(result.isValid(), () -> result.toString());
        assertTrue(result.getWarnings().stream()
                .anyMatch(m -> "PRIMARY_OBJECT_NOT_FOUND".equals(m.getCode())
                        && m.getMessage().contains("designation")),
                () -> result.toString());
    }
}
