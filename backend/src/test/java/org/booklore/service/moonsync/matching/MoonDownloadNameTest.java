package org.booklore.service.moonsync.matching;

import org.booklore.model.enums.BookFileType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** By Moon+ 10.8's {@code NetBookInfo.getDownloadTo}, {@code T.deleteSpecialChar} and {@code OpdsEntries.XmlHandler}; the same in 11.0. */
class MoonDownloadNameTest {

    /** The first was seen on a phone with 11.0. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "The Man in the High Castle|Philip K. Dick|The Man in the High Castle - Philip K. Dick.epub",
            "Alice's Adventures|Lewis Carroll|Alices Adventures - Lewis Carroll.epub",
            "Alice’s Adventures|Lewis Carroll|Alices Adventures - Lewis Carroll.epub",
            "Dune: Part One (1965) [Deluxe], 1!?|Frank Herbert|Dune Part One 1965 Deluxe 1 - Frank Herbert.epub",
            "Vol. 1_2 - Émile|Jean-Jacques Rousseau|Vol. 1_2 - Émile - Jean-Jacques Rousseau.epub",
            "  Dune |  Frank Herbert |Dune - Frank Herbert.epub",
            "A/B|C|AB - C.epub",
    })
    void isTheTitleAndTheAuthorWithoutSpecialCharacters(String title, String author, String expected) {
        assertThat(MoonDownloadName.of(title, List.of(author), BookFileType.EPUB)).contains(expected);
    }

    /** An entity in the feed divides the text for Moon+, which trims each part. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "Pride & Prejudice|PridePrejudice - A.epub",
            "The \"Big\" Man|TheBigMan - A.epub",
            "a < b > c|abc - A.epub",
            // This one is no entity in the feed.
            "Pride + Prejudice|Pride  Prejudice - A.epub",
    })
    void losesTheBlanksNextToAnEntityOfTheFeed(String title, String expected) {
        assertThat(MoonDownloadName.of(title, List.of("A"), BookFileType.EPUB)).contains(expected);
    }

    @Test
    void putsSeveralAuthorsTogetherWithoutAnythingInBetween() {
        assertThat(MoonDownloadName.of("Good Omens", List.of("Terry Pratchett", "Neil Gaiman"), BookFileType.EPUB))
                .contains("Good Omens - Terry PratchettNeil Gaiman.epub");
    }

    /** Moon+ counts it as two characters. */
    @Test
    void aLongNameWithAnEmojiIsRecognizedToo() {
        String known = MoonDownloadName.of("\uD83D\uDCD6" + "x".repeat(120), List.of("A"), BookFileType.EPUB).orElseThrow();

        assertThat(MoonDownloadName.withoutRandomNumber("\uD83D\uDCD6" + "x".repeat(98) + "42.epub")).isEqualTo(known);
    }

    /** All of it at once, as seen on a phone with 11.0. */
    @Test
    void isWhatAPhoneCalledIt() {
        assertThat(MoonDownloadName.of("TEST - Pinocchio's Café & Friends", List.of("Carlo Collodi", "J. R. Tolkien"), BookFileType.EPUB))
                .contains("TEST - Pinocchios CaféFriends - Carlo CollodiJ. R. Tolkien.epub");
    }

    @Test
    void endsInTheHyphenWithoutAnAuthor() {
        assertThat(MoonDownloadName.of("Beowulf", List.of(), BookFileType.PDF)).contains("Beowulf -.pdf");
    }

    @Test
    void thereIsNoneWithoutATitle() {
        assertThat(MoonDownloadName.of(null, List.of("A"), BookFileType.EPUB)).isEmpty();
        assertThat(MoonDownloadName.of(" ", List.of("A"), BookFileType.EPUB)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = BookFileType.class, names = {"EPUB", "MOBI", "PDF"})
    void hasTheExtensionOfTheFormat(BookFileType type) {
        assertThat(MoonDownloadName.of("T", List.of("A"), type)).contains("T - A." + type.name().toLowerCase());
    }

    /** Moon+ doesn't know the type that Grimmory's feed gives an AZW3, and takes it for a DjVu file. */
    @Test
    void thereIsNoneForAnAzw3() {
        assertThat(MoonDownloadName.of("T", List.of("A"), BookFileType.AZW3)).isEmpty();
    }

    @Test
    void ofALongNameOnlyTheBeginningIsKnown() {
        String title = "x".repeat(120);

        String known = MoonDownloadName.of(title, List.of("A"), BookFileType.EPUB).orElseThrow();

        assertThat(known).isEqualTo("x".repeat(100) + ".epub");
        assertThat(MoonDownloadName.isWhole(known)).isFalse();
        assertThat(MoonDownloadName.isWhole("Dune - Frank Herbert.epub")).isTrue();
    }

    @Test
    void theRandomNumberOfALongNameIsLeftOut() {
        String known = "x".repeat(100) + ".epub";

        assertThat(MoonDownloadName.withoutRandomNumber("x".repeat(100) + "7.epub")).isEqualTo(known);
        assertThat(MoonDownloadName.withoutRandomNumber("x".repeat(100) + "42.epub")).isEqualTo(known);
        assertThat(MoonDownloadName.withoutRandomNumber(known)).isEqualTo(known);
        assertThat(MoonDownloadName.withoutRandomNumber("x".repeat(100) + "123.epub")).as("0 to 99").isEqualTo("x".repeat(100) + "123.epub");
        assertThat(MoonDownloadName.withoutRandomNumber("x".repeat(100) + "ab.epub")).isEqualTo("x".repeat(100) + "ab.epub");
        assertThat(MoonDownloadName.withoutRandomNumber("Dune 42.epub")).isEqualTo("Dune 42.epub");
    }
}
