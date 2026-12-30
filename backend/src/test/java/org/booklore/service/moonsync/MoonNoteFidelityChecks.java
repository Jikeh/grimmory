package org.booklore.service.moonsync;

import org.booklore.service.moonsync.emulator.DeviceMoonReader;
import org.booklore.service.moonsync.emulator.EmulatedMoonReader;
import org.booklore.service.moonsync.emulator.MoonBook;
import org.booklore.service.moonsync.emulator.MoonNote;
import org.booklore.service.moonsync.emulator.MoonPage;
import org.booklore.service.moonsync.emulator.MoonPassage;
import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.emulator.MoonReader.DeleteWay;
import org.booklore.service.moonsync.emulator.MoonReader.PromptAnswer;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationHeader;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Whether Moon+ takes notes from its folder, and loses them, as the emulator does: 4a to 4e under "Checks on a real phone" in the
 * switches guide, whose numbers the tests have. As {@link MoonFidelityChecks}, they run with the emulator in every build, and with a phone
 * when there is one. What Moon+ has is read from what it uploads after a change to another highlight, which is all of its notes.
 */
abstract class MoonNoteFidelityChecks {

    private static final MoonPassage FIRST = DeviceMoonReader.LIZZY;
    private static final MoonPassage SECOND = DeviceMoonReader.FORTNIGHT;
    private static final String BOOKMARK = "A bookmark of the checks";
    private static final int SIZE_TOLERANCE = 100_000;
    /** Where a bookmark on the page is. */
    private static final MoonPassage PAGE = new MoonPassage(FIRST.chapter(), FIRST.split(), 0, "");

    private boolean bookmarked;
    /** The book's other notes, while its file doesn't have them. */
    private @Nullable List<MoonAnnotationRecord> savedOthers;

    abstract MoonStore folder();

    abstract MoonReader phone();

    /** With the size that the phone's file has. */
    abstract MoonBook epub();

    /** Also after a check that failed, or the next one would find its notes. They go by records of deleted notes, as some don't show on the phone. */
    @AfterEach
    void tidyUp() {
        phone().forceStop();
        List<MoonAnnotationRecord> kept = savedOthers != null ? savedOthers : others();
        List<MoonAnnotationRecord> gone = Stream.concat(records().stream().filter(MoonNoteFidelityChecks::isOurs),
                (bookmarked ? Stream.of(FIRST, SECOND, PAGE) : Stream.of(FIRST, SECOND)).map(this::record)).map(MoonAnnotationRecord::asDeleted).toList();
        write(epub().sizeBytes(), Stream.concat(kept.stream(), gone.stream()).toList());
        openThere();
        phone().close();
        write(epub().sizeBytes(), kept);
    }

    /** 4a: Moon+ reads its own record of a deleted note of two lines one line off, and makes a note without a length of it. */
    @Test
    void aDeletedNoteOfTwoLinesComesBackWithoutALength() {
        onPhone(() -> {
            phone().addHighlight(FIRST, "one\ntwo");
            phone().addHighlight(SECOND, "");
        });

        onPhone(() -> {
            phone().deleteHighlight(FIRST, DeleteWay.TRASH_BIN);
            phone().pauseAndResume();
            phone().changeColor(SECOND);
        });

        assertThat(live(FIRST)).singleElement().satisfies(left -> {
            assertThat(left.length()).isZero();
            assertThat(left.note()).isEqualTo("one");
            assertThat(left.text()).isEqualTo("two");
        });
    }

    /** 4b: without a word, and with one byte less it does. */
    @Test
    void ignoresAFileForABookOfAnotherSize() {
        List<MoonAnnotationRecord> withFirst = Stream.concat(records().stream(), Stream.of(record(FIRST))).toList();
        write(epub().sizeBytes() + SIZE_TOLERANCE + 1, withFirst);
        onPhone(() -> phone().addHighlight(SECOND, ""));
        assertThat(live(FIRST)).isEmpty();
        assertThat(live(SECOND)).hasSize(1);

        write(epub().sizeBytes() + SIZE_TOLERANCE, withFirst);
        onPhone(() -> phone().changeColor(SECOND));
        assertThat(live(FIRST)).hasSize(1);
    }

    /** 4c. The note shows that Moon+ took the file. */
    @Test
    void keepsAHighlightThatTheFileLeavesOut() {
        haveBoth();
        write(epub().sizeBytes(), records().stream().filter(record -> !isOn(FIRST, record))
                .map(record -> isOn(SECOND, record) ? record.withNoteText("from the file") : record).toList());

        onPhone(() -> phone().changeColor(SECOND));

        assertThat(live(SECOND)).extracting(MoonAnnotationRecord::noteText).containsExactly("from the file");
        assertThat(live(FIRST)).hasSize(1);
    }

