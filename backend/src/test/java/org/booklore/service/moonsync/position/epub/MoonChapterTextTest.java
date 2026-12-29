package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonChapterText.ChunkPosition;
import org.booklore.service.moonsync.position.epub.MoonChapterText.SpinePosition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link MoonChapterText}: Moon+ positions ↔ spine-file plain offsets, on small books. The first book is readsync's
 * {@code tests/unit/test_epub_moon_offset.py} fixture, its tests adapted (deviation: a Moon+ offset counts from the
 * start of Moon+'s chapter, which Moon+ renders on its own, not from the chapter's anchor in a rendering of the whole
 * spine file; readsync's "5 → 18" is 19 here, the heading's own text having no line break inside). Two more deviations:
 * an offset past the text gives its end, not exact, where readsync gives nothing, and so does the end of the file the
 * other way ({@code select_chunk_containing} is half open): a range's end is a position too. readsync's test of a book
 * that can't be downloaded has no counterpart, as this class reads no book.
 */
class MoonChapterTextTest {

    private static final String BODY = "<html><body><p>Part one text.</p><h2 id=\"part2\">Part two</h2>"
            + "<p>Part two text.</p></body></html>";

    @TempDir
    Path dir;

    private MoonChapterText chapter(int number, Map<String, String> files, String navPoints) {
        String[] names = files.keySet().toArray(String[]::new);
        EpubPackage epub = EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(true, names), TestEpubs.ncx(navPoints), files));
        return MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(number).orElseThrow(), epub, MoonRenderMode.DEFAULT);
    }

    @Test
    void withoutTrimmingTheOffsetsPassEveryLineBreakAndBlankLine() {
        EpubPackage epub = EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(false, "a.xhtml"), null,
                Map.of("a.xhtml", "<html><body><p>one</p><p>&nbsp;</p><p>two</p></body></html>")));
        MoonChapterText text = MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(0).orElseThrow(), epub,
                new MoonRenderMode(false, false));
        assertThat(text.rendered(0).text()).isEqualTo("one\n\n\u00a0\n\ntwo");
        assertThat(text.toSpine(0, 2)).contains(new SpinePosition(0, 2, true));
        assertThat(text.toSpine(0, 5)).contains(new SpinePosition(0, 3, true));
        assertThat(text.toSpine(0, 8)).contains(new SpinePosition(0, 4, true));
        assertThat(text.toMoon(0, 3)).contains(new ChunkPosition(0, 5, true));
        assertThat(text.toMoon(0, 4)).contains(new ChunkPosition(0, 8, true));
        assertThat(text.toMoon(0, 6)).contains(new ChunkPosition(0, 10, true));
    }

    /**
     * {@code Epub.getPageListTitle}: by the number in the page's name, not by where it leads. {@code Epub.getChaptersFromToc} stops before the list at an
     * {@code <a>} without {@code href}, and at a {@code <nav>} without {@code epub:type}.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "<nav epub:type='toc'><ol><li><a href='a.xhtml'>One</a></li><li><a href='b.xhtml'>Two</a></li></ol></nav>            | p. 5",
            "<nav epub:type='toc'><ol><li><a href='a.xhtml'>One</a></li><li><a>Two</a></li></ol></nav>                           | Page 5",
            "<nav epub:type='toc'><ol><li><a href='a.xhtml'>One</a></li><li><a href='b.xhtml'>Two</a></li></ol></nav><nav></nav> | Page 5"})
    void aPrintPageIsCalledAsInTheListOfPages(String toc, String shown) {
        String nav = """
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body>""" + toc + """
                <nav epub:type="page-list"><ol><li><a href="a.xhtml#x">iv</a></li><li><a href="a.xhtml#y"> p. 5 </a></li>
                <li><a href="gone.xhtml">6</a></li><li><a href="b.xhtml">p. 5 again</a></li></ol></nav></body></html>""";
        Map<String, String> files = Map.of("a.xhtml", "<html><body><p>one</p><a id=\"page5\"></a><p>two</p><a id=\"page6\"></a></body></html>",
                "b.xhtml", "<html><body><p>three</p></body></html>", "nav.xhtml", nav);
        String opf = TestEpubs.opf(true, "a.xhtml", "b.xhtml").replace("</manifest>",
                "<item id=\"nav\" href=\"nav.xhtml\" properties=\"nav\" media-type=\"application/xhtml+xml\"/></manifest>");
        String ncx = TestEpubs.ncx(TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "b.xhtml"));

        EpubPackage epub = EpubPackage.read(TestEpubs.epub(dir, opf, ncx, files));

        assertThat(MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(0).orElseThrow(), epub, MoonRenderMode.DEFAULT).rendered(0).text())
                .startsWith("one\n\n" + shown + " \ntwo\n\nPage 6");
    }

    private MoonChapterText partTwo() {
        return chapter(1, Map.of("chapter1.xhtml", BODY), TestEpubs.navPoint("1", "One", "chapter1.xhtml")
                + TestEpubs.navPoint("2", "Two", "chapter1.xhtml#part2"));
    }

    @Test
    void theChapterIsRenderedFromItsOwnStart() {
        assertThat(partTwo().rendered(0).text()).isEqualTo("Part two\n\nPart two text.");
    }

    @Test
    void offsetZeroIsTheChaptersAnchor() {
        assertThat(partTwo().toSpine(0, 0)).contains(new SpinePosition(0, 14, true));
    }

    @Test
    void aMoonOffsetIsTranslatedNotAdded() {
        MoonChapterText text = partTwo();
        assertThat(text.toSpine(0, 5)).contains(new SpinePosition(0, 19, true));
        // "Part two\n\nPart two text.": past the heading's two line breaks, 10 is the paragraph's first character.
        assertThat(text.toSpine(0, 10)).contains(new SpinePosition(0, 22, true));
        assertThat(text.toSpine(0, 12)).contains(new SpinePosition(0, 24, true));
    }

    @Test
    void aLineBreakMoonInsertedMapsToTheNextCharacter() {
        assertThat(partTwo().toSpine(0, 8)).contains(new SpinePosition(0, 22, true));
        assertThat(partTwo().toSpine(0, 9)).contains(new SpinePosition(0, 22, true));
    }

    @Test
    void anOffsetPastTheTextIsItsEndButNotExact() {
        MoonChapterText text = partTwo();
        int end = text.rendered(0).text().length();
        assertThat(text.toSpine(0, end)).contains(new SpinePosition(0, 36, true));
        assertThat(text.toSpine(0, end + 1)).contains(new SpinePosition(0, 36, false));
        assertThat(text.toSpine(0, 20_000)).contains(new SpinePosition(0, 36, false));
    }

    @Test
    void aCharacterAfterAPrintPageNumberIsNotExactInMoon() {
        MoonChapterText text = chapter(0, Map.of("a.xhtml",
                "<html><body><p>abc</p><p><a id=\"page12\"></a>def</p></body></html>"), "");
        assertThat(text.rendered(0).exactLength()).isEqualTo(4);
        assertThat(text.toMoon(0, 2)).contains(new ChunkPosition(0, 2, true));
        assertThat(text.toMoon(0, 3)).contains(new ChunkPosition(0, "abc\n\nPage 12 \n".length(), false));
        assertThat(text.toSpine(0, 4)).contains(new SpinePosition(0, 3, true)); // the number stands before "def"
    }

    @Test
    void aChunkThatDoesNotExistIsNoPosition() {
        assertThat(partTwo().toSpine(1, 5)).isEmpty();
        assertThat(partTwo().toSpine(-1, 5)).isEmpty();
        assertThat(partTwo().toSpine(0, -1)).isEmpty();
    }

    @Test
    void spineOffsetsMapBackToTheChapter() {
        MoonChapterText text = partTwo();
        assertThat(text.toMoon(0, 14)).contains(new ChunkPosition(0, 0, true));
        assertThat(text.toMoon(0, 19)).contains(new ChunkPosition(0, 5, true));
        assertThat(text.toMoon(0, 22)).contains(new ChunkPosition(0, 10, true));
        assertThat(text.toMoon(0, 5)).isEmpty(); // chapter 0's text
        assertThat(text.toMoon(1, 0)).isEmpty();
    }

    @Test
    void aRangesEndIsConvertedByItsLastCharacter() {
        MoonChapterText text = chapter(0, Map.of("a.xhtml", "<html><body><p>First</p><p>Second</p></body></html>"), "");
        assertThat(text.rendered(0).text()).isEqualTo("First\nSecond");
        assertThat(text.toMoon(0, 4)).contains(new ChunkPosition(0, 4, true)); // so "First" ends at 5
        assertThat(text.toMoon(0, 5)).contains(new ChunkPosition(0, 6, true)); // the character after it
    }

    @Test
    void aSplitChapterRestartsItsOffsetsInEachChunk() {
        String body = "<html><body><p>" + "x".repeat(MoonSplit.SPLIT_TRIGGER) + "</p><p>second</p></body></html>";
        MoonChapterText text = chapter(0, Map.of("big.xhtml", body), TestEpubs.navPoint("1", "Big", "big.xhtml")
                + TestEpubs.navPoint("2", "Other", "big.xhtml#none"));
        assertThat(text.chunkCount()).isEqualTo(2);
        assertThat(text.rendered(0).text()).endsWith("x\n[1/2]");
        assertThat(text.rendered(1).text()).isEqualTo("second");
        assertThat(text.toSpine(1, 0)).contains(new SpinePosition(0, MoonSplit.SPLIT_TRIGGER, true));
        // The end of chunk 0 and the start of chunk 1 are the same file offset: it belongs to chunk 1.
        assertThat(text.toMoon(0, MoonSplit.SPLIT_TRIGGER)).contains(new ChunkPosition(1, 0, true));
        assertThat(text.toMoon(0, 3)).contains(new ChunkPosition(0, 3, true));
    }

    /** A chunk can end with a file's markup without any of its text, which then starts the next chunk. */
    @Test
    void textAfterMarkupThatEndsAChunkIsInTheNextChunk() {
        String paragraphs = "<p>" + "x".repeat(MoonSplit.SPLIT_TRIGGER) + "</p>";
        Map<String, String> files = new LinkedHashMap<>();
        files.put("a.xhtml", "<html><body>" + paragraphs + "</body></html>");
        files.put("b.xhtml", "<html><body><div><p>Second file</p></div></body></html>");
        files.put("c.xhtml", "<html><body><p>C</p></body></html>");
        MoonChapterText twoFiles = chapter(0, files, TestEpubs.navPoint("1", "A", "a.xhtml")
                + TestEpubs.navPoint("2", "C", "c.xhtml"));
        assertThat(twoFiles.rendered(1).text()).isEqualTo("Second file");
        assertThat(twoFiles.toSpine(1, 0)).contains(new SpinePosition(1, 0, true));
        assertThat(twoFiles.toMoon(1, 0)).contains(new ChunkPosition(1, 0, true));

        // Moon+ removes the comment, which leaves two pieces of the file, the second starting before the cut.
        String body = "<html><body>" + paragraphs + "<!-- c --><div><p>Second part</p></div></body></html>";
        MoonChapterText oneFile = chapter(0, Map.of("big.xhtml", body), TestEpubs.navPoint("1", "Big", "big.xhtml")
                + TestEpubs.navPoint("2", "Other", "big.xhtml#none"));
        assertThat(oneFile.rendered(1).text()).isEqualTo("Second part");
        assertThat(oneFile.toMoon(0, MoonSplit.SPLIT_TRIGGER)).contains(new ChunkPosition(1, 0, true));
        assertThat(oneFile.toMoon(0, MoonSplit.SPLIT_TRIGGER + 4)).contains(new ChunkPosition(1, 4, true));
    }

    /**
     * An HTML parser moves a table's text outside its cells in front of the table, in the whole file also the text
     * after the place where a chapter starts: "two words" is the file's text from 12 on, not from 10.
     */
    @Test
    void aChapterThatStartsInATableWithLooseTextIsMappedByWhereItsTextIsWritten() {
        MoonChapterText text = chapter(1, Map.of("a.xhtml", "<html><body><p>before</p><table><tr><td>one</td></tr>&nbsp;"
                        + "<tr id=\"c2\"><td>two words</td></tr>&nbsp;<tr><td>three</td></tr>&nbsp;</table><p>after</p></body></html>"),
                TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", "a.xhtml#c2"));
        assertThat(text.rendered(0).text()).startsWith("two words");
        assertThat(text.toSpine(0, 0)).contains(new SpinePosition(0, 12, true));
        assertThat(text.toSpine(0, 4)).contains(new SpinePosition(0, 16, true));
        assertThat(text.toMoon(0, 12)).contains(new ChunkPosition(0, 0, true));
        assertThat(text.toMoon(0, 9)).isEmpty(); // "one" is the first chapter's, though loose text of this one ends there
    }

    @Test
    void aTableWithLooseTextCutIntoChunksIsMappedByWhereItsTextIsWritten() {
        String body = "<html><body><table>" + IntStream.range(0, 3000)
                .mapToObj(i -> "&#13;\n<tr>&#13;\n<td>row number " + i + "</td>&#13;\n</tr>").collect(Collectors.joining())
                + "</table></body></html>";
        MoonChapterText text = chapter(0, Map.of("big.xhtml", body), TestEpubs.navPoint("1", "Big", "big.xhtml")
                + TestEpubs.navPoint("2", "Other", "big.xhtml#none"));
        String plain = TestEpubs.plainText(body);
        assertThat(text.chunkCount()).isEqualTo(2);
        for (int split = 0; split < 2; split++) {
            String row = split == 0 ? "row number 5" : "row number 2500";
            int moon = text.rendered(split).text().indexOf(row);
            int spine = plain.indexOf(row);
            assertThat(text.toSpine(split, moon)).map(SpinePosition::offset).contains(spine);
            assertThat(text.toMoon(0, spine)).map(ChunkPosition::split).contains(split);
            assertThat(text.toMoon(0, spine)).map(ChunkPosition::offset).contains(moon);
        }
    }

    /** The file's text is "LooseCellNext.": what an HTML parser put first, Moon+ shows after the cell. */
    @Test
    void aTablesLooseTextIsNowhereExact() {
        MoonChapterText text = chapter(0, Map.of("a.xhtml", "<html><body><p>Before</p><table><tr><td>Cell</td></tr>Loose</table>"
                + "<p>Next.</p></body></html>"), "");
        assertThat(text.toMoon(0, 5)).contains(new ChunkPosition(0, 5, true));
        for (int loose = 6; loose < 11; loose++) {
            assertThat(text.toMoon(0, loose)).map(ChunkPosition::exact).contains(false);
        }
        assertThat(text.toSpine(0, text.rendered(0).text().indexOf("Loose"))).map(SpinePosition::exact).contains(false);
    }

    /** The parsers read the loose text differently too, so the move can't be seen from its characters. */
    @ParameterizedTest
    @ValueSource(strings = {
            "<table><tr><td>Cell</td></tr>I <3 you</table>",
            "<table><tr><td>Cell</td></tr><p>I <3 you</p></table>",
            "<table><tr><td>Cell</td></tr>&COPY; 2010</table>",
            "<table><tr><td>Cell</td></tr><xmp>a &amp; b</xmp></table>",
            "<table><tr>&COPY; 2010<td>Cell</td></tr></table>"})
    void looseTextTheParsersReadDifferentlyIsNotExact(String table) {
        MoonChapterText text = chapter(0, Map.of("a.xhtml",
                "<html><body><p>Before</p>" + table + "<p>Next.</p></body></html>"), "");
        assertThat(text.toMoon(0, 5)).contains(new ChunkPosition(0, 5, true));
        assertThat(text.toMoon(0, 6)).map(ChunkPosition::exact).contains(false);
    }

    /** Only TagSoup knows CDATA sections in HTML, and only Moon+'s reads on after {@code ]]]>}. */
    @ParameterizedTest
    @ValueSource(strings = {"<![CDATA[x>y]]>", "<![CDATA[b]]]>", "<![CDATA[b]]>", "<![>l", "<![> <img src=\"x.png\"/>"})
    void nothingAfterTextOnlyMoonsParserReadsIsExact(String markup) {
        MoonChapterText text = chapter(0, Map.of("a.xhtml", "<html><body><p>a</p>" + markup + "<p>bcd</p></body></html>"), "");
        assertThat(text.toMoon(0, 0)).contains(new ChunkPosition(0, 0, true));
        for (int moon = 1; moon < text.rendered(0).text().length(); moon++) {
            assertThat(text.toSpine(0, moon).filter(SpinePosition::exact)).isEmpty();
        }
        assertThat(text.toMoon(0, 1)).map(ChunkPosition::exact).contains(false);
    }

    /** In the whole file all of it is the text area's text; the second chapter alone has a script, which Moon+ shows. */
    @Test
    void aScriptThatIsTextInItsFileIsNotExact() {
        Map<String, String> files = Map.of("a.xhtml",
                "<html><body><p>one</p><textarea>two<p id=\"x\">three</p><script>four</script></body></html>");
        MoonChapterText text = chapter(1, files,
                TestEpubs.navPoint("1", "A", "a.xhtml") + TestEpubs.navPoint("2", "B", "a.xhtml#x"));
        int four = text.rendered(0).text().indexOf("four");
        assertThat(four).isPositive();
        String plain = TestEpubs.plainText(files.get("a.xhtml"));
        assertThat(text.toSpine(0, text.rendered(0).text().indexOf("three"))).map(SpinePosition::offset).contains(plain.indexOf("three"));
        for (int moon = four; moon < four + 4; moon++) {
            assertThat(text.toSpine(0, moon).filter(SpinePosition::exact)).isEmpty();
        }
    }

    /** Where Moon+ only inserts something, the uncertain text's first character still is the plain text's next one. */
    @Test
    void theFirstCharacterTheParsersReadDifferentlyIsNotExact() {
        MoonChapterText lessThan = chapter(0, Map.of("a.xhtml",
                "<html><body><p>One.</p><p>I <3 you all, said she.</p><p>Next.</p></body></html>"), "");
        assertThat(lessThan.toSpine(0, 4)).map(SpinePosition::exact).contains(true);
        assertThat(lessThan.toSpine(0, 5)).map(SpinePosition::exact).contains(false);

        MoonChapterText raw = chapter(0, Map.of("a.xhtml",
                "<html><body><p>x</p><xmp>a &amp; b</xmp><p>y</p></body></html>"), "");
        assertThat(raw.toSpine(0, 0)).contains(new SpinePosition(0, 0, true));
        assertThat(raw.toSpine(0, 2)).map(SpinePosition::exact).contains(false);
    }

    /** Without the comment, the newline comes right after {@code <pre>}, where an HTML parser drops it. */
    @Test
    void aNewlineDroppedAfterARemovedCommentMovesNothing() {
        String file = "<html><body><p>one two</p><pre><!-- c -->\ncode here</pre><p>three four</p></body></html>";
        MoonChapterText text = chapter(0, Map.of("a.xhtml", file), "");
        String plain = TestEpubs.plainText(file);
        for (String words : List.of("one two", "code here", "three four")) {
            int moon = text.rendered(0).text().indexOf(words);
            int spine = plain.indexOf(words);
            assertThat(text.toSpine(0, moon)).map(SpinePosition::offset).contains(spine);
            assertThat(text.toMoon(0, spine)).map(ChunkPosition::offset).contains(moon);
        }
    }

    @Test
    void windowsLineEndsAndCharacterReferencesAreMappedToo() {
        String file = "<html>\r\n<body>\r\n<p>a &amp; b\r\nc</p>\r\n<!-- c -->\r\n<p>d &eacute;&#13; e</p>\r\n</body></html>";
        MoonChapterText text = chapter(0, Map.of("a.xhtml", file), "");
        String plain = TestEpubs.plainText(file);
        for (String character : List.of("a", "&", "b", "c", "d", "\u00E9", "e")) {
            int moon = text.rendered(0).text().indexOf(character);
            assertThat(text.toSpine(0, moon)).map(SpinePosition::offset).contains(plain.indexOf(character));
            assertThat(text.toMoon(0, plain.indexOf(character))).map(ChunkPosition::offset).contains(moon);
        }
    }

    @Test
    void theEndOfAChunkIsItsLastFilesWhenOnlyMoonsMarkupFollows() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("a.xhtml", "<html><body><p>one</p><img src=\"x.png\"/></body></html>");
        files.put("b.xhtml", "<html><body></body></html>");
        files.put("c.xhtml", "<html><body><p>C</p></body></html>");
        MoonChapterText text = chapter(0, files, TestEpubs.navPoint("1", "A", "a.xhtml")
                + TestEpubs.navPoint("2", "C", "c.xhtml"));
        assertThat(text.rendered(0).text()).isEqualTo("one\n\uFFFC");
        assertThat(text.toSpine(0, 4)).map(SpinePosition::spineIndex).contains(0);
        assertThat(text.toSpine(0, 4)).map(SpinePosition::offset).contains(3);
        assertThat(text.toMoon(0, 3)).isPresent();
    }

    @Test
    void blanksThatStartAChunkAreGoneUnderACarriedDivThatKeepsWhiteSpace() {
        String x = "x".repeat(MoonSplit.SPLIT_TRIGGER);
        String body = "<html><body><div style=\"white-space:pre-wrap\">" + x + "<i>y</i>  \n ab<b>c</b></div></body></html>";
        MoonChapterText text = chapter(0, Map.of("big.xhtml", body), TestEpubs.navPoint("1", "Big", "big.xhtml")
                + TestEpubs.navPoint("2", "Other", "big.xhtml#none"));
        assertThat(text.chunkCount()).isEqualTo(2);
        int cut = MoonSplit.SPLIT_TRIGGER; // after the <i>
        assertThat(text.rendered(1).text()).isEqualTo("y  \n abc");
        assertThat(text.toSpine(1, 0)).contains(new SpinePosition(0, cut, true));

        String blanks = body.replace("<i>y</i>", "<i>");
        MoonChapterText blank = chapter(0, Map.of("big.xhtml", blanks), TestEpubs.navPoint("1", "Big", "big.xhtml")
                + TestEpubs.navPoint("2", "Other", "big.xhtml#none"));
        assertThat(blank.rendered(1).text()).isEqualTo("abc");
        assertThat(blank.toSpine(1, 0)).contains(new SpinePosition(0, cut + 4, true));
        assertThat(blank.toMoon(0, cut + 5)).contains(new ChunkPosition(1, 1, true));
    }

    @Test
    void aFileMoonAppendsToTheChapterMapsToItsOwnSpineIndex() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("a.xhtml", "<html><body><p>A text</p></body></html>");
        files.put("b.xhtml", "<html><body><p>B text</p></body></html>");
        files.put("c.xhtml", "<html><body><p>C text</p></body></html>");
        MoonChapterText text = chapter(0, files, TestEpubs.navPoint("1", "A", "a.xhtml")
                + TestEpubs.navPoint("2", "C", "c.xhtml"));
        String rendered = text.rendered(0).text();
        assertThat(rendered).isEqualTo("A text\nB text");
        int b = rendered.indexOf('B');
        assertThat(text.toSpine(0, b)).contains(new SpinePosition(1, 0, true));
        assertThat(text.toSpine(0, 2)).contains(new SpinePosition(0, 2, true));
        assertThat(text.toMoon(1, 2)).contains(new ChunkPosition(0, b + 2, true));
        assertThat(text.toMoon(2, 0)).isEmpty();
    }

    /**
     * A file starting with a BOM: the parser opens the body at it, as jsdom does, so the head's white space is body
     * text and Moon+'s chapter starts after it.
     */
    @Test
    void textBeforeTheBodyTagCountsInTheSpineFilesOffsets() {
        String file = "\uFEFF<html>\n<head> <title>t</title></head>\n<body><p>A text</p></body></html>";
        MoonChapterText text = chapter(0, Map.of("a.xhtml", file), TestEpubs.navPoint("1", "A", "a.xhtml")
                + TestEpubs.navPoint("2", "None", "a.xhtml#none"));
        String plain = TestEpubs.plainText(file);
        int start = plain.indexOf("A text");
        assertThat(start).isPositive();
        assertThat(text.rendered(0).text()).isEqualTo("A text");
        assertThat(text.toSpine(0, 2)).contains(new SpinePosition(0, start + 2, true));
        assertThat(text.toMoon(0, start + 2)).contains(new ChunkPosition(0, 2, true));
    }

    /** {@code <title/>} is an open tag in HTML and swallows the file: it has no plain text to point into. */
    @Test
    void aFileWithoutPlainTextIsNoSpinePosition() {
        String file = "<html><head><title/></head><body><p>A text</p></body></html>";
        MoonChapterText text = chapter(0, Map.of("a.xhtml", file), TestEpubs.navPoint("1", "A", "a.xhtml")
                + TestEpubs.navPoint("2", "None", "a.xhtml#none"));
        assertThat(text.rendered(0).text()).isEqualTo("A text");
        assertThat(text.toSpine(0, 2)).isEmpty();
        assertThat(text.toMoon(0, 2)).isEmpty();
    }

    @Test
    void aPictureInACommentIsNone() {
        assertThat(MoonChapterText.pictureTags("<img/><!-- <img/> --><IMAGE/><!----><imgs/><img/>")).containsExactly(0, 21, 43);
        assertThat(MoonChapterText.pictureTags("<!-- <img/> --><!-- <img/> <!-- --><img/>")).containsExactly(35);
        assertThat(MoonChapterText.pictureTags("<!-- a --><!-- never ends <img/>")).containsExactly(26);
    }

    /** It takes hours to look for the end of each up to the end of the file. */
    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void commentsWithoutAnEndTakeNoTime() {
        String comments = "<!--".repeat(1_000_000);
        assertThat(MoonChapterText.pictureTags(comments + "<img/>" + comments)).containsExactly(4_000_000);
    }

    @Test
    void textMoonInsertedItselfIsNoSpinePosition() {
        // An ID chapter left empty becomes Moon+'s own <center><h2>title</h2></center> (MoonChapterAssemblyTest).
        Map<String, String> files = new LinkedHashMap<>();
        files.put("a.xhtml", "<html><body><p>one</p><span id=\"p2\"></span></body></html>");
        files.put("b.xhtml", "<html><body><p>b</p></body></html>");
        MoonChapterText text = chapter(1, files, TestEpubs.navPoint("1", "One", "a.xhtml")
                + TestEpubs.navPoint("2", "Chapter 2", "a.xhtml#p2") + TestEpubs.navPoint("3", "B", "b.xhtml"));
        assertThat(text.rendered(0).text()).isEqualTo("Chapter 2");
        assertThat(text.toSpine(0, 0)).isEmpty();
    }
}
