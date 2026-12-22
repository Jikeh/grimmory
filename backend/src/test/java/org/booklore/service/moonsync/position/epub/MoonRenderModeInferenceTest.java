package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonRenderModeInference.Result;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * readsync's {@code tests/unit/test_moon_render_mode.py}, same scenarios and expectations. The fake renderer's text
 * depends on the chapter and the mode: chapter 1 only renders right with trimming off, chapter 2 only with it on, so
 * an old highlight matches one mode and a new one the other (the real bug's shape).
 */
class MoonRenderModeInferenceTest {

    private static final MoonRenderMode TRIM = MoonRenderMode.DEFAULT;
    private static final MoonRenderMode NO_TRIM = new MoonRenderMode(false, false);

    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");
    private static final Instant RECENT = NOW.minus(Duration.ofDays(1));
    private static final Instant OLDER_BUT_FRESH = NOW.minus(Duration.ofDays(300));
    private static final Instant STALE = NOW.minus(Duration.ofDays(1000));

    private static final int NATIVE_COLOR = 1996532479;
    private static final int GRIMMORY_COLOR = 2012924949;

    private static final MoonRenderModeInference.ChunkText FAKE = (chapter, split, mode) -> {
        boolean trim = mode.trimBlankSpace();
        return Optional.of(switch (chapter) {
            case 1 -> trim ? "Z---------" : "A---------";
            case 2 -> trim ? "B---------" : "Y---------";
            default -> "?---------";
        });
    };

    @Test
    void prefersTheMostRecentlyCreatedHighlightsMode() {
        List<MoonAnnotationRecord> records = List.of(highlight(1, "A", OLDER_BUT_FRESH, 0), highlight(2, "B", RECENT, 0));
        assertThat(infer(records)).isEqualTo(new Result(TRIM, true));
    }

    @Test
    void prefersRecencyRegardlessOfWhichModeIsNewer() {
        List<MoonAnnotationRecord> records = List.of(highlight(2, "B", OLDER_BUT_FRESH, 0), highlight(1, "A", RECENT, 0));
        assertThat(infer(records)).isEqualTo(new Result(NO_TRIM, true));
    }

    @Test
    void fallsBackToAnOlderHighlightWhenTheNewestMatchesNeitherMode() {
        List<MoonAnnotationRecord> records = List.of(highlight(99, "nope", RECENT, 0), highlight(1, "A", OLDER_BUT_FRESH, 0));
        assertThat(infer(records)).isEqualTo(new Result(NO_TRIM, true));
    }

    @Test
    void leavesOutHighlightsInAMinorityColour() {
        // Three of Moon+'s own highlights (its default colour) need trimming off; the newest, in Grimmory's colour,
        // would confirm the mode that wrote it.
        List<MoonAnnotationRecord> records = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            records.add(highlight(1, "A", OLDER_BUT_FRESH.plus(Duration.ofDays(i)), NATIVE_COLOR));
        }
        records.add(highlight(2, "B", RECENT, GRIMMORY_COLOR));
        assertThat(infer(records)).isEqualTo(new Result(NO_TRIM, true));
    }

    /** The colour is settled before the age: else the only fresh highlight, Grimmory's own, would decide. */
    @Test
    void oldHighlightsCountForTheMajorityColour() {
        List<MoonAnnotationRecord> records = List.of(highlight(1, "A", STALE, NATIVE_COLOR), highlight(1, "A", STALE, NATIVE_COLOR),
                highlight(2, "B", RECENT, GRIMMORY_COLOR));
        assertThat(infer(records)).isEqualTo(new Result(MoonRenderMode.DEFAULT, false));
    }

    @Test
    void aHighlightIsComparedInItsOwnSplitChunk() {
        MoonRenderModeInference.ChunkText chunks = (chapter, split, mode) ->
                Optional.of(mode.trimBlankSpace() == (split == 0) ? "text" : "else");
        MoonAnnotationRecord second = new MoonAnnotationRecord("1", "b.epub", "/b.epub", "/b.epub", 1, 1, 0, 4, 0,
                RECENT.toEpochMilli(), "", "", "text", "0", "0", "0");
        assertThat(MoonRenderModeInference.infer(List.of(second), chunks, NOW)).isEqualTo(new Result(NO_TRIM, true));
        assertThat(MoonRenderModeInference.infer(List.of(at(0, 4, "text")), chunks, NOW)).isEqualTo(new Result(TRIM, true));
    }

    @Test
    void anEvenColourSplitLeavesEveryHighlightIn() {
        List<MoonAnnotationRecord> records = List.of(highlight(1, "A", OLDER_BUT_FRESH, 111), highlight(2, "B", RECENT, 222));
        assertThat(infer(records)).isEqualTo(new Result(TRIM, true));
    }

    @Test
    void noUsableHighlightsGiveTheUncalibratedDefault() {
        assertThat(infer(List.of())).isEqualTo(new Result(MoonRenderMode.DEFAULT, false));
    }

    @Test
    void staleHighlightsAreNotTrustedEvenThoughTheyMatch() {
        assertThat(infer(List.of(highlight(1, "A", STALE, 0)))).isEqualTo(new Result(MoonRenderMode.DEFAULT, false));
    }

    @Test
    void bookmarksAndDeletedRecordsAreNoEvidence() {
        MoonAnnotationRecord bookmark = new MoonAnnotationRecord("1", "b.epub", "/b.epub", "/b.epub", 1, 0, 0, 1, 0,
                RECENT.toEpochMilli(), "Bookmark", "", "A", "0", "0", "0");
        MoonAnnotationRecord deleted = new MoonAnnotationRecord("0", "0", "0", "0", 1, 0, 0, 1, 0,
                RECENT.toEpochMilli(), "", "", "A", "0", "0", MoonAnnotationRecord.DELETED_MARKER);
        assertThat(infer(List.of(bookmark))).isEqualTo(new Result(MoonRenderMode.DEFAULT, false));
        assertThat(infer(List.of(deleted))).isEqualTo(new Result(MoonRenderMode.DEFAULT, false));
    }

    @Test
    void aChunkThatFailsToRenderIsSkipped() {
        MoonRenderModeInference.ChunkText failing = (chapter, split, mode) -> {
            if (chapter == 2) {
                throw new IllegalArgumentException("broken chapter");
            }
            return FAKE.text(chapter, split, mode);
        };
        List<MoonAnnotationRecord> records = List.of(highlight(2, "B", RECENT, 0), highlight(1, "A", OLDER_BUT_FRESH, 0));
        assertThat(MoonRenderModeInference.infer(records, failing, NOW)).isEqualTo(new Result(NO_TRIM, true));
    }

    @Test
    void aHighlightIsComparedAcrossItsLineBreaks() {
        MoonRenderModeInference.ChunkText twoLines = (chapter, split, mode) -> Optional.of(
                mode.trimBlankSpace() ? "one\ntwo" : "one\n\ntwo");
        MoonAnnotationRecord record = new MoonAnnotationRecord("1", "b.epub", "/b.epub", "/b.epub", 1, 0, 0, 7, 0,
                RECENT.toEpochMilli(), "", "", "one<BR>two", "0", "0", "0");
        assertThat(MoonRenderModeInference.infer(List.of(record), twoLines, NOW)).isEqualTo(new Result(TRIM, true));
    }

    @Test
    void aHighlightIsComparedAtItsOffset() {
        MoonRenderModeInference.ChunkText padded = (chapter, split, mode) -> Optional.of(
                (mode.trimBlankSpace() ? "x".repeat(9) : "x".repeat(10)) + "text" + "y".repeat(5));
        assertThat(MoonRenderModeInference.infer(List.of(at(10, 4, "text")), padded, NOW)).isEqualTo(new Result(NO_TRIM, true));
        assertThat(MoonRenderModeInference.infer(List.of(at(9, 4, "text")), padded, NOW)).isEqualTo(new Result(TRIM, true));
    }

    @Test
    void freshHighlightsThatMatchNoModeGiveTheUncalibratedDefault() {
        assertThat(infer(List.of(highlight(1, "nope", RECENT, 0), highlight(2, "nope", OLDER_BUT_FRESH, 0))))
                .isEqualTo(new Result(MoonRenderMode.DEFAULT, false));
    }

    @Test
    void aDamagedHighlightIsSkipped() {
        MoonAnnotationRecord good = highlight(1, "A", OLDER_BUT_FRESH, 0);
        for (MoonAnnotationRecord damaged : List.of(at(-1, 1, "A"), at(Long.MIN_VALUE, 1, "A"), at(Long.MAX_VALUE, 1, "A"),
                at(1, Integer.MAX_VALUE, "A"), at(0, Integer.MIN_VALUE, "A"))) {
            assertThat(infer(List.of(damaged, good))).as(damaged.toString()).isEqualTo(new Result(NO_TRIM, true));
        }
    }

    /** The text of a real chapter: Moon+'s first one here holds two spine files, and the highlight is in the second. */
    @Test
    void aHighlightIsComparedWithTheAssembledChapter(@TempDir Path dir) {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("a.xhtml", "<html><body><p>A text</p></body></html>");
        files.put("b.xhtml", "<html><body><p>B text</p><p>more</p></body></html>");
        files.put("c.xhtml", "<html><body><p>C text</p></body></html>");
        EpubPackage epub = EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(true, files.keySet().toArray(String[]::new)),
                TestEpubs.ncx(TestEpubs.navPoint("1", "A", "a.xhtml") + TestEpubs.navPoint("2", "C", "c.xhtml")), files));
        MoonChapterAssembly assembly = MoonChapterAssembly.of(epub);
        MoonRenderModeInference.ChunkText book = (chapter, split, mode) -> assembly.chapter(chapter)
                .map(html -> MoonChapterText.of(html, epub, mode))
                .filter(text -> split < text.chunkCount())
                .map(text -> text.rendered(split).text());

        MoonAnnotationRecord trimmed = at(0, "A text\n".length(), "B text\nmore".length(), "B text<BR>more");
        assertThat(MoonRenderModeInference.infer(List.of(trimmed), book, NOW)).isEqualTo(new Result(TRIM, true));
        MoonAnnotationRecord untrimmed = at(0, "A text\n\n".length(), "B text\n\nmore".length(), "B text<BR><BR>more");
        assertThat(MoonRenderModeInference.infer(List.of(untrimmed), book, NOW)).isEqualTo(new Result(NO_TRIM, true));
    }

    private static MoonAnnotationRecord at(long offset, int length, String text) {
        return at(1, offset, length, text);
    }

    private static MoonAnnotationRecord at(int chapter, long offset, int length, String text) {
        return new MoonAnnotationRecord("1", "b.epub", "/b.epub", "/b.epub", chapter, 0, offset, length, 0,
                RECENT.toEpochMilli(), "", "", text, "0", "0", "0");
    }

    private static Result infer(List<MoonAnnotationRecord> records) {
        return MoonRenderModeInference.infer(records, FAKE, NOW);
    }

    private static MoonAnnotationRecord highlight(int chapter, String text, Instant created, int color) {
        return new MoonAnnotationRecord("1", "book.epub", "/sdcard/book.epub", "/sdcard/book.epub", chapter, 0, 0, 1,
                color, created.toEpochMilli(), "", "", text, "0", "0", "0");
    }
}
