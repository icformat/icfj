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
import org.icformat.icfj.validation.ValidationResult;
import org.junit.jupiter.api.Test;

/**
 * Master types may be declared as children of a container in the schema
 * (e.g. {@code masterindextables: > m0000002:}). Those types must resolve in the
 * {@code @masters} section whether they are referenced flat (by type name alone)
 * or nested under their container. See the discussion around nested masters.
 */
class NestedMastersTest {

    private String nestedFixture() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/nested_masters.icf")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** The same document with the masters referenced flat instead of nested. */
    private static final String FLAT = String.join("\n",
            "@kind icf",
            "@version 1.0",
            "@delimiter comma",
            "@escape backslash",
            "",
            "@schema id=masterindextables",
            "",
            "masterindextables:",
            "",
            "  m0000002:",
            "    [masterindexvaluesid, masterid]",
            "",
            "  m0000001:",
            "    [masterindexvaluesid, masterid]",
            "",
            "@masters",
            "",
            "m0000002:",
            "  = 1, 10",
            "",
            "m0000001:",
            "  = 2, 5",
            "",
            "@data");

    @Test
    void parsesNestedMastersWithoutErrors() throws IOException {
        ValidationResult result = Icf.validate(nestedFixture());
        assertFalse(result.getErrors().stream()
                        .anyMatch(m -> "UNKNOWN_MASTER_TYPE".equals(m.getCode())),
                () -> result.toString());

        IcfMasters masters = Icf.parse(nestedFixture()).getMasters();
        assertMasterContents(masters);
    }

    @Test
    void parsesFlatMastersReferencingNestedTypes() {
        ValidationResult result = Icf.validate(FLAT);
        assertFalse(result.getErrors().stream()
                        .anyMatch(m -> "UNKNOWN_MASTER_TYPE".equals(m.getCode())),
                () -> result.toString());

        assertMasterContents(Icf.parse(FLAT).getMasters());
    }

    @Test
    void nestedAndFlatFormsYieldIdenticalMasters() throws IOException {
        IcfDocument nested = Icf.parse(nestedFixture());
        IcfDocument flat = Icf.parse(FLAT);
        assertEquals(flat.getMasters().asMap().keySet(), nested.getMasters().asMap().keySet());
        assertEquals(flat.toIcfNode(), nested.toIcfNode());
    }

    @Test
    void roundTripsNestedMasters() throws IOException {
        IcfDocument original = Icf.parse(nestedFixture());
        String written = Icf.write(original);

        assertTrue(Icf.isValid(written), () -> "written ICF must be valid:\n" + written);
        IcfDocument reparsed = Icf.parse(written);
        assertEquals(original.getMasters().asMap().keySet(), reparsed.getMasters().asMap().keySet());
        assertMasterContents(reparsed.getMasters());
    }

    private static void assertMasterContents(IcfMasters masters) {
        // The grouping container is organizational only — it must not become a type.
        assertNull(masters.getType("masterindextables"));
        assertEquals(2, masters.typeCount());

        IcfArray m2 = masters.getType("m0000002");
        assertNotNull(m2);
        assertEquals(1, m2.size());
        assertEquals("1", m2.get(0).path("masterindexvaluesid").asText());
        assertEquals("10", m2.get(0).path("masterid").asText());

        IcfArray m1 = masters.getType("m0000001");
        assertNotNull(m1);
        assertEquals("2", m1.get(0).path("masterindexvaluesid").asText());
        assertEquals("5", m1.get(0).path("masterid").asText());
    }
}
