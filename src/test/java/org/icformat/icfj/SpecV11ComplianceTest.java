package org.icformat.icfj;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.icformat.icfj.model.SchemaNode;
import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/**
 * ICF 1.1 diagnostics and behaviors (upgrade checklist §1, §3, §4, §5, §8, §9):
 * version gate, reserved object names, schema/row annotation diagnostics,
 * constraint validation, and row-marker discipline.
 */
class SpecV11ComplianceTest {

    private static String doc(String... lines) {
        return String.join("\n", lines);
    }

    private static boolean hasCode(ValidationResult result, String code) {
        return result.getMessages().stream().anyMatch(m -> code.equals(m.getCode()));
    }

    // ---- failed annotation openers do not cascade (tri-library parity) -----

    @Test
    void failedAnnotationOpenersSinkTheirEntriesWithoutCascadingDiagnostics() {
        // The agreed tri-library behavior: a failed `!name:` opener keeps a
        // discarded sink open, so its entry rows are swallowed — one diagnostic
        // per root cause, no UNEXPECTED_SCHEMA_LINE / ROW_WITHOUT_OWNER cascade.
        ValidationResult result = Icf.validate(doc(
                "@kind icf",
                "@version 1.1",
                "@schema",
                "",
                "!defaults:",
                "  = a=1",
                "",
                "X:",
                "  [a]",
                "  !bogus:",
                "    = 1",
                "  !com.example.keep:",
                "    = 2",
                "  !defaults:",
                "    = nodefault",
                "",
                "@data",
                "",
                "@record",
                "",
                "!overrides:",
                "  = a=1",
                "",
                "X:",
                "  = 1"));

        java.util.List<String> codes = result.getMessages().stream()
                .map(m -> m.getSeverity() + ":" + m.getCode())
                .sorted()
                .collect(java.util.stream.Collectors.toList());
        assertEquals(Arrays.asList(
                "ERROR:ANNOTATION_WITHOUT_OWNER",
                "ERROR:ROW_ANNOTATION_WITHOUT_ROW",
                "WARNING:MALFORMED_ANNOTATION_ENTRY",
                "WARNING:UNKNOWN_ANNOTATION"),
                codes, () -> result.toString());
    }

    // ---- §1: version gate ------------------------------------------------

    @Test
    void acceptsVersions10And11SilentlyWarnsAt12ErrorsAt20() {
        String body = "\n@schema\nDoc:\n  [x]\n@data\n";

        ValidationResult v10 = Icf.validate("@version 1.0" + body);
        assertTrue(v10.isValid());
        assertFalse(hasCode(v10, "HIGHER_MINOR_VERSION"), () -> v10.toString());

        ValidationResult v11 = Icf.validate("@version 1.1" + body);
        assertTrue(v11.isValid());
        assertFalse(hasCode(v11, "HIGHER_MINOR_VERSION"), () -> v11.toString());

        ValidationResult v12 = Icf.validate("@version 1.2" + body);
        assertTrue(v12.isValid());
        assertTrue(hasCode(v12, "HIGHER_MINOR_VERSION"), () -> v12.toString());

        ValidationResult v20 = Icf.validate("@version 2.0" + body);
        assertFalse(v20.isValid());
        assertTrue(hasCode(v20, "UNSUPPORTED_MAJOR_VERSION"), () -> v20.toString());
    }

    // ---- §3: reserved names as object names --------------------------------

    @Test
    void warnsOnReservedObjectNameInIcfDocuments() {
        ValidationResult result = Icf.validate(doc(
                "@kind icf",
                "@schema",
                "masters:",
                "  Vendor:",
                "    [id, name]",
                "@data"));
        assertTrue(result.isValid(), () -> result.toString());
        assertTrue(hasCode(result, "RESERVED_OBJECT_NAME"), () -> result.toString());
    }

    @Test
    void reservedNameWarningFiresInEveryDocumentKind() {
        // ICX 1.1 §4 aligns ICX with the ICF reserved-name rule: the former
        // @kind icx exemption is gone. A legacy ICX 1.0 file using index[] gets
        // the non-fatal warning but stays valid.
        ValidationResult result = Icf.validate(doc(
                "@kind icx",
                "@schema",
                "index[]:",
                "  [RecordID, UUID, Line, Offset, Size, Checksum]",
                "@data",
                "@record",
                "index:",
                "  - R1,,1,0,10,"));
        assertTrue(result.isValid(), () -> result.toString());
        assertTrue(hasCode(result, "RESERVED_OBJECT_NAME"), () -> result.toString());
    }

