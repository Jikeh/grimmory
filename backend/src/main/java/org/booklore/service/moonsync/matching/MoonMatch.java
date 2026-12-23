package org.booklore.service.moonsync.matching;

/**
 * One of Moon+'s books and the Grimmory book file it is.
 *
 * @param moonFileName the name of the book's file on the phone
 * @param confidence   the strategy's score, from 0 to 1
 */
public record MoonMatch(String moonFileName, long bookFileId, MoonMatchStrategy strategy, double confidence) {
}
