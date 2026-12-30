package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPassage;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderSelection;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.Failure;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.Found;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.FoundInMoon;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Highlights in small books. The first cases are readsync's {@code test_moon_grimmory_grimmory_write_interop.py}; what that tests
 * besides (pairs of other apps, a Node bridge that fails) isn't there in Grimmory.
 */
class MoonHighlightFinderTest {

    @TempDir
    Path dir;

    private static String page(String body) {
        return "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title></head><body>" + body + "</body></html>";
    }

    private MoonCfiConverter converter(Map<String, String> files) {
        return new MoonCfiConverter(EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(false, files.keySet().toArray(String[]::new)), null, files)),
                MoonRenderMode.DEFAULT);
    }

    private MoonHighlightFinder book(String body) {
        return new MoonHighlightFinder(converter(Map.of("one.xhtml", page(body))));
    }

    /** As Moon+ writes it: a line break is {@code <BR>}. */
    private static MoonAnnotationRecord highlight(int chapter, int split, long offset, int length, String text) {
        return MoonAnnotationFile.parseText(String.join("\n", "1000", "indent:true", "trim:true", "#", "1", "Book", "/a.epub", "/a.epub",
                "" + chapter, "" + split, "" + offset, "" + length, "1996532479", "1700000000000", "", "", text, "0", "0", "0", "")).records().getFirst();
    }

    private static MoonAnnotationRecord highlight(long offset, String text) {
        return highlight(0, 0, offset, text.replace("<BR>", "\n").length(), text);
    }

    private static String cfi(Found found) {
        assertThat(found.failure()).isNull();
        assertThat(found.place().exact()).isTrue();
        return found.place().cfi();
    }

    // ---- test_moon_grimmory_grimmory_write_interop.py ----

    @Test
    void enrichesRecordWithResolvedGrimmoryCfi() {
        assertThat(cfi(book("<p>Hello world.</p>").find(highlight(6, "world")))).isEqualTo("epubcfi(/6/2!/4/2,/1:6,/1:11)");
    }

    @Test
    void addsChunkRawstartForNonFirstChunk() {
        String filler = "<p>" + "lorem ipsum ".repeat(50) + "</p>";
        MoonCfiConverter converter = converter(Map.of("one.xhtml", page(filler.repeat(250) + "<p>The needle in it.</p>")));
        String shown = converter.textInMoon(0, 1).orElseThrow();
        int offset = shown.indexOf("needle");

        Found found = new MoonHighlightFinder(converter).find(highlight(0, 1, offset, 6, "needle"));

        assertThat(cfi(found)).isEqualTo("epubcfi(/6/2!/4/502,/1:4,/1:10)");
        assertThat(converter.textOf(found.place())).isEqualTo("needle");
    }

    /** readsync's record without coordinates: Moon+'s always have some, but they can be of a chapter that the book doesn't have. */
    @Test
    void dropsRecordWithoutAChapter() {
        assertThat(book("<p>Hello world.</p>").find(highlight(7, 0, 6, 5, "world"))).isEqualTo(new Found(null, Failure.NO_PLACE));
    }

    @Test
    void dropsRecordWhenNoChunkMatchesSubIndex() {
        assertThat(book("<p>Hello world.</p>").find(highlight(0, 99, 6, 5, "world"))).isEqualTo(new Found(null, Failure.NO_PLACE));
        assertThat(book("<p>Hello world.</p>").find(highlight(0, -1, 6, 5, "world"))).isEqualTo(new Found(null, Failure.NO_PLACE));
    }

    // ---- Not in readsync ----

    /** Its CFIs end in the blank after the paragraph, the reader's own don't, and Grimmory compares them as texts. */
    @Test
    void endsWhereTheReaderEndsASelection() {
        MoonHighlightFinder book = book("<p>Hello world.</p>\n<p>And more.</p>");
        assertThat(cfi(book.find(highlight(6, "world.")))).isEqualTo("epubcfi(/6/2!/4/2,/1:6,/1:12)");
    }

    @Test
    void goesOverParagraphsAndElements() {
        MoonHighlightFinder book = book("<p>One <i>two</i>.</p>\n<p>Three four.</p>");
        assertThat(cfi(book.find(highlight(4, "two.<BR>Three")))).isEqualTo("epubcfi(/6/2!/4,/2/2/1:0,/4/1:5)");
    }

    /** Dragging the end of a selection further than the text takes in Moon+'s line break. */
    @Test
    void leavesOutLineBreaksOfMoonsAtItsEnds() {
        MoonHighlightFinder book = book("<p>One.</p><p>Two.</p><p>Three.</p>");
        assertThat(cfi(book.find(highlight(4, "<BR>Two.<BR>")))).isEqualTo("epubcfi(/6/2!/4/4,/1:0,/1:4)");
    }

    @Test
    void aHighlightOfNothingInTheBookHasNoPlace() {
        assertThat(book("<p>One.</p><p>Two.</p>").find(highlight(4, "<BR>")).failure()).isEqualTo(Failure.NO_PLACE);
    }

    /** As when Moon+ showed the book without trimming its blanks then, or readsync wrote it a few characters off. */
    @Test
    void goesByItsTextWhereTheBookHasAnotherOne() {
        MoonHighlightFinder book = book("<p>Hello world, hello.</p>");
        assertThat(cfi(book.find(highlight(2, "world")))).isEqualTo("epubcfi(/6/2!/4/2,/1:6,/1:11)");
        assertThat(cfi(book.find(highlight(5000, "world")))).isEqualTo("epubcfi(/6/2!/4/2,/1:6,/1:11)");
        assertThat(cfi(book.find(highlight(0, 0, 6, 0, "world")))).isEqualTo("epubcfi(/6/2!/4/2,/1:6,/1:11)");
    }

    /** Those that an older Moon+ made have other offsets, and other blanks and line breaks between paragraphs [device: made in 2015]. */
    @Test
    void goesByItsTextWithoutItsBlanks() {
        MoonHighlightFinder book = book("<p>Before.</p><p>One <i>two</i>.</p><p>Three four.</p><p>After.</p>");
        assertThat(cfi(book.find(highlight(0, "<BR>One  two.<BR><BR> Three four.")))).isEqualTo("epubcfi(/6/2!/4,/4/1:0,/6/1:11)");
        assertThat(book("<p>a b</p><p>ab</p>").find(highlight(1, "a<BR>b")).failure()).as("twice").isEqualTo(Failure.OTHER_TEXT);
    }

    @Test
    void doesNotGuessWhichOfSeveralTextsIsMeant() {
        assertThat(book("<p>so and so and so</p>").find(highlight(4, "so")).failure()).isEqualTo(Failure.OTHER_TEXT);
        assertThat(book("<p>Another edition.</p>").find(highlight(4, "world")).failure()).isEqualTo(Failure.OTHER_TEXT);
        assertThat(book("<p>Another edition.</p>").find(highlight(-4, "world")).failure()).isEqualTo(Failure.OTHER_TEXT);
    }

    /** Moon+ puts files that no chapter starts in into the one before. A CFI is in one file. */
    @Test
    void aHighlightOverTwoFilesHasNoPlace() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("one.xhtml", page("<p>One.</p>"));
        files.put("two.xhtml", page("<p>Two.</p>"));
        files.put("three.xhtml", page("<p>Three.</p>"));
        MoonCfiConverter converter = new MoonCfiConverter(EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(true, "one.xhtml", "two.xhtml", "three.xhtml"),
                TestEpubs.ncx(TestEpubs.navPoint("1", "One", "one.xhtml") + TestEpubs.navPoint("2", "Three", "three.xhtml")), files)), MoonRenderMode.DEFAULT);
        String shown = converter.textInMoon(0, 0).orElseThrow();
        assertThat(shown).contains("One.").contains("Two.");
        String over = shown.substring(shown.indexOf("One."), shown.indexOf("Two.") + 4);

        assertThat(new MoonHighlightFinder(converter).find(highlight(shown.indexOf("One."), over.replace("\n", "<BR>"))).failure()).isEqualTo(Failure.NO_PLACE);
        assertThat(cfi(new MoonHighlightFinder(converter).find(highlight(shown.indexOf("Two."), "Two.")))).startsWith("epubcfi(/6/4!");
    }

    @Test
    void aBookThatIsGoneByTheTimeItIsReadHasNoPlaces() throws Exception {
        MoonHighlightFinder book = book("<p>Hello world.</p>");
        Files.delete(dir.resolve("book.epub"));

        assertThat(book.find(highlight(6, "world")).failure()).isEqualTo(Failure.NO_PLACE);
        assertThat(book.find("epubcfi(/6/2!/4/2,/1:6,/1:11)", "world")).isEmpty();
    }

    // ---- Grimmory's ----

    @Test
    void grimmorysAreWhereTheirCfisSay() {
        MoonHighlightFinder book = book("<p>so and so</p>");
        assertThat(book.find("epubcfi(/6/2!/4/2,/1:7,/1:9)", "so")).contains(new ReaderSelection("epubcfi(/6/2!/4/2,/1:7,/1:9)", 0, 7, 9, true));
    }

    /** readsync counted some CFIs in another tree than the reader's, and wrote the texts with Moon+'s line breaks. */
    @Test
    void grimmorysAreWhereTheirTextIsWhenTheirCfiLeadsToAnotherOne() {
        MoonHighlightFinder book = book("<p>First.</p><p>One needle.</p><p>Here.</p>");
        assertThat(book.find("epubcfi(/6/2!/4/2,/1:0,/1:5)", "needle.<BR>Here")).map(place -> List.of(place.start(), place.end())).contains(List.of(10, 21));
        assertThat(book.find("epubcfi(/6/2!/4/98,/1:0,/1:5)", "needle")).map(ReaderSelection::start).contains(10);
        assertThat(book.find("epubcfi(/6/2!/4/98,/1:0,/1:5)", "e")).isEmpty();
        assertThat(book.find("epubcfi(/6/2!/4/2,/1:0,/1:5)", "e")).map(ReaderSelection::start).contains(0);
        assertThat(book.find("epubcfi(/6/98!/4/2,/1:0,/1:5)", "needle")).isEmpty();
        assertThat(book.find("no CFI", "needle")).isEmpty();
    }

    // ---- To Moon+: test_moon_grimmory_annotations_interop.py ----

    @Test
    void enrichesRecordWithMoonNativeCoordinates() {
        MoonHighlightFinder book = book("<p>First.</p><p>Hello world.</p>");
        assertThat(book.findInMoon("epubcfi(/6/2!/4/4,/1:6,/1:11)", "world")).isEqualTo(new FoundInMoon(new MoonPassage(0, 0, 13, "world", true), null));
    }

    @Test
    void dropsRecordWithNoCfi() {
        assertThat(book("<p>Hello world.</p>").findInMoon("", "world")).isEqualTo(new FoundInMoon(null, Failure.NO_PLACE));
    }

    /** Unless the text is in the file once: readsync's own CFIs can lead elsewhere. */
    @Test
    void dropsRecordWhenCfiResolvesToAPointNotARange() {
        assertThat(book("<p>so and so</p>").findInMoon("epubcfi(/6/2!/4/2/1:0)", "so")).isEqualTo(new FoundInMoon(null, Failure.NO_PLACE));
        assertThat(book("<p>Hello world.</p>").findInMoon("epubcfi(/6/2!/4/2/1:0)", "world").passage()).isEqualTo(new MoonPassage(0, 0, 6, "world", true));
    }

    @Test
    void dropsRecordSpanningTwoSplitChunks() {
        String filler = "<p>" + "lorem ipsum ".repeat(50) + "</p>";
        MoonCfiConverter converter = converter(Map.of("one.xhtml", page(filler.repeat(250))));
        int cut = 1 + (int) converter.textInMoon(0, 0).orElseThrow().lines().filter(line -> line.startsWith("lorem")).count();
        String last = "/4/" + 2 * (cut - 1);
        String next = "/4/" + 2 * cut;
        MoonHighlightFinder book = new MoonHighlightFinder(converter);

        FoundInMoon inSecond = book.findInMoon("epubcfi(/6/2!" + next + ",/1:0,/1:11)", "lorem ipsum");
        assertThat(inSecond.passage()).extracting(MoonPassage::split, MoonPassage::text).containsExactly(1, "lorem ipsum");
        assertThat(book.findInMoon("epubcfi(/6/2!/4," + last.substring(2) + "/1:588," + next.substring(2) + "/1:11)", "lorem ipsum lorem ipsum"))
                .isEqualTo(new FoundInMoon(null, Failure.NO_PLACE));
    }

    // ---- Not in readsync ----

    /** Without the blanks at the ends of a selection, and with Moon+'s line break within. */
    @Test
    void hasMoonsOwnTextBetweenTheVisibleEnds() {
        MoonHighlightFinder book = book("<p>One two.</p>\n<p>Three four.</p>\n");
        assertThat(book.findInMoon("epubcfi(/6/2!/4,/2/1:3,/4/1:6)", " two.\n\nThree ").passage()).isEqualTo(new MoonPassage(0, 0, 4, "two.\nThree", true));
    }

    /** The line that Moon+ draws there isn't in the book. */
    @Test
    void goesOverAnHr() {
        MoonHighlightFinder book = book("<p>One two.</p><hr/><p>Three four.</p>");
        String shown = "two.\n\u2500\u2500\u2500\nThree";
        assertThat(book.findInMoon("epubcfi(/6/2!/4,/2/1:4,/6/1:5)", "two.Three")).isEqualTo(new FoundInMoon(new MoonPassage(0, 0, 4, shown, true), null));
        assertThat(cfi(book.find(highlight(4, shown.replace("\n", "<BR>"))))).isEqualTo("epubcfi(/6/2!/4,/2/1:4,/6/1:5)");
        assertThat(cfi(book.find(highlight(5000, shown.replace("\n", "<BR>"))))).as("by its text").isEqualTo("epubcfi(/6/2!/4,/2/1:4,/6/1:5)");
    }

    /** The browser moves it in front of the table, so it isn't in what someone selects there. The line isn't in either, but only Moon+ has it. */
    @Test
    void textThatMoonShowsInAnotherPlaceIsNotOnlyMoons() {
        String table = "<p>Before.</p><table><tr><td>cell</td></tr>LOOSE</table>%s<p>After.<br></p>";
        assertThat(book(table.formatted("")).findInMoon("epubcfi(/6/2!/4,/4/2/2/2/1:0,/6/1:5)", "cellAfter").failure()).isEqualTo(Failure.OTHER_TEXT);
        assertThat(book(table.replace("LOOSE", "").formatted("<hr>")).findInMoon("epubcfi(/6/2!/4,/4/2/2/2/1:0,/8/1:5)", "cellAfter").passage()).isNotNull();
    }

    /** The first two chapters have a part of it each, and the third one all of the file. */
    @Test
    void goesOverTwoChaptersWhereAnotherHasBoth() {
        MoonHighlightFinder book = new MoonHighlightFinder(new MoonCfiConverter(EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(true, "a.xhtml"),
                TestEpubs.ncx(TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "a.xhtml#two") + TestEpubs.navPoint("3", "All", "a.xhtml")),
                Map.of("a.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title></head><body><p>One two.</p><h2 id=\"two\">Three four.</h2></body></html>"))),
                MoonRenderMode.DEFAULT));
        MoonPassage found = book.findInMoon("epubcfi(/6/2!/4,/2/1:4,/4/1:5)", "two.Three").passage();
        assertThat(found).isNotNull();
        assertThat(found.chapter()).isEqualTo(2);
        assertThat(found.text()).startsWith("two.").endsWith("Three");
    }

    /**
     * As the stars that stand for a picture between two scenes in some books. Neither app shows them, but the reader has them in the text of what
     * someone selects.
     */
    @Test
    void goesOverTextThatIsHidden() {
        MoonHighlightFinder book = book("<p>One two.</p><p style=\"display:none\">* * *</p><p>Three four.</p>");
        assertThat(book.findInMoon("epubcfi(/6/2!/4,/2/1:4,/6/1:5)", "two.* * *Three")).isEqualTo(new FoundInMoon(new MoonPassage(0, 0, 4, "two.\nThree", true), null));
        assertThat(book.findInMoon("epubcfi(/6/2!/4,/2/1:4,/6/1:5)", "two.\nThree").passage()).as("made on the phone").isEqualTo(new MoonPassage(0, 0, 4, "two.\nThree", true));
        assertThat(book.findInMoon("epubcfi(/6/2!/4,/2/1:4,/6/1:5)", "two.\nThrow").failure()).isEqualTo(Failure.OTHER_TEXT);
        assertThat(book.findInMoon("epubcfi(/6/2!/4,/2/1:4,/4/1:3)", "two.* *").failure()).as("ends in it").isEqualTo(Failure.OTHER_TEXT);
        assertThat(book.findInMoon("epubcfi(/6/2!/4,/4/1:2,/6/1:5)", "* *Three").failure()).as("starts in it").isEqualTo(Failure.OTHER_TEXT);
    }

    /** Such as a drawing in a book on programming has them. */
    @Test
    void keepsTheLinesThatAreInTheBook() {
        MoonHighlightFinder book = book("<p>One \u250C\u2500\u2500 two \u2500\u2500\u2500 three</p>");
        assertThat(book.findInMoon("epubcfi(/6/2!/4/2,/1:4,/1:7)", "\u250C\u2500\u2500").passage()).isEqualTo(new MoonPassage(0, 0, 4, "\u250C\u2500\u2500", true));
        assertThat(book.findInMoon("epubcfi(/6/2!/4/2,/1:12,/1:15)", "\u2500\u2500\u2500").passage()).isEqualTo(new MoonPassage(0, 0, 12, "\u2500\u2500\u2500", true));
        // Not the blanks at its place, but where it is.
        assertThat(cfi(book("<pre>One      two \u2500\u2500\u2500 three</pre>").find(highlight(5, "\u2500\u2500\u2500")))).isEqualTo("epubcfi(/6/2!/4/2,/1:13,/1:16)");
    }

    /** After a print page number, which a setting can turn off. */
    @Test
    void isNotCertainOfAShortTextThatCanBeThereByChance() {
        MoonHighlightFinder book = book("<p>One.</p><p><a id=\"page6\"></a>The word and the other word</p>");
        String before = "One.\n\nPage 6 \n";
        assertThat(book.find(highlight((before + "The ").length(), "word")).place().exact()).isFalse();
        assertThat(book.find(highlight((before + "The word and the ").length(), "other word")).place().exact()).isTrue();
    }

    /** Moon+ takes a drop cap back when another float comes in its line, and then has its letter twice ({@code removeFloatInSameLine}). */
    @Test
    void goesOverALetterThatMoonHasTwice() {
        MoonHighlightFinder book = book("<p>One two.</p><p><span style=\"float:left\">T</span><span style=\"float:left\">h</span>ree four.</p>");
        assertThat(book.findInMoon("epubcfi(/6/2!/4,/2/1:4,/4/3:3)", "two.Three")).isEqualTo(new FoundInMoon(new MoonPassage(0, 0, 4, "two.\nTThree", true), null));
        MoonHighlightFinder spaced = book("<p>One two.</p><p><span style=\"float:left\">I </span><span style=\"float:left\">W</span>e four.</p>");
        FoundInMoon found = spaced.findInMoon("epubcfi(/6/2!/4,/2/1:4,/4/3:1)", "two.I We");
        assertThat(found.failure()).isNull();
        assertThat(found.passage().text()).startsWith("two.\nI").contains("I I").endsWith("We");
    }

    /** The print page number, and what is written in the file without being shown by the reader. */
    @Test
    void goesOverWhatOnlyMoonShows() {
        assertThat(book("<p>One two.</p><div><a id=\"page6\"></a></div><p>Three four.</p>").findInMoon("epubcfi(/6/2!/4,/2/1:4,/6/1:5)", "two.Three"))
                .isEqualTo(new FoundInMoon(new MoonPassage(0, 0, 4, "two.\n\nPage 6 \nThree", false), null));
        assertThat(book("<p>One two.</p><script>var x = 1;</script><p>Three four.</p>").findInMoon("epubcfi(/6/2!/4,/2/1:4,/6/1:5)", "two.Three"))
                .extracting(FoundInMoon::failure).isNull();
    }

    @Test
    void isOnlyWhereMoonShowsTheSameText() {
        assertThat(book("<p>Hello world.</p>").findInMoon("epubcfi(/6/2!/4/2,/1:6,/1:11)", "another")).isEqualTo(new FoundInMoon(null, Failure.OTHER_TEXT));
        // Moon+ hides it, at the end of the chapter and before other text.
        assertThat(book("<p>Shown</p><p style=\"display:none\">hidden</p>").findInMoon("epubcfi(/6/2!/4,/2/1:0,/4/1:6)", "Shownhidden"))
                .isEqualTo(new FoundInMoon(null, Failure.OTHER_TEXT));
        assertThat(book("<p style=\"display:none\">hidden</p><p>Shown</p>").findInMoon("epubcfi(/6/2!/4/2,/1:0,/1:6)", "hidden"))
                .isEqualTo(new FoundInMoon(null, Failure.OTHER_TEXT));
    }

    @Test
    void passagesOverlapWhenTheyShareACharacter() {
        ReaderSelection passage = new ReaderSelection("", 1, 5, 9, true);
        assertThat(passage.overlaps(new ReaderSelection("", 1, 8, 20, true))).isTrue();
        assertThat(passage.overlaps(new ReaderSelection("", 1, 9, 20, true))).isFalse();
        assertThat(passage.overlaps(new ReaderSelection("", 2, 5, 9, true))).isFalse();
    }

    @Test
    void aBookWithoutPlacesHasNoneOnEitherSide() {
        MoonHighlightFinder book = new MoonHighlightFinder(MoonCfiConverter.withoutPlaces());
        assertThat(book.find(highlight(0, "One.")).failure()).isEqualTo(Failure.NO_PLACE);
        assertThat(book.findInMoon("epubcfi(/6/2!/4/2,/1:0,/1:4)", "One.").failure()).isEqualTo(Failure.NO_PLACE);
    }
}
