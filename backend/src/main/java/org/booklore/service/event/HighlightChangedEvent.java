package org.booklore.service.event;

/**
 * A user made a highlight in Grimmory, or changed or deleted one. Not published for what came from Moon+.
 *
 * @param isDeletion whether they deleted it
 */
public record HighlightChangedEvent(long userId, long bookId, boolean isDeletion) {
}
