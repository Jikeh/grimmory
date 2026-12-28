package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * readsync's {@code tests/unit/test_identity.py}, as far as it is about texts: Grimmory's keys of highlights are tested with
 * {@code MoonHighlightKeyTest}. Then what {@link HighlightText} does more.
 */
class HighlightTextTest {

    /** Adapted: readsync keeps one blank for several. */
    @Test
    void normalizeTextStripsBrAndWhitespace() {
        assertThat(HighlightText.key("Hello<BR>World  \n  Again")).isEqualTo("helloworldagain");
    }

    @Test
    void normalizeTextStripsSingleTrailingSentencePunct() {
        assertThat(HighlightText.key("La guerra è pace.")).isEqualTo(HighlightText.key("La guerra è pace"));
    }

    @Test
    void normalizeTextOnlyStripsOneTrailingCharNotMidTextPeriods() {
        assertThat(HighlightText.key("Mr. Smith left.")).isEqualTo("mr.smithleft");
        assertThat(HighlightText.key("Mr. Smith left")).isEqualTo("mr.smithleft");
    }

    @Test
    void normalizeTextStripsTrailingQuestionAndExclamationMarksToo() {
        assertThat(HighlightText.key("Really?")).isEqualTo(HighlightText.key("Really"));
        assertThat(HighlightText.key("Wow!")).isEqualTo(HighlightText.key("Wow"));
    }

    // ---- Not in readsync ----

    /** Selecting two paragraphs in Grimmory's reader gives their texts without anything in between. */
    @Test
    void paragraphsAreTheSameWithAndWithoutALineBreakBetween() {
        assertThat(HighlightText.key("One.\nTwo.")).isEqualTo(HighlightText.key("One.Two."));
    }

    @Test
    void whatShowsNothingAndPicturesDoNotCount() {
        assertThat(HighlightText.key("\uFFFCsoft\u00ADhyphen\u200B\u00A0here")).isEqualTo("softhyphenhere");
    }

    /** Moon+ draws it for an {@code <hr>}, and Grimmory's reader has no character there. */
    @Test
    void theLineThatMoonDrawsDoesNotCount() {
        assertThat(HighlightText.key("Before.\n\u2500\u2500\u2500\nAfter")).isEqualTo(HighlightText.key("Before.After"));
        assertThat(HighlightText.keyInMoon("Before.\n\u2500\u2500\u2500\nAfter.")).isEqualTo("before.\u2500\u2500\u2500after");
    }

    @Test
    void aHighlightOfASingleSignKeepsIt() {
        assertThat(HighlightText.key("?")).isEqualTo("?");
        assertThat(HighlightText.key(" \n")).isEmpty();
    }

    @Test
    void knowsWhereItsCharactersWere() {
        HighlightText text = HighlightText.of(" A \n bc");
        assertThat(text.visible()).isEqualTo("abc");
        assertThat(text.placeOf(0)).isEqualTo(1);
        assertThat(text.placeOf(2)).isEqualTo(6);
    }
}
