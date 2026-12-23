package org.booklore.service.moonsync.matching;

/**
 * What matching knows about a book, on either side. Everything but the file name may be missing.
 *
 * @param fileName the book file's own name, extension included
 * @param author   every author, separated by commas
 */
public record BookIdentity(String fileName, String title, String author, String isbn) {

    /** What the name of one of Moon+'s files says: usually {@code Title - Author_123.epub}. */
    static BookIdentity ofMoonFile(String bookFileName) {
        int dot = bookFileName.lastIndexOf('.');
        String stem = MoonFileNames.withoutCopyNumber(dot < 0 ? bookFileName : bookFileName.substring(0, dot));
        int separator = stem.indexOf(" - ");
        if (separator < 0) {
            return new BookIdentity(bookFileName, stem.strip(), null, null);
        }
        String author = stem.substring(separator + 3).strip();
        return new BookIdentity(bookFileName, stem.substring(0, separator).strip(), author.isEmpty() ? null : author, null);
    }
}
