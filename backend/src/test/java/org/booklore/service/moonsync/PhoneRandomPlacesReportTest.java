package org.booklore.service.moonsync;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.OptionalInt;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** What {@link PhoneRandomPlacesTest} says of its runs, which needs no phone. */
class PhoneRandomPlacesReportTest {

    @Test
    void countsWhatWasUncertainAndHowFarOffItWas() {
        assertThat(PhoneRandomPlacesTest.summary(List.of(
                "== TEST - A.epub, seed 1, place 1, draw 1",
                found(true, null, 0, "Moon+ has 1@0#5+2 \"a: b\""),
                found(true, "a table (of two)", null, "in Grimmory it is there"),
                found(false, "a table (of two)", -12, "Moon+ has more"),
                found(false, "a floated image", null, "nowhere near"),
                "== TEST - A.epub, seed 1, place 1: checked",
                "== TEST - A.epub, seed 1, place 2, draw 1",
                found(false, null, 3, "Moon+ has 1@0#5+30 \"Chapter 2: The\", and more"),
                "== TEST - A.epub, seed 1, place 2: WRONG",
                "== TEST - A.epub, seed 1, place 3, draw 1",
                "== TEST - A.epub, seed 1, place 3: not checked"))).isEqualTo("So far: 1 places checked, 1 wrong, and 1 times one that couldn't be checked. Compared there: {WRONG by 3=1, "
                + "off by -12, uncertain: a table (of two)=1, off, uncertain: a floated image=1, right=1, right, uncertain: a table (of two)=1}");
    }

    @Test
    void aPlaceThatWasWrongStaysSoUntilThatOneIsRight() {
        String place = "== TEST - A.epub, seed 1, place 1";
        List<String> found = List.of(place + ", draw 1", "   not checked: no upload", place + ": not checked", place + ", draw 2", found(false, null, null, "x"));
        assertThat(PhoneRandomPlacesTest.wrongDraw(found, place)).as("stopped right after it").hasValue(2);
        assertThat(PhoneRandomPlacesTest.wrongDraw(and(found, place + ": WRONG", place + ", draw 2", place + ": not checked"), place)).hasValue(2);
        assertThat(PhoneRandomPlacesTest.wrongDraw(and(found, place + ", draw 3", place + ": checked"), place)).as("another place").hasValue(2);
        assertThat(PhoneRandomPlacesTest.wrongDraw(and(found, place + ", draw 2", found(true, null, null, "x"), place + ": checked"), place)).isEmpty();
        assertThat(PhoneRandomPlacesTest.wrongDraw(found, "== TEST - B.epub, seed 1, place 1")).isEmpty();
    }

    /** A page of a glossary. Moon+ shows "I" in the fourth line of it (seen on the phone). */
    @Test
    void anEmptyLineTakesNoRoomOnThePage() {
        String shown = "25.\n\nH\n\nHyle. See Interpret. Gen.\n\nI\n\nIntellect. Sometimes it is to be interpreted Soul.";
        assertThat(PhoneRandomPlacesTest.endOfLine(2, 0, shown)).isEqualTo(shown.indexOf("Intellect"));
        assertThat(PhoneRandomPlacesTest.endOfLine(27, 0, "a".repeat(5000))).as("full lines, fewer than the 40 of a page").isEqualTo(35 * 75);
    }

    /** A line as the run writes it. */
    private static String found(boolean right, @Nullable String whyUncertain, @Nullable Integer off, String what) {
        return "   " + PhoneRandomPlacesTest.result(right, whyUncertain, off == null ? OptionalInt.empty() : OptionalInt.of(off), what);
    }

    private static List<String> and(List<String> report, String... more) {
        return Stream.concat(report.stream(), Stream.of(more)).toList();
    }
}
