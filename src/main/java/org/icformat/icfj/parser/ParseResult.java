package org.icformat.icfj.parser;

import java.util.Collections;
import java.util.List;

import org.icformat.icfj.IcfDocument;
import org.icformat.icfj.validation.ValidationMessage;

/**
 * The result of a single parse: the (best-effort) document together with every
 * diagnostic gathered along the way. The parser never throws on content
 * problems; callers decide how to react to error-severity messages.
 */
public final class ParseResult {

    private final IcfDocument document;
    private final List<ValidationMessage> messages;

    public ParseResult(IcfDocument document, List<ValidationMessage> messages) {
        this.document = document;
        this.messages = Collections.unmodifiableList(messages);
    }

    public IcfDocument getDocument() {
        return document;
    }

    public List<ValidationMessage> getMessages() {
        return messages;
    }
}
