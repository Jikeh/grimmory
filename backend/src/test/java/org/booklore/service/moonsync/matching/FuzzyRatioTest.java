package org.booklore.service.moonsync.matching;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * readsync's 90% threshold means rapidfuzz's {@code WRatio}, so the scores must be its scores. The expected values come
 * from readsync's own {@code _normalize} and rapidfuzz 3.14.5, run in the Moon+ harness's reference image.
 */
class FuzzyRatioTest {

    record Case(String a, String b, String normalizedA, String normalizedB, double score) {
        @Override
        public String toString() {
            return a + " / " + b;
        }
    }

    static List<Case> cases() throws IOException {
        try (InputStream json = FuzzyRatioTest.class.getResourceAsStream("/moonsync/matching/rapidfuzz-wratio.json")) {
            return JsonMapper.builder().build().readValue(json, new TypeReference<>() {
            });
        }
    }

    @ParameterizedTest
    @MethodSource("cases")
    void scoresAsRapidfuzzDoes(Case c) {
        assertThat(TitleText.normalize(c.a())).isEqualTo(c.normalizedA());
        assertThat(TitleText.normalize(c.b())).isEqualTo(c.normalizedB());
        assertThat(FuzzyRatio.weighted(c.normalizedA(), c.normalizedB())).isCloseTo(c.score(), within(1e-9));
        assertThat(FuzzyRatio.weighted(c.normalizedB(), c.normalizedA())).isCloseTo(c.score(), within(1e-9));
    }
}
