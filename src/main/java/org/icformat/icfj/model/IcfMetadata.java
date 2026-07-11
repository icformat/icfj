package org.icformat.icfj.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The metadata directives declared in an ICF document (lines beginning with
 * {@code @} other than the {@code @schema}, {@code @data} and {@code @record}
 * section markers).
 *
 * <p>Directive names are stored without the leading {@code @}.
 */
public final class IcfMetadata {

    public static final char DEFAULT_DELIMITER = ',';
    public static final char DEFAULT_ESCAPE = '\\';

    /** Default {@code @hashmethod} when a document declares none. */
    public static final String DEFAULT_HASH_METHOD = "sha256";

    private final Map<String, String> directives = new LinkedHashMap<>();
    private final Map<String, String> userMetadata = new LinkedHashMap<>();

    public void put(String name, String value) {
        directives.put(name, value);
    }

    public String get(String name) {
        return directives.get(name);
    }

    public boolean has(String name) {
        return directives.containsKey(name);
    }

    /** All directives, in declaration order. */
    public Map<String, String> asMap() {
        return Collections.unmodifiableMap(directives);
    }

    // ---- @metadata user-defined section (spec §5) -----------------------

    /** Adds or replaces a user-defined metadata entry (from the {@code @metadata} section). */
    public void putUserMetadata(String name, String value) {
        userMetadata.put(name, value);
    }

    /** Returns a user-defined metadata value, or {@code null} if absent. */
    public String getUserMetadata(String name) {
        return userMetadata.get(name);
    }

    public boolean hasUserMetadata(String name) {
        return userMetadata.containsKey(name);
    }

    /** All user-defined metadata, in declaration order. */
    public Map<String, String> userMetadataAsMap() {
        return Collections.unmodifiableMap(userMetadata);
    }

    public boolean hasUserMetadata() {
        return !userMetadata.isEmpty();
    }

    /**
     * The {@code @kind} directive &mdash; identifies the file format
     * ({@code "icf"} or {@code "icx"}). When the document declares no
     * {@code @kind}, returns {@code null}; the writer emits {@code "icf"}
     * as the default when serializing an {@link org.icformat.icfj.IcfDocument}
     * and {@code "icx"} when {@link org.icformat.icfj.writer.IcxGenerator}
     * built the document.
     */
    public String getKind() {
        return get("kind");
    }

    /**
     * The {@code @records} directive &mdash; total record count. Returns the
     * raw string so non-numeric author intent is preserved; use
     * {@link #getRecordsAsInt()} for a parsed value.
     */
    public String getRecords() {
        return get("records");
    }

    /**
     * Parses {@code @records} as an integer, or returns {@code null} when the
     * directive is absent or non-numeric.
     */
    public Integer getRecordsAsInt() {
        String value = get("records");
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public String getVersion() {
        return get("version");
    }

    public String getEncoding() {
        return get("encoding");
    }

    public String getSpecification() {
        return get("specification");
    }

    public String getSchemaUrl() {
        return get("schema-url");
    }

    public String getNamespace() {
        return get("namespace");
    }

    public String getVendor() {
        return get("vendor");
    }

    public String getGenerator() {
        return get("generator");
    }

    public String getCreated() {
        return get("created");
    }

    public String getModified() {
        return get("modified");
    }

    public String getChecksum() {
        return get("checksum");
    }

    public String getRevision() {
        return get("revision");
    }

    /**
     * The {@code @hashmethod} directive &mdash; the checksum algorithm used by the
     * document. Defaults to {@link #DEFAULT_HASH_METHOD} ({@code "sha256"}) when
     * absent; {@code md5} and {@code crc32} are also built in, and {@code crc32c}
     * / {@code xxh3} are reserved names for the future hash-method extension point.
     */
    public String getHashMethod() {
        return get("hashmethod");
    }

    /**
     * ICX-only: the {@code @sourcechecksum} directive &mdash; the content checksum
     * of the source ICF file (excluding its metadata). Mirrors the source ICF's
     * own {@code @checksum} value (ICX spec §4).
     */
    public String getSourceChecksum() {
        return get("sourcechecksum");
    }

    /**
     * ICX-only: the {@code @sourcefilechecksum} directive &mdash; the full-file
     * checksum of the source ICF file, including its metadata (ICX spec §4).
     */
    public String getSourceFileChecksum() {
        return get("sourcefilechecksum");
    }

    /** ICX-only: the {@code @sourcerevision} directive (the ICF revision the index was built from). */
    public String getSourceRevision() {
        return get("sourcerevision");
    }

    /**
     * ICX-only (spec v1.2 §5): the {@code @sourcebytes} directive &mdash; the
     * UTF-8 byte length of the source ICF file, a cheap staleness check for the
     * index's byte offsets. Raw string; {@code null} when absent.
     */
    public String getSourceBytes() {
        return get("sourcebytes");
    }

    /** ICX-only: the {@code @source} directive (the associated ICF file path). */
    public String getSource() {
        return get("source");
    }

    /** Optional {@code @index} directive: an associated ICX index filename (spec §13 example). */
    public String getIndex() {
        return get("index");
    }

    /** Resolves {@code @delimiter} to a character. Defaults to comma. */
    public char getDelimiterChar() {
        return resolveDelimiter(get("delimiter"));
    }

    /** Resolves {@code @escape} to a character. Defaults to backslash. */
    public char getEscapeChar() {
        return resolveEscape(get("escape"));
    }

    public static char resolveDelimiter(String value) {
        if (value == null) {
            return DEFAULT_DELIMITER;
        }
        switch (value.trim().toLowerCase()) {
            case "":
            case "comma":
                return ',';
            case "tab":
                return '\t';
            case "semicolon":
                return ';';
            case "pipe":
                return '|';
            case "space":
                return ' ';
            default:
                String v = value.trim();
                return v.length() == 1 ? v.charAt(0) : DEFAULT_DELIMITER;
        }
    }

    public static char resolveEscape(String value) {
        if (value == null) {
            return DEFAULT_ESCAPE;
        }
        String v = value.trim();
        if (v.isEmpty() || v.equalsIgnoreCase("backslash")) {
            return '\\';
        }
        return v.length() == 1 ? v.charAt(0) : DEFAULT_ESCAPE;
    }

    @Override
    public String toString() {
        return "IcfMetadata" + directives;
    }
}
