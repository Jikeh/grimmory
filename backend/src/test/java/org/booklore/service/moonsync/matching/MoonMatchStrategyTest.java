package org.booklore.service.moonsync.matching;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** The strategies one by one. Ported from readsync's {@code tests/unit/test_matching.py} unless a test says otherwise. */
class MoonMatchStrategyTest {

    @Test
    void theSameIsbnMatchesWhateverItsPunctuation() {
        assertThat(score(MoonMatchStrategy.ISBN, isbn("978-0-13-468599-1"), isbn("9780134685991"))).isEqualTo(1.0);
    }

    @Test
    void withoutAnIsbnThereIsNoIsbnMatch() {
        assertThat(score(MoonMatchStrategy.ISBN, isbn(null), isbn(null))).isZero();
        assertThat(score(MoonMatchStrategy.ISBN, BookIdentity.ofMoonFile("Dune.epub"), isbn("9780134685991"))).isZero();
    }

    @ParameterizedTest
    @CsvSource({
            "Network Troubleshooting Tools - Joseph D Sloan.epub, Network Troubleshooting Tools - Joseph D Sloan.epub, 1",
            "Some Book.epub, SOME BOOK.EPUB, 1",
            // Not in readsync: Grimmory's naming patterns collapse repeated spaces.
            "TEST - Pride  Prejudice.epub, TEST - Pride Prejudice.epub, 1",
            // Not in readsync, which left this to the title: the copy number Moon+'s files may end in.
            "Dune - Frank Herbert_230.epub, Dune - Frank Herbert.epub, 1",
            "Dune - Frank Herbert_230.epub, dune - frank herbert_230.epub, 1",
            // Only Moon+'s number is ignored: these are two volumes.
            "Naruto_1.epub, Naruto_2.epub, 0",
            "Naruto.epub, Naruto_2.epub, 0",
            "Dune.epub, Dune Messiah.epub, 0",
    })
    void fileNames(String moon, String grimmory, double score) {
        assertThat(score(MoonMatchStrategy.FILE_NAME, BookIdentity.ofMoonFile(moon), new BookIdentity(grimmory, null, null, null)))
                .isEqualTo(score);
    }

    @Test
    void titlesAndAuthorsMatchWithoutCaseAndPunctuation() {
        assertThat(score(MoonMatchStrategy.TITLE_AUTHOR,
                book("Nineteen Eighty-Four!", "George Orwell"), book("nineteen eightyfour", "george orwell"))).isEqualTo(1.0);
    }

    @Test
    void anotherTitleIsAnotherBook() {
        assertThat(score(MoonMatchStrategy.TITLE_AUTHOR, book("1984", null), book("1985", null))).isZero();
    }

    /** Not in readsync, where two titles without a letter or number are equal. */
    @Test
    void titlesOfPunctuationOnlyAreNotEqual() {
        assertThat(score(MoonMatchStrategy.TITLE_AUTHOR, book("!!!", null), book("???", null))).isZero();
    }

    @Test
    void alikeTitlesAndAuthorsReachTheFuzzyThreshold() {
        assertThat(score(MoonMatchStrategy.FUZZY_TITLE_AUTHOR, book("1984", "George Orwell"), book("1984", "G. Orwell")))
                .isBetween(MoonMatchStrategy.FUZZY_TITLE_AUTHOR.threshold(), 1.0);
    }

    @Test
    void otherBooksStayBelowTheFuzzyThreshold() {
        assertThat(score(MoonMatchStrategy.FUZZY_TITLE_AUTHOR, book("1984", "George Orwell"), book("Brave New World", "Aldous Huxley")))
                .isLessThan(MoonMatchStrategy.FUZZY_TITLE_AUTHOR.threshold());
    }

    @Test
    void readsTitleAndAuthorFromAMoonFileName() {
        BookIdentity identity = BookIdentity.ofMoonFile("1984 - George Orwell_107.epub");

        assertThat(identity.title()).isEqualTo("1984");
        assertThat(identity.author()).isEqualTo("George Orwell");
    }

    @Test
    void aFileNameWithoutADashIsTheTitle() {
        BookIdentity identity = BookIdentity.ofMoonFile("SomeBook.epub");

        assertThat(identity.title()).isEqualTo("SomeBook");
        assertThat(identity.author()).isNull();
    }

    private static double score(MoonMatchStrategy strategy, BookIdentity moon, BookIdentity grimmory) {
        return strategy.score(MatchKeys.of(moon), MatchKeys.of(grimmory));
    }

    private static BookIdentity isbn(String isbn) {
        return new BookIdentity("book.epub", null, null, isbn);
    }

    private static BookIdentity book(String title, String author) {
        return new BookIdentity("book.epub", title, author, null);
    }
}
