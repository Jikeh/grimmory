package org.booklore.service.moonsync.position.pdf;

import org.booklore.service.moonsync.position.pdf.PdfPageText.Range;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Each rule by a made-up line. That they are Moon+'s was seen on a phone (moon-format-reference.md, "Moon+'s count of characters and PDFium's"). */
class PdfPageTextTest {

    private static final double SIZE = 10;

    @Test
    void plainLinesCountTheSame() {
        PdfPageText page = page("One line\r\nand two", line("One line"), line("and two"));

        assertThat(page.inMoon(new Range(10, 12))).contains(new Range(10, 12));
    }

    @Test
    void aHyphenAtTheEndOfALineIsThree() {
        PdfPageText page = page("hyphen\u0002ated word", line("hyphen-"), line("ated word"));

        assertThat(page.inMoon(new Range(7, 10))).contains(new Range(9, 12));
    }

    @Test
    void blanksBetweenAHyphenAndTheEndOfTheLineCount() {
        PdfPageText page = page("block-to\u0002text", line("block-to- "), line("text"));

        assertThat(page.inMoon(new Range(9, 12))).contains(new Range(12, 15));
    }

    @Test
    void blanksAroundAMinusCountOnce() {
        PdfPageText page = page("a - 1 b", line("a  -  1 b"));

        assertThat(page.inMoon(new Range(4, 4))).contains(new Range(6, 6));
        assertThat(page.inMoon(new Range(6, 6))).contains(new Range(8, 8));
    }

    @Test
    void everyBlankOfTheContentCounts() {
        PdfPageText page = page("7 Title\r\nbody", line("7      Title"), line("body"));

        assertThat(page.inMoon(new Range(2, 6))).contains(new Range(7, 11));
        assertThat(page.inMoon(new Range(9, 12))).contains(new Range(14, 17));
    }

    @Test
    void aWideGapAfterABlankIsAnotherOneAndANarrowOneIsnt() {
        assertThat(page("Figure  5", line("Figure ", 0, 0), line("5", 0, 35 + 1.8)).inMoon(new Range(8, 8))).contains(new Range(8, 8));
        assertThat(page("Figure  5", line("Figure ", 0, 0), line("5", 0, 35 + 1.6)).inMoon(new Range(8, 8))).contains(new Range(7, 7));
    }

    @Test
    void behindAGapThatCanBeEitherNothingIsCertain() {
        PdfPageText page = page("Figure  5 more", line("Figure ", 0, 0), line("5 more", 0, 35 + 1.7));

        assertThat(page.inMoon(new Range(0, 5))).contains(new Range(0, 5));
        assertThat(page.inMoon(new Range(8, 8))).isEmpty();
    }

    @Test
    void aLigatureIsAsManyCharactersAsTheFontSays() {
        assertThat(page("office x", glyphs(0, "o", "\uFB03", "c", "e", " ", "x")).inMoon(new Range(7, 7))).contains(new Range(5, 5));
        assertThat(page("office x", glyphs(0, "o", "ffi", "c", "e", " ", "x")).inMoon(new Range(7, 7))).contains(new Range(7, 7));
    }

    @Test
    void noLineEndsAfterADropCap() {
        PdfPageText page = page("I\r\nn Chapter", List.of(new PdfLetter("I", 0, 12, 20, 45)), List.of(new PdfLetter("n", 13, 5, 0, 8)), line(" Chapter", 0, 18));

        assertThat(page.inMoon(new Range(5, 11))).contains(new Range(3, 9));
    }

    @Test
    void aPageWhoseContentIsInAnotherOrderIsntCertain() {
        PdfPageText page = page("one two", line("two one"));

        assertThat(page.inMoon(new Range(0, 2))).isEmpty();
        assertThat(page.find("two", 0)).contains(new Range(4, 6));
    }

    @Test
    void theNearestOfSeveralIsFoundOnSuchAPage() {
        PdfPageText page = page("word a word b word", line("b word a word word"));

        assertThat(page.find("word", 14)).contains(new Range(14, 17));
        assertThat(page.find("word", 8)).contains(new Range(7, 10));
    }

    @Test
    void aTextIsFoundWhateverItsBlanksHyphensAndLigatures() {
        PdfPageText page = page("The office has a hyphen\u0002ated word", line("The office has a hyphen-"), line("ated word"));

        assertThat(page.find("o\uFB03ce has  a hyphen-\r\nated", 4)).contains(new Range(4, 27));
        assertThat(page.find("no such text", 4)).isEmpty();
        assertThat(page.find(" \r\n", 4)).isEmpty();
    }

    @Test
    void ofARepeatedTextTheOneNearestToTheStartIsMeant() {
        PdfPageText page = page("word a word b word", line("word     a word b word"));

        assertThat(page.find("word", 0)).contains(new Range(0, 3));
        assertThat(page.find("word", 11)).contains(new Range(7, 10));
        assertThat(page.find(" word", 17)).contains(new Range(14, 17));
    }

    @SafeVarargs
    private static PdfPageText page(String pdfium, List<PdfLetter>... content) {
        List<PdfLetter> all = new ArrayList<>();
        for (int i = 0; i < content.length; i++) {
            double down = i * 20.0;
            content[i].forEach(each -> all.add(new PdfLetter(each.text(), each.x(), each.width(), each.baseline() == 0 ? down : each.baseline(), each.size())));
        }
        // Lines given with a place of their own stay on one line.
        return PdfPageText.of(pdfium.chars().mapToObj(code -> new PdfCharacter(code, 0, 0, 0, 0)).toList(), all);
    }

    private static List<PdfLetter> line(String text) {
        return glyphs(0, text.split(""));
    }

    private static List<PdfLetter> line(String text, double baseline, double x) {
        return glyphs(x, text.split("")).stream().map(each -> new PdfLetter(each.text(), each.x(), each.width(), baseline + 1, each.size())).toList();
    }

    private static List<PdfLetter> glyphs(double x, String... texts) {
        List<PdfLetter> glyphs = new ArrayList<>();
        for (int i = 0; i < texts.length; i++) {
            glyphs.add(new PdfLetter(texts[i], x + i * 5, 5, 0, SIZE));
        }
        return glyphs;
    }
}
