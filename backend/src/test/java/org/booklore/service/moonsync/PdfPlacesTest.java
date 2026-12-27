package org.booklore.service.moonsync;

import org.booklore.service.moonsync.BookPlaces.InMoon;
import org.booklore.service.moonsync.BookPlaces.InReader;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PdfPlacesTest {

    private final PdfPlaces pdf = new PdfPlaces(338);

    @Test
    void countsPagesFromOneWhereMoonCountsFromZero() {
        assertThat(pdf.toReader(MoonPosition.parse("1*22:6.8%"))).contains(new InReader("23", null, true));
        assertThat(pdf.toMoon("23", null)).contains(new InMoon("22", true));
    }

    @Test
    void hasNoPlaceForAPageThatThePdfDoesNotHave() {
        assertThat(pdf.toReader(MoonPosition.parse("1*337:100%"))).isPresent();
        assertThat(pdf.toReader(MoonPosition.parse("1*338:100%"))).isEmpty();
        assertThat(pdf.toMoon("339", null)).isEmpty();
        assertThat(pdf.toMoon("0", null)).isEmpty();
        assertThat(pdf.toMoon("epubcfi(/6/2!/4)", null)).isEmpty();
        assertThat(pdf.percent("339")).isEmpty();
    }

    @Test
    void hasNoPlaceInMoonWhileThatIsOnAPageThatThePdfDoesNotHave() {
        assertThat(pdf.toMoon("23", MoonPosition.parse("1*337:100%"))).isPresent();
        assertThat(pdf.toMoon("23", MoonPosition.parse("1*338:47.1%"))).isEmpty();
    }

    /** Percentages of a phone: {@code moonsync/device/cs-for-dummies-pdf.json}. */
    @ParameterizedTest
    @CsvSource({"1, 1*0:0.2%", "4, 1*3:1.1%", "23, 1*22:6.8%", "24, 1*23:7.1%", "338, 1*337:100%"})
    void givesThePercentageThatMoonWrites(String page, String written) {
        double percent = pdf.percentInMoon(new GrimmoryPlace(page, 0f, null));

        assertThat(MoonPlace.positionAt(pdf.toMoon(page, null).orElseThrow().key(), "1", percent).serialize()).isEqualTo(written);
    }

    /** Grimmory rounds to 100% there. */
    @Test
    void isNotFinishedOnTheLastPageButOneOfALongPdf() {
        assertThat(new PdfPlaces(5000).percentInMoon(new GrimmoryPlace("4999", 100f, null))).isLessThan(100);
    }

    /** What the reader does with a percentage, too: {@code pdf-page.spec.ts}. */
    @ParameterizedTest
    @CsvSource({"338, 6.8, 23", "338, 0, 1", "338, 0.3, 1", "338, 100, 338", "3, 50, 2", "4, 12.5, 1", "2000, 12.3, 246", "10, 101, 10"})
    void aPercentageMeansThePageThatTheReaderOpensForIt(int pages, float percent, int page) {
        assertThat(new PdfPlaces(pages).pageAt(percent)).isEqualTo(page);
        assertThat(new PdfPlaces(pages).definite(new GrimmoryPlace(null, percent, null)).position()).isEqualTo(String.valueOf(page));
    }

    @Test
    void thePercentageOfAPageLeadsBackToIt() {
        assertThat(IntStream.rangeClosed(1, 338)).allSatisfy(page ->
                assertThat(pdf.pageAt(Math.round(pdf.percent(String.valueOf(page)).orElseThrow() * 10) / 10f)).isEqualTo(page));
    }

    @Test
    void keepsAPageAndGivesNoPlaceForNone() {
        GrimmoryPlace place = new GrimmoryPlace("23", 50f, null);
        assertThat(pdf.definite(place)).isEqualTo(place);
        assertThat(pdf.definite(GrimmoryPlace.NONE)).isEqualTo(GrimmoryPlace.NONE);
    }

    @Test
    void readsHowManyPagesThereAre(@TempDir Path directory) throws IOException {
        Path file = MadeUpPdf.write(directory.resolve("made up.pdf"), 12);
        assertThat(PdfPlaces.read(file).percent("12")).hasValue(100);

        Files.writeString(file, "not a PDF");
        assertThatThrownBy(() -> PdfPlaces.read(file)).isInstanceOf(RuntimeException.class);
    }
}
