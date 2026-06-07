package org.icformat.icfj.validation;

import org.icformat.icfj.parser.IcfParser;
import org.icformat.icfj.parser.ParseResult;

/**
 * Validates ICF text by running it through the {@link IcfParser} and reporting
 * every diagnostic the parser collected. Never throws on content problems.
 */
public final class IcfValidator {

    private final IcfParser parser = new IcfParser();

    public ValidationResult validate(String text) {
        ParseResult result = parser.parse(text);
        return new ValidationResult(result.getMessages());
    }
}
