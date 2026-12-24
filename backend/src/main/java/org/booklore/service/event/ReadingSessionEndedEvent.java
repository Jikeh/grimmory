package org.booklore.service.event;

/** A reading session of a user was recorded. The reader sends none for less than 30 seconds, or when it can't. */
public record ReadingSessionEndedEvent(long userId, long bookId) {
}
