package org.icformat.icfj.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Demonstrates building an {@link IcfNode} tree programmatically with the
 * {@code put}/{@code add} API, then converting it to a string.
 */
class IcfBuilderTest {

    @Test
    void buildsTreeStepByStepThenConvertsToString() {
        // Start from an empty object and fill it in step by step.
        IcfObject root = IcfNode.object();

        // Scalar fields via chained put (returns the same object).
        root.put("invoiceNo", "INV-2026-001")
            .put("amount", 42000L)        // numbers/booleans stored as text
            .put("paid", true)
            .putNull("notes");

        // A nested object: putObject returns the child to keep building into.
        root.putObject("vendor")
            .put("id", "VEN100")
            .put("email", "vendor@example.com");

        // A collection of objects: addObject returns each new element.
        IcfArray items = root.putArray("items");
        items.addObject().put("sku", "A1").put("qty", 100);
        items.addObject().put("sku", "A2").put("qty", 50);

        // A collection of scalars.
        root.putArray("tags").add("urgent").add("q2");

        // Navigate the built tree.
        assertEquals("INV-2026-001", root.path("invoiceNo").asText());
        assertEquals("42000", root.path("amount").asText());
        assertEquals("true", root.path("paid").asText());
        assertTrue(root.path("notes").isNull());
        assertEquals("vendor@example.com", root.path("vendor").path("email").asText());
        assertEquals(2, root.path("items").size());
        assertEquals("50", root.path("items").get(1).path("qty").asText());
        assertEquals("q2", root.path("tags").get(1).asText());

        // Convert to a string with no external library.
        String json = root.toJsonString();
        assertEquals("{\"invoiceNo\":\"INV-2026-001\",\"amount\":\"42000\",\"paid\":\"true\","
                + "\"notes\":null,\"vendor\":{\"id\":\"VEN100\",\"email\":\"vendor@example.com\"},"
                + "\"items\":[{\"sku\":\"A1\",\"qty\":\"100\"},{\"sku\":\"A2\",\"qty\":\"50\"}],"
                + "\"tags\":[\"urgent\",\"q2\"]}", json);
    }

    @Test
    void putNodeOverloadAcceptsPrebuiltSubtrees() {
        IcfObject address = IcfNode.object().put("city", "Coimbatore");
        IcfArray phones = IcfNode.array().add("111").add("222");

        IcfObject root = IcfNode.object()
            .put("address", address)   // put(String, IcfNode) alias of set
            .put("phones", phones);

        assertEquals("Coimbatore", root.path("address").path("city").asText());
        assertEquals(2, root.path("phones").size());
    }
}
