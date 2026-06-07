package org.icformat.icfj.writer;

/**
 * Tunable settings for {@link IcfWriter}.
 */
public final class WriterOptions {

    private int indentWidth = 2;
    private String newline = "\n";
    private String scalarArrayField = "value";
    private boolean textBlocksEnabled = true;
    private String textBlockTag = "TEXT";
    private boolean computeChecksum = false;

    public static WriterOptions defaults() {
        return new WriterOptions();
    }

    /** Number of spaces per indentation level (specification recommends 2). */
    public int getIndentWidth() {
        return indentWidth;
    }

    public WriterOptions indentWidth(int indentWidth) {
        this.indentWidth = Math.max(1, indentWidth);
        return this;
    }

    /** Line terminator. Defaults to LF, the ICF canonical line ending. */
    public String getNewline() {
        return newline;
    }

    public WriterOptions newline(String newline) {
        this.newline = newline;
        return this;
    }

    /**
     * Field name synthesized for a collection whose elements are scalars (ICF has
     * no scalar arrays, so each value becomes a single-field row). Defaults to
     * {@code "value"}.
     */
    public String getScalarArrayField() {
        return scalarArrayField;
    }

    public WriterOptions scalarArrayField(String scalarArrayField) {
        this.scalarArrayField = scalarArrayField;
        return this;
    }

    /**
     * Whether single-value rows with multiline content should be emitted as
     * preformatted text blocks ({@code <<TAG ... TAG>>}, spec §18) instead of
     * comma-row syntax with escaped {@code \n}. Defaults to {@code true}.
     */
    public boolean isTextBlocksEnabled() {
        return textBlocksEnabled;
    }

    public WriterOptions textBlocksEnabled(boolean enabled) {
        this.textBlocksEnabled = enabled;
        return this;
    }

    /** Tag identifier used by the writer for emitted text blocks. Defaults to {@code "TEXT"}. */
    public String getTextBlockTag() {
        return textBlockTag;
    }

    public WriterOptions textBlockTag(String textBlockTag) {
        if (textBlockTag != null && !textBlockTag.isEmpty()) {
            this.textBlockTag = textBlockTag;
        }
        return this;
    }

    /**
     * Whether the writer should compute and emit the document's {@code @checksum}
     * at serialization time (ICF spec §19). When enabled, the writer hashes the
     * canonical content sections ({@code @schema}/{@code @masters}/{@code @data},
     * excluding all metadata) with the document's {@code @hashmethod} and emits a
     * fresh {@code @checksum}, replacing any value stored on the document. When
     * disabled (the default), a stored {@code @checksum} is passed through verbatim.
     */
    public boolean isComputeChecksumEnabled() {
        return computeChecksum;
    }

    public WriterOptions computeChecksum(boolean enabled) {
        this.computeChecksum = enabled;
        return this;
    }
}
