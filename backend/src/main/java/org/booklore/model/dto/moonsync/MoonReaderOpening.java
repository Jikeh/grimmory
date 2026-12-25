package org.booklore.model.dto.moonsync;

/**
 * The place that Grimmory's reader is about to open, which can be older than the one Grimmory knows by now.
 *
 * @param cfi        null when only the percentage is known
 * @param percentage null for a book that wasn't read yet
 */
public record MoonReaderOpening(String cfi, Float percentage) {
}
