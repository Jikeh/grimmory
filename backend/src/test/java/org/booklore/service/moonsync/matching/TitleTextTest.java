package org.booklore.service.moonsync.matching;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** The expected texts are what readsync's {@code _normalize} makes of them. */
class TitleTextTest {

    @ParameterizedTest
    @CsvSource({
            "Straße, strasse",
            "STRAẞE, strasse",
            "Τῷ Θεῷ, τω θεω",
            "ΟΔΥΣΣΕΥΣ, οδυσσευσ",
            "Οδυσσεύς, οδυσσευσ",
            "Les  Misérables!, les miserables",
            "ﬁn de siècle, fin de siecle",
    })
    void normalizesAsReadsyncDoes(String title, String normalized) {
        assertThat(TitleText.normalize(title)).isEqualTo(normalized);
    }

    @ParameterizedTest
    @CsvSource({"STRAẞE.epub, Strasse.EPUB", "Straße.epub, STRASSE.epub", "Le  Père.epub, le père.epub"})
    void fileNamesDifferingInCaseOrSpacesAreTheSame(String one, String other) {
        assertThat(TitleText.fileNameKey(one)).isEqualTo(TitleText.fileNameKey(other));
    }
}
