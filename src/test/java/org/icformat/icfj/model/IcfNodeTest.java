package org.icformat.icfj.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class IcfNodeTest {

    @Test
    void buildsAndNavigatesObjectTree() {
        IcfObject root = IcfNode.object();
        root.put("id", "D001");
        IcfObject child = root.putObject("vendor");
        child.put("name", "Acme");
        IcfArray items = root.putArray("items");
        items.addObject().put("sku", "A1");
        items.addObject().put("sku", "A2");

        assertEquals("D001", root.path("id").asText());
        assertEquals("Acme", root.path("vendor").path("name").asText());
        assertEquals(2, root.path("items").size());
        assertEquals("A2", root.path("items").get(1).path("sku").asText());
    }

    @Test
    void pathNeverReturnsNullButGetCan() {
        IcfObject root = IcfNode.object();
        assertNull(root.get("nope"));
        assertTrue(root.path("nope").isMissing());
        // chaining through missing stays missing and yields the default text
        assertEquals("", root.path("a").path("b").path("c").asText());
        assertSame(IcfMissing.INSTANCE, root.path("a").path("b"));
    }

    @Test
    void nullIsDistinctFromEmptyString() {
        IcfObject root = IcfNode.object();
        root.putNull("phone");
        root.put("fax", "");

        assertTrue(root.path("phone").isNull());
        assertFalse(root.path("fax").isNull());
        assertTrue(root.path("fax").isString());
        assertEquals("", root.path("fax").asText());
    }

    @Test
    void ofNullProducesNullNode() {
        assertTrue(IcfNode.of(null).isNull());
        assertTrue(IcfNode.of("x").isString());
    }

    @Test
    void serializesToJsonWithoutExternalLibrary() {
        IcfObject root = IcfNode.object();
        root.put("id", "D001");
        root.putNull("phone");
        root.putArray("tags").add("a").add("b");

        assertEquals("{\"id\":\"D001\",\"phone\":null,\"tags\":[\"a\",\"b\"]}", root.toJsonString());
    }

    @Test
    void escapesJsonSpecialCharacters() {
        IcfString node = IcfNode.text("line1\nline2 \"quoted\" \\slash\\ \ttab");
        assertEquals("\"line1\\nline2 \\\"quoted\\\" \\\\slash\\\\ \\ttab\"", node.toJsonString());
    }

    @Test
    void prettyPrintsNestedStructures() {
        IcfObject root = IcfNode.object();
        root.put("id", "D001");
        root.putObject("vendor").put("name", "Acme");

        String expected = String.join("\n",
                "{",
                "  \"id\": \"D001\",",
                "  \"vendor\": {",
                "    \"name\": \"Acme\"",
                "  }",
                "}");
        assertEquals(expected, root.toPrettyString());
    }

    @Test
    void valueEqualityWorksForTrees() {
        IcfObject a = IcfNode.object();
        a.put("x", "1").putArray("ys").add("p").add("q");
        IcfObject b = IcfNode.object();
        b.put("x", "1").putArray("ys").add("p").add("q");

        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }
}