    @Test
    void missingKindAlsoGetsTheReservedNameWarning() {
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "masters:",
                "  Vendor:",
                "    [id]",
                "@data"));
        assertTrue(hasCode(result, "RESERVED_OBJECT_NAME"), () -> result.toString());
    }

    // ---- §12b: ICX v1.1 shared-index fallback -------------------------------

    @Test
    void recordindexFallbackResolvesUndeclaredTypes() {
        // ICX 1.1 §6: undeclared @masters/@data types implicitly use the shared
        // recordindex[] structure. No UNKNOWN_MASTER_TYPE/UNKNOWN_NODE, and no
        // reserved-name warning (recordindex is not a reserved directive name).
        String text = doc(
                "@kind icx",
                "@version 1.1",
                "@schema",
                "recordindex[]:",
                "  [RecordID, UUID, Line, Offset, Size, Checksum]",
                "@masters",
                "Vendor:",
                "  - VEN001,,53,1120,58,sha256:VEND",
                "@data",
                "@record",
                "Invoice:",
                "  - INV001,,75,1600,980,sha256:DOC");
        ValidationResult result = Icf.validate(text);
        assertTrue(result.isValid(), () -> result.toString());
        assertFalse(hasCode(result, "RESERVED_OBJECT_NAME"), () -> result.toString());
        assertFalse(hasCode(result, "UNKNOWN_MASTER_TYPE"), () -> result.toString());
        assertFalse(hasCode(result, "UNKNOWN_NODE"), () -> result.toString());

        IcfDocument parsed = Icf.parse(text);
        assertEquals("sha256:VEND",
                parsed.getMasters().find("Vendor", "VEN001").path("Checksum").asText());
        assertEquals("INV001",
                parsed.getRecord(0).getData().path("Invoice").path(0).path("RecordID").asText());
    }

    @Test
    void recordindexIsPreferredOverLegacyIndexWhenBothAreDeclared() {
        IcfDocument parsed = Icf.parseLenient(doc(
                "@kind icx",
                "@schema",
                "recordindex[]:",
                "  [NewA, NewB]",
                "index[]:",
                "  [OldA, OldB]",
                "@data",
                "@record",
                "Invoice:",
                "  - 1, 2"));
        // The undeclared type takes the ICX 1.1 recordindex fields, not the legacy ones.
        assertEquals("1", parsed.getRecord(0).getData().path("Invoice").path(0).path("NewA").asText());
        assertFalse(parsed.getRecord(0).getData().path("Invoice").path(0).has("OldA"));
    }

    @Test
    void legacyIndexFallbackStillResolvesButWarnsReservedName() {
        // ICX 1.0 compat: index[] still supplies the shared schema; the document
        // stays valid but now carries the sanctioned RESERVED_OBJECT_NAME warning.
        String text = doc(
                "@kind icx",
                "@version 1.0",
                "@schema",
                "index[]:",
                "  [RecordID, UUID, Line, Offset, Size, Checksum]",
                "@data",
                "@record",
                "Invoice:",
                "  - INV001,,75,1600,980,sha256:DOC");
        ValidationResult result = Icf.validate(text);
        assertTrue(result.isValid(), () -> result.toString());
        assertTrue(hasCode(result, "RESERVED_OBJECT_NAME"), () -> result.toString());
        assertFalse(hasCode(result, "UNKNOWN_NODE"), () -> result.toString());

        IcfDocument parsed = Icf.parseLenient(text);
        assertEquals("INV001",
                parsed.getRecord(0).getData().path("Invoice").path(0).path("RecordID").asText());
    }

    // ---- §4: schema annotations -------------------------------------------

    @Test
    void acceptsCompactAnnotationFormAndMergesRepeatedBlocks() {
        IcfDocument docModel = Icf.parseLenient(doc(
                "@schema",
                "employee:",
                "  [empid, empname]",
                "  !indexes: empid",
                "  !indexes:",
                "    = empname",
                "@data"));
        SchemaNode employee = docModel.getSchema().getTopLevelNode("employee");
        assertEquals(Arrays.asList("empid", "empname"), employee.getIndexes());
    }

    @Test
    void preservesNamespacedAnnotationsWithoutWarning() {
        String text = doc(
                "@schema",
                "employee:",
                "  [empid]",
                "  !com.docuventa.retention:",
                "    = years=7",
                "@data");
        ValidationResult result = Icf.validate(text);
        assertFalse(hasCode(result, "UNKNOWN_ANNOTATION"), () -> result.toString());
        SchemaNode employee = Icf.parseLenient(text).getSchema().getTopLevelNode("employee");
        assertEquals(Arrays.asList("years=7"), employee.getAnnotation("com.docuventa.retention"));
    }

    @Test
    void warnsOnUnknownAnnotationButStillStoresIt() {
        String text = doc(
                "@schema",
                "employee:",
                "  [empid]",
                "  !custom:",
                "    = something",
                "@data");
        ValidationResult result = Icf.validate(text);
        assertTrue(result.isValid());
        assertTrue(hasCode(result, "UNKNOWN_ANNOTATION"), () -> result.toString());
        SchemaNode employee = Icf.parseLenient(text).getSchema().getTopLevelNode("employee");
        assertEquals(Arrays.asList("something"), employee.getAnnotation("custom"));
    }

    @Test
    void errorsOnAnnotationWithoutOwner() {
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "!indexes:",
                "  = empid",
                "employee:",
                "  [empid]",
                "@data"));
        assertFalse(result.isValid());
        assertTrue(hasCode(result, "ANNOTATION_WITHOUT_OWNER"), () -> result.toString());
    }

    @Test
    void warnsOnAnnotationAfterChildrenButStillStoresIt() {
        String text = doc(
                "@schema",
                "employee:",
                "  [empid]",
                "  address:",
                "    [street]",
                "  !indexes:",
                "    = empid",
                "@data");
        ValidationResult result = Icf.validate(text);
        assertTrue(result.isValid());
        assertTrue(hasCode(result, "ANNOTATION_AFTER_CHILDREN"), () -> result.toString());
        SchemaNode employee = Icf.parseLenient(text).getSchema().getTopLevelNode("employee");
        assertEquals(Arrays.asList("empid"), employee.getIndexes());
    }

    @Test
    void warnsOnMalformedStandardAnnotationEntriesButPreservesThem() {
        String text = doc(
                "@schema",
                "employee:",
                "  [empid]",
                "  !defaults:",
                "    = statusonly",
                "  !constraints:",
                "    = empid",
                "@data");
        ValidationResult result = Icf.validate(text);
        assertTrue(result.isValid());
        assertEquals(2, result.getMessages().stream()
                .filter(m -> "MALFORMED_ANNOTATION_ENTRY".equals(m.getCode())).count(),
                () -> result.toString());
        SchemaNode employee = Icf.parseLenient(text).getSchema().getTopLevelNode("employee");
        assertEquals(Arrays.asList("statusonly"), employee.getAnnotation("defaults"));
        assertTrue(employee.getDefaults().isEmpty()); // not parseable as k=v
    }

    // ---- §5: row annotations ------------------------------------------------

    @Test
    void errorsOnRowAnnotationWithoutPrecedingRow() {
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "salary[]:",
                "  [month, amount]",
                "@data",
                "@record",
                "salary:",
                "!overrides:",
                "  = idstatus=x"));
        assertFalse(result.isValid());
        assertTrue(hasCode(result, "ROW_ANNOTATION_WITHOUT_ROW"), () -> result.toString());
    }

    @Test
    void bindsRowAnnotationsToMasterRowsAndRoundTripsThem() {
        IcfDocument docModel = Icf.parseLenient(doc(
                "@schema",
                "Vendor[]:",
                "  [id, name]",
                "@masters",
                "Vendor:",
                "  - V1, Acme",
                "  !overrides:",
                "    = name=Acme Corp",
                "  - V2, Globex",
                "@data"));
        org.icformat.icfj.model.IcfObject row0 =
                (org.icformat.icfj.model.IcfObject) docModel.getMasters().getType("Vendor").get(0);
        org.icformat.icfj.model.IcfObject row1 =
                (org.icformat.icfj.model.IcfObject) docModel.getMasters().getType("Vendor").get(1);
        assertEquals("Acme Corp", row0.getOverrides().get("name"));
        assertFalse(row1.hasRowAnnotations());

        // §10 round-trip guarantee: master row annotations survive write → parse.
        IcfDocument reparsed = Icf.parseLenient(Icf.write(docModel));
        assertEquals(docModel.getMasters().asMap(), reparsed.getMasters().asMap());
    }

    // ---- §8: constraint validation -------------------------------------------

    @Test
    void warnsOnMissingRequiredFieldDocumentStaysValid() {
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "employee:",
                "  [empid, empemail]",
                "  !constraints:",
                "    = empemail:required",
                "@data",
                "@record id=1",
                "employee:",
                "  = 1,",
                "@record id=2",
                "employee:",
                "  = 2, b@example.com"));
        assertTrue(result.isValid(), () -> result.toString());
        assertEquals(1, result.getMessages().stream()
                .filter(m -> "REQUIRED_FIELD_MISSING".equals(m.getCode())).count(),
                () -> result.toString());
    }

    @Test
    void warnsOnUniqueViolationAcrossRecordsAndMasters() {
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "Vendor[]:",
                "  [id, name]",
                "  !constraints:",
                "    = id:unique",
                "@masters",
                "Vendor:",
                "  - V1, Acme",
                "  - V1, Duplicate",
                "@data"));
        assertTrue(result.isValid(), () -> result.toString());
        assertEquals(1, result.getMessages().stream()
                .filter(m -> "UNIQUE_CONSTRAINT_VIOLATION".equals(m.getCode())).count(),
                () -> result.toString());
    }

    @Test
    void warnsOnUnknownConstraintKeyword() {
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "employee:",
                "  [empid]",
                "  !constraints:",
                "    = empid:unico",
                "@data",
                "@record",
                "employee:",
                "  = 1"));
        assertTrue(result.isValid(), () -> result.toString());
        assertTrue(hasCode(result, "UNKNOWN_CONSTRAINT"), () -> result.toString());
    }

    // ---- §9: row-marker discipline ---------------------------------------------

    @Test
    void warnsOnWrongRowMarkers() {
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "Header:",
                "  [title]",
                "Items[]:",
                "  [sku]",
                "@data",
                "@record",
                "Header:",
                "  - DashOnSingleton",
                "Items:",
                "  = EqualsOnCollection"));
        assertTrue(result.isValid(), () -> result.toString());
        assertEquals(2, result.getMessages().stream()
                .filter(m -> "WRONG_ROW_MARKER".equals(m.getCode())).count(),
                () -> result.toString());
    }

    @Test
    void warnsOnCompactSyntaxOnCollections() {
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "Items[]:",
                "  [sku, qty]",
                "@data",
                "@record",
                "Items:A1, 10"));
        assertTrue(result.isValid(), () -> result.toString());
        assertTrue(hasCode(result, "COMPACT_COLLECTION_SYNTAX"), () -> result.toString());
        // Still parsed as one row (unchanged v1.0 behavior).
        IcfDocument docModel = Icf.parseLenient(doc(
                "@schema",
                "Items[]:",
                "  [sku, qty]",
                "@data",
                "@record",
                "Items:A1, 10"));
        assertEquals(1, docModel.getRecord(0).getData().path("Items").size());
    }

    // ---- reference-candidate pattern (checklist §6) ----------------------------

    @Test
    void referenceCandidatePatternAcceptsDotsAndHyphensInTheTypeName() {
        ValidationResult result = Icf.validate(doc(
                "@schema",
                "com.acme-vendor[]:",
                "  [id, name]",
                "Doc:",
                "  [ref]",
                "@masters",
                "com.acme-vendor:",
                "  - V1, Acme",
                "@data",
                "@record",
                "Doc:",
                "  = com.acme-vendor:V9"));
        assertTrue(result.isValid(), () -> result.toString());
        assertTrue(hasCode(result, "UNRESOLVED_MASTER_REFERENCE"), () -> result.toString());
    }
}
