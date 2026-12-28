package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

    @Test
    void doesNotFindItAnywhereElse() {
        assertThat(passages.distance(cfi, 15, 0, PAGE_13 + 1, 0)).isEmpty();
        assertThat(passages.distance(cfi, 15, 0, PAGE_13 + 70, 60)).isEmpty();
        assertThat(passages.distance(cfi, 14, 0, PAGE_13, 60)).isEmpty();
    }
}
