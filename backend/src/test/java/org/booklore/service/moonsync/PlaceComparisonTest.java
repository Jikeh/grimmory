package org.booklore.service.moonsync;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class PlaceComparisonTest {

    /** Moon+ cuts its percentage and Grimmory's reader rounds. In a longer PDF the two can come to the same one for pages next to each other. */
    @ParameterizedTest
    @ValueSource(ints = {2, 10, 338, 500, 650})
    void tellsMoonsPercentageOfThePageAfterFromThatOfGrimmorysReader(int pages) {
        PlaceComparison places = new PlaceComparison(new PdfPlaces(pages));

        assertThat(IntStream.range(1, pages)).allSatisfy(page -> {
            double moons = Math.floor(1000.0 * (page + 1) / pages) / 10;
            float readers = Math.round(1000.0 * page / pages) / 10f;
            assertThat(places.hasPercentOfMoon(new GrimmoryPlace(String.valueOf(page), (float) moons, null), moons)).isTrue();
            assertThat(places.hasPercentOfMoon(new GrimmoryPlace(String.valueOf(page), readers, null), moons)).isFalse();
        });
    }
}
