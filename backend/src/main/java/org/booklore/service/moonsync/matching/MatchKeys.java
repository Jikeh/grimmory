package org.booklore.service.moonsync.matching;

import java.util.Locale;

/**
 * A {@link BookIdentity} made comparable, once per book: every one of Moon+'s books is compared with every book file.
 * What is missing or blank is null; a title or author of punctuation only is empty.
 *
 * @param fileNameWithoutCopyNumber {@code fileName} without the {@code _123} Moon+'s copy may end in
 */
record MatchKeys(String fileName, String fileNameWithoutCopyNumber, String extension, String title, String author, String isbn) {

    static MatchKeys of(BookIdentity book) {
        return new MatchKeys(
                TitleText.fileNameKey(book.fileName()),
                TitleText.fileNameKey(MoonFileNames.fileNameWithoutCopyNumber(book.fileName())),
                MoonFileNames.extension(book.fileName()),
                normalize(book.title()),
                normalize(book.author()),
                book.isbn() == null ? null : book.isbn().replaceAll("[^0-9Xx]", "").toUpperCase(Locale.ROOT));
    }

    private static String normalize(String text) {
        return text == null || text.isBlank() ? null : TitleText.normalize(text);
    }
}
