package org.icformat.icfj.exception;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import org.icformat.icfj.validation.ValidationMessage;

/**
 * Thrown when an ICF document cannot be parsed because it contains
 * {@link org.icformat.icfj.validation.Severity#ERROR error-level} problems.
 *
 * <p>The full list of diagnostics (including any warnings collected before the
 * failure) is available through {@link #getMessages()}.
 */
public class IcfParseException extends IcfException {

    private static final long serialVersionUID = 1L;

    private final transient List<ValidationMessage> messages;

    public IcfParseException(List<ValidationMessage> messages) {
        super(buildMessage(messages));
        this.messages = Collections.unmodifiableList(new ArrayList<>(messages));
    }

    public List<ValidationMessage> getMessages() {
        return messages;
    }

    private static String buildMessage(List<ValidationMessage> messages) {
        String detail = messages.stream()
                .map(ValidationMessage::toString)
                .collect(Collectors.joining(System.lineSeparator()));
        return "ICF document is not valid:" + System.lineSeparator() + detail;
    }
}
