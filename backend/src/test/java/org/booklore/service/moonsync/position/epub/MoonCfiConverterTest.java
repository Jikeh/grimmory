package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonRange;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.booklore.service.moonsync.position.epub.MoonPlaceTrace.Excerpt;
import org.booklore.service.moonsync.position.epub.MoonPlaceTrace.Failure;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * Moon+ positions ↔ the reader's CFIs on small books. Ports the CFI cases of readsync's
 * {@code test_grimmory_epub_cfi.py}, {@code test_moon_grimmory_progress_interop.py},
 * {@code test_moon_grimmory_grimmory_write_interop.py} and {@code test_grimmory_moon_forward_resolution_fixture.py};
 * what those test besides (the HTTP calls, PDF pages, device ids, the percent) isn't this library's. Nor are highlight
 * records: which ones readsync converts or drops, there and in {@code test_moon_grimmory_annotations_interop.py}.
 */
class MoonCfiConverterTest {

    @TempDir
    Path dir;

    private static String page(String body) {
        return "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title></head><body>" + body + "</body></html>";
    }

    private MoonCfiConverter book(Map<String, String> files) {
        return new MoonCfiConverter(EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(false, files.keySet().toArray(String[]::new)),
                null, files)), MoonRenderMode.DEFAULT);
    }

    private MoonCfiConverter book(Map<String, String> files, String navPoints) {
        return new MoonCfiConverter(EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(true, files.keySet().toArray(String[]::new)),
                TestEpubs.ncx(navPoints), files)), MoonRenderMode.DEFAULT);
    }

    private MoonCfiConverter helloWorld() {
        return book(Map.of("text/chapter1.xhtml", page("<p>Hello world.</p>")));
    }

    private static MoonRange at(int chapter, int split, int offset) {
        MoonPoint point = new MoonPoint(chapter, split, offset, true);
        return new MoonRange(point, point);
    }

    // ---- test_grimmory_epub_cfi.py ----

    @Test
    void aPositionBecomesACfiAndThePathOfItsFileInTheZip() {
        assertThat(helloWorld().toCfi(0, 0, 6)).contains(new ReaderPosition("epubcfi(/6/2!/4/2/1:6)", "OEBPS/text/chapter1.xhtml", true));
        assertThat(helloWorld().toMoon("epubcfi(/6/2!/4/2/1:6)")).contains(at(0, 0, 6));
    }

    @Test
    void aChunkOrChapterTheBookDoesNotHaveIsUnresolvable() {
        assertThat(helloWorld().toCfi(0, 1, 6)).isEmpty();
        assertThat(helloWorld().toCfi(1, 0, 6)).isEmpty();
        assertThat(helloWorld().toCfi(-1, 0, 6)).isEmpty();
        assertThat(helloWorld().toCfi(0, -1, 6)).isEmpty();
        assertThat(helloWorld().toCfi(0, 0, -1)).isEmpty();
    }

    /** In readsync, a book that can't be downloaded; here, a file its zip doesn't have. */
    @Test
    void aFileThatCannotBeReadIsUnresolvable() {
        EpubPackage epub = EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(false, "a.xhtml", "gone.xhtml"), null,
                Map.of("a.xhtml", page("<p>one</p>"))));
        MoonCfiConverter converter = new MoonCfiConverter(epub, MoonRenderMode.DEFAULT);
        assertThat(converter.toCfi(1, 0, 0)).isEmpty();
        assertThat(converter.toMoon("epubcfi(/6/4!/4/2/1:0)")).isEmpty();
    }

    @Test
    void aBookWithAMissingFrontPageOrFirstChapterIsUnresolvable() {
        Map<String, String> files = Map.of("one.xhtml", page("<p>one</p>"), "two.xhtml", page("<p>two</p>"));
        String navPoints = TestEpubs.navPoint("1", "One", "one.xhtml") + TestEpubs.navPoint("2", "Two", "two.xhtml");
        MoonCfiConverter noCover = new MoonCfiConverter(EpubPackage.read(TestEpubs.epub(dir,
                TestEpubs.opf(true, "cover.xhtml", "one.xhtml", "two.xhtml"), TestEpubs.ncx(navPoints), files)), MoonRenderMode.DEFAULT);
        assertThat(noCover.toCfi(1, 0, 0)).isEmpty();
        assertThat(noCover.toMoon("epubcfi(/6/4!/4/2/1:0)")).isEmpty();
        MoonCfiConverter noFirst = new MoonCfiConverter(EpubPackage.read(TestEpubs.epub(dir,
                TestEpubs.opf(true, "gone.xhtml", "two.xhtml"),
                TestEpubs.ncx(TestEpubs.navPoint("1", "One", "gone.xhtml#x") + TestEpubs.navPoint("2", "Two", "two.xhtml")), files)),
                MoonRenderMode.DEFAULT);
        assertThat(noFirst.toCfi(1, 0, 0)).isEmpty();
        assertThat(noFirst.toMoon("epubcfi(/6/4!/4/2/1:0)")).isEmpty();
    }

    @Test
    void aBookThatIsGoneByTheTimeItIsReadIsUnresolvable() throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("one.xhtml", longPage());
        files.put("more.xhtml", longPage());
        files.put("two.xhtml", page("<p>two</p>"));
        MoonCfiConverter converter = book(files, TestEpubs.navPoint("1", "One", "one.xhtml") + TestEpubs.navPoint("2", "Two", "two.xhtml"));
        assertThat(converter.toCfi(0, 0, 0)).isPresent();
        Files.delete(dir.resolve("book.epub"));
        assertThat(converter.toCfi(0, 3, 0)).isEmpty();
        assertThat(converter.toMoon("epubcfi(/6/6!/4/2/1:0)")).isEmpty();
    }

    /** As the reader does: an href is a URL, so a space in it is encoded. */
    @Test
    void anEncodedOrDottedHrefIsFound() {
        EpubPackage epub = EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(false, "ch%201.xhtml", "../OEBPS/./b.xhtml", "50%25.xhtml"), null,
                Map.of("ch 1.xhtml", page("<p>one</p>"), "b.xhtml", page("<p>two</p>"), "50%25.xhtml", page("<p>as written</p>"))));
        MoonCfiConverter converter = new MoonCfiConverter(epub, MoonRenderMode.DEFAULT);
        assertThat(converter.toCfi(0, 0, 1)).contains(new ReaderPosition("epubcfi(/6/2!/4/2/1:1)", "OEBPS/ch 1.xhtml", true));
        assertThat(converter.toMoon("epubcfi(/6/2!/4/2/1:1)")).contains(at(0, 0, 1));
        assertThat(converter.toCfi(1, 0, 1)).contains(new ReaderPosition("epubcfi(/6/4!/4/2/1:1)", "OEBPS/b.xhtml", true));
        assertThat(converter.toCfi(2, 0, 1)).contains(new ReaderPosition("epubcfi(/6/6!/4/2/1:1)", "OEBPS/50%25.xhtml", true));
    }

    /**
     * The contents name a later place first, so its chapter is cut at an id that belongs to no chapter
     * ({@code getIdPTagInHtml}). As a MOBI book, since the numbers of such an EPUB aren't readsync's.
     */
    @Test
    void aPlaceWhereAnotherChapterEndsBelongsToTheChapterThatHasItsText() {
        Map<String, String> files = Map.of("a.xhtml", page("<p id=\"top\">Top.</p><p id=\"b1\">First.</p><p id=\"b2\">Second.</p>"));
        MoonCfiConverter converter = new MoonCfiConverter(TestEpubs.mobi(TestEpubs.epub(dir, TestEpubs.opf(true, "a.xhtml"),
                TestEpubs.ncx(TestEpubs.navPoint("1", "One", "a.xhtml#b1") + TestEpubs.navPoint("2", "Two", "a.xhtml#top")), files)),
                MoonRenderMode.DEFAULT);
        assertThat(converter.toMoon("epubcfi(/6/2!/4/4/1:0)")).as("both have it").contains(at(0, 0, 0));
        assertThat(converter.toMoon("epubcfi(/6/2!/4/6/1:0)")).contains(at(1, 0, "Top.\nFirst.\n".length()));
    }

    /** Adapted, as in {@link MoonChapterTextTest}: Moon+ renders the chapter on its own, so its offset 5 is the file's 19. */
    @Test
    void aMergedChaptersOffsetCountsFromItsOwnStart() {
        MoonCfiConverter converter = book(Map.of("text/chapter1.xhtml",
                        page("<p>Part one text.</p><h2 id=\"part2\">Part two</h2><p>Part two text.</p>")),
                TestEpubs.navPoint("1", "One", "text/chapter1.xhtml") + TestEpubs.navPoint("2", "Two", "text/chapter1.xhtml#part2"));
        ReaderPosition position = converter.toCfi(1, 0, 5).orElseThrow();
        assertThat(position).isEqualTo(new ReaderPosition("epubcfi(/6/2!/4/4[part2]/1:5)", "OEBPS/text/chapter1.xhtml", true));
        assertThat(converter.toMoon(position.cfi())).contains(at(1, 0, 5));
        assertThat(converter.toMoon("epubcfi(/6/2!/4/2/1:5)")).contains(at(0, 0, 5));
        assertThat(converter.toMoon("epubcfi(/6/2!/4/4[part2])")).as("where one ends and the next starts").contains(at(1, 0, 0));
    }

    /**
     * The reader names the first element on a page, which can be an empty paragraph above a heading. Moon+ has that at the end of the chapter before,
     * and would show the last page of it. Found with {@code tools/reader-cfi pages} in a MOBI book.
     */
    @ParameterizedTest
    @ValueSource(strings = {" <a></a> ", "&#8203;", "\u2060 \uFEFF"})
    void aPageThatStartsWithABlankIsWhereItsTextIs(String blank) {
        String body = "<p>Part one text.</p><p>" + blank + "</p><h2 id=\"part2\">Part two</h2><p>Part two text.</p>";
        MoonCfiConverter converter = book(Map.of("a.xhtml", page(body)),
                TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "a.xhtml#part2"));
        assertThat(converter.startInMoon("epubcfi(/6/2!/4,/4,/8/1:4)", MoonCfiConverter.NO_CHAPTER)).contains(new MoonPoint(1, 0, 0, true));
        assertThat(converter.startInMoon("epubcfi(/6/2!/4,/4,/8/1:4)", 0)).as("also while Moon+ is in the chapter before").contains(new MoonPoint(1, 0, 0, true));
        assertThat(converter.startInMoon("epubcfi(/6/2!/4,/2/1:5,/8/1:4)", MoonCfiConverter.NO_CHAPTER)).contains(new MoonPoint(0, 0, 5, true));
    }

    /** Its picture comes before its text. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "<h2 id='part2'><img src='a.png'/></h2><p>Text</p>",
            "<h2 id='part2'> <img src='a.png'/> </h2> <p>Text</p>",
            "<h2 id='part2'><img src='a.png'/></h2> <h2 id='part3'>Part three</h2>"})
    void aPageThatStartsWithABlankBeforeAChapterWithAPictureIsAtThePicture(String partTwo) {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>Part one text.</p><p> </p>" + partTwo)),
                TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "a.xhtml#part2")
                        + (partTwo.contains("part3") ? TestEpubs.navPoint("3", "Three", "a.xhtml#part3") : ""));
        MoonPoint start = converter.startInMoon("epubcfi(/6/2!/4,/4,/8/1:1)", MoonCfiConverter.NO_CHAPTER).orElseThrow();
        assertThat(start.chapter()).isEqualTo(1);
        assertThat(converter.textInMoon(1, 0).orElseThrow().substring(start.offset())).startsWith("\uFFFC");
    }

    /** The reader names the element that the picture is in, and its text starts after the picture. Found with {@code tools/reader-cfi pages}. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "<div><img src='a.png'/></div><p>After.</p>                               | /4 | #After.",
            "<div><a id='x'></a><img src='a.png'/></div><p>After.</p>                 | /4 | #After.",
            "<div><img src='a.png'/></div><div><img src='b.png'/></div><p>After.</p>  | /4 | ##After.",
            "<div><img src='a.png'/></div><div><img src='b.png'/></div><p>After.</p>  | /6 | #After.",
            "<div>In it<img src='a.png'/></div><p>After.</p>                          | /4 | Init#After.",
            "<div> <img src='a.png'/> </div> <div> <img src='b.png'/> </div> <p>After.</p> | /4 | ##After.",
            "<div> <img src='a.png'/> </div> <div> <img src='b.png'/> </div> <p>After.</p> | /6 | #After.",
            "<p>&#8203;</p><div><img src='b.png'/></div><p>After.</p>                 | /4 | #After.",
            "<div><img src='a.png' style='display:none'/></div> <div><img src='b.png'/></div><p>After.</p> | /4 | #After.",
            "<p><img src='a.png'/> <br/>After.</p>                                    | /4/3:0 | After.",
            "<p>In it <br/><img src='a.png'/> <br/>After.</p>                         | /4/1:5 | #After.",
            "<div><img src='a.png'/></div><p>After.</p>                               | /6 | After."})
    void aPageThatStartsWithAPictureIsAtThePicture(String body, String start, String shown) {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>Before.</p>" + body)));
        String end = start.startsWith("/4/") ? "/4/5:3" : "/" + (body.contains("b.png") ? 8 : 6) + "/1:3";
        MoonPoint point = converter.startInMoon("epubcfi(/6/2!/4," + start + "," + end + ")", MoonCfiConverter.NO_CHAPTER).orElseThrow();
        assertThat(converter.textInMoon(0, 0).orElseThrow().substring(point.offset()).replaceAll("[\\s\u00A0]", "").replace('\uFFFC', '#')).isEqualTo(shown);
    }

    /**
     * The blank paragraph that the reader names is of the page after the picture. And Moon+'s text can lack a blank that the reader's has, as the line break at
     * the start of a {@code <pre>}: then there is still the text after it. Found with {@code tools/reader-cfi pages}.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "<div><img src='a.png'/></div><p> </p><p>After.</p>               | /6 | 0 | After.",
            "<div><img src='a.png'/></div><p> </p><h2 id='part2'>Part two</h2> | /6 | 1 | Part two",
            "<pre>\\n After.</pre>                                             | /4 | 0 | After.",
            "<pre>\\n After.</pre>                                             | /4/1:0 | 0 | After."})
    void aPageThatStartsWithABlankIsAtTheTextAfterIt(String body, String start, int chapter, String shown) {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>Before.</p>" + body.replace("\\n", "\n"))),
                TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "a.xhtml" + (chapter == 1 ? "#part2" : "")));
        MoonPoint point = converter.startInMoon("epubcfi(/6/2!/4," + start + "," + (start.startsWith("/4") ? "/4/1:4" : "/8/1:3") + ")", MoonCfiConverter.NO_CHAPTER).orElseThrow();
        assertThat(point.chapter()).isEqualTo(chapter);
        assertThat(converter.textInMoon(chapter, 0).orElseThrow().substring(point.offset()).strip()).isEqualTo(shown);
    }

    /** As a picture that is alone in a section of a MOBI book. Moon+ has it between the texts of the files before and after it, in one chapter or in two. */
    @ParameterizedTest
    @CsvSource({"4, 0, '', e", "6, 1, '', e", "8, 2, '', e", "4, 0, ' ', e", "6, 1, ' ', e", "8, 2, ' ', e", "4, 0, '', f", "6, 1, '', f", "8, 2, ' ', f", "2, -1, '', f"})
    void aPageOfAFileWithoutTextIsAtItsPicture(int file, int picture, String blank, String second) {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("a.xhtml", page(blank + "<div><p>Before.</p></div>" + blank));
        files.put("b.xhtml", page(blank + "<div><img src=\"b.png\"/></div>" + blank));
        files.put("c.xhtml", page(blank + "<div><img src=\"c.png\"/></div>" + blank));
        files.put("d.xhtml", page(blank + "<div><img src=\"d.png\"/></div>" + blank));
        files.put("e.xhtml", page("<p>After.</p>"));
        files.put("f.xhtml", page("<p>The end.</p>"));
        MoonCfiConverter converter = book(files, TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", second + ".xhtml"));
        if (picture < 0) {
            assertThat(converter.startInMoon("epubcfi(/6/2!/4/2,,/2)", MoonCfiConverter.NO_CHAPTER)).map(MoonPoint::offset).contains(0);
            return;
        }
        MoonPoint point = converter.startInMoon("epubcfi(/6/" + file + "!/4/2,,/2)", MoonCfiConverter.NO_CHAPTER).orElseThrow();
        String shown = converter.textInMoon(0, 0).orElseThrow();
        assertThat(point.chapter()).isZero();
        assertThat(shown.charAt(point.offset())).isEqualTo('\uFFFC');
        assertThat(shown.substring(0, point.offset()).chars().filter(c -> c == '\uFFFC')).hasSize(picture);
    }

    /** And the next file starts right after it, with a text or with a picture of its own. */
    @ParameterizedTest
    @CsvSource({"<p>After.</p>, 0", "'<div><img src=\"b.png\"/></div><p>After.</p>', 1"})
    void aPictureAtTheEndOfAFileIsNotWhatTheNextOneStartsWith(String next, int inNext) {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("a.xhtml", page("<p>Before.</p><div><img src=\"a.png\"/></div>"));
        files.put("b.xhtml", page(next));
        files.put("c.xhtml", page("<p>The end.</p>"));
        MoonCfiConverter converter = book(files, TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "c.xhtml"));
        String shown = converter.textInMoon(0, 0).orElseThrow();
        assertThat(converter.startInMoon("epubcfi(/6/2!/4/4,,/2)", MoonCfiConverter.NO_CHAPTER)).map(MoonPoint::offset).contains(shown.indexOf('\uFFFC'));
        assertThat(converter.startInMoon("epubcfi(/6/4!/4,/2,/2/1:3)", MoonCfiConverter.NO_CHAPTER)).map(MoonPoint::offset)
                .contains(inNext == 0 ? shown.indexOf("After.") : shown.lastIndexOf('\uFFFC'));
    }

    /** It isn't looked through any further than this. */
    @ParameterizedTest
    @CsvSource({"10, 1, true", "300, 0, false"})
    void aPageBeforeALotOfHiddenTextIsNotCertain(int hidden, int chapter, boolean exact) {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>One.</p><p> </p>" + "<p style=\"display:none\">x</p>".repeat(hidden) + "<h2 id=\"two\">Two</h2>")),
                TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "a.xhtml#two"));
        MoonPoint point = converter.startInMoon("epubcfi(/6/2!/4/3:0)", MoonCfiConverter.NO_CHAPTER)
                .or(() -> converter.startInMoon("epubcfi(/6/2!/4/4/1:0)", MoonCfiConverter.NO_CHAPTER)).orElseThrow();
        assertThat(point.chapter()).isEqualTo(chapter);
        assertThat(point.exact()).isEqualTo(exact);
    }

    /** Two entries of the table of contents that lead to the same file: Moon+ has all of it in both chapters. */
    @Test
    void aPictureIsInTheChapterThatMoonIsIn() {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>Before.</p><div><img src=\"a.png\"/></div><p>After.</p>")),
                TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "a.xhtml"));
        String cfi = "epubcfi(/6/2!/4,/4,/6/1:3)";
        assertThat(converter.startInMoon(cfi, 0)).map(MoonPoint::chapter).contains(converter.startInMoon("epubcfi(/6/2!/4/2/1:0)", 0).orElseThrow().chapter());
        assertThat(converter.startInMoon(cfi, 1)).map(MoonPoint::chapter).contains(converter.startInMoon("epubcfi(/6/2!/4/2/1:0)", 1).orElseThrow().chapter());
    }

    /** Moon+ hides the second one, and the same picture in the other chapter isn't it. */
    @ParameterizedTest
    @ValueSource(strings = {"<p>After.</p>", ""})
    void aPictureOfWhichMoonHidesTheNextStaysInTheChapterToo(String after) {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>Before.</p><div><img src=\"a.png\"/><img src=\"b.png\" style=\"display:none\"/></div>" + after)),
                TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "a.xhtml"));
        MoonPoint before = converter.startInMoon("epubcfi(/6/2!/4/2/1:0)", 1).orElseThrow();
        MoonPoint picture = converter.startInMoon("epubcfi(/6/2!/4,/4,/4/4)", 1).orElseThrow();
        assertThat(picture.exact()).isEqualTo(before.exact());
        if (!after.isEmpty()) {
            assertThat(picture.chapter()).isEqualTo(before.chapter());
        }
        assertThat(converter.textInMoon(picture.chapter(), 0).orElseThrow().charAt(picture.offset())).isEqualTo('\uFFFC');
    }

    /** Moon+ has it on the last page of the chapter before, or on the first one of its own. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "<div><img src='a.png'/></div><h2 id='part2'>Part two</h2>                                    | /4 | 0 | #",
            "<div><img src='a.png'/></div><div id='part2'><img src='b.png'/></div><p>Part two</p>         | /4 | 0 | #",
            "<div><img src='a.png'/></div><div id='part2'><img src='b.png'/></div><p>Part two</p>         | /6 | 1 | #Part two",
            "<div> <img src='a.png'/> </div> <h2 id='part2'>Part two</h2>                                 | /4 | 0 | #"})
    void aPageThatStartsWithAPictureBetweenTwoChaptersIsAtThePicture(String body, String start, int chapter, String shown) {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>Part one text.</p>" + body)),
                TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "a.xhtml#part2"));
        MoonPoint point = converter.startInMoon("epubcfi(/6/2!/4," + start + ",/" + (body.contains("b.png") ? 8 : 6) + "/1:3)", MoonCfiConverter.NO_CHAPTER).orElseThrow();
        assertThat(point.chapter()).isEqualTo(chapter);
        assertThat(converter.textInMoon(chapter, 0).orElseThrow().substring(point.offset()).strip().replaceAll("[\\n ]*\uFFFC[\\n ]*", "#")).isEqualTo(shown);
    }

    /** All of them are at the same place in the text, as there is none, not even a blank one, in between. */
    @ParameterizedTest
    @CsvSource({"1, ''", "2, ''", "3, ''", "4, ''", "1, <p>After.</p>", "2, <p>After.</p>", "3, <p>After.</p>", "4, <p>After.</p>"})
    void aPictureOfSeveralChaptersWithNothingElseIsInItsOwn(int picture, String after) {
        String body = IntStream.rangeClosed(1, 4).mapToObj(i -> "<div id=\"p" + i + "\"><img src=\"" + i + ".png\"/></div>").collect(Collectors.joining());
        MoonCfiConverter converter = book(Map.of("a.xhtml", page(body + after)), IntStream.rangeClosed(1, 4)
                .mapToObj(i -> TestEpubs.navPoint(String.valueOf(i), "Plate " + i, "a.xhtml" + (i == 1 ? "" : "#p" + i))).collect(Collectors.joining()));
        assertThat(converter.startInMoon("epubcfi(/6/2!/4/" + 2 * picture + ",,/2)", MoonCfiConverter.NO_CHAPTER)).map(MoonPoint::chapter).contains(picture - 1);
    }

    /** Moon+ may leave out the entry of the file that is missing: then the number of the one after it isn't known, and so not what is in it. */
    @Test
    void aPageInAChapterThatIsNotKnownIsNotCertain() {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>One.</p><h2 id=\"two\">Two</h2><p>More.</p>")),
                TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Missing", "missing.xhtml") + TestEpubs.navPoint("3", "Two", "a.xhtml#two"));
        assertThat(converter.startInMoon("epubcfi(/6/2!/4,/2,/6/1:3)", MoonCfiConverter.NO_CHAPTER)).map(MoonPoint::exact).contains(true);
        assertThat(converter.startInMoon("epubcfi(/6/2!/4,/4,/6/1:3)", MoonCfiConverter.NO_CHAPTER).filter(MoonPoint::exact)).isEmpty();
    }

    /** The reader names the file for a page of a book with a fixed layout. */
    @ParameterizedTest
    @ValueSource(strings = {"<div><img src='a.png'/></div>\n<p>Caption</p>", "\n<div><img src='a.png'/></div><p>Caption</p>", "<img src='a.png'/><p>Caption</p>"})
    void aWholePageThatStartsWithAPictureIsAtThePicture(String body) {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page(body)));
        assertThat(converter.startInMoon("epubcfi(/6/2)", MoonCfiConverter.NO_CHAPTER)).map(MoonPoint::offset).contains(converter.textInMoon(0, 0).orElseThrow().indexOf('\uFFFC'));
    }

    /** A hidden picture and a player, which is the same character in Moon+'s text as a picture. */
    @Test
    void aPlayerIsNotThePictureThatIsHidden() {
        String own = " style=\"display:block\"/>";
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>Before.</p><div style=\"display:none\"><img src=\"a.png\"" + own + "</div><p><img src=\"b.png\"" + own
                + "</p><p>Text.</p><audio src=\"x.mp3\"></audio><p>End.</p>")));
        String shown = converter.textInMoon(0, 0).orElseThrow();
        assertThat(shown.chars().filter(c -> c == '\uFFFC')).hasSize(2);
        assertThat(converter.startInMoon("epubcfi(/6/2!/4,/6,/8/1:3)", MoonCfiConverter.NO_CHAPTER)).map(MoonPoint::offset).contains(shown.indexOf('\uFFFC'));
    }

    /** As the bracket before a page number. The picture is on the page before the first one's, and on the second one's. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "<div><img src='a.png' style='display:block'/></div><p><span style='display:none'>12</span>After.</p>        | /6 | After.",
            "<div><img src='a.png' style='display:block'/></div><p><span style='display:none'>12</span>After.</p>        | /4 | #After.",
            "<div><p><span style='display:none'>12</span><img src='a.png' style='display:block'/></p></div><p>After.</p> | /4 | #After."})
    void aPageThatStartsWithHiddenTextIsAtWhatComesAfterIt(String body, String start, String shown) {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>Before.</p>" + body)));
        MoonPoint point = converter.startInMoon("epubcfi(/6/2!/4," + start + ",/8)", MoonCfiConverter.NO_CHAPTER)
                .or(() -> converter.startInMoon("epubcfi(/6/2!/4," + start + ",/6)", MoonCfiConverter.NO_CHAPTER)).orElseThrow();
        assertThat(converter.textInMoon(0, 0).orElseThrow().substring(point.offset()).replaceAll("\\s", "").replace('\uFFFC', '#')).isEqualTo(shown);
    }

    /** Neither app shows the stars, so the page's text is the heading here, too. */
    @Test
    void aPageThatStartsWithHiddenTextIsWhereItsTextIs() {
        String body = "<p>Part one text.</p><p> </p><p style=\"display:none\">* * *</p><p style=\"display:none\">more</p><h2 id=\"part2\">Part two</h2>";
        MoonCfiConverter converter = book(Map.of("a.xhtml", page(body)),
                TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "a.xhtml#part2"));
        assertThat(converter.startInMoon("epubcfi(/6/2!/4,/4,/10/1:4)", MoonCfiConverter.NO_CHAPTER)).contains(new MoonPoint(1, 0, 0, true));
        assertThat(converter.startInMoon("epubcfi(/6/2!/4,/6,/10/1:4)", MoonCfiConverter.NO_CHAPTER)).contains(new MoonPoint(1, 0, 0, true));
    }

    @Test
    void aPageThatStartsWithABlankBeforeTheNextChunkIsInThatChunk() {
        MoonCfiConverter converter = book(Map.of("a.xhtml", longPage()));
        int first = converter.toCfi(0, 1, 0).map(place -> Integer.parseInt(place.cfi().replaceAll(".*/4/(\\d+)/1:0\\)", "$1"))).orElseThrow();
        MoonCfiConverter spaced = book(Map.of("a.xhtml", longPage().replace(".</p>", ".</p> ")));
        MoonPoint start = spaced.startInMoon("epubcfi(/6/2!/4/" + (first - 1) + ":0)", MoonCfiConverter.NO_CHAPTER).orElseThrow();
        assertThat(spaced.toCfi(start.chapter(), start.split(), start.offset()).orElseThrow().cfi()).isEqualTo("epubcfi(/6/2!/4/" + first + "/1:0)");
    }

    @Test
    void aPageThatStartsWithAPictureAtTheEndOfAChapterStaysThere() {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>Part one text.</p><p><img src=\"a.png\"/> </p><h2 id=\"part2\">Part two</h2>")),
                TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "a.xhtml#part2"));
        assertThat(converter.startInMoon("epubcfi(/6/2!/4,/4,/6/1:4)", MoonCfiConverter.NO_CHAPTER)).map(MoonPoint::chapter).contains(0);
    }

    /** The reader opens a CFI in the blank after the last paragraph at the start of the file. */
    @Test
    void theEndOfAChapterIsAfterItsLastCharacter() {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>one</p>\n<p>two</p>\n\n")));
        for (int offset : new int[]{7, 8, 99}) {
            assertThat(converter.toCfi(0, 0, offset).orElseThrow().cfi()).isEqualTo("epubcfi(/6/2!/4/4/1:3)");
        }
        assertThat(converter.toMoon("epubcfi(/6/2!/4/4/1:3)")).contains(at(0, 0, 7));
        assertThat(converter.toMoon("epubcfi(/6/2!/4/5:4)")).as("as readsync wrote it").contains(at(0, 0, 7));
    }

    // ---- test_moon_grimmory_progress_interop.py, test_moon_grimmory_grimmory_write_interop.py ----

    private static String longPage() {
        return page(IntStream.range(0, 2500).mapToObj("<p>Paragraph %d of a file Moon+ cuts in chunks.</p>"::formatted)
                .collect(Collectors.joining()));
    }

    @Test
    void aPositionInALaterChunkCountsFromTheChunksStart() {
        MoonCfiConverter converter = book(Map.of("a.xhtml", longPage()));
        ReaderPosition start = converter.toCfi(0, 1, 0).orElseThrow();
        assertThat(start.cfi()).matches("epubcfi\\(/6/2!/4/\\d{4}/1:0\\)");
        assertThat(converter.toMoon(start.cfi())).as("the first chunk's end is the second one's start").contains(at(0, 1, 0));
        assertThat(converter.toMoon(converter.toCfi(0, 1, 123).orElseThrow().cfi())).contains(at(0, 1, 123));
    }

    @Test
    void aRangeGivesBothItsEndsAlsoAcrossChunks() {
        MoonCfiConverter converter = book(Map.of("a.xhtml", longPage()));
        String second = converter.toCfi(0, 1, 7).orElseThrow().cfi().replaceAll("epubcfi\\(/6/2!/4(.*)\\)", "$1");
        assertThat(converter.toMoon("epubcfi(/6/2!/4,/2/1:3," + second + ")"))
                .contains(new MoonRange(new MoonPoint(0, 0, 3, true), new MoonPoint(0, 1, 7, true)));
        String endless = "epubcfi(/6/2!/4,/2/1:3,/9998/1:0)";
        assertThat(converter.toMoon(endless)).as("one end leads nowhere").isEmpty();
        assertThat(converter.startInMoon(endless, MoonCfiConverter.NO_CHAPTER)).as("its start").contains(converter.toMoon("epubcfi(/6/2!/4/2/1:3)").orElseThrow().start());
    }

    /**
     * Nine real highlights whose Moon+ position and Grimmory CFI are both known. Without trimming, a heading's margin
     * makes Moon+'s offsets uncertain in general, so they aren't called exact.
     */
    @Test
    void theNineRealPairsConvertToEachOther() throws IOException {
        Path pairs = TestEpubs.readsyncFixture("1984_annotation_pairs.json").orElse(null);
        assumeThat(pairs).as("readsync's fixtures (set MOON_READSYNC_FIXTURES)").isNotNull();
        MoonCfiConverter converter = new MoonCfiConverter(EpubPackage.read(TestEpubs.readsyncFixture("1984.epub").orElseThrow()),
                new MoonRenderMode(false, false));
        int checked = 0;
        for (JsonNode pair : JsonMapper.builder().build().readTree(Files.readString(pairs)).get("pairs")) {
            String cfi = pair.get("grimmory_cfi").asString();
            int split = pair.get("sub_index").asInt();
            int chapter = pair.get("chapter_index").asInt();
            int start = pair.get("start_offset").asInt();
            // A line break Moon+ inserted has no place in the file: the next character is the nearest one.
            int shown = start;
            for (String text = pair.get("moon_text").asString(); text.startsWith("<BR>"); text = text.substring(4)) {
                shown++;
            }
            assertThat(EpubCfi.parse(converter.toCfi(chapter, split, start).orElseThrow().cfi()).orElseThrow().start())
                    .isEqualTo(EpubCfi.parse(cfi).orElseThrow().start());
            MoonRange range = converter.toMoon(cfi).orElseThrow();
            assertThat(range.start()).as(cfi).isEqualTo(new MoonPoint(chapter, split, shown, false));
            assertThat(range.end()).as(cfi).isEqualTo(new MoonPoint(chapter, split, start + coveredLength(pair), false));
            assertThat(converter.toMoon(converter.toCfi(chapter, split, start).orElseThrow().cfi()).orElseThrow().start())
                    .as(cfi).isEqualTo(range.start());
            checked++;
        }
        assertThat(checked).isEqualTo(9);
    }

    /** Moon+'s length without the blank it selected after the last word, and with the full stop only Grimmory's has. */
    private static int coveredLength(JsonNode pair) {
        String moon = pair.get("moon_text").asString().replace("<BR>", "\n");
        int blankEnd = moon.length() - moon.stripTrailing().length();
        boolean oneMore = pair.get("grimmory_text").asString().endsWith(".") && !moon.stripTrailing().endsWith(".");
        return pair.get("span_length").asInt() - blankEnd + (oneMore ? 1 : 0);
    }

    // ---- Beyond readsync ----

    @Test
    void cfisCountInTheReadersTree() {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>one <a id=\"x\"/>two</p><table><tr><td>cell</td></tr></table>")));
        assertThat(converter.toCfi(0, 0, 4).orElseThrow().cfi()).isEqualTo("epubcfi(/6/2!/4/2/3:0)");
        assertThat(converter.toMoon("epubcfi(/6/2!/4/2/3:0)")).contains(at(0, 0, 4));
        assertThat(converter.toMoon("epubcfi(/6/2!/4/4/2/2/1:0)").orElseThrow().start().offset()).isEqualTo("one two\n".length());
    }

    @Test
    void anElementsPlaceIsItsFirstText() {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>one</p><p>two</p><p>three</p>")));
        MoonRange range = converter.toMoon("epubcfi(/6/2!/4,/4,/6)").orElseThrow();
        assertThat(range).isEqualTo(new MoonRange(at(0, 0, 4).start(), at(0, 0, 8).start())); // "one\ntwo\nthree"
    }

    @Test
    void aPictureWithoutTextAroundItKeepsItsPlace() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("cover.xhtml", page("\n<div>\n<img src=\"cover.png\"/>\n</div>\n"));
        files.put("one.xhtml", page("<p>" + "Contents, long enough to be front matter. ".repeat(4) + "</p>"));
        files.put("two.xhtml", page("<p>Chapter one.</p>"));
        MoonCfiConverter converter = book(files, TestEpubs.navPoint("1", "One", "two.xhtml") + TestEpubs.navPoint("2", "Again", "two.xhtml"));
        ReaderPosition cover = converter.toCfi(0, 0, 0).orElseThrow();
        assertThat(cover.href()).isEqualTo("OEBPS/cover.xhtml");
        MoonPoint back = converter.toMoon(cover.cfi()).orElseThrow().start();
        assertThat(back).isEqualTo(new MoonPoint(0, 0, 0, false)); // the picture's size, so its line, isn't known
        assertThat(converter.toMoon("epubcfi(/6/4!/4/2/1:0)").orElseThrow().start().offset()).isEqualTo(2); // the picture and a line break
    }

    @Test
    void frontMatterIsChapterZeroAndAFileNoChapterStartsInBelongsToTheOneBefore() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("cover.xhtml", page("<p>" + "Front matter that is long enough to be shown. ".repeat(4) + "</p>"));
        files.put("one.xhtml", page("<p>Chapter one.</p>"));
        files.put("more.xhtml", page("<p>" + "More of chapter one. ".repeat(10) + "</p>"));
        files.put("two.xhtml", page("<p>Chapter two.</p>"));
        MoonCfiConverter converter = book(files, TestEpubs.navPoint("1", "One", "one.xhtml") + TestEpubs.navPoint("2", "Two", "two.xhtml"));
        assertThat(converter.toMoon("epubcfi(/6/2!/4/2/1:6)")).contains(at(0, 0, 6));
        MoonPoint more = converter.toMoon("epubcfi(/6/6!/4/2/1:5)").orElseThrow().start();
        assertThat(more.chapter()).isEqualTo(1);
        assertThat(converter.toCfi(1, 0, more.offset())).contains(new ReaderPosition("epubcfi(/6/6!/4/2/1:5)", "OEBPS/more.xhtml", true));
        assertThat(converter.toMoon("epubcfi(/6/8!/4/2/1:0)")).contains(at(2, 0, 0));
    }

    /**
     * As in Pinocchio: the last chapter starts in the first file again, and as no chapter starts in the book's last file,
     * Moon+ appends every file up to there to it.
     */
    @Test
    void textInTwoChaptersIsInTheLastKnownOneOrElseTheOneThatStartsClosest() {
        Map<String, String> files = new LinkedHashMap<>();
        StringBuilder navPoints = new StringBuilder();
        for (int i = 1; i <= 5; i++) {
            files.put(i + ".xhtml", page("<p>File %d. %s</p>".formatted(i, "Some more of its text. ".repeat(10))));
            navPoints.append(TestEpubs.navPoint("n" + i, "Chapter " + i, i + ".xhtml"));
        }
        files.put("notes.xhtml", page("<p>" + "Notes without a chapter. ".repeat(10) + "</p>"));
        MoonCfiConverter converter = book(files, navPoints + TestEpubs.navPoint("n6", "Again", "1.xhtml"));
        String inThird = "epubcfi(/6/6!/4/2/1:5)";
        assertThat(converter.toMoon(inThird)).contains(at(2, 0, 5));
        MoonPoint again = converter.toMoon(inThird, 5).orElseThrow().start();
        assertThat(again.chapter()).isEqualTo(5);
        assertThat(converter.toCfi(5, again.split(), again.offset()).orElseThrow().cfi()).isEqualTo(inThird);
        assertThat(converter.toMoon(inThird, 1)).as("a chapter without it").contains(at(2, 0, 5));
    }

    /** The first chapter goes on to the end of its file, as the second isn't in it; the third starts further down there. */
    @Test
    void theChapterThatStartsClosestIsNotTheFirstWithTheText() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("a.xhtml", page("<p>" + "The first part. ".repeat(60) + "</p><p id=\"later\">The later part.</p>"));
        files.put("b.xhtml", page("<p>Another file.</p>"));
        MoonCfiConverter converter = book(files, TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "b.xhtml")
                + TestEpubs.navPoint("3", "Three", "a.xhtml#later"));
        String later = "epubcfi(/6/2!/4/4[later]/1:4)";
        assertThat(converter.toMoon(later)).contains(at(2, 0, 4));
        assertThat(converter.toMoon(later, 0).orElseThrow().start().chapter()).isZero();
    }

    @Test
    void anOffsetPastTheTextIsItsEndButNotExact() {
        assertThat(helloWorld().toCfi(0, 0, 500)).contains(new ReaderPosition("epubcfi(/6/2!/4/2/1:12)", "OEBPS/text/chapter1.xhtml", false));
    }

    /** The reader counts every element of the package document and of its spine, and writes their ids. */
    @Test
    void theStepsToTheFileAreThePackageDocumentsOwn() {
        String opf = """
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata/><manifest>
                <item id="f0" href="a.xhtml" media-type="application/xhtml+xml"/><item id="f1" href="b.xhtml" media-type="application/xhtml+xml"/>
                </manifest><collection/><spine id="s"><itemref idref="f0"/><itemref/><itemref id="second" idref="f1"/></spine></package>
                """;
        EpubPackage epub = EpubPackage.read(TestEpubs.epub(dir, opf, null, Map.of("a.xhtml", page("<p>one</p>"), "b.xhtml", page("<p>two</p>"))));
        MoonCfiConverter converter = new MoonCfiConverter(epub, MoonRenderMode.DEFAULT);
        assertThat(converter.toCfi(1, 0, 0).orElseThrow().cfi()).isEqualTo("epubcfi(/8/6!/4/2/1:0)");
        assertThat(converter.toMoon("epubcfi(/8[s]/6[second]!/4/2/1:1)")).contains(at(1, 0, 1));
        assertThat(converter.toMoon("epubcfi(/6/4!/4/2/1:1)")).isEmpty();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"1738611943423*0@0#6:50%", "epubcfi(/6/2!/4/2/1:13)", "epubcfi(/6/4!/4/2/1:0)", "epubcfi(/6/3!/4/2/1:0)",
            "epubcfi(!/4/2/1:0)", "epubcfi(/6/2!/4/40/1:0)", "epubcfi(/6/4)"})
    void aCfiThatIsNotOfThisBookIsUnresolvable(String cfi) {
        assertThat(helloWorld().toMoon(cfi)).isEmpty();
    }

    @Test
    void aPictureInAFileWithoutTextHasThePicturesCfi() {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<img src=\"a.png\"/>")));
        assertThat(converter.toCfi(0, 0, 0)).contains(new ReaderPosition("epubcfi(/6/2!/4/2)", "OEBPS/a.xhtml", true));
        assertThat(converter.toMoon("epubcfi(/6/2!/4/2)")).contains(at(0, 0, 0));
    }

    // ---- How far into the book, and which page ----

    /** Two files of 1,000 characters of text each; the second is padded with a comment to three times the first's size. */
    private MoonCfiConverter smallAndLargeFile() {
        String text = "<p>" + "0123456789".repeat(100) + "</p>";
        String small = page(text);
        Map<String, String> files = new LinkedHashMap<>();
        files.put("one.xhtml", small);
        files.put("two.xhtml", page(text + "<!--" + "x".repeat(2 * small.length() - 7) + "-->"));
        return book(files);
    }

    /** The reader's percentage goes by the files' sizes ({@code progress.js}, SectionProgress), not by their text. */
    @Test
    void theFractionCountsFilesBySizeAndTheirTextInThem() {
        MoonCfiConverter converter = smallAndLargeFile();
        assertThat(converter.fraction("epubcfi(/6/2!/4/2/1:0)")).hasValue(0);
        assertThat(converter.fraction("epubcfi(/6/2!/4/2/1:500)")).hasValueCloseTo(0.125, within(1e-9));
        assertThat(converter.fraction("epubcfi(/6/4!/4/2/1:0)")).hasValueCloseTo(0.25, within(1e-9));
        assertThat(converter.fraction("epubcfi(/6/4!/4/2,/1:500,/1:900)")).as("of a page, its start").hasValueCloseTo(0.625, within(1e-9));
        assertThat(converter.fraction("epubcfi(/6/8!/4/2/1:0)")).isEmpty();
        assertThat(converter.fraction("1499432427357*57@0#0:71.9%")).isEmpty();
        assertThat(converter.fraction(null)).isEmpty();
    }

    @Test
    void aFileOutsideTheReadingOrderHasNoShareOfTheBook() {
        String opf = TestEpubs.opf(false, "one.xhtml", "notes.xhtml", "two.xhtml")
                .replace("<itemref idref=\"f1\"/>", "<itemref idref=\"f1\" linear=\"no\"/>");
        String text = page("<p>0123456789</p>");
        MoonCfiConverter converter = new MoonCfiConverter(EpubPackage.read(TestEpubs.epub(dir, opf, null,
                Map.of("one.xhtml", text, "notes.xhtml", text, "two.xhtml", text))), MoonRenderMode.DEFAULT);
        assertThat(converter.fraction("epubcfi(/6/4!/4/2/1:5)")).hasValue(0.5);
        assertThat(converter.fraction("epubcfi(/6/6!/4/2/1:5)")).hasValue(0.75);
    }

    @Test
    void aPageCoversThePlacesFromItsFirstCharacterToItsLast() { // its end is the character after that
        MoonCfiConverter converter = smallAndLargeFile();
        String page = "epubcfi(/6/2!/4/2,/1:100,/1:200)";
        assertThat(converter.covers(page, "epubcfi(/6/2!/4/2/1:100)")).isTrue();
        assertThat(converter.covers(page, "epubcfi(/6/2!/4/2/1:199)")).isTrue();
        assertThat(converter.covers(page, "epubcfi(/6/2!/4/2/1:200)")).as("on the next page").isFalse();
        assertThat(converter.covers(page, "epubcfi(/6/2!/4/2/1:99)")).isFalse();
        assertThat(converter.covers(page, "epubcfi(/6/2!/4/2/1:201)")).isFalse();
        assertThat(converter.covers(page, "epubcfi(/6/2!/4/2,/1:150,/1:900)")).as("another page starting on it").isTrue();
        assertThat(converter.covers(page, "epubcfi(/6/4!/4/2/1:150)")).as("another file").isFalse();
        assertThat(converter.covers(page, "epubcfi(/6/2!/4/8/1:0)")).as("nowhere").isFalse();
        assertThat(converter.covers("not a CFI", page)).isFalse();
    }

    /** As the reader opens such a place (foliate in Chromium). */
    @Test
    void aPageCoversAPlaceAtTheBlankItEndsWithButNotTheNextPage() {
        MoonCfiConverter converter = book(Map.of("one.xhtml", page("<p>one two three</p>")));
        String page = "epubcfi(/6/2!/4/2,/1:0,/1:7)";
        assertThat(converter.covers(page, "epubcfi(/6/2!/4/2/1:7)")).isTrue();
        assertThat(converter.covers(page, "epubcfi(/6/2!/4/2,/1:7,/1:13)")).isFalse();
    }

    @Test
    void theLastPageOfAFileCoversTheEndOfItsText() {
        MoonCfiConverter converter = book(Map.of("one.xhtml", page("<p>one two</p>\n\n")));
        assertThat(converter.covers("epubcfi(/6/2!/4/2,/1:4,/1:7)", "epubcfi(/6/2!/4/2/1:7)")).isTrue();
        assertThat(converter.covers("epubcfi(/6/2!/4/2/1:4)", "epubcfi(/6/2!/4/2/1:4)")).as("a single place").isTrue();
    }

    @Test
    void theReaderOpensABookAtItsFirstTextOrAHeadingLater() {
        String text = page("\n  <h1>Hidden</h1>\n  <p>" + "0123456789".repeat(20) + "</p>");
        Map<String, String> files = new LinkedHashMap<>();
        files.put("one.xhtml", text);
        files.put("two.xhtml", text);
        MoonCfiConverter converter = book(files);
        assertThat(converter.isAtStart("epubcfi(/6/2!/4,/2,/4/1:150)")).hasValue(true);
        assertThat(converter.isAtStart("epubcfi(/6/2!/4/4/1:0)")).as("after a heading that may be hidden").hasValue(true);
        assertThat(converter.isAtStart("epubcfi(/6/2!/4/4/1:150)")).as("read on").hasValue(false);
        assertThat(converter.isAtStart("epubcfi(/6/4!/4/2/1:0)")).as("the next file").hasValue(false);
    }

    @Test
    void aFileOfAFixedLayoutIsOnePlace() {
        MoonCfiConverter converter = smallAndLargeFile();
        assertThat(converter.isAtStart("epubcfi(/6/2)")).hasValue(true);
        assertThat(converter.isAtStart("epubcfi(/6/4)")).hasValue(false);
        assertThat(converter.covers("epubcfi(/6/4)", "epubcfi(/6/4!/4/2/1:50)")).isTrue();
        assertThat(converter.covers("epubcfi(/6/4)", "epubcfi(/6/2!/4/2/1:50)")).isFalse();
        assertThat(converter.startInMoon("epubcfi(/6/4)", MoonCfiConverter.NO_CHAPTER)).hasValue(converter.toMoon("epubcfi(/6/4!/4/2/1:0)").orElseThrow().start());
    }

    /** As the reader saves them (foliate in Chromium). */
    @Test
    void aPageWithOnlyAPictureIsThePicture() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("cover.xhtml", page("<img src=\"a.png\"/>\n"));
        files.put("one.xhtml", page("<p>Before.</p><div><img src=\"a.png\"/></div><p>After.</p>"));
        MoonCfiConverter converter = book(files);
        assertThat(converter.isAtStart("epubcfi(/6/2!/4/2)")).as("KOReader's look the same").isEmpty();
        assertThat(converter.isAtStart("epubcfi(/6/4!/4/4/2)")).as("in the next file").hasValue(false);
        assertThat(converter.covers("epubcfi(/6/2!/4)", "epubcfi(/6/2!/4/3:1)")).as("the blank after the picture").isTrue();
        assertThat(converter.covers("epubcfi(/6/2!/4/2)", "epubcfi(/6/4!/4/2/1:0)")).isFalse();
        assertThat(converter.startInMoon("epubcfi(/6/4!/4/4)", MoonCfiConverter.NO_CHAPTER)).map(MoonPoint::offset)
                .hasValue("Before.\n".length());
    }

    /** The end of a page is the offset after its last character, which can be the last one of the file, or the one right before the picture. */
    @ParameterizedTest
    @CsvSource({"/2, /2/1:4, false", "/2, /4/2, true", "/4, /6/1:4, true", "/6, /6/1:4, false"})
    void aPageCoversThePicturesOnIt(String start, String end, boolean covers) {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>One.</p><div><img src=\"a.png\"/></div><p>Two.</p>")));
        String picture = converter.toCfi(0, 0, converter.textInMoon(0, 0).orElseThrow().indexOf('\uFFFC')).orElseThrow().cfi();
        assertThat(picture).isEqualTo("epubcfi(/6/2!/4/4/2)");
        assertThat(converter.covers("epubcfi(/6/2!/4," + start + "," + end + ")", picture)).isEqualTo(covers);
    }

    /** The reader names the body when no picture is wholly in the window, as while scrolling. That can be at any of them. */
    @Test
    void aWholeFileWithSeveralPicturesIsNoPlace() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("one.xhtml", page("<img src=\"a.png\"/>"));
        files.put("two.xhtml", page("<img src=\"a.png\"/>\n<img src=\"b.png\"/>"));
        MoonCfiConverter converter = book(files);
        assertThat(converter.startInMoon("epubcfi(/6/2!/4)", MoonCfiConverter.NO_CHAPTER)).isPresent();
        assertThat(converter.startInMoon("epubcfi(/6/4!/4)", MoonCfiConverter.NO_CHAPTER)).isEmpty();
        assertThat(converter.leadsToAPlace("epubcfi(/6/4!/4)")).isFalse();
        assertThat(converter.startInMoon("epubcfi(/6/4!/4/4)", MoonCfiConverter.NO_CHAPTER)).as("the second one").isPresent();
    }

    /** The browser shows b.png first, as it reads a file that isn't well-formed as HTML. */
    @ParameterizedTest
    @CsvSource({"<td><img src='a.png' style='display:block'></td></tr><img src='b.png' style='display:block'>, false", "<td><img src='a.png' style='display:block'><img src='b.png' style='display:block'></td></tr>, true"})
    void aPictureThatTheBrowserMovesOutOfATableIsNotCertain(String row, boolean exact) {
        MoonCfiConverter converter = book(Map.of("a.xhtml", page("<p>Before.</p><div><table><tr>" + row + "</table></div><p>After.<br></p>")));
        assertThat(converter.startInMoon("epubcfi(/6/2!/4,/4,/6/1:3)", MoonCfiConverter.NO_CHAPTER)).map(MoonPoint::exact).contains(exact);
    }

    @Test
    void aWholeFileWithTextIsNoPlace() {
        MoonCfiConverter converter = smallAndLargeFile();
        assertThat(converter.startInMoon("epubcfi(/6/4!/4)", MoonCfiConverter.NO_CHAPTER)).isEmpty();
        assertThat(converter.fraction("epubcfi(/6/4!/4)")).isEmpty();
        assertThat(converter.covers("epubcfi(/6/4!/4/2,/1:0,/1:90)", "epubcfi(/6/4!/4)")).isFalse();
        assertThat(converter.leadsToAPlace("epubcfi(/6/4!/4)")).isFalse();
        assertThat(converter.leadsToAPlace("epubcfi(/6/4!/4/2)")).as("a paragraph from KOReader sync").isFalse();
        assertThat(converter.leadsToAPlace("epubcfi(/6/4!/4,/2,/2/1:90)")).as("a page that starts with it").isTrue();
        assertThat(converter.isAtStart("epubcfi(/6/2!/4)")).as("it can be far on in the file").isEmpty();
    }

    // ---- Step by step ----

    private static final String TWO = "<p>Two.</p><p>Hello world.</p>";

    private MoonCfiConverter twoChapters() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("one.xhtml", page("<p>One.</p>"));
        files.put("two.xhtml", page(TWO));
        return book(files, TestEpubs.navPoint("1", "First", "one.xhtml") + TestEpubs.navPoint("2", "Second", "two.xhtml"));
    }

    @Test
    void eachStepToACfiCanBeLookedAt() {
        MoonPlaceTrace trace = twoChapters().trace(1, 0, "Two.\nHello ".length());

        assertThat(trace.chapter()).isEqualTo(new MoonPlaceTrace.Chapter("Second",
                List.of(new MoonPlaceTrace.File(1, "OEBPS/two.xhtml", page(TWO).indexOf(TWO))), 1));
        assertThat(trace.chunk().htmlStart()).isZero();
        assertThat(trace.chunk().htmlEnd()).isEqualTo(TWO.length());
        assertThat(trace.chunk().plainOffset()).as("without the line break that Moon+ adds").isEqualTo("Two.Hello ".length());
        assertThat(trace.chunk().inexactFrom()).isNull();
        assertThat(trace.chunk().text().before()).isEqualTo("Two.\nHello ");
        assertThat(trace.chunk().text().after()).startsWith("world.");
        assertThat(trace.section()).isEqualTo(new MoonPlaceTrace.Section(1, "OEBPS/two.xhtml", "Two.Hello ".length(), true,
                new Excerpt("Two.Hello ", "world.")));
        assertThat(trace.place()).isEqualTo(new ReaderPosition("epubcfi(/6/4!/4/4/1:6)", "OEBPS/two.xhtml", true));
        assertThat(trace.failure()).isNull();
    }

    @Test
    void theStepThatLeadsNowhereSaysWhy() {
        MoonPlaceTrace noChapter = twoChapters().trace(2, 0, 0);
        assertThat(noChapter.failure()).isEqualTo(Failure.NO_CHAPTER);
        assertThat(noChapter.chapter()).isNull();

        MoonPlaceTrace noChunk = twoChapters().trace(1, 1, 0);
        assertThat(noChunk.failure()).isEqualTo(Failure.NO_CHUNK);
        assertThat(noChunk.chapter().chunks()).isEqualTo(1);
        assertThat(noChunk.chunk()).isNull();
    }

    @Test
    void aBookThatMoonNumbersInAnotherWaySaysSo() {
        MoonPlaceTrace trace = book(Map.of("one.xhtml", page("<p>One.</p>")), TestEpubs.navPoint("1", "First", "one.xhtml#")
                + TestEpubs.navPoint("2", "Second", "one.xhtml")).trace(0, 0, 0);

        assertThat(trace.failure()).isEqualTo(Failure.BOOK_UNSUPPORTED);
        assertThat(trace.detail()).contains("empty '#'");
    }

    /** Moon+ leaves out an entry whose file is missing, and so has other numbers from there on. */
    @Test
    void aChapterWhoseNumberIsNotCertainIsNotCalledMissing() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("one.xhtml", page("<p>One.</p>"));
        files.put("two.xhtml", page("<p>Two.</p>"));
        MoonCfiConverter converter = book(files, TestEpubs.navPoint("1", "First", "one.xhtml") + TestEpubs.navPoint("2", "Gone", "gone.xhtml")
                + TestEpubs.navPoint("3", "Second", "two.xhtml"));

        assertThat(converter.trace(1, 0, 0).failure()).isEqualTo(Failure.NUMBER_UNCERTAIN);
        assertThat(converter.trace(2, 0, 0).failure()).as("Moon+ only has two").isEqualTo(Failure.NO_CHAPTER);
    }

    @Test
    void aChapterInAFileThatTheReaderNeverShowsSaysSo() {
        Map<String, String> files = Map.of("one.xhtml", page("<p>One.</p>"), "two.xhtml", page("<p>Two.</p>"), "extra.xhtml", page("<p>Extra.</p>"));
        MoonCfiConverter converter = new MoonCfiConverter(EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(true, "one.xhtml", "two.xhtml"),
                TestEpubs.ncx(TestEpubs.navPoint("1", "First", "one.xhtml") + TestEpubs.navPoint("2", "Extra", "extra.xhtml")
                        + TestEpubs.navPoint("3", "Second", "two.xhtml")), files)), MoonRenderMode.DEFAULT);

        assertThat(converter.trace(1, 0, 0).failure()).isEqualTo(Failure.OUTSIDE_BOOK);
        assertThat(converter.trace(2, 0, 0).failure()).isNull();
    }

    /** Moon+ shows the title of a chapter that is empty. */
    @Test
    void textThatMoonAddedItselfIsInNoFile() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("one.xhtml", page("<p>One.</p>"));
        files.put("two.xhtml", page("<p></p>"));
        MoonPlaceTrace trace = book(files, TestEpubs.navPoint("1", "First", "one.xhtml") + TestEpubs.navPoint("2", "Second", "two.xhtml")).trace(1, 0, 0);

        assertThat(trace.failure()).isEqualTo(Failure.NOT_IN_BOOK);
        assertThat(trace.chunk().text().after()).contains("Second");
        assertThat(trace.section()).isNull();
    }

    @Test
    void aFileThatTheReaderCountsInAnotherWayHasNoCfis() {
        String opf = TestEpubs.opf(false, "one.xhtml", "two.svg").replace("two.svg\" media-type=\"application/xhtml+xml", "two.svg\" media-type=\"image/svg+xml");
        MoonPlaceTrace trace = new MoonCfiConverter(EpubPackage.read(TestEpubs.epub(dir, opf, null, Map.of("one.xhtml", page("<p>One.</p>"),
                "two.svg", "<svg xmlns=\"http://www.w3.org/2000/svg\"><text>Words</text></svg>"))), MoonRenderMode.DEFAULT).trace(1, 0, 0);

        assertThat(trace.failure()).isEqualTo(Failure.NO_CFI);
        assertThat(trace.section().href()).isEqualTo("OEBPS/two.svg");
        assertThat(trace.place()).isNull();
    }

    @Test
    void theTextAtACfiCanBeLookedAt() {
        assertThat(twoChapters().textAt("epubcfi(/6/4!/4/4,/1:6,/1:12)")).contains(new Excerpt("Two.Hello ", "world."));
        assertThat(twoChapters().textAt("epubcfi(/6/8!/4/2/1:0)")).isEmpty();
    }

    /** Half a character can't be sent to a browser. */
    @Test
    void anExcerptHasNoHalvesOfCharacters() {
        String smile = "\uD83D\uDE00";
        assertThat(Excerpt.of("a" + smile + "b", 2)).isEqualTo(new Excerpt("a?", "?b"));
        assertThat(Excerpt.of(smile.repeat(100) + "|", 200).after()).isEqualTo("|");
    }

    // ---- Calibration ----

    @Test
    void takesTheRenderModeTheHighlightsConfirm() {
        // Without trimming, Moon+ shows the blank paragraph: a break, a no-break space and a break more.
        Map<String, String> files = Map.of("one.xhtml", page("<p>Before.</p><p>&#160;</p><p>The words in question.</p>"));
        EpubPackage epub = EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(false, "one.xhtml"), null, files));
        MoonRenderMode untrimmed = new MoonRenderMode(false, false);
        int offset = new MoonCfiConverter(epub, untrimmed).toMoon("epubcfi(/6/2!/4/6/1:0)").orElseThrow().start().offset();
        assertThat(offset).isNotEqualTo(new MoonCfiConverter(epub, MoonRenderMode.DEFAULT).toMoon("epubcfi(/6/2!/4/6/1:0)").orElseThrow().start().offset());
        Instant now = Instant.parse("2026-12-24T12:00:00Z");
        MoonAnnotationRecord highlight = MoonAnnotationFile.parseText(String.join("\n", "1000", "indent:true", "trim:true", "#", "1", "Book",
                "/a.epub", "/a.epub", "0", "0", String.valueOf(offset), "9", "1996532479", String.valueOf(now.toEpochMilli()), "", "", "The words",
                "0", "0", "0", "")).highlights().getFirst();

        MoonCfiConverter calibrated = MoonCfiConverter.calibrated(epub, List.of(highlight), now);
        MoonCfiConverter uncalibrated = MoonCfiConverter.calibrated(epub, List.of(), now);

        assertThat(calibrated.toCfi(0, 0, offset)).map(ReaderPosition::cfi).contains("epubcfi(/6/2!/4/6/1:0)");
        assertThat(uncalibrated.toCfi(0, 0, offset)).map(ReaderPosition::cfi).isNotEqualTo(Optional.of("epubcfi(/6/2!/4/6/1:0)"));
        assertThat(calibrated.renderMode()).isEqualTo(new MoonRenderModeInference.Result(untrimmed, true));
        assertThat(uncalibrated.renderMode()).isEqualTo(new MoonRenderModeInference.Result(MoonRenderMode.DEFAULT, false));
    }
}
