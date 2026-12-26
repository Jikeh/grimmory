package org.booklore.service.moonsync;

import org.booklore.service.moonsync.emulator.MoonBook;
import org.booklore.service.moonsync.emulator.MoonPage;
import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.emulator.MoonReader.PromptAnswer;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.junit.jupiter.api.Test;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Whether Moon+ asks about a position as the emulator does, for positions that another device wrote: the checks of section 2
 * and 3e under "Checks on a real phone" in the switches guide, whose numbers the tests have. They run with the emulator in every
 * build, and with a phone when there is one.
 */
abstract class MoonFidelityChecks {

    private static final String ANOTHER_DEVICE = "1700000000000";
    /** Of Ulysses: "II", in Part I, so well into the list of chapters but not into the book. */
    static final int CHAPTER = 4;
    private static final int NEXT_CHAPTER = CHAPTER + 1;

    abstract MoonStore folder();

    abstract MoonReader phone();

    abstract MoonBook epub();

    abstract MoonBook pdf();

    /** How far from the place that was meant a page can start on the phone, in characters. */
    abstract int tolerance();

    /** 2a and 2b. */
    @Test
    void asksAboutAPlaceMoreThan80CharactersAway() {
        MoonPosition.Epub place = readOnPage2();

        anotherDeviceIsAt(epub(), place.chapter(), place.offset() + 80);
        assertThatOpeningAsks(epub(), false);
        phone().close();

        anotherDeviceIsAt(epub(), place.chapter(), place.offset() + 81);
        assertThatOpeningAsks(epub(), true);
        phone().answerPrompt(PromptAnswer.CANCEL);
        phone().close();
    }

    /** 2c. */
    @Test
    void asksAboutTheSameOffsetInAnotherChapter() {
        MoonPosition.Epub place = readOnPage2();

        anotherDeviceIsAt(epub(), NEXT_CHAPTER, place.offset());

        assertThatOpeningAsks(epub(), true);
        phone().answerPrompt(PromptAnswer.CANCEL);
        phone().close();
    }

    /** 2d. */
    @Test
    void asksAboutTheNextPageOfAPdf() {
        long page = pageOfPdf();

        anotherDeviceIsAt(page + 1);

        assertThatOpeningAsks(pdf(), true);
        phone().answerPrompt(PromptAnswer.OK);
        phone().close();
        assertThat(((MoonPosition.Pdf) inFolder(pdf())).page()).isEqualTo(page + 1);
        assertThat(inFolder(pdf()).deviceId()).isNotEqualTo(ANOTHER_DEVICE);
    }

    /** 2e. */
    @Test
    void ignoresTheStartOfTheBook() {
        MoonPosition.Epub place = readOnPage2();

        anotherDeviceIsAt(epub(), 0, 0);

        assertThatOpeningAsks(epub(), false);
        assertThatThePhoneIsAt(place.chapter(), place.offset());
    }

    /** 2f: Moon+ has saved the position as its own before it asks. */
    @Test
    void goesThereWithoutAskingWhenItWasStoppedWhileItAsked() {
        MoonPosition.Epub place = readOnPage2();
        anotherDeviceIsAt(epub(), NEXT_CHAPTER, place.offset());
        assertThatOpeningAsks(epub(), true);

        phone().forceStop();

        assertThatOpeningAsks(epub(), false);
        assertThatThePhoneIsAt(NEXT_CHAPTER, place.offset());
    }

    /** 2g: a PDF's own page is saved apart from it. */
    @Test
    void asksAgainAboutAPdfWhenItWasStoppedWhileItAsked() {
        anotherDeviceIsAt(pageOfPdf() + 1);
        assertThatOpeningAsks(pdf(), true);

        phone().forceStop();

        assertThatOpeningAsks(pdf(), true);
        phone().answerPrompt(PromptAnswer.CANCEL);
        phone().close();
    }

    /** 3e: Moon+ doesn't look at what is in the folder before it leaves out an upload. */
    @Test
    void leavesTheOtherPositionInTheFolderAfterCancel() {
        MoonPosition.Epub place = readOnPage2();
        anotherDeviceIsAt(epub(), NEXT_CHAPTER, place.offset());
        MoonPosition other = inFolder(epub());

        assertThatOpeningAsks(epub(), true);
        phone().answerPrompt(PromptAnswer.CANCEL);
        phone().close();

        assertThat(inFolder(epub())).isEqualTo(other);
    }

    // ---- Steps ----

    /** @return where Moon+ says it is */
    private MoonPosition.Epub readOnPage2() {
        openAndStay(epub());
        phone().readTo(MoonPage.of(CHAPTER, 0, 2000, 3));
        phone().close();
        MoonPosition.Epub place = (MoonPosition.Epub) inFolder(epub());
        assertThat(place.deviceId()).isNotEqualTo(ANOTHER_DEVICE);
        assertThat(place.chapter()).isEqualTo(CHAPTER);
        return place;
    }

    private long pageOfPdf() {
        openAndStay(pdf());
        phone().close();
        assertThat(inFolder(pdf()).deviceId()).isNotEqualTo(ANOTHER_DEVICE);
        return ((MoonPosition.Pdf) inFolder(pdf())).page();
    }

    private void openAndStay(MoonBook book) {
        phone().open(book);
        if (phone().isPromptShown()) {
            phone().answerPrompt(PromptAnswer.CANCEL);
        }
    }

    private void anotherDeviceIsAt(MoonBook book, int chapter, long offset) {
        write(book, chapter + "@0#" + offset + ":" + (offset == 0 ? "0.0" : "3.0") + "%");
    }

    private void anotherDeviceIsAt(long pdfPage) {
        write(pdf(), pdfPage + ":5.0%");
    }

    private void write(MoonBook book, String position) {
        folder().write(MoonFile.positionName(book.fileName()), (ANOTHER_DEVICE + "*" + position).getBytes(UTF_8));
    }

    private void assertThatOpeningAsks(MoonBook book, boolean asks) {
        phone().open(book);
        assertThat(phone().isPromptShown()).isEqualTo(asks);
    }

    /** "Sync to cloud" uploads in any case, and closing also when it uploaded another place last. */
    private void assertThatThePhoneIsAt(int chapter, long offset) {
        phone().syncUp();
        phone().close();
        MoonPosition.Epub place = (MoonPosition.Epub) inFolder(epub());
        assertThat(place.deviceId()).isNotEqualTo(ANOTHER_DEVICE);
        assertThat(place.chapter()).isEqualTo(chapter);
        assertThat(Math.abs(place.offset() - offset)).isLessThanOrEqualTo(tolerance());
    }

    private MoonPosition inFolder(MoonBook book) {
        return MoonPosition.parse(new String(folder().read(MoonFile.positionName(book.fileName())).orElseThrow(), UTF_8));
    }
}