    /** 4d: the record of the first one deletes any bookmark there. */
    @Test
    void losesABookmarkThatReplacedAnother() {
        String replaced = BOOKMARK + " 1";
        String replacing = BOOKMARK + " 2";
        bookmarked = true;
        onPhone(() -> {
            phone().addBookmark(replaced);
            phone().addBookmark(replacing);
            phone().pause();
            assertThat(records()).filteredOn(MoonNoteFidelityChecks::isOurs).satisfiesExactlyInAnyOrder(
                    record -> assertThat(record.isBookmark() && record.bookmark().equals(replacing)).as("%s", record).isTrue(),
                    record -> assertThat(record.isDeleted() && record.bookmark().equals(replaced)).as("%s", record).isTrue());
            phone().resume();
            phone().addHighlight(SECOND, "");
        });

        assertThat(records()).filteredOn(MoonNoteFidelityChecks::isOurs).noneMatch(MoonAnnotationRecord::isBookmark);
    }

    /** 4e: Moon+ reads the size of the book from the first line. With a header, the same record deletes the highlight. */
    @Test
    void ignoresDeletedNotesWithoutAHeader() {
        haveBoth();
        MoonAnnotationFile onlyDeleted = file(epub().sizeBytes(), List.of(record(FIRST).asDeleted()));
        String text = onlyDeleted.toText();
        savedOthers = others();
        folder().write(notesName(), EmulatedMoonReader.compress(text.substring(text.indexOf('#'))));
        onPhone(() -> phone().changeColor(SECOND));
        assertThat(live(FIRST)).hasSize(1);

        folder().write(notesName(), onlyDeleted.toBytes());
        onPhone(() -> phone().changeColor(SECOND));
        assertThat(live(FIRST)).isEmpty();
    }

    // ---- Steps ----

    private void haveBoth() {
        onPhone(() -> {
            phone().addHighlight(FIRST, "");
            phone().addHighlight(SECOND, "");
        });
        assertThat(live(FIRST)).hasSize(1);
        assertThat(live(SECOND)).hasSize(1);
    }

    private void onPhone(Runnable steps) {
        Optional<MoonFile> before = folder().find(notesName());
        openThere();
        steps.run();
        phone().close();
        assertThat(folder().find(notesName())).as("Moon+'s own upload").isPresent().isNotEqualTo(before);
    }

    private void openThere() {
        phone().open(epub());
        if (phone().isPromptShown()) {
            phone().answerPrompt(PromptAnswer.CANCEL);
        }
        phone().readTo(MoonPage.of(FIRST.chapter(), FIRST.split(), 0, 0));
    }

    /** In Moon+'s file, without the records of deleted ones. */
    private List<MoonAnnotationRecord> live(MoonPassage passage) {
        return records().stream().filter(record -> isOn(passage, record) && !record.isDeleted()).toList();
    }

    private List<MoonAnnotationRecord> others() {
        return records().stream().filter(record -> !isOurs(record)).toList();
    }

    private List<MoonAnnotationRecord> records() {
        return folder().read(notesName()).map(content -> MoonAnnotationFile.parse(content).records()).orElse(List.of());
    }

    private void write(long bookSize, List<MoonAnnotationRecord> records) {
        folder().write(notesName(), file(bookSize, records).toBytes());
    }

    private static MoonAnnotationFile file(long bookSize, List<MoonAnnotationRecord> records) {
        return MoonAnnotationFile.of(new MoonAnnotationHeader(String.valueOf(bookSize), true, true), records);
    }

    private String notesName() {
        return MoonFile.notesName(epub().fileName());
    }

    private static boolean isOurs(MoonAnnotationRecord record) {
        return isOn(FIRST, record) || isOn(SECOND, record) || record.bookmark().startsWith(BOOKMARK);
    }

    private static boolean isOn(MoonPassage passage, MoonAnnotationRecord record) {
        return record.chapter() == passage.chapter() && record.split() == passage.split() && record.offset() == passage.offset();
    }

    /** As another device would upload it. */
    private MoonAnnotationRecord record(MoonPassage passage) {
        return new MoonAnnotationRecord("1", epub().title(), epub().path(), epub().path().toLowerCase(Locale.ROOT), passage.chapter(), passage.split(), passage.offset(),
                passage.text().length(), MoonNote.HIGHLIGHT_COLOR, System.currentTimeMillis(), "", "", passage.text(), "0", "0", "0");
    }
}
