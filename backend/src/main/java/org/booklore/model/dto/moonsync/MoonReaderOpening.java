package org.booklore.model.dto.moonsync;

/**
 * The place that Grimmory's reader is about to open, or where it is when it looks again. It can be older than the one Grimmory knows by now.
 *
 * @param cfi        null when only the percentage is known, and in a PDF
 * @param page       of a PDF, counted from 1; null when only the percentage is known, and in other books
 * @param percentage null for a book that wasn't read yet
 * @param stayedOpen whether the reader is there since before this, and looks again; null counts as false
 */
public record MoonReaderOpening(String cfi, Integer page, Float percentage, Boolean stayedOpen) {
}
