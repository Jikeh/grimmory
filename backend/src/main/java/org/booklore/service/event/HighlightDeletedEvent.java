package org.booklore.service.event;

import org.booklore.model.dto.Annotation;

/**
 * A user is deleting a highlight in Grimmory. Published within the transaction, while the highlight and what refers to it are still there. Not
 * for one that sync deletes.
 */
public record HighlightDeletedEvent(Annotation highlight) {
}
