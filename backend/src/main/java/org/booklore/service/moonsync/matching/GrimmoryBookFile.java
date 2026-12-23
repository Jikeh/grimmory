package org.booklore.service.moonsync.matching;

/**
 * A book file of Grimmory that one of Moon+'s books may be.
 *
 * @param primary whether it is its book's primary file
 */
public record GrimmoryBookFile(long bookFileId, long bookId, boolean primary, BookIdentity identity) {
}
