package org.icformat.icfj;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.icformat.icfj.model.IcfMasters;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.validation.ValidationMessage;
import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/**
 * Master-to-master (foreign-key) references, spec §13: a master row may reference
 * another master via the {@code Type:Id} syntax in a field value. Parsing stores
 * the value as a plain string; {@link IcfMasters#resolveReference(String)} resolves
 * it; and a final pass warns (non-fatally) on dangling references. Mirrors icf.js.
 */
class MasterReferenceTest {

    private String fkFixture() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/master_fk.icf")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void roundTripsMasterToMasterForeignKey() throws IOException {
        IcfDocument original = Icf.parse(fkFixture());

        IcfObject project = original.getMasters().find("Project", "P001");
        assertNotNull(project);
        assertEquals("Vendor:V001", project.path("VendorRef").asText());

        // The reference resolves to the Vendor master it points at.
        IcfObject vendor = original.getMasters().resolveReference(project.path("VendorRef").asText());
        assertNotNull(vendor);
        assertEquals("ABC Developers", vendor.path("Name").asText());

        // Survives a write -> parse cycle unchanged.
        String written = Icf.write(original);
        assertTrue(written.contains("Vendor:V001"), () -> written);
        IcfDocument reparsed = Icf.parse(written);
        assertEquals("Vendor:V001",
                reparsed.getMasters().find("Project", "P001").path("VendorRef").asText());
        assertEquals("ABC Developers",
                reparsed.getMasters().resolveReference("Vendor:V001").path("Name").asText());
    }

    @Test
    void acceptsResolvableForeignKey() throws IOException {
        ValidationResult result = Icf.validate(fkFixture());
        assertTrue(result.isValid(), () -> result.toString());
        assertFalse(hasCode(result, "UNRESOLVED_MASTER_REFERENCE"), () -> result.toString());
    }

    @Test
    void warnsNonFatallyOnDanglingForeignKey() {
        String icf = String.join("\n",
                "@schema",
                "masters:",
                "  Vendor[]:",
                "    [VendorID, Name]",
                "  Project[]:",
                "    [ProjectID, Name, VendorRef]",
                "@masters",
                "Vendor:",
                "  - V001, ABC Developers",
                "Project:",
                "  - P001, XYZ Project, Vendor:V999",
                "@data");

        ValidationResult result = Icf.validate(icf);
        // Non-fatal: dangling references are warnings, not errors.
        assertTrue(result.isValid(), () -> result.toString());
        ValidationMessage warning = result.getWarnings().stream()
                .filter(m -> "UNRESOLVED_MASTER_REFERENCE".equals(m.getCode()))
                .findFirst()
                .orElse(null);
        assertNotNull(warning, () -> result.toString());
        assertTrue(warning.getMessage().contains("Vendor:V999"), warning::getMessage);
    }

    @Test
    void doesNotFalselyFlagEmailsUrlsOrTimes() {
        // None of these values should be treated as a master reference: an email has
        // no colon-prefixed identifier, a URL's prefix isn't a declared master type,
        // and a time's prefix starts with a digit (so it isn't even a candidate).
        String icf = String.join("\n",
                "@schema",
                "masters:",
                "  Vendor[]:",
                "    [VendorID, Name]",
                "doc:",
                "  [email, url, time]",
                "@masters",
                "Vendor:",
                "  - V001, ABC Developers",
                "@data",
                "@record id=D1",
                "doc:",
                "  = vendor@example.com, http://x.test/a, 09:00:00");

        ValidationResult result = Icf.validate(icf);
        assertFalse(hasCode(result, "UNRESOLVED_MASTER_REFERENCE"), () -> result.toString());
    }

    private static boolean hasCode(ValidationResult result, String code) {
        return result.getMessages().stream().anyMatch(m -> code.equals(m.getCode()));
    }
}
