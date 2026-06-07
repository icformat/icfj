package org.icformat.icfj.checksum;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

class ChecksumsTest {

    private static byte[] abc() {
        return "abc".getBytes(StandardCharsets.US_ASCII);
    }

    @Test
    void computesSha256WithSelfDescribingPrefix() {
        assertEquals(
                "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                Checksums.compute("sha256", abc()));
    }

    @Test
    void computesMd5() {
        assertEquals("md5:900150983cd24fb0d6963f7d28e17f72", Checksums.compute("md5", abc()));
    }

    @Test
    void computesCrc32AsEightHexDigits() {
        assertEquals("crc32:352441c2", Checksums.compute("crc32", abc()));
    }

    @Test
    void methodNameIsCaseInsensitive() {
        assertEquals(Checksums.compute("sha256", abc()), Checksums.compute("SHA256", abc()));
    }

    @Test
    void hashesOnlyTheRequestedRange() {
        byte[] data = "xxabcyy".getBytes(StandardCharsets.US_ASCII);
        assertEquals(Checksums.compute("sha256", abc()), Checksums.compute("sha256", data, 2, 3));
    }

    @Test
    void supportReflectsBuiltInsAndReservedNames() {
        assertTrue(Checksums.isSupported("sha256"));
        assertTrue(Checksums.isSupported("md5"));
        assertTrue(Checksums.isSupported("crc32"));

        // Reserved names are recognized but not yet computable.
        assertFalse(Checksums.isSupported("crc32c"));
        assertFalse(Checksums.isSupported("xxh3"));
        assertTrue(Checksums.isRecognized("crc32c"));
        assertTrue(Checksums.isRecognized("xxh3"));
        assertFalse(Checksums.isRecognized("nonsense"));
    }

    @Test
    void computeThrowsForReservedAndUnknownMethods() {
        assertThrows(IllegalArgumentException.class, () -> Checksums.compute("xxh3", abc()));
        assertThrows(IllegalArgumentException.class, () -> Checksums.compute("nonsense", abc()));
    }

    @Test
    void supportedMethodsListsBuiltIns() {
        assertTrue(Checksums.supportedMethods().containsAll(Checksums.BUILT_IN));
    }

    @Test
    void registeringAReservedMethodActivatesIt() {
        assertFalse(Checksums.isSupported("crc32c"));
        try {
            // A stand-in provider (returns two fixed bytes); the registry doesn't care how.
            Checksums.register("crc32c", (data, off, len) -> new byte[] {0x0a, (byte) 0xb1});

            assertTrue(Checksums.isSupported("crc32c"));
            assertEquals("crc32c:0ab1", Checksums.compute("crc32c", abc()));
            assertTrue(Checksums.supportedMethods().contains("crc32c"));
        } finally {
            assertTrue(Checksums.unregister("crc32c"));
        }
        // Cleaned up: back to reserved-but-unsupported.
        assertFalse(Checksums.isSupported("crc32c"));
        assertTrue(Checksums.isRecognized("crc32c"));
    }

    @Test
    void registerRejectsBlankNameOrNullFunction() {
        assertThrows(IllegalArgumentException.class,
                () -> Checksums.register("  ", (d, o, l) -> new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> Checksums.register("custom", null));
    }
}
