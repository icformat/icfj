package org.icformat.icfj;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.icformat.icfj.parser.IcfParser;
import org.icformat.icfj.parser.ParseResult;
import org.icformat.icfj.exception.IcfParseException;
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.validation.IcfValidator;
import org.icformat.icfj.validation.ValidationResult;
import org.icformat.icfj.writer.IcfWriter;
import org.icformat.icfj.writer.IcxGenerator;
import org.icformat.icfj.writer.WriterOptions;

/**
 * Entry point for the icfj library.
 *
 * <pre>{@code
 * IcfDocument doc = Icf.parse(Paths.get("invoice_archive.icf"));
 * IcfNode data = doc.toIcfNode();
 *
 * ValidationResult result = Icf.validate(icfText);
 * if (!result.isValid()) {
 *     result.getErrors().forEach(System.out::println);
 * }
 *
 * String icf = Icf.write(myBuiltNode); // serialize back to .icf text
 * }</pre>
 *
 * <p>All input is read as UTF-8 (the ICF default encoding).
 */
public final class Icf {

    private static final IcfParser PARSER = new IcfParser();
    private static final IcfValidator VALIDATOR = new IcfValidator();
    private static final IcfWriter WRITER = new IcfWriter();
    private static final IcfWriter CHECKSUM_WRITER =
            new IcfWriter(WriterOptions.defaults().computeChecksum(true));
    private static final IcxGenerator ICX_GENERATOR = new IcxGenerator();

    private Icf() {
    }

    // ---- parse ----------------------------------------------------------

    /**
     * Parses ICF text into a document.
     *
     * @throws IcfParseException if the document contains error-level problems
     */
    public static IcfDocument parse(String text) {
        ParseResult result = PARSER.parse(text);
        boolean hasError = result.getMessages().stream()
                .anyMatch(m -> m.getSeverity() == org.icformat.icfj.validation.Severity.ERROR);
        if (hasError) {
            throw new IcfParseException(result.getMessages());
        }
        return result.getDocument();
    }

    public static IcfDocument parse(Reader reader) throws IOException {
        return parse(readAll(reader));
    }

    public static IcfDocument parse(InputStream in) throws IOException {
        return parse(new String(readBytes(in), StandardCharsets.UTF_8));
    }

    public static IcfDocument parse(Path path) throws IOException {
        return parse(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
    }

    /**
     * Parses ICF text, tolerating errors: returns a best-effort document and
     * never throws on content problems. Use {@link #validate(String)} to inspect
     * the diagnostics.
     */
    public static IcfDocument parseLenient(String text) {
        return PARSER.parse(text).getDocument();
    }

    // ---- validate -------------------------------------------------------

    public static ValidationResult validate(String text) {
        return VALIDATOR.validate(text);
    }

    public static ValidationResult validate(Reader reader) throws IOException {
        return validate(readAll(reader));
    }

    public static ValidationResult validate(InputStream in) throws IOException {
        return validate(new String(readBytes(in), StandardCharsets.UTF_8));
    }

    public static ValidationResult validate(Path path) throws IOException {
        return validate(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
    }

    /** Convenience: {@code true} when the text parses with no error-level problems. */
    public static boolean isValid(String text) {
        return validate(text).isValid();
    }

    // ---- write ----------------------------------------------------------

    /**
     * Serializes a document to ICF text using its own metadata and schema (round-trip faithful).
     *
     * @throws org.icformat.icfj.exception.IcfWriteException when a record's shape doesn't
     *         match the schema's declared kind &mdash; a collection node receives non-array
     *         data, a container node receives non-object data, or a row value resolves to
     *         a non-scalar.
     */
    public static String write(IcfDocument document) {
        return WRITER.writeToString(document);
    }

    /**
     * Serializes a programmatically built node to ICF text, inferring a schema
     * from its structure. An object is written as one record; an array as many.
     *
     * @throws org.icformat.icfj.exception.IcfWriteException if the structure cannot be represented in ICF
     */
    public static String write(IcfNode data) {
        return WRITER.writeToString(data);
    }

    public static void write(IcfDocument document, Path path) throws IOException {
        Files.write(path, write(document).getBytes(StandardCharsets.UTF_8));
    }

    public static void write(IcfNode data, Path path) throws IOException {
        Files.write(path, write(data).getBytes(StandardCharsets.UTF_8));
    }

    // ---- write with checksum -------------------------------------------

    /**
     * Like {@link #write(IcfDocument)}, but computes and emits a fresh
     * {@code @checksum} over the canonical content (spec §19) using the document's
     * {@code @hashmethod} (default {@code sha256}), replacing any stored value.
     * If the {@code @hashmethod} is not registered with
     * {@link org.icformat.icfj.checksum.Checksums}, no checksum is emitted.
     */
    public static String writeWithChecksum(IcfDocument document) {
        return CHECKSUM_WRITER.writeToString(document);
    }

    /** Like {@link #write(IcfNode)}, but also emits a computed {@code @checksum} (spec §19). */
    public static String writeWithChecksum(IcfNode data) {
        return CHECKSUM_WRITER.writeToString(data);
    }

    public static void writeWithChecksum(IcfDocument document, Path path) throws IOException {
        Files.write(path, writeWithChecksum(document).getBytes(StandardCharsets.UTF_8));
    }

    public static void writeWithChecksum(IcfNode data, Path path) throws IOException {
        Files.write(path, writeWithChecksum(data).getBytes(StandardCharsets.UTF_8));
    }

    // ---- ICX (companion index) -----------------------------------------

    /**
     * Builds an {@link IcfDocument} that represents the ICX index of {@code source}.
     * Serialize it with {@link #write(IcfDocument)} (or one of its overloads) to
     * produce the {@code .icx} text.
     *
     * <p>The {@code Line}, {@code Offset}, {@code Size} and {@code Checksum} index
     * fields are emitted as empty strings; supply the source text via
     * {@link #generateIcx(IcfDocument, String, String)} to populate them.
     */
    public static IcfDocument generateIcx(IcfDocument source) {
        return ICX_GENERATOR.generate(source);
    }

    /** Same as {@link #generateIcx(IcfDocument)} but also writes an {@code @source} directive. */
    public static IcfDocument generateIcx(IcfDocument source, String sourceFileName) {
        return ICX_GENERATOR.generate(source, sourceFileName);
    }

    /**
     * Builds the ICX index and populates positional fields (line, byte offset, size,
     * SHA-256 checksum) for each record by re-scanning {@code sourceText}.
     */
    public static IcfDocument generateIcx(IcfDocument source, String sourceFileName, String sourceText) {
        return ICX_GENERATOR.generate(source, sourceFileName, sourceText);
    }

    // ---- io helpers -----------------------------------------------------

    private static String readAll(Reader reader) throws IOException {
        StringBuilder sb = new StringBuilder();
        char[] buffer = new char[8192];
        int read;
        while ((read = reader.read(buffer)) != -1) {
            sb.append(buffer, 0, read);
        }
        return sb.toString();
    }

    private static byte[] readBytes(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}
