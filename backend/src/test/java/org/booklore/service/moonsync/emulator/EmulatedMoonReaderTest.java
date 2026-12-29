package org.booklore.service.moonsync.emulator;

import org.booklore.service.moonsync.MutableClock;
import org.booklore.service.moonsync.emulator.MoonReader.DeleteWay;
import org.booklore.service.moonsync.emulator.MoonReader.PromptAnswer;
import org.booklore.service.moonsync.emulator.MoonReader.SyncDownMode;
import org.booklore.service.moonsync.emulator.MoonReader.TurnDirection;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.store.InMemoryMoonStore;
import org.booklore.service.moonsync.store.MoonFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * One test per rule of the emulated Moon+. Each names where the rule comes from: a class and method of the decompiled
 * Moon+ 10.8 (11.0 is the same but renamed), or a device run ("device": the spec's "Device findings" and
 * {@code docs/moon-sync/moon-format-reference.md}).
 */
class EmulatedMoonReaderTest {

    private static final Instant START = Instant.parse("2026-11-20T20:00:00Z");
    private static final long START_MILLIS = START.toEpochMilli();
    private static final String PHONE = "1738611943423";
    private static final String OTHER_DEVICE = "1700000000000";

    private static final MoonBook BOOK = new MoonBook("/sdcard/Books/TEST - Pride Prejudice.epub", "Pride & Prejudice", 700_000);
    private static final MoonBook OTHER_BOOK = new MoonBook("/sdcard/Books/TEST - ULYSSES.epub", "Ulysses", 900_000);
    private static final MoonBook PDF = new MoonBook("/sdcard/Books/TEST - CS FOR DUMMIES.pdf", "CS for Dummies", 5_000_000);

    private static final MoonPage CHAPTER_1_PAGE_2 = MoonPage.of(1, 0, 1762, 0.39);
    private static final MoonPage CHAPTER_2 = MoonPage.of(2, 0, 0, 0.7);
    private static final MoonPage CHAPTER_2_PAGE_2 = MoonPage.of(2, 0, 1368, 0.9);

    private static final MoonPassage BINGLEY = new MoonPassage(2, 0, 396, "I hope Mr. Bingley will like it, Lizzy.");
    private static final MoonPassage FORTNIGHT = new MoonPassage(2, 0, 1346, "To-morrow fortnight.");
    private static final MoonPassage CHAPTER_3_PASSAGE = new MoonPassage(3, 0, 120, "Not all that Mrs. Bennet");

    private final MutableClock clock = new MutableClock(START);
    private final InMemoryMoonStore store = new InMemoryMoonStore(clock);
    private EmulatedMoonReader moon;

    @BeforeEach
    void startMoon() {
        moon = new EmulatedMoonReader(store, clock, PHONE, MoonSettings.likeThePhone());
    }

    private String po(MoonBook book) {
        return store.read(MoonFile.positionName(book.fileName())).map(bytes -> new String(bytes, UTF_8)).orElse(null);
    }

    private void putPo(MoonBook book, String content) {
        store.write(MoonFile.positionName(book.fileName()), content.getBytes(UTF_8));
    }

    private String an(MoonBook book) {
        return store.read(MoonFile.notesName(book.fileName())).map(EmulatedMoonReader::decompress).orElse(null);
    }

    private void putAn(MoonBook book, String text) {
        store.write(MoonFile.notesName(book.fileName()), EmulatedMoonReader.compress(text));
    }

    private Instant modified(String name) {
        return store.find(name).orElseThrow().modifiedAt();
    }

    private Instant poModified() {
        return modified(MoonFile.positionName(BOOK.fileName()));
    }

    private Instant anModified() {
        return modified(MoonFile.notesName(BOOK.fileName()));
    }

    private List<MoonAnnotationRecord> records(MoonBook book) {
        return MoonAnnotationFile.parseText(an(book)).records();
    }

    /** An {@code .an} record as another device would upload it. */
    private static String record(int chapter, int split, long position, int length, String bookmark, String note, String text, String bak) {
        return String.join("\n", "#", "7", "Title", "/other/path.epub", "/other/path.epub", "" + chapter, "" + split, "" + position,
                "" + length, "1996532479", "1700000000001", bookmark, note, text, "0", "0", bak) + "\n";
    }

    private static String header(long size) {
        return size + "\nindent:true\ntrim:true\n";
    }

    private List<String> shownHighlights() {
        return moon.highlights().stream().map(MoonNote::original).toList();
    }

    private void minutesPass(long minutes) {
        clock.advance(Duration.ofMinutes(minutes));
    }

    @Nested
    class PositionUpload {

        /** {@code Sync.uploadCloudPositionFile}, {@code ActivityTxt.saveLastPostion}; device: P&P {@code 1@0#1762:0.3%}. */
        @Test
        void closingUploadsTheDeviceIdAndThePageStart() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.close();

            assertThat(po(BOOK)).isEqualTo("1738611943423*1@0#1762:0.3%");
        }

        /** {@code T.getPercentStr}; device: the end of every book is {@code 100%}. */
        @ParameterizedTest
        @CsvSource({"0, 0.0", "0.39, 0.3", "32.69, 32.6", "99.99, 99.9", "64.1, 64.1", "100, 100"})
        void percentIsTruncatedToOneDecimalAndTheEndHasNone(double percent, String written) {
            moon.open(BOOK);
            moon.readTo(MoonPage.of(5, 0, 300, percent));
            moon.close();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*5@0#300:" + written + "%");
        }

        /** {@code ActivityTxt.pdfSaveLastPosition}, {@code getPercentStr2}; device: PDF page 4 of 338. */
        @Test
        void aPdfHasAZeroBasedPageAndTheShareOfPagesRead() {
            moon.open(PDF);
            moon.readTo(MoonPage.pdf(3, 338));
            moon.close();
            assertThat(po(PDF)).isEqualTo(PHONE + "*3:1.1%");

            moon.open(PDF);
            moon.readTo(MoonPage.pdf(337, 338));
            moon.close();
            assertThat(po(PDF)).isEqualTo(PHONE + "*337:100%");
        }

        /** {@code A.deviceRandomID} and {@code A.POSITION_FILE} are preferences, so they outlive the process. */
        @Test
        void deviceIdAndLocalPositionSurviveARestart() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.close();
            store.remove(MoonFile.positionName(BOOK.fileName()));

            moon.restart(BOOK);
            assertThat(moon.page().offset()).isEqualTo(1762);
            moon.close();

