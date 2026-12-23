package org.booklore.service.moonsync.matching;

/**
 * One of Moon+'s books and the Grimmory book file it is.
 *
 * @param moonFileName  the name of the book's file on the phone
 * @param numberIgnored whether that name was only the book file's without the number it ends in
 */
public record MoonMatch(String moonFileName, long bookFileId, boolean numberIgnored) {
}
