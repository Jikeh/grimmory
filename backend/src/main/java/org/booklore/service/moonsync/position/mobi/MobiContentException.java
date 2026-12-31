package org.booklore.service.moonsync.position.mobi;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * A MOBI-family book's text could not be decoded: it isn't a MOBI file, can't be read, is damaged or protected, or is far
 * larger than any real book. Grimmory's reader may still open some of these. Callers degrade to a percent-only position, as with an EPUB's {@code EpubContentException},
 * and leave highlights out.
 */
public class MobiContentException extends RuntimeException {

    public MobiContentException(String message) {
        super(message);
    }

    public MobiContentException(String message, Throwable cause) {
        super(message, cause);
    }

    /** Whether the file couldn't be read, as when it is missing. That can be only just now, unlike when it isn't a book that can be decoded. */
    public boolean mayBeTemporary() {
        return getCause() instanceof IOException || getCause() instanceof UncheckedIOException;
    }
}
