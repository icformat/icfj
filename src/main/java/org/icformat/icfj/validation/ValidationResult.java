package org.icformat.icfj.validation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Outcome of validating an ICF document: an ordered list of diagnostics.
 *
 * <p>A document is considered {@linkplain #isValid() valid} when it contains no
 * {@link Severity#ERROR} messages. Warnings do not affect validity.
 */
public final class ValidationResult {

    private final List<ValidationMessage> messages;

    public ValidationResult(List<ValidationMessage> messages) {
        this.messages = Collections.unmodifiableList(new ArrayList<>(messages));
    }

    public List<ValidationMessage> getMessages() {
        return messages;
    }

    public List<ValidationMessage> getErrors() {
        return filter(Severity.ERROR);
    }

    public List<ValidationMessage> getWarnings() {
        return filter(Severity.WARNING);
    }

    /** {@code true} when there are no error-severity messages. */
    public boolean isValid() {
        return messages.stream().noneMatch(m -> m.getSeverity() == Severity.ERROR);
    }

    public boolean hasWarnings() {
        return messages.stream().anyMatch(m -> m.getSeverity() == Severity.WARNING);
    }

    private List<ValidationMessage> filter(Severity severity) {
        return messages.stream()
                .filter(m -> m.getSeverity() == severity)
                .collect(Collectors.toList());
    }

    @Override
    public String toString() {
        if (messages.isEmpty()) {
            return "ValidationResult: valid, no messages";
        }
        return "ValidationResult: " + (isValid() ? "valid" : "invalid") + System.lineSeparator()
                + messages.stream().map(ValidationMessage::toString)
                        .collect(Collectors.joining(System.lineSeparator()));
    }
}
