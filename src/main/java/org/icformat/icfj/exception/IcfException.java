package org.icformat.icfj.exception;

/**
 * Base class for all unchecked exceptions raised by the icfj library.
 */
public class IcfException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public IcfException(String message) {
        super(message);
    }

    public IcfException(String message, Throwable cause) {
        super(message, cause);
    }
}