            assertThat(po(BOOK)).isEqualTo("1738611943423*1@0#1762:0.3%");
        }

        /** {@code ActivityTxt.getReadingPosition} falls back to a position saved for a file of the same name. */
        @Test
        void aBookMovedToAnotherFolderKeepsItsPosition() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.close();
            moon.open(new MoonBook("/sdcard/Moved/TEST - Pride Prejudice.epub", BOOK.title(), BOOK.sizeBytes()));

            assertThat(moon.page().chapter()).isEqualTo(1);
            assertThat(moon.page().offset()).isEqualTo(1762);
        }

        /** {@code Sync.uploadCloudPositionFile}: 5-minute rule; device: an unchanged close left the file alone. */
        @Test
        void anUnchangedPositionIsNotUploadedAgainWithinFiveMinutes() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.close();
            Instant uploaded = poModified();

            minutesPass(4);
            moon.open(BOOK);
            moon.close();
            assertThat(poModified()).isEqualTo(uploaded);

            minutesPass(1);
            moon.open(BOOK);
            moon.close();
            assertThat(poModified()).isEqualTo(START.plus(Duration.ofMinutes(5)));
        }

        /** {@code Sync.lastUploadedText} is one static field: it holds only the last upload, and dies with the app. */
        @Test
        void onlyTheLastUploadIsRememberedAndNotAcrossARestart() {
            moon.open(BOOK);
            moon.close();
            minutesPass(1);
            moon.open(OTHER_BOOK);
            moon.close();
            minutesPass(1);
            moon.open(BOOK);
            moon.close();
            assertThat(poModified()).isEqualTo(START.plus(Duration.ofMinutes(2)));

            minutesPass(1);
            moon.restart(BOOK);
            moon.close();
            assertThat(poModified()).isEqualTo(START.plus(Duration.ofMinutes(3)));
        }

        /** {@code ActivityTxt.doSyncToCloud} forces; device: the modified time moves, the content doesn't. */
        @Test
        void syncToCloudUploadsAnUnchangedPosition() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.syncUp();
            minutesPass(1);
            moon.syncUp();

            assertThat(poModified()).isEqualTo(START.plus(Duration.ofMinutes(1)));
        }

        /** Device: ulysses {@code po-forced-sync-stale-after-jump}. {@code Sync} uploads the saved position, not the screen's. */
        @Test
        void syncToCloudAfterAChapterJumpUploadsTheOldPosition() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.readTo(CHAPTER_2);
            moon.syncUp();
            assertThat(po(BOOK)).isEqualTo(PHONE + "*1@0#1762:0.3%");

            moon.close();
            assertThat(po(BOOK)).isEqualTo(PHONE + "*2@0#0:0.7%");
        }

        /** Device: ulysses {@code po-forced-sync-stale-after-prev}: the upload had the start of the chapter turned back to. */
        @Test
        void syncToCloudAfterTurningBackAChapterUploadsThatChaptersStart() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_2);
            moon.turn(TurnDirection.PREV, CHAPTER_1_PAGE_2);
            moon.syncUp();
            assertThat(po(BOOK)).isEqualTo(PHONE + "*1@0#0:0.3%");

            moon.close();
            assertThat(po(BOOK)).isEqualTo(PHONE + "*1@0#1762:0.3%");
        }

        /** {@code ActivityTxt.pageUpToPriorChapter} treats an earlier chunk like an earlier chapter; no device run had one. */
        @Test
        void syncToCloudAfterTurningBackAChunkUploadsThatChunksStart() {
            moon.open(BOOK);
            moon.readTo(MoonPage.of(15, 1, 0, 50));
            moon.turn(TurnDirection.PREV, MoonPage.of(15, 0, 39_000, 49.9));
            moon.syncUp();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*15@0#0:49.9%");
        }

        /** Device: only chapter jumps and turning back gave a stale upload. */
        @Test
        void turningForwardSavesThePage() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_2);
            moon.turn(TurnDirection.NEXT, CHAPTER_2_PAGE_2);
            moon.syncUp();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*2@0#1368:0.9%");
        }

        /** The saved 0 means {@code ActivityTxt.saveLastPostion} ran before the page was scrolled, where any spacing gives line 0. */
        @Test
        void withLargeLineSpacingTurningBackAChapterStillSavesItsStart() {
            moon.changeSettings(MoonSettings.likeThePhone().withLargeLineSpacing(true));
            moon.open(BOOK);
            moon.readTo(CHAPTER_2);
            moon.turn(TurnDirection.PREV, CHAPTER_1_PAGE_2.withSecondLineOffset(1800));
            moon.syncUp();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*1@0#0:0.3%");
        }

        /** Device: pride {@code po-inv1-ch2-p2}, line spacing 12. */
        @Test
        void withLargeLineSpacingTheSecondLineIsSaved() {
            moon.changeSettings(MoonSettings.likeThePhone().withLargeLineSpacing(true));
            moon.open(BOOK);
            moon.readTo(MoonPage.of(2, 0, 500, 0.8).withSecondLineOffset(534));
            moon.close();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*2@0#534:0.8%");
        }

        /** {@code ActivityTxt.onPause}, {@code onResume}; device: the dictionary on long-press. */
        @Test
        void leavingForAnotherAppSyncsUpAndDown() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_2);
            putAn(BOOK, header(700_000) + record(2, 0, 396, 39, "", "from elsewhere", BINGLEY.text(), "0"));
            moon.pauseAndResume();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*2@0#0:0.7%");
            assertThat(shownHighlights()).containsExactly(BINGLEY.text());
        }
    }

    @Nested
    class ManualSync {

        @BeforeEach
        void syncManually() {
            moon.changeSettings(MoonSettings.likeThePhone().withSyncManually(true));
        }

        /** {@code ActivityTxt.onPause}, {@code loadNotes}, {@code onResume} check {@code A.syncManually}; device. */
        @Test
        void nothingIsSyncedOnOpenPauseOrClose() {
            putPo(BOOK, OTHER_DEVICE + "*9@0#0:50.0%");
            putAn(BOOK, header(700_000) + record(2, 0, 396, 39, "", "", BINGLEY.text(), "0"));

            moon.open(BOOK);
            assertThat(moon.isPromptShown()).isFalse();
            assertThat(moon.highlights()).isEmpty();
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.addHighlight(FORTNIGHT, "");
            moon.pauseAndResume();
            moon.close();

            assertThat(po(BOOK)).isEqualTo(OTHER_DEVICE + "*9@0#0:50.0%");
            assertThat(records(BOOK)).extracting(MoonAnnotationRecord::text).containsExactly(BINGLEY.text());
        }

        /** {@code ActivityTxt.doSyncToCloud}, {@code doSyncFromCloud} don't check it. */
        @Test
        void theReaderBarStillSyncs() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.syncUp();
            assertThat(po(BOOK)).isEqualTo(PHONE + "*1@0#1762:0.3%");

            putPo(BOOK, OTHER_DEVICE + "*9@0#0:50.0%");
            moon.syncDown(SyncDownMode.FORCED);
            assertThat(moon.isPromptShown()).isTrue();
        }
    }

    @Nested
    class NotesUpload {

        /** {@code BookDb.exportNotesToText}, {@code ActivityTxt.createDotNoteInfo}; device: highlights carry the EPUB title. */
        @Test
        void aHighlightIsUploadedWithTheBooksTitle() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "first line\nsecond line ");
            moon.close();

            assertThat(an(BOOK)).isEqualTo("""
                    700000
                    indent:true
                    trim:true
                    #
                    1
                    Pride & Prejudice
                    /sdcard/Books/TEST - Pride Prejudice.epub
                    /sdcard/books/test - pride prejudice.epub
                    2
                    0
                    396
                    39
                    1996532479
                    %d

                    first line<BR>second line\s
                    I hope Mr. Bingley will like it, Lizzy.
                    0
                    0
                    0
                    """.formatted(START_MILLIS));
        }

        /** {@code BookDb.bookmarkToNote}, {@code ActivityTxt.createBookmark2}; device: P&P bookmark at 1762. */
        @Test
        void aBookmarkHasTheFileNameAsTitleAndThePageStartAsPosition() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.addBookmark("Bookmark test ");
            moon.close();

            assertThat(records(BOOK)).singleElement().satisfies(bookmark -> {
                assertThat(bookmark.isBookmark()).isTrue();
                assertThat(bookmark.filename()).isEqualTo("TEST - Pride Prejudice.epub");
                assertThat(bookmark.bookmark()).isEqualTo("Bookmark test ");
                assertThat(bookmark.note()).isEmpty();
                assertThat(bookmark.text()).isEmpty();
                assertThat(bookmark.length()).isZero();
                assertThat(List.of(bookmark.chapter(), bookmark.split())).containsExactly(1, 0);
                assertThat(bookmark.offset()).isEqualTo(1762);
            });
            assertThat(po(BOOK)).contains("1@0#1762:");
        }

        /** {@code BookDb.getNotesHighlights}, {@code getBookmarks} sort them; until then new ones come last. */
        @Test
        void openingTheBookSortsTheNotesByPosition() {
            moon.open(BOOK);
            moon.addHighlight(FORTNIGHT, "");
            moon.addHighlight(BINGLEY, "");
            assertThat(shownHighlights()).containsExactly(FORTNIGHT.text(), BINGLEY.text());
            moon.close();
            moon.open(BOOK);

            assertThat(shownHighlights()).containsExactly(BINGLEY.text(), FORTNIGHT.text());
        }

        /** {@code A.updateNote}; device: step 05 has one record with a new id and time, after the others. */
        @Test
        void anEditedNoteLeavesOneRecordWithTheNewNote() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "old");
            moon.addHighlight(FORTNIGHT, "");
            minutesPass(2);
            moon.editNote(BINGLEY, "new");
            moon.close();

            assertThat(records(BOOK)).extracting(MoonAnnotationRecord::id, MoonAnnotationRecord::note, MoonAnnotationRecord::time)
                    .containsExactly(
                            tuple("2", "", START_MILLIS),
                            tuple("3", "new", START_MILLIS + 120_000));
        }

        /** {@code ActivityTxt.doHighlight2}, {@code A.updateNote}: as an edited note, with nothing but the colour changed. */
        @Test
        void anotherColourLeavesOneRecordWithTheTimeOfTheChange() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "a note");
            moon.close();
            int before = records(BOOK).getFirst().color();
            minutesPass(2);
            moon.open(BOOK);
            moon.changeColor(BINGLEY);
            moon.close();

            assertThat(records(BOOK)).singleElement().satisfies(changed -> {
                assertThat(changed.color()).isNotEqualTo(before);
                assertThat(changed.time()).isEqualTo(START_MILLIS + 120_000);
                assertThat(changed.note()).isEqualTo("a note");
                assertThat(changed.text()).isEqualTo(BINGLEY.text());
            });
        }

        /** {@code ActivityTxt.do_edit_note} compares the text first. */
        @Test
        void savingANoteUnchangedIsNoChange() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "same");
            moon.close();
            minutesPass(10);
            moon.open(BOOK);
            moon.editNote(BINGLEY, "same");
            moon.close();

            assertThat(anModified()).isEqualTo(START);
        }

        /** {@code A.updateBookmark} keeps the time and records no deletion. */
        @Test
        void aRenamedBookmarkLeavesOneRecord() {
            moon.open(BOOK);
            moon.addBookmark("old");
            minutesPass(2);
            moon.editBookmark("old", "new");
            moon.close();

            assertThat(records(BOOK)).singleElement().satisfies(bookmark -> {
                assertThat(bookmark.bookmark()).isEqualTo("new");
                assertThat(bookmark.time()).isEqualTo(START_MILLIS);
            });
        }

        /** {@code BookDb.getBookmarks} doesn't read the note and colour, and {@code BookDb.bookmarkToNote} writes its own. */
        @Test
        void aRenamedCloudBookmarkLosesItsNoteAndColour() {
            putAn(BOOK, header(700_000) + record(2, 0, 396, 0, "theirs", "note", "", "0").replace("1996532479", "-65536"));
            moon.open(BOOK);
            moon.editBookmark("theirs", "mine");
            moon.close();

            assertThat(records(BOOK)).extracting(MoonAnnotationRecord::bookmark, MoonAnnotationRecord::note, MoonAnnotationRecord::color)
                    .containsExactly(tuple("mine", "", 1996532479));
        }

        /** {@code PrefChapters.createBookmarkAndExit}, {@code ActivityTxt.createBookmark} (10.6 bytecode; jadx garbles it). */
        @Test
        void bookmarkingABookmarkedPageReplacesTheBookmark() {
            moon.open(BOOK);
            moon.addBookmark("one");
            moon.addBookmark("two");
            moon.close();

            assertThat(records(BOOK)).extracting(MoonAnnotationRecord::bookmark, MoonAnnotationRecord::isDeleted)
                    .containsExactly(tuple("two", false), tuple("one", true));
        }

        /** {@code BookDb.importNotesFromText}: the record of the old bookmark matches any bookmark at its position. */
        @Test
        void aReplacedBookmarkIsLostOnTheNextSyncDown() {
            moon.open(BOOK);
            moon.addBookmark("one");
            moon.addBookmark("two");
            moon.pauseAndResume();

            assertThat(moon.bookmarks()).isEmpty();
            assertThat(records(BOOK)).extracting(MoonAnnotationRecord::bookmark).containsExactly("two", "one");
        }

        /** {@code Sync.uploadCloudNoteFile} checks {@code A.hasNewNoteForUpload}; device: only after a note change. */
        @Test
        void notesAreUploadedOnlyAfterAChange() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "");
            moon.close();

            minutesPass(10);
            moon.open(BOOK);
            moon.readTo(CHAPTER_2_PAGE_2);
            moon.close();

            assertThat(poModified()).isEqualTo(START.plus(Duration.ofMinutes(10)));
            assertThat(anModified()).isEqualTo(START);
        }

        /** {@code Sync.uploadCloudPositionFile} still calls {@code uploadCloudNoteFile} when it skips the position. */
        @Test
        void changedNotesAreUploadedEvenWhenThePositionIsNot() {
            moon.open(BOOK);
            moon.close();
            minutesPass(1);
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "");
            moon.close();

            assertThat(poModified()).isEqualTo(START);
            assertThat(anModified()).isEqualTo(START.plus(Duration.ofMinutes(1)));
        }

        /** {@code Sync.dealUploadedCloudPosition} uploads the notes once the position is there. */
        @Test
        void thePositionIsUploadedBeforeTheNotes() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "");
            moon.close();

            assertThat(store.list()).extracting(MoonFile::name)
                    .containsExactly("TEST - Pride Prejudice.epub.po", "TEST - Pride Prejudice.epub.an");
        }

        /** {@code Sync.dealDownloadedCloudPosition}: no {@code .po} in the cloud sets {@code A.hasNewNoteForUpload}. */
        @Test
        void aMissingCloudPositionFlagsTheNotesForUpload() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "");
            moon.close();
            store.remove(MoonFile.positionName(BOOK.fileName()));
            store.remove(MoonFile.notesName(BOOK.fileName()));

            minutesPass(10);
            moon.open(BOOK);
            moon.close();

            assertThat(records(BOOK)).extracting(MoonAnnotationRecord::text).containsExactly(BINGLEY.text());
        }

        /** {@code A.hasNewNoteForUpload} is a static field: a change not yet uploaded is forgotten on restart. */
        @Test
        void aChangeNotUploadedBeforeARestartStaysOnThePhone() {
            moon.open(BOOK);
            moon.close();
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "");
            moon.restart(BOOK);
            moon.close();

            assertThat(shownAfterReopening()).containsExactly(BINGLEY.text());
            assertThat(an(BOOK)).isNull();
        }

        private List<String> shownAfterReopening() {
            moon.open(BOOK);
            return shownHighlights();
        }
    }

    @Nested
    class DeletedNotes {

        private void haveHighlights(MoonPassage... passages) {
            moon.open(BOOK);
            for (MoonPassage passage : passages) {
                moon.addHighlight(passage, "note");
            }
            moon.close();
            minutesPass(10);
            moon.open(BOOK);
        }

        /** {@code A.removeNote}, {@code BookDb.deletedNotesToText}; device: samples steps 12 and 13. */
        @ParameterizedTest
        @EnumSource(DeleteWay.class)
        void aDeleteWritesA16LineRecordIntoTheNextUpload(DeleteWay way) {
            haveHighlights(BINGLEY, FORTNIGHT);
            moon.deleteHighlight(BINGLEY, way);
            moon.close();

            assertThat(an(BOOK)).startsWith(header(700_000)).endsWith("""
                    #
                    0
                    0
                    0
                    0
                    2
                    0
                    396
                    0
                    0
                    %d

                    note
                    0
                    0
                    0
                    *DELETED*
                    """.formatted(START_MILLIS));
            assertThat(records(BOOK)).hasSize(2);
        }

        /** {@code BookDb.exportNotesToText} writes no header without rows; device: ulysses {@code del-U1}. */
        @Test
        void withNoLiveNotesLeftTheFileIsOnlyDeletedRecords() {
            haveHighlights(BINGLEY);
            moon.deleteHighlight(BINGLEY, DeleteWay.TRASH_BIN);
            moon.close();

            MoonAnnotationFile file = MoonAnnotationFile.parseText(an(BOOK));
            assertThat(an(BOOK)).startsWith("#\n0\n");
            assertThat(file.header()).isEmpty();
            assertThat(file.records()).singleElement().satisfies(record -> assertThat(record.isDeleted()).isTrue());
        }

        /** {@code A.removeBookmark}; {@code PrefChapters}'s Delete. */
        @Test
        void deletingFromTheBookmarksPanelRecordsHighlightsAndBookmarks() {
            haveHighlights(BINGLEY, FORTNIGHT);
            moon.readTo(CHAPTER_2_PAGE_2);
            moon.addBookmark("a note page");
            moon.deleteListed("note");
            moon.close();

            assertThat(records(BOOK)).hasSize(3).allSatisfy(record -> assertThat(record.isDeleted()).isTrue());
            assertThat(records(BOOK)).extracting(MoonAnnotationRecord::bookmark).containsExactly("", "", "a note page");
        }

        /** {@code ActivityTxt.initExtras}; device: step 13 no longer has step 12's record. */
        @Test
        void reopeningTheBookClearsTheListBeforeTheNextUpload() {
            haveHighlights(BINGLEY);
            moon.deleteHighlight(BINGLEY, DeleteWay.TRASH_BIN);
            moon.close();
            assertThat(records(BOOK)).singleElement().satisfies(record -> assertThat(record.isDeleted()).isTrue());

            moon.open(BOOK);
            moon.addHighlight(FORTNIGHT, "");
            moon.close();

            assertThat(records(BOOK)).singleElement().satisfies(record -> {
                assertThat(record.isDeleted()).isFalse();
                assertThat(record.text()).isEqualTo(FORTNIGHT.text());
            });
        }

        /** {@code Sync.uploadCloudNoteFile}: without a further change the file stays as it is, records included. */
        @Test
        void reopeningWithoutAChangeLeavesTheRecordInTheCloud() {
            haveHighlights(BINGLEY);
            moon.deleteHighlight(BINGLEY, DeleteWay.TRASH_BIN);
            moon.close();
            moon.open(BOOK);
            moon.close();

            assertThat(records(BOOK)).singleElement().satisfies(record -> assertThat(record.isDeleted()).isTrue());
        }

        /** {@code A.deletedNotes} is a static field. The cloud's copy then brings the highlight back. */
        @Test
        void restartingTheAppClearsTheList() {
            haveHighlights(BINGLEY);
            moon.deleteHighlight(BINGLEY, DeleteWay.TRASH_BIN);
            moon.restart(BOOK);
            moon.addHighlight(FORTNIGHT, "");
            moon.close();

            assertThat(records(BOOK)).allSatisfy(record -> assertThat(record.isDeleted()).isFalse());
            assertThat(records(BOOK)).extracting(MoonAnnotationRecord::text).containsExactly(BINGLEY.text(), FORTNIGHT.text());
        }

        /** {@code BookDb.importNotesFromText}: how Grimmory deletes one ({@code MoonAnnotationRecord.asDeleted}). It only takes the place, and needs the header. */
        @Test
        void aRecordInTheCloudDeletesTheHighlightOnThePhone() {
            haveHighlights(BINGLEY, FORTNIGHT);
            moon.close();
            MoonAnnotationFile file = MoonAnnotationFile.parseText(an(BOOK));
            putAn(BOOK, file.withRecords(file.records().stream().map(MoonAnnotationRecord::asDeleted).toList()).toText());

            moon.open(BOOK);

            assertThat(moon.highlights()).isEmpty();
        }

        /** {@code ActivityTxt.initExtras}. */
        @Test
        void recordsDoNotLeakIntoOtherBooks() {
            haveHighlights(BINGLEY);
            moon.deleteHighlight(BINGLEY, DeleteWay.TRASH_BIN);
            moon.close();
            moon.open(OTHER_BOOK);
            moon.addHighlight(FORTNIGHT, "");
            moon.close();

            assertThat(records(OTHER_BOOK)).extracting(MoonAnnotationRecord::isDeleted).containsExactly(false);
        }

        /** {@code Sync.uploadCloudNoteFile} uploads only text over 10 characters, so the old file stays. */
        @Test
        void nothingIsUploadedWhenNeitherNotesNorRecordsAreLeft() {
            haveHighlights(BINGLEY);
            moon.changeSettings(MoonSettings.likeThePhone().withSyncManually(true));
            moon.deleteHighlight(BINGLEY, DeleteWay.TRASH_BIN);
            moon.close();
            moon.open(BOOK);
            moon.syncUp();

            assertThat(records(BOOK)).singleElement().satisfies(record -> assertThat(record.isDeleted()).isFalse());
        }
    }

    @Nested
    class NotesDownload {

        /** {@code BookDb.importNotesFromText}: line breaks decoded, own path and file name, everything else verbatim. */
        @Test
        void cloudNotesAreAddedToTheLocalOnes() {
            moon.open(BOOK);
            moon.addHighlight(FORTNIGHT, "");
            moon.close();
            putAn(BOOK, header(700_000) + record(2, 0, 396, 39, "", " two<BR>lines ", BINGLEY.text(), "1"));

            moon.open(BOOK);

            assertThat(shownHighlights()).containsExactlyInAnyOrder(FORTNIGHT.text(), BINGLEY.text());
            assertThat(moon.highlights()).filteredOn(note -> note.position() == 396).singleElement().satisfies(note -> {
                assertThat(note.note()).isEqualTo(" two\nlines ");
                assertThat(note.path()).isEqualTo(BOOK.path());
                assertThat(note.title()).isEqualTo(BOOK.fileName());
                assertThat(note.time()).isEqualTo(1_700_000_000_001L);
                assertThat(note.squiggly()).isTrue();
            });
        }

        /** {@code BookDb.insertNote}: a note without a time gets the current one. */
        @Test
        void aCloudNoteWithoutATimeGetsTheCurrentOne() {
            putAn(BOOK, header(700_000) + record(2, 0, 396, 39, "", "", BINGLEY.text(), "0").replace("1700000000001", "0"));
            moon.open(BOOK);

            assertThat(moon.highlights()).extracting(MoonNote::time).containsExactly(START_MILLIS);
        }

        /** {@code Sync.dealDownloadedCloudNote} skips a file without content. */
        @Test
        void anEmptyFileIsIgnored() {
            store.write(MoonFile.notesName(BOOK.fileName()), new byte[0]);
            moon.open(BOOK);

            assertThat(moon.highlights()).isEmpty();
        }

        /** Nothing in {@code BookDb.importNotesFromText} removes a note the file doesn't name. */
        @Test
        void aNoteMissingFromTheCloudFileStays() {
            moon.open(BOOK);
            moon.addHighlight(FORTNIGHT, "");
            moon.addHighlight(BINGLEY, "");
            moon.close();
            putAn(BOOK, header(700_000) + record(2, 0, 396, 39, "", "", BINGLEY.text(), "0"));

            moon.open(BOOK);

            assertThat(shownHighlights()).containsExactlyInAnyOrder(FORTNIGHT.text(), BINGLEY.text());
        }

        /** {@code BookDb.importNotesFromText}, {@code differentNote}: the cloud's version replaces the local one. */
        @Test
        void aCloudNoteReplacesTheLocalNoteAtItsPosition() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "local");
            moon.close();
            putAn(BOOK, header(700_000) + record(2, 0, 396, 39, "", "cloud", BINGLEY.text(), "0"));

            moon.open(BOOK);

            assertThat(moon.highlights()).extracting(MoonNote::note).containsExactly("cloud");
        }

        /** {@code BookDb.importNotesFromText} deletes by chapter, split and position. */
        @Test
        void aDeletedRecordRemovesTheLocalNote() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "");
            moon.addHighlight(FORTNIGHT, "");
            moon.close();
            putAn(BOOK, header(700_000) + record(2, 0, 1346, 20, "", "", FORTNIGHT.text(), "0")
                    + record(2, 0, 396, 0, "", "", "0", "*DELETED*"));

            moon.open(BOOK);

            assertThat(shownHighlights()).containsExactly(FORTNIGHT.text());
        }

        /** {@code BookDb.importNotesFromText}: {@code Math.abs(localSize - total_length) > 100000} rejects the file. */
        @ParameterizedTest
        @CsvSource({"600000, true", "800000, true", "599999, false", "800001, false"})
        void aFileForAnotherSizeOfBookIsRejected(long totalLength, boolean imported) {
            putAn(BOOK, header(totalLength) + record(2, 0, 396, 39, "", "", BINGLEY.text(), "0"));
            moon.open(BOOK);

            assertThat(moon.highlights()).hasSize(imported ? 1 : 0);
        }

        /** {@code BookDb.importNotesFromText} reads the size from line 0, which is {@code #} here, and gives up. */
        @Test
        void aFileWithoutAHeaderIsNotImported() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "");
            moon.close();
            putAn(BOOK, record(2, 0, 396, 0, "", "", "0", "*DELETED*"));

            moon.open(BOOK);

            assertThat(shownHighlights()).containsExactly(BINGLEY.text());
        }

        /**
         * {@code BookDb.deletedNotesToText} doesn't escape line breaks, so {@code importNotesFromText} reads the columns
         * one line off: the marker isn't where it looks, and the record comes back as a note without a length.
         */
        @Test
        void aDeletedNoteWithTwoLinesComesBackAsAnInvisibleNote() {
            moon.open(BOOK);
            moon.addHighlight(FORTNIGHT, "");
            moon.addHighlight(BINGLEY, "one\ntwo");
            moon.deleteHighlight(BINGLEY, DeleteWay.TRASH_BIN);
            moon.pauseAndResume();
            assertThat(shownHighlights()).containsExactly(FORTNIGHT.text());

            moon.editNote(FORTNIGHT, "changed");
            moon.close();

            MoonAnnotationRecord ghost = records(BOOK).stream().filter(record -> !record.isDeleted() && record.offset() == 396).findFirst().orElseThrow();
            assertThat(ghost.length()).isZero();
            assertThat(ghost.note()).isEqualTo("one");
            assertThat(ghost.text()).isEqualTo("two");
        }

        /** The same with three lines: {@code Integer.valueOf} fails on the third and ends the import there. */
        @Test
        void aDeletedNoteWithThreeLinesEndsTheImport() {
            putAn(BOOK, header(700_000)
                    + record(2, 0, 1346, 20, "", "", FORTNIGHT.text(), "0")
                    + record(2, 0, 396, 0, "", "one\ntwo\nthree", "0", "*DELETED*")
                    + record(3, 0, 5, 4, "", "", "late", "0"));
            moon.open(BOOK);
            moon.close();
            moon.open(BOOK);

            assertThat(shownHighlights()).containsExactly(FORTNIGHT.text());
        }

        /** Device: pride notes 1. {@code confirmNoteNotExistAgain} finds the deleted note in the list from before. */
        @Test
        void aHighlightAtABookmarksPositionWipesBoth() {
            MoonPassage heading = new MoonPassage(2, 0, 0, "Chapter 2");
            moon.open(BOOK);
            moon.readTo(CHAPTER_2);
            moon.addBookmark("Driver bookmark 2");
            moon.addHighlight(heading, "");
            moon.pauseAndResume();
            moon.addHighlight(BINGLEY, "");
            moon.close();
            moon.open(BOOK);

            assertThat(shownHighlights()).containsExactly(BINGLEY.text());
            assertThat(moon.bookmarks()).isEmpty();
        }

        /** Device: pride notes 2. */
        @Test
        void aHighlightRecreatedWhereADeletedRecordIsPendingVanishes() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "");
            moon.addHighlight(FORTNIGHT, "");
            moon.deleteHighlight(BINGLEY, DeleteWay.TRASH_BIN);
            moon.addHighlight(BINGLEY, "again");
            moon.pauseAndResume();

            assertThat(shownHighlights()).containsExactly(FORTNIGHT.text());
        }

        /** Device: pride notes 3. */
        @Test
        void aHighlightRecreatedOnceTheRecordIsGoneStays() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "");
            moon.deleteHighlight(BINGLEY, DeleteWay.TRASH_BIN);
            moon.close();
            moon.open(BOOK);
            moon.addHighlight(FORTNIGHT, "");
            moon.close();
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "again");
            moon.pauseAndResume();

            assertThat(shownHighlights()).containsExactlyInAnyOrder(FORTNIGHT.text(), BINGLEY.text());
        }

        /**
         * {@code ActivityTxt.removeCurrentNote} calls {@code A.refreshNotes} when the highlight had no row left: every
         * highlight still on screen gets its row back.
         */
        @Test
        void deletingAWipedHighlightRestoresTheOthers() {
            haveBookmarkedHighlightsWipedByAnImport();
            moon.deleteHighlight(BINGLEY, DeleteWay.TRASH_BIN);
            moon.close();

            assertThat(records(BOOK)).extracting(MoonAnnotationRecord::chapter, MoonAnnotationRecord::isDeleted)
                    .containsExactly(tuple(3, false), tuple(2, true));
        }

        /** {@code A.refreshNotes} keeps the first of several highlights with the same position and length. */
        @Test
        void restoringWipedHighlightsDropsDuplicates() {
            moon.open(BOOK);
            moon.readTo(MoonPage.of(2, 0, BINGLEY.offset(), 1));
            moon.addBookmark("at 2");
            moon.addHighlight(BINGLEY, "first");
            moon.addHighlight(BINGLEY, "second");
            moon.readTo(MoonPage.of(3, 0, CHAPTER_3_PASSAGE.offset(), 1));
            moon.addBookmark("at 3");
            moon.addHighlight(CHAPTER_3_PASSAGE, "");
            moon.pauseAndResume();
            assertThat(moon.highlights()).hasSize(3);

            moon.deleteHighlight(CHAPTER_3_PASSAGE, DeleteWay.TRASH_BIN);

            assertThat(moon.highlights()).extracting(MoonNote::note).containsExactly("first");
        }

        /** {@code BookDb.removeNote}: with no row of the same text, whatever is at the position goes. */
        @Test
        void deletingAWipedHighlightTakesABookmarkAtItsPosition() {
            haveBookmarkedHighlightsWipedByAnImport();
            moon.addBookmark("again at 3");
            moon.deleteHighlight(CHAPTER_3_PASSAGE, DeleteWay.TRASH_BIN);
            moon.close();

            assertThat(records(BOOK)).allSatisfy(record -> assertThat(record.isDeleted()).isTrue());
        }

        /** {@code PrefChapters}' Delete calls {@code A.removeNote} alone. */
        @Test
        void deletingAWipedHighlightFromThePanelRestoresNothing() {
            haveBookmarkedHighlightsWipedByAnImport();
            moon.deleteListed(BINGLEY.text());
            moon.close();

            assertThat(records(BOOK)).extracting(MoonAnnotationRecord::chapter, MoonAnnotationRecord::isDeleted)
                    .containsExactly(tuple(2, true));
        }

        /** Both highlights are still on screen afterwards, but have no row. */
        private void haveBookmarkedHighlightsWipedByAnImport() {
            moon.open(BOOK);
            for (MoonPassage passage : List.of(BINGLEY, CHAPTER_3_PASSAGE)) {
                moon.readTo(MoonPage.of(passage.chapter(), 0, passage.offset(), 1));
                moon.addBookmark("at " + passage.chapter());
                moon.addHighlight(passage, "");
            }
            moon.pauseAndResume();
            assertThat(shownHighlights()).containsExactly(BINGLEY.text(), CHAPTER_3_PASSAGE.text());
        }

        /** {@code BookDb.importNotesFromText}'s bookmark clause: a bookmark only replaces bookmarks. */
        @Test
        void aCloudBookmarkLeavesTheHighlightAtItsPosition() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "");
            moon.close();
            putAn(BOOK, header(700_000) + record(2, 0, 396, 0, "cloud bookmark", "", "", "0"));

            moon.open(BOOK);

            assertThat(shownHighlights()).containsExactly(BINGLEY.text());
            assertThat(moon.bookmarks()).extracting(MoonNote::bookmark).containsExactly("cloud bookmark");
        }
    }

    @Nested
    class PositionDownload {

        /** Leaves the phone at a page it uploaded long enough ago to upload it again. */
        private void readTo(MoonPage page) {
            moon.open(BOOK);
            moon.readTo(page);
            moon.close();
            minutesPass(10);
        }

        /** {@code Sync.notifyNewCloudPosition}, {@code ActivityTxt.showHintForCloudPositionSync}. */
        @Test
        void anotherDevicesPositionPromptsOnOpenAndOkJumpsThere() {
            readTo(CHAPTER_1_PAGE_2);
            putPo(BOOK, OTHER_DEVICE + "*7@1#4281:41.5%");

            moon.open(BOOK);
            assertThat(moon.isPromptShown()).isTrue();
            moon.answerPrompt(PromptAnswer.OK);
            assertThat(moon.isPromptShown()).isFalse();
            assertThat(moon.page()).isEqualTo(MoonPage.of(7, 1, 4281, 41.5));

            moon.close();
            assertThat(po(BOOK)).isEqualTo(PHONE + "*7@1#4281:41.5%");
        }

        /** {@code ActivityTxt.showHintForCloudPositionSync}'s Cancel; device: a later forced sync prompts again. */
        @Test
        void cancelKeepsTheLocalPositionAndAForcedSyncPromptsAgain() {
            readTo(CHAPTER_1_PAGE_2);
            putPo(BOOK, OTHER_DEVICE + "*7@1#4281:41.5%");

            moon.open(BOOK);
            moon.answerPrompt(PromptAnswer.CANCEL);
            assertThat(moon.page().offset()).isEqualTo(1762);
            moon.syncDown(SyncDownMode.FORCED);
            assertThat(moon.isPromptShown()).isTrue();
            moon.answerPrompt(PromptAnswer.CANCEL);

            moon.close();
            assertThat(po(BOOK)).isEqualTo(PHONE + "*1@0#1762:0.3%");
        }

        /** The 5-minute rule of {@code Sync.uploadCloudPositionFile} doesn't look at what the cloud holds by now. */
        @Test
        void aPositionCancelledWithinFiveMinutesOfTheLastUploadStaysInTheCloud() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.close();
            putPo(BOOK, OTHER_DEVICE + "*7@1#4281:41.5%");
            moon.open(BOOK);
            moon.answerPrompt(PromptAnswer.CANCEL);
            moon.close();

            assertThat(po(BOOK)).isEqualTo(OTHER_DEVICE + "*7@1#4281:41.5%");
        }

        /** {@code ActivityTxt.showHintForCloudPositionSync}: more than 80 characters, or another chapter or chunk. */
        @ParameterizedTest
        @CsvSource({"1@0#1842, false", "1@0#1682, false", "1@0#1843, true", "1@0#1681, true", "1@1#1762, true", "2@0#1762, true"})
        void promptsOnlyForAPositionFarEnoughAway(String position, boolean prompts) {
            readTo(CHAPTER_1_PAGE_2);
            putPo(BOOK, OTHER_DEVICE + "*" + position + ":0.3%");

            moon.open(BOOK);

            assertThat(moon.isPromptShown()).isEqualTo(prompts);
        }

        /** {@code ActivityTxt.saveLastPostion} takes the offset from the screen again. */
        @Test
        void aPositionTooCloseToPromptLeavesTheScreenAlone() {
            readTo(CHAPTER_1_PAGE_2);
            putPo(BOOK, OTHER_DEVICE + "*1@0#1800:0.3%");

            moon.open(BOOK);
            assertThat(moon.page().offset()).isEqualTo(1762);
            moon.close();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*1@0#1762:0.3%");
        }

        /** {@code ActivityTxt.showHintForCloudPositionSync}: for a PDF any other page prompts. */
        @ParameterizedTest
        @CsvSource({"3, false", "4, true", "2, true"})
        void aPdfPromptsForAnyOtherPage(int page, boolean prompts) {
            moon.open(PDF);
            moon.readTo(MoonPage.pdf(3, 338));
            moon.close();
            putPo(PDF, OTHER_DEVICE + "*" + page + ":1.1%");

            moon.open(PDF);

            assertThat(moon.isPromptShown()).isEqualTo(prompts);
        }

        /**
         * {@code ActivityTxt.showHintForCloudPositionSync} reads the cloud position into the current one, and puts the old
         * one back when it is chapter 0, chunk 0, offset 0: the start of a book (or a PDF's first page) is never offered.
         */
        @Test
        void aCloudPositionAtTheVeryStartIsIgnored() {
            readTo(CHAPTER_1_PAGE_2);
            putPo(BOOK, OTHER_DEVICE + "*0@0#0:0.0%");

            moon.open(BOOK);
            assertThat(moon.isPromptShown()).isFalse();
            assertThat(moon.page().offset()).isEqualTo(1762);
            moon.close();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*1@0#1762:0.3%");
        }

        /** The same method: a phone still at the start is asked like any other. */
        @Test
        void aBookNeverReadOnThePhonePromptsToo() {
            putPo(BOOK, OTHER_DEVICE + "*7@1#4281:41.5%");
            moon.open(BOOK);

            assertThat(moon.isPromptShown()).isTrue();
        }

        /** {@code Sync.notifyNewCloudPosition} skips this phone's own device id; device: switches guide, "Checks on a real phone", 1. */
        @Test
        void anAutomaticSyncIgnoresAPositionWithThePhonesOwnId() {
            readTo(CHAPTER_1_PAGE_2);
            putPo(BOOK, PHONE + "*7@1#4281:41.5%");

            moon.open(BOOK);

            assertThat(moon.isPromptShown()).isFalse();
        }

        /** {@code ActivityTxt.onResume} downloads by the same rule as opening; device: switches guide, "Checks on a real phone", 1. */
        @ParameterizedTest
        @CsvSource({PHONE + ", false", OTHER_DEVICE + ", true"})
        void aPositionWrittenWhileInAnotherAppPromptsUnlessItHasThePhonesOwnId(String device, boolean prompts) {
            moon.open(BOOK);
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.pause();
            putPo(BOOK, device + "*7@1#4281:41.5%");
            moon.resume();

            assertThat(moon.isPromptShown()).isEqualTo(prompts);
        }

        /** The toggle: positions readsync wrote with a borrowed id have been applied, against the code and checklist 1a. */
        @Test
        void withTheOwnIdRuleOffAnAutomaticSyncPromptsForIt() {
            moon.changeSettings(MoonSettings.likeThePhone().withIgnoreOwnDeviceId(false));
            readTo(CHAPTER_1_PAGE_2);
            putPo(BOOK, PHONE + "*7@1#4281:41.5%");

            moon.open(BOOK);

            assertThat(moon.isPromptShown()).isTrue();
        }

        /** {@code ActivityTxt.doSyncFromCloud} forces; device. */
        @Test
        void syncFromCloudPromptsForThePhonesOwnId() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.syncUp();
            moon.turn(TurnDirection.NEXT, MoonPage.of(1, 0, 3500, 0.5));
            moon.syncDown(SyncDownMode.FORCED);
            assertThat(moon.isPromptShown()).isTrue();
            moon.answerPrompt(PromptAnswer.OK);

            assertThat(moon.page().offset()).isEqualTo(1762);
        }

        /** The driver's "normal" sync-down is a close and an open. */
        @Test
        void aNormalSyncDownUploadsFirst() {
            putPo(BOOK, OTHER_DEVICE + "*1@0#1700:0.3%");
            moon.open(BOOK);
            moon.answerPrompt(PromptAnswer.CANCEL);
            moon.readTo(CHAPTER_2_PAGE_2);
            moon.syncDown(SyncDownMode.NORMAL);

            assertThat(moon.isPromptShown()).isFalse();
            assertThat(po(BOOK)).isEqualTo(PHONE + "*2@0#1368:0.9%");
            assertThat(moon.page().offset()).isEqualTo(1368);
        }

        /** {@code Sync.notifyNewCloudPosition} saves the cloud's position before {@code ActivityTxt} asks. */
        @Test
        void killedWhileAskingMoonOpensAtTheCloudsPosition() {
            readTo(CHAPTER_1_PAGE_2);
            putPo(BOOK, OTHER_DEVICE + "*7@1#4281:41.5%");
            moon.open(BOOK);

            moon.restart(BOOK);

            assertThat(moon.isPromptShown()).isFalse();
            assertThat(moon.page().chapter()).isEqualTo(7);
        }

        /**
         * {@code ActivityTxt.pdfLoadLastPositionHandler} goes to the page {@code pdfSaveLastPosition} noted next to the
         * position, which the cloud's position doesn't replace.
         */
        @Test
        void killedWhileAskingAPdfOpensAtItsOwnPageAndAsksAgain() {
            moon.open(PDF);
            moon.readTo(MoonPage.pdf(3, 338));
            moon.close();
            minutesPass(10);
            putPo(PDF, OTHER_DEVICE + "*9:2.9%");
            moon.open(PDF);

            moon.restart(PDF);

            assertThat(moon.page().offset()).isEqualTo(3);
            assertThat(moon.isPromptShown()).isTrue();
            moon.answerPrompt(PromptAnswer.OK);
            assertThat(moon.page().offset()).isEqualTo(9);
        }

        /** {@code ActivityTxt.saveLastPostion} does nothing while {@code inCloudSyncing}. */
        @Test
        void leavingTheAppWhileAskingUploadsTheCloudsPositionAsThePhonesOwn() {
            readTo(CHAPTER_1_PAGE_2);
            putPo(BOOK, OTHER_DEVICE + "*7@1#4281:41.5%");
            moon.open(BOOK);

            moon.pauseAndResume();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*7@1#4281:41.5%");
            assertThat(moon.isPromptShown()).isTrue();
        }

        /** {@code ActivityTxt.pdfSaveLastPosition} does save then, over the page Moon+ was about to jump to. */
        @Test
        void leavingAPdfWhileAskingMakesOkStayOnThePage() {
            moon.open(PDF);
            moon.readTo(MoonPage.pdf(3, 338));
            moon.close();
            minutesPass(10);
            putPo(PDF, OTHER_DEVICE + "*9:2.9%");
            moon.open(PDF);

            moon.pauseAndResume();
            assertThat(po(PDF)).isEqualTo(PHONE + "*3:1.1%");
            assertThat(moon.isPromptShown()).isTrue();
            moon.answerPrompt(PromptAnswer.OK);

            assertThat(moon.page().offset()).isEqualTo(3);
        }

        /** The dialog is modal ({@code setCancelable(false)}). */
        @Test
        void nothingElseWorksWhileAsking() {
            putPo(BOOK, OTHER_DEVICE + "*7@1#4281:41.5%");
            moon.open(BOOK);

            assertThatIllegalStateException().isThrownBy(moon::close);
            assertThatIllegalStateException().isThrownBy(() -> moon.readTo(CHAPTER_2));
        }

        /** {@code Sync.notifyNewCloudPosition}: -1 stands for no scroll offset. */
        @Test
        void aScrollOffsetOfMinusOneIsNotKept() {
            putPo(BOOK, OTHER_DEVICE + "*5@0#0:20.0%|-1");
            moon.open(BOOK);
            moon.answerPrompt(PromptAnswer.OK);
            moon.close();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*5@0#0:20.0%");
        }

        /** {@code Sync.notifyNewCloudPosition} drops text without a {@code *}. */
        @Test
        void aFileThatIsNoPositionIsIgnored() {
            putPo(BOOK, "not a position");
            moon.open(BOOK);

            assertThat(moon.isPromptShown()).isFalse();
        }

        /** Moon+ would fail on the numbers; here the test that wrote the file fails instead. */
        @Test
        void aBrokenPositionFailsLoudly() {
            putPo(BOOK, OTHER_DEVICE + "*7@1#x:41.5%");

            assertThatThrownBy(() -> moon.open(BOOK)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    class WebViewMode {

        @BeforeEach
        void useTheWebView() {
            moon.changeSettings(MoonSettings.likeThePhone().withWebView(true));
        }

        /** {@code ActivityTxt.saveLastPostion}: only the scroll offset follows the screen within a chapter. */
        @Test
        void theScrollOffsetIsUploadedAndTheTextOffsetStaysPut() {
            moon.open(BOOK);
            moon.readTo(MoonPage.of(2, 0, 1368, 0.9).withScrollY(2400));
            moon.close();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*2@0#0:0.9%|2400");
        }

        /** {@code ActivityTxt.webViewPageDown}, {@code webViewPageUp}, {@code do_next_chapter} save nothing; {@code onPause} does. */
        @Test
        void turningPagesSavesNothingUntilThePause() {
            moon.open(BOOK);
            moon.readTo(MoonPage.of(2, 0, 0, 0.7).withScrollY(100));
            moon.pauseAndResume();
            moon.turn(TurnDirection.NEXT, MoonPage.of(2, 0, 1368, 0.9).withScrollY(2400));
            moon.syncUp();
            assertThat(po(BOOK)).isEqualTo(PHONE + "*2@0#0:0.7%|100");

            moon.pause();
            assertThat(po(BOOK)).isEqualTo(PHONE + "*2@0#0:0.9%|2400");
        }

        /** {@code ActivityTxt.showHintForCloudPositionSync} compares {@code A.lastWebY} only. */
        @ParameterizedTest
        @CsvSource({"9@0#5000:80.0%|2400, false", "2@0#0:0.9%|2401, true", "9@0#5000:80.0%, false"})
        void onlyTheScrollOffsetIsCompared(String position, boolean prompts) {
            moon.open(BOOK);
            moon.readTo(MoonPage.of(2, 0, 1368, 0.9).withScrollY(2400));
            moon.close();
            putPo(BOOK, OTHER_DEVICE + "*" + position);

            moon.open(BOOK);

            assertThat(moon.isPromptShown()).isEqualTo(prompts);
        }

        /**
         * {@code ActivityTxt.showHintForCloudPositionSync} returns with the cloud's chapter and offset in {@code A.last*}, and
         * {@code saveLastPostion} writes those.
         */
        @ParameterizedTest
        @CsvSource({"9@0#5000:80.0%|2400", "9@0#5000:80.0%"})
        void withoutAPromptTheCloudsChapterIsAdopted(String position) {
            moon.open(BOOK);
            moon.readTo(MoonPage.of(2, 0, 1368, 0.9).withScrollY(2400));
            moon.close();
            minutesPass(10);
            putPo(BOOK, OTHER_DEVICE + "*" + position);

            moon.open(BOOK);
            moon.close();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*9@0#5000:80.0%|2400");
        }

        /** {@code ActivityTxt.showInWebView} restores a scroll offset only for the first chapter it shows after opening. */
        @Test
        void okShowsTheTopOfTheCloudsChapter() {
            moon.open(BOOK);
            moon.readTo(MoonPage.of(2, 0, 1368, 0.9).withScrollY(2400));
            moon.close();
            minutesPass(10);
            putPo(BOOK, OTHER_DEVICE + "*9@0#5000:80.0%|3000");

            moon.open(BOOK);
            moon.answerPrompt(PromptAnswer.OK);
            moon.close();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*9@0#5000:80.0%|0");
        }

        /** {@code ActivityTxt.initExtras} starts at -1, so even scroll offset 0 is another one; once saved it is 0. */
        @Test
        void aBookNeverReadPromptsForAnyScrollOffset() {
            putPo(BOOK, OTHER_DEVICE + "*5@0#0:20.0%|0");
            moon.open(BOOK);
            assertThat(moon.isPromptShown()).isTrue();

            moon.answerPrompt(PromptAnswer.CANCEL);
            moon.close();
            moon.open(OTHER_BOOK);
            moon.close();
            assertThat(po(OTHER_BOOK)).isEqualTo(PHONE + "*0@0#0:0.0%|0");
        }

        /** {@code ActivityTxt.getReadingPosition} leaves {@code A.lastWebY} alone when no scroll offset was ever saved. */
        @Test
        void aPositionWithoutAScrollOffsetNeverPromptsInABookNeverSaved() {
            moon.open(BOOK);
            moon.readTo(CHAPTER_2);
            putPo(BOOK, OTHER_DEVICE + "*9@0#50:80.0%");
            moon.syncDown(SyncDownMode.FORCED);

            assertThat(moon.isPromptShown()).isFalse();
            assertThat(moon.page().chapter()).isEqualTo(9);
        }

        /** {@code Sync.uploadCloudPositionFile} adds the saved scroll offset whatever the mode is now. */
        @Test
        void theSuffixStaysAfterTheModeIsSwitchedOff() {
            moon.open(BOOK);
            moon.readTo(MoonPage.of(2, 0, 1368, 0.9).withScrollY(2400));
            moon.close();
            moon.changeSettings(MoonSettings.likeThePhone());
            moon.open(BOOK);
            moon.readTo(CHAPTER_1_PAGE_2);
            moon.close();

            assertThat(po(BOOK)).isEqualTo(PHONE + "*1@0#1762:0.3%|2400");
        }
    }

    @Nested
    class Misuse {

        @Test
        void readerActionsNeedAnOpenBook() {
            assertThatIllegalStateException().isThrownBy(() -> moon.readTo(CHAPTER_2));
            assertThatIllegalStateException().isThrownBy(moon::close);
            moon.open(BOOK);
            assertThatIllegalStateException().isThrownBy(() -> moon.open(OTHER_BOOK));
            assertThatIllegalStateException().isThrownBy(moon::resume);
            moon.pause();
            assertThatIllegalStateException().isThrownBy(() -> moon.readTo(CHAPTER_2));
        }

        @Test
        void missingNotesAreReported() {
            moon.open(BOOK);
            assertThatIllegalStateException().isThrownBy(() -> moon.editNote(BINGLEY, "x"));
            assertThatIllegalStateException().isThrownBy(() -> moon.deleteHighlight(BINGLEY, DeleteWay.TRASH_BIN));
            assertThatIllegalStateException().isThrownBy(() -> moon.editBookmark("none", "x"));
            assertThatIllegalStateException().isThrownBy(() -> moon.deleteListed("none"));
        }

        /** {@code PrefEditNote} hides its Delete button when the note is empty. */
        @Test
        void aHighlightWithoutANoteCannotBeDeletedFromTheNotePopup() {
            moon.open(BOOK);
            moon.addHighlight(BINGLEY, "");
            assertThatIllegalStateException().isThrownBy(() -> moon.deleteHighlight(BINGLEY, DeleteWay.NOTE_POPUP));
        }

        /** PDF notes have a format of their own, which Grimmory doesn't sync. */
        @Test
        void pdfNotesAreNotEmulated() {
            moon.open(PDF);
            assertThatThrownBy(() -> moon.addHighlight(BINGLEY, "")).isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> moon.addBookmark("x")).isInstanceOf(UnsupportedOperationException.class);
        }
    }
}
