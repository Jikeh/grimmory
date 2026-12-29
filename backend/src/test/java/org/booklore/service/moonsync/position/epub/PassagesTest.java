package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** What the scenarios compare the two sides by has to notice when they are apart. */
class PassagesTest {

    /** Where page 13 of XII starts on the phone ({@code device/ulysses.json}), and in the reader. */
    private static final int PAGE_13 = 24956;

    private final Passages passages = Passages.of(TestEpubs.resource("moonsync/books/ulysses.epub"));
    private final String cfi = new MoonCfiConverter(EpubPackage.read(TestEpubs.resource("moonsync/books/ulysses.epub")), MoonRenderMode.DEFAULT)
            .toCfi(15, 0, PAGE_13).orElseThrow().cfi();

    @Test
    void findsThePassageWhereItIs() {
        assertThat(passages.distance(cfi, 15, 0, PAGE_13, 0)).hasValue(0);
        assertThat(passages.inReader(cfi)).isEqualTo(passages.onPhone(15, 0, PAGE_13)).hasSize(40);
    }

    @Test
    void saysHowFarAwayItIs() {
        assertThat(passages.distance(cfi, 15, 0, PAGE_13 + 45, 60)).hasValue(-45);
        assertThat(passages.distance(cfi, 15, 0, PAGE_13 - 45, 60)).hasValue(45);
    }

    /** Moon+ draws a line for an {@code <hr>}, and the text of the page before goes on in the next file. */
    @Test
    void leavesOutWhatMoonAddsAndGoesByTheTextBeforeWhereLittleFollows(@TempDir Path directory) {
        Path book = TestEpubs.epub(directory, TestEpubs.opf(true, "one.xhtml", "two.xhtml"),
                TestEpubs.ncx(TestEpubs.navPoint("1", "One", "one.xhtml") + TestEpubs.navPoint("2", "Two", "two.xhtml")), Map.of(
                        "one.xhtml", "<html><body><p>The end of a long part.</p><hr/><p>A new one, after a line.</p></body></html>",
                        "two.xhtml", "<html><body><p>TWO</p></body></html>"));
        Passages passages = Passages.of(book);
        String drawn = passages.chapter(0).orElseThrow().rendered(0).text();

        assertThat(passages.distance("epubcfi(/6/2!/4/6/1:0)", 0, 0, drawn.indexOf('\u2500'), 0)).hasValue(0);
        assertThat(passages.distance("epubcfi(/6/2!/4/6/1:20)", 0, 0, drawn.indexOf("ine."), 0)).hasValue(0);
        assertThat(passages.distance("epubcfi(/6/2!/4/6/1:21)", 0, 0, drawn.indexOf("ine."), 0)).isEmpty();
        assertThat(passages.distance("epubcfi(/6/4!/4/2/1:1)", 1, 0, 1, 0)).hasValue(0);
        assertThat(passages.distance("epubcfi(/6/4!/4/2/1:1)", 1, 0, 0, 0)).isEmpty();
    }

    /** Text that Moon+ hides is left out on both sides. But a place at an end of a chapter has nothing after it, or before, that could be another text. */
    @Test
    void aPlaceBeforeOrAfterHiddenTextIsTheSameButNotOneInAnotherChapter(@TempDir Path directory) {
        String filler = "<p>" + "Some more words here. ".repeat(20) + "</p>";
        Path book = TestEpubs.epub(directory, TestEpubs.opf(true, "one.xhtml"),
                TestEpubs.ncx(TestEpubs.navPoint("1", "One", "one.xhtml") + TestEpubs.navPoint("2", "Two", "one.xhtml#two") + TestEpubs.navPoint("3", "Three", "one.xhtml#three")),
                Map.of("one.xhtml", "<html><body><p>The first chapter.</p>" + filler + "<p style=\"display:none\">* * *</p><h2 id=\"two\">Another one</h2>" + filler
                        + "<h2 id=\"three\">The last one</h2>" + filler + "</body></html>"));
        Passages passages = Passages.of(book);
        String hidden = "epubcfi(/6/2!/4/6/1:0)";
        int endOfFirst = passages.chapter(0).orElseThrow().rendered(0).text().length();

        assertThat(passages.isSameWithoutHidden(hidden, 1, 0, 0)).isTrue();
        assertThat(passages.isSameWithoutHidden(hidden, 0, 0, endOfFirst)).as("the end of the chapter before").isFalse();
        assertThat(passages.isSameWithoutHidden("epubcfi(/6/2!/4/14/1:50)", 0, 0, endOfFirst)).as("far on").isFalse();
        assertThat(passages.isSameWithoutHidden("epubcfi(/6/2!/4/2/1:4)", 2, 0, 0)).as("far back").isFalse();
        assertThat(passages.coveredInMoon("epubcfi(/6/2!/4,/2/1:4,/8/1:7)")).endsWith("Somemorewordshere.Another");
    }

