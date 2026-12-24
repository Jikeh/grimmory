package org.booklore.service.moonsync.position.mobi;

/**
 * A MOBI-family book's text could not be decoded (not a MOBI file, damaged, protected, or a shape Grimmory's reader can't
 * open either). Callers degrade to a percent-only position, as with an EPUB's {@code EpubContentException}.
 */
public class MobiContentException extends RuntimeException {

    public MobiContentException(String message) {
        super(message);
    }

    public MobiContentException(String message, Throwable cause) {
        super(message, cause);
    }
}
