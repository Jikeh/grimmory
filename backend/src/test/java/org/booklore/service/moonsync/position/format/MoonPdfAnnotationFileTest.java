package org.booklore.service.moonsync.position.format;

import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile.Deletion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The records are those that Moon+ 11.0 wrote on a phone on 2027-01-01 for a made-up PDF, unless a test says otherwise. */
class MoonPdfAnnotationFileTest {

    private static final String TWO_LINES = "#A*#0#A1#1798801794551#A2#13#A3#68#A4#1996532479#A5#0#A6##A7#first line of a plain paragraph is here\r\nand the second #A8##A@#";
    private static final String UNDERLINE = "#A*#0#A1#1798801806378#A2#74#A3#79#A4#-11184811#A5#1#A6##A7#goes o#A8##A@#";
    private static final String WITH_NOTE = "#A*#0#A1#1798801981021#A2#158#A3#164#A4#1996532479#A5#0#A6#Edited note#A7#Another#A8##A@#";
    private static final String BOOKMARK = "#A*#1#A1#1798802576669#A2#0#A3#0#A4#0#A5#0#A6##A7##A8#My bookmark#A@#";
    private static final String DELETED = "#\n0\n0\n0\n0\n107\n110\n0\n0\n0\n1798801818170\n\n\n0\n0\n0\n*DELETED*\n";

    @Test
    void highlightsAndBookmarks() {
        MoonPdfAnnotationFile file = MoonPdfAnnotationFile.parseText("9" + TWO_LINES + UNDERLINE + WITH_NOTE + BOOKMARK);

        assertThat(file.pages()).hasValue(9);
        assertThat(file.notes()).containsExactly(
                new MoonPdfNote(0, 1798801794551L, 13, 68, 0x7700AAFF, MoonPdfNote.HIGHLIGHT, "", "first line of a plain paragraph is here\r\nand the second ", ""),
                new MoonPdfNote(0, 1798801806378L, 74, 79, 0xFF555555, MoonPdfNote.UNDERLINE, "", "goes o", ""),
                new MoonPdfNote(0, 1798801981021L, 158, 164, 0x7700AAFF, MoonPdfNote.HIGHLIGHT, "Edited note", "Another", ""),
                new MoonPdfNote(1, 1798802576669L, 0, 0, 0, MoonPdfNote.HIGHLIGHT, "", "", "My bookmark"));
        assertThat(file.notes()).extracting(MoonPdfNote::isHighlight).containsExactly(true, true, true, false);
    }

    @Test
    void whatWasDeletedOnThePhone() {
        MoonPdfAnnotationFile file = MoonPdfAnnotationFile.parseText("9" + UNDERLINE + DELETED);

        assertThat(file.notes()).hasSize(1);
        assertThat(file.deleted()).containsExactly(new Deletion(0, 107, 110, 1798801818170L));
    }

    @Test
    void onlyDeletionsAreLeft() {
        MoonPdfAnnotationFile file = MoonPdfAnnotationFile.parseText(DELETED);

        assertThat(file.pages()).isEmpty();
        assertThat(file.notes()).isEmpty();
        assertThat(file.deleted()).containsExactly(new Deletion(0, 107, 110, 1798801818170L));
    }

    /** Grimmory took the last one out. */
    @ParameterizedTest
    @ValueSource(strings = {"", "#\n0\nBook.pdf\n/sdcard/Book.pdf\n/sdcard/book.pdf\n12\n30\n4\n0\n-1\n1700000000000\n\n\n0\n0\n0\n*DELETED*\n"})
    void nothingIsLeft(String deletions) {
        MoonPdfAnnotationFile file = MoonPdfAnnotationFile.parseText("9" + deletions);

        assertThat(file.pages()).hasValue(9);
        assertThat(file.notes()).isEmpty();
        assertThat(file.deleted()).hasSize(deletions.isEmpty() ? 0 : 1);
        assertThat(MoonAnnotationFile.unpack(file.toBytes())).isEqualTo("9" + deletions);
    }

    @Test
    void whatStaysIsWrittenAsItWas() {
        String text = "9" + TWO_LINES + UNDERLINE + WITH_NOTE + BOOKMARK + DELETED;
        MoonPdfAnnotationFile file = MoonPdfAnnotationFile.parseText(text);
        MoonPdfNote added = new MoonPdfNote(0, 5, 151, 155, 0x77007800, MoonPdfNote.HIGHLIGHT, "From Grimmory\nline two", "Done.", "");

        List<MoonPdfNote> more = new ArrayList<>(file.notes());
        more.add(added);

        assertThat(file.with(9, file.notes()).toText()).isEqualTo(text);
        assertThat(file.with(9, more).toText())
                .isEqualTo("9" + TWO_LINES + UNDERLINE + WITH_NOTE + BOOKMARK + "#A*#0#A1#5#A2#151#A3#155#A4#1996519424#A5#0#A6#From Grimmory\nline two#A7#Done.#A8##A@#" + DELETED);
        assertThat(MoonPdfAnnotationFile.parseText(MoonAnnotationFile.unpack(file.with(9, more).toBytes())).notes()).isEqualTo(more);
    }

    /** Made up: nothing is escaped, and Moon+ itself would take "odd #A7#note#A7#Another" apart at the first tag. */
    @ParameterizedTest
    @ValueSource(strings = {"odd #A7# note", "#A8#", "ends with #A@#", "#A@# and #A*#1", "#A6##A7#"})
    void tagsInANoteDontSpoilItsRecord(String note) {
        MoonPdfAnnotationFile file = MoonPdfAnnotationFile.parseText("9#A*#0#A1#1#A2#158#A3#164#A4#1#A5#0#A6#" + note + "#A7#Another#A8##A@#" + UNDERLINE);

        assertThat(file.notes()).extracting(MoonPdfNote::note).containsExactly(note, "");
        assertThat(file.notes().getFirst().text()).isEqualTo("Another");
    }

    @Test
    void tagsInANoteFromGrimmoryAreTakenApartAsMoonCantReadThem() {
        String text = MoonPdfAnnotationFile.of(9, List.of(new MoonPdfNote(0, 1, 158, 164, 1, 0, "a #A7# b #A@##A*# c #A9#", "Another", ""))).toText();

        assertThat(text).isEqualTo("9#A*#0#A1#1#A2#158#A3#164#A4#1#A5#0#A6#a # A7# b # A@## A*# c #A9##A7#Another#A8##A@#");
    }

    @Test
    void aFileOfAnOlderVersionHasNoBookmarkField() {
        assertThat(MoonPdfAnnotationFile.parseText("9#A*#0#A1#1#A2#158#A3#164#A4#1#A5#0#A6#note#A7#Another#A@#").notes())
                .containsExactly(new MoonPdfNote(0, 1, 158, 164, 1, 0, "note", "Another", ""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "nine" + UNDERLINE, "9" + UNDERLINE + "rest", "9#A*#0#A1#1#A2#158#A3#164#A4#1#A5#0#A6#note#A7#Anot", "407595\nindent:false\ntrim:false\n",
            "9#A*#0#A1#1#A2#158#A3#164#A4#1#A5#0#A6#note#A8##A@#", "9#A*#99999999999#A1#1#A2#1#A3#1#A4#1#A5#0#A6##A7#a#A8##A@#"})
    void anythingElseIsRefused(String text) {
        assertThatThrownBy(() -> MoonPdfAnnotationFile.parseText(text)).isInstanceOf(MoonFormatException.class);
    }
}
