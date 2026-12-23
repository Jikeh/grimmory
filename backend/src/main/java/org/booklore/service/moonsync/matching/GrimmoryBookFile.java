package org.booklore.service.moonsync.matching;

/**
 * A book file of Grimmory that one of Moon+'s books may be.
 *
 * @param primary    whether it is its book's primary file
 * @param accessible whether the linked user can open it; if not, it is never matched, but no other file gets its place
 * @param fileName   its own name, extension included
 */
public record GrimmoryBookFile(long bookFileId, long bookId, boolean primary, boolean accessible, String fileName) {
}
