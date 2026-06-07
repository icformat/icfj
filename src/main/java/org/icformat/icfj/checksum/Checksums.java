package org.icformat.icfj.checksum;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.zip.CRC32;

/**
 * Computes checksum strings for ICF/ICX, honoring the {@code @hashmethod}
 * directive (ICF spec §19, ICX spec §4, §7).
 *
 * <p>Returned values are <b>self-describing</b>: {@code "<method>:<hex>"}, e.g.
 * {@code sha256:ba7816bf...}. This matches the spec examples and keeps a value
 * interpretable even when the {@code @hashmethod} header is stripped.
 *
 * <h2>Extension point</h2>
 * Hash methods live in a process-wide registry. Three methods are registered out
 * of the box, each reachable from the JDK with no external dependency:
 * {@link #SHA256} (the default), {@link #MD5} and {@link #CRC32}. Applications can
 * add more &mdash; including the spec's {@link #CRC32C} and {@link #XXH3}
 * <em>reserved</em> names, or entirely custom ones &mdash; via
 * {@link #register(String, HashFunction)}:
 *
 * <pre>{@code
 * Checksums.register("crc32c", (data, off, len) -> myCrc32c(data, off, len)); // returns digest bytes
 * Checksums.compute("crc32c", payload); // now "crc32c:...."
 * }</pre>
 *
 * <p>The registry is thread-safe. {@code crc32c} and {@code xxh3} are
 * <em>recognized</em> names ({@link #isRecognized}) but are not registered by
 * default, so {@link #isSupported} returns {@code false} for them until an
 * application supplies a provider.
 */
public final class Checksums {

    public static final String SHA256 = "sha256";
    public static final String MD5 = "md5";
    public static final String CRC32 = "crc32";

    /** Spec-recognized name; not registered by default (supply a provider to enable). */
    public static final String CRC32C = "crc32c";
    /** Spec-recognized name; not registered by default (supply a provider to enable). */
    public static final String XXH3 = "xxh3";

    /** Method names registered out of the box (no external dependency). */
    public static final Set<String> BUILT_IN = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(SHA256, MD5, CRC32)));

    /** Spec-recognized names that are not registered by default. */
    public static final Set<String> RESERVED = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(CRC32C, XXH3)));

    /**
     * A pluggable hash implementation: produces the raw digest bytes for a byte
     * range. {@link Checksums} hex-encodes the result and prefixes the method
     * name, so implementations only deal in bytes.
     */
    @FunctionalInterface
    public interface HashFunction {
        byte[] digest(byte[] data, int offset, int length);
    }

    private static final ConcurrentMap<String, HashFunction> REGISTRY = new ConcurrentHashMap<>();

    static {
        register(SHA256, (data, off, len) -> messageDigest("SHA-256", data, off, len));
        register(MD5, (data, off, len) -> messageDigest("MD5", data, off, len));
        register(CRC32, (data, off, len) -> {
            CRC32 crc = new CRC32();
            crc.update(data, off, len);
            long v = crc.getValue();
            return new byte[] {
                    (byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v
            };
        });
    }

    private Checksums() {
    }

    private static String normalize(String method) {
        return method == null ? "" : method.trim().toLowerCase(Locale.ROOT);
    }

    // ---- registry -------------------------------------------------------

    /**
     * Registers (or replaces) a hash method. The {@code method} name is matched
     * case-insensitively. Registering a name that is in {@link #RESERVED} (e.g.
     * {@code crc32c}) activates it.
     *
     * @throws IllegalArgumentException if {@code method} is blank or {@code function} is null.
     */
    public static void register(String method, HashFunction function) {
        String m = normalize(method);
        if (m.isEmpty()) {
            throw new IllegalArgumentException("Hash method name must not be blank.");
        }
        if (function == null) {
            throw new IllegalArgumentException("Hash function must not be null.");
        }
        REGISTRY.put(m, function);
    }

    /**
     * Removes a registered hash method.
     *
     * @return {@code true} if a method was removed.
     */
    public static boolean unregister(String method) {
        return REGISTRY.remove(normalize(method)) != null;
    }

    /** The currently registered (computable) method names, sorted. */
    public static Set<String> supportedMethods() {
        return Collections.unmodifiableSet(new TreeSet<>(REGISTRY.keySet()));
    }

    // ---- queries --------------------------------------------------------

    /** True when {@code method} is registered and therefore computable by {@link #compute}. */
    public static boolean isSupported(String method) {
        return REGISTRY.containsKey(normalize(method));
    }

    /** True when {@code method} is registered <b>or</b> a reserved spec name. */
    public static boolean isRecognized(String method) {
        String m = normalize(method);
        return REGISTRY.containsKey(m) || RESERVED.contains(m);
    }

    // ---- compute --------------------------------------------------------

    /** Computes {@code "<method>:<hex>"} over all of {@code data}. */
    public static String compute(String method, byte[] data) {
        return compute(method, data, 0, data.length);
    }

    /**
     * Computes {@code "<method>:<hex>"} over {@code data[offset, offset+length)}.
     *
     * @throws IllegalArgumentException if {@code method} is not registered (reserved
     *         names included, until a provider is registered for them).
     */
    public static String compute(String method, byte[] data, int offset, int length) {
        String m = normalize(method);
        HashFunction function = REGISTRY.get(m);
        if (function == null) {
            throw new IllegalArgumentException(RESERVED.contains(m)
                    ? "Hash method '" + m + "' is reserved; register a provider via "
                            + "Checksums.register(\"" + m + "\", ...) to enable it."
                    : "Unknown hash method: '" + method + "'.");
        }
        return m + ":" + toHex(function.digest(data, offset, length));
    }

    private static byte[] messageDigest(String algorithm, byte[] data, int offset, int length) {
        try {
            MessageDigest digest = MessageDigest.getInstance(algorithm);
            digest.update(data, offset, length);
            return digest.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(algorithm + " not available", e);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
