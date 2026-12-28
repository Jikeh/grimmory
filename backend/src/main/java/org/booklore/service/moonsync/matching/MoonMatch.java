package org.booklore.service.moonsync.matching;

import org.booklore.model.enums.MoonNameMatch;

/**
 * One of Moon+'s books and the Grimmory book file it is.
 *
 * @param moonFileName the name of the book's file on the phone
 * @param by           how that name was the book file's
 */
public record MoonMatch(String moonFileName, long bookFileId, MoonNameMatch by) {
}