    /** The text of a file is all compared when it is that short, also where Moon+ goes on with the next one. */
    @Test
    void aShortFileIsNotTheNextOneThatStartsTheSame(@TempDir Path directory) {
        Path book = TestEpubs.epub(directory, TestEpubs.opf(true, "one.xhtml", "two.xhtml", "three.xhtml"),
                TestEpubs.ncx(TestEpubs.navPoint("1", "One", "one.xhtml") + TestEpubs.navPoint("2", "Three", "three.xhtml")), Map.of(
                        "one.xhtml", "<html><body><p>CHAPTER I</p></body></html>",
                        "two.xhtml", "<html><body><p>CHAPTER II</p></body></html>",
                        "three.xhtml", "<html><body><p>CHAPTER III</p></body></html>"));
        Passages passages = Passages.of(book);
        String first = passages.chapter(0).orElseThrow().rendered(0).text();

        assertThat(passages.distance("epubcfi(/6/2!/4/2/1:0)", 0, 0, 0, 0)).hasValue(0);
        assertThat(passages.distance("epubcfi(/6/2!/4/2/1:0)", 0, 0, first.indexOf("CHAPTER II"), 0)).isEmpty();
        assertThat(passages.distance("epubcfi(/6/2!/4/2/1:0)", 1, 0, 0, 0)).isEmpty();
        assertThat(passages.distance("epubcfi(/6/4!/4/2/1:0)", 0, 0, first.indexOf("CHAPTER II"), 0)).hasValue(0);
        assertThat(passages.distance("epubcfi(/6/4!/4/2/1:8)", 0, 0, first.indexOf("II") + 1, 0)).as("the second I").isEmpty();
        assertThat(passages.distance("epubcfi(/6/6!/4/2/1:0)", 1, 0, 0, 0)).hasValue(0);
    }

    /** Of one file, so that only the place in it tells. */
    @Test
    void aShortChapterIsNotTheNextOneThatStartsTheSame(@TempDir Path directory) {
        Path book = TestEpubs.epub(directory, TestEpubs.opf(true, "one.xhtml"),
                TestEpubs.ncx(TestEpubs.navPoint("1", "One", "one.xhtml") + TestEpubs.navPoint("2", "Two", "one.xhtml#two")),
                Map.of("one.xhtml", "<html><body><h2>PART</h2><h2 id=\"two\">PART ONE</h2><p><img src=\"a.png\"/></p><p>Text</p></body></html>"));
        Passages passages = Passages.of(book);

        assertThat(passages.distance("epubcfi(/6/2!/4/2/1:0)", 0, 0, 0, 0)).hasValue(0);
        assertThat(passages.distance("epubcfi(/6/2!/4/4/1:0)", 1, 0, 0, 0)).hasValue(0);
        assertThat(passages.distance("epubcfi(/6/2!/4/4/1:0)", 0, 0, 0, 0)).isEmpty();
        assertThat(passages.isSameWithoutHidden("epubcfi(/6/2!/4/4/1:0)", 1, 0, 0)).isTrue();
        assertThat(passages.isSameWithoutHidden("epubcfi(/6/2!/4/4/1:0)", 0, 0, 0)).as("nothing is hidden").isFalse();
        assertThat(passages.distance("epubcfi(/6/2!/4/2/1:0)", "", "PARTPARTONEText", 0, 0, 0, 0)).as("read by the browser").hasValue(0);
        assertThat(passages.distance("epubcfi(/6/2!/4/4/1:0)", "PART", "PARTONEText", 1, 0, 0, 0)).hasValue(0);
        assertThat(passages.distance("epubcfi(/6/2!/4/4/1:0)", "PART", "PARTONEText", 0, 0, 0, 0)).isEmpty();
        String second = passages.chapter(1).orElseThrow().rendered(0).text();
        assertThat(passages.isBeforePictures("epubcfi(/6/2!/4/8/1:0)", 1, 0, second.indexOf('\uFFFC'))).as("the picture isn't the text after it").isTrue();
        assertThat(passages.isBeforePictures("epubcfi(/6/2!/4/8/1:0)", 1, 0, second.indexOf("Text"))).isFalse();
    }

    /** Gothic letters, each of two halves. */
    @Test
    void knowsTheTextBeforeAPlaceWhateverItsCharacters(@TempDir Path directory) {
        String letters = "\uD800\uDF30\uD800\uDF31\uD800\uDF32";
        Passages passages = Passages.of(TestEpubs.epub(directory, TestEpubs.opf(false, "one.xhtml"), null, Map.of("one.xhtml", "<html><body><p>" + letters + " end</p></body></html>")));
        assertThat(passages.distance("epubcfi(/6/2!/4/2/1:7)", letters, "end", 0, 0, 7, 0)).hasValue(0);
        assertThat(passages.distance("epubcfi(/6/2!/4/2/1:7)", 0, 0, 7, 0)).hasValue(0);
    }

