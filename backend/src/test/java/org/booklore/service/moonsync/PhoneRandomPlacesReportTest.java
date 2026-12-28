package org.booklore.service.moonsync;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** What {@link PhoneRandomPlacesTest} says of its runs, which needs no phone. */
class PhoneRandomPlacesReportTest {

    @Test
    void countsWhatWasUncertainAndHowFarOffItWas() {
        assertThat(PhoneRandomPlacesTest.summary(List.of(
                "== TEST - A.epub, seed 1, place 1, try 1",
                "   right: Moon+ has 1@0#5+2 \"a: b\"",
                "   right, though uncertain (a table (of two)): in Grimmory it is there",
                "   off by -12, but uncertain (a table (of two)): Moon+ has more",
                "   off, but uncertain (a floated image): nowhere near",
                "== TEST - A.epub, seed 1, place 1: checked",
                "== TEST - A.epub, seed 1, place 2, try 1",
                "   WRONG by 3: Moon+ has less",
                "== TEST - A.epub, seed 1, place 2: WRONG",
                "== TEST - A.epub, seed 1, place 3, try 1"))).isEqualTo("So far: 1 places checked, 1 wrong. Compared there: {WRONG by 3=1, "
                + "off by -12, uncertain: a table (of two)=1, off, uncertain: a floated image=1, right=1, right, uncertain: a table (of two)=1}");
    }
}
