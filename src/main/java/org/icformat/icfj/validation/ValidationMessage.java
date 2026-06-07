package org.icformat.icfj.validation;

import java.util.Objects;

/**
 * A single diagnostic produced while parsing or validating an ICF document.
 */
public final class ValidationMessage {

    private final Severity severity;
    private final String code;
    private final String message;
    private final int line;

    public ValidationMessage(Severity severity, String code, String message, int line) {
        this.severity = Objects.requireNonNull(severity, "severity");
        this.code = Objects.requireNonNull(code, "code");
        this.message = Objects.requireNonNull(message, "message");
        this.line = line;
    }

    public Severity getSeverity() {
        return severity;
    }

    /** Stable machine-readable code, e.g. {@code FIELD_COUNT_MISMATCH}. */
    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    /** 1-based source line number, or {@code 0} when not tied to a specific line. */
    public int getLine() {
        return line;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(severity);
        if (line > 0) {
            sb.append(" (line ").append(line).append(')');
        }
        sb.append(" [").append(code).append("] ").append(message);
        return sb.toString();
    }
}