    /** The next chapter starts with the text after the picture. */
    @Test
    void aPictureAtTheEndOfAChapterHasTheTextBeforeIt(@TempDir Path directory) {
        Passages passages = Passages.of(TestEpubs.epub(directory, TestEpubs.opf(true, "one.xhtml"),
                TestEpubs.ncx(TestEpubs.navPoint("1", "One", "one.xhtml") + TestEpubs.navPoint("2", "Two", "one.xhtml#two")),
                Map.of("one.xhtml", "<html><body><p>One.</p><div><img src='a.png'/></div><h2 id='two'>Two</h2></body></html>")));
        String first = passages.chapter(0).orElseThrow().rendered(0).text();
        assertThat(passages.isPictureAtTheEnd("One.", 0, 0, 0, first.indexOf('\uFFFC'))).isTrue();
        assertThat(passages.isPictureAtTheEnd("Other.", 0, 0, 0, first.indexOf('\uFFFC'))).isFalse();
        assertThat(passages.isPictureAtTheEnd("", 0, 0, 0, 0)).as("there is text after it").isFalse();
    }

    /** The dots between a title and its page in a table of contents: they all look the same. */
    @Test
    void aDotIsNotTheNextOne(@TempDir Path directory) {
        Passages passages = Passages.of(TestEpubs.epub(directory, TestEpubs.opf(false, "one.xhtml"), null,
                Map.of("one.xhtml", "<html><body><p>" + ".".repeat(200) + "</p></body></html>")));
        assertThat(passages.distance("epubcfi(/6/2!/4/2/1:100)", 0, 0, 100, 0)).hasValue(0);
        assertThat(passages.distance("epubcfi(/6/2!/4/2/1:100)", 0, 0, 101, 0)).isEmpty();
        assertThat(passages.isSameWithoutHidden("epubcfi(/6/2!/4/2/1:100)", 0, 0, 101)).isFalse();
    }

    /** The place is at the hidden number, which comes before the picture or after it. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "<p><span style='display:none'>12</span><img src='a.png'/></p><p>After.</p> | /4/2/1:0 | false",
            "<p><img src='a.png'/><span style='display:none'>12</span></p><p>After.</p> | /4/4/1:0 | true"})
    void aPictureAfterHiddenTextIsWhereThatTextIs(String body, String place, boolean before, @TempDir Path directory) {
        Passages passages = Passages.of(TestEpubs.epub(directory, TestEpubs.opf(false, "one.xhtml"), null,
                Map.of("one.xhtml", "<html><body><p>Before.</p>" + body + "</body></html>")));
        int picture = passages.chapter(0).orElseThrow().rendered(0).text().indexOf('\uFFFC');
        assertThat(passages.isBeforePictures("epubcfi(/6/2!/4" + place + ")", 0, 0, picture)).isEqualTo(before);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            ",/2/1:0,/4/2/6/2/1:3 | ,/4/2/2/4/1:0,/6/1:2 | true",
            ",/2/1:0,/4/2/6/2/1:3 | ,/6/1:0,/6/1:2 | false",
            ",/2/1:0,/2/1:3 | ,/4/2/2/4/1:0,/6/1:2 | false"})
    void aPageCanEndInTheTableThatAnotherStartsIn(String page, String later, boolean inOne, @TempDir Path directory) {
        Passages passages = Passages.of(TestEpubs.epub(directory, TestEpubs.opf(false, "one.xhtml"), null, Map.of("one.xhtml",
                "<html><body><p>Before.</p><table><tbody><tr><td>a</td><td>b</td></tr><tr><td>c</td></tr><tr><td>last</td></tr></tbody></table><p>After.</p></body></html>")));
        assertThat(passages.areInOneTable("epubcfi(/6/2!/4" + page + ")", "epubcfi(/6/2!/4" + later + ")")).isEqualTo(inOne);
    }

    @Test
    void aCfiCoversATextWhereverMoonHasIt(@TempDir Path directory) {
        Passages passages = Passages.of(TestEpubs.epub(directory, TestEpubs.opf(false, "one.xhtml"), null, Map.of("one.xhtml", "<html><body><p>One two</p><p>three.</p></body></html>")));
        assertThat(passages.covers("epubcfi(/6/2!/4,/2/1:4,/4/1:5)", "two\n\uFFFCthree")).isTrue();
        assertThat(passages.covers("epubcfi(/6/2!/4,/2/1:4,/4/1:5)", "two three.")).isFalse();
    }

    @Test
    void doesNotFindItAnywhereElse() {
        assertThat(passages.distance(cfi, 15, 0, PAGE_13 + 1, 0)).isEmpty();
        assertThat(passages.distance(cfi, 15, 0, PAGE_13 + 70, 60)).isEmpty();
        assertThat(passages.distance(cfi, 14, 0, PAGE_13, 60)).isEmpty();
    }
}
