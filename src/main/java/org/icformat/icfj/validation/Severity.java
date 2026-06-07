package org.icformat.icfj.validation;

/**
 * Severity of a {@link ValidationMessage}.
 */
public enum Severity {
    /** A violation that makes the document invalid. */
    ERROR,
    /** A recommendation or non-fatal deviation from the specification. */
    WARNING
}
