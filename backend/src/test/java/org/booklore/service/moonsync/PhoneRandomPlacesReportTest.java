package org.booklore.service.moonsync;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** What {@link PhoneRandomPlacesTest} says of its runs, which needs no phone. */
class PhoneRandomPlacesReportTest {

    @Test
    void countsWhatWasUncertainAndHowFarOffItWas() {
        assertThat(PhoneRandomPlacesTest.summary(List.of(
                "== TEST - A.epub, seed 1, place 1, draw 1",
                "   right: Moon+ has 1@0#5+2 \"a: b\"",
                "   right, though uncertain (a table (of two)): in Grimmory it is there",
                "   off by -12, but uncertain (a table (of two)): Moon+ has more",
                "   off, but uncertain (a floated image): nowhere near",
                "== TEST - A.epub, seed 1, place 1: checked",
                "== TEST - A.epub, seed 1, place 2, draw 1",
                "   WRONG by 3: Moon+ has 1@0#5+30 \"Chapter 2: The\", and more",
                "== TEST - A.epub, seed 1, place 2: WRONG",
                "== TEST - A.epub, seed 1, place 3, draw 1"))).isEqualTo("So far: 1 places checked, 1 wrong. Compared there: {WRONG by 3=1, "
                + "off by -12, uncertain: a table (of two)=1, off, uncertain: a floated image=1, right=1, right, uncertain: a table (of two)=1}");
    }

    @Test
    void aPlaceThatWasWrongStaysSoUntilThatOneIsRight() {
        String place = "== TEST - A.epub, seed 1, place 1";
        List<String> found = List.of(place + ", draw 1", "   not checked: no upload", place + ": not checked", place + ", draw 2", "   WRONG: x");
        assertThat(PhoneRandomPlacesTest.wrongDraw(found, place)).as("stopped right after it").hasValue(2);
        assertThat(PhoneRandomPlacesTest.wrongDraw(and(found, place + ": WRONG", place + ", draw 2", place + ": not checked"), place)).hasValue(2);
        assertThat(PhoneRandomPlacesTest.wrongDraw(and(found, place + ", draw 3", place + ": checked"), place)).as("another place").hasValue(2);
        assertThat(PhoneRandomPlacesTest.wrongDraw(and(found, place + ", draw 2", "   right: x", place + ": checked"), place)).isEmpty();
        assertThat(PhoneRandomPlacesTest.wrongDraw(found, "== TEST - B.epub, seed 1, place 1")).isEmpty();
    }

    private static List<String> and(List<String> report, String... more) {
        return Stream.concat(report.stream(), Stream.of(more)).toList();
    }
}
