package org.booklore.service.event;

/**
 * A user's place in a book was saved, by Grimmory's reader or KOReader. Not published for a place that came from Moon+, nor
 * for Kobo's, which is only a percentage. Also when the place is the same as before, as on opening a book.
 */
public record BookReadEvent(long userId, long bookId) {
}
