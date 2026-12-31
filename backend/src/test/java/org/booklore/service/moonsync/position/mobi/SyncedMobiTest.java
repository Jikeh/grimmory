package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.ChapterCfi;
import org.booklore.service.moonsync.position.epub.ChapterText;
import org.booklore.service.moonsync.position.epub.EpubCfi;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonRange;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.booklore.service.moonsync.position.epub.MoonChapterAssembly;
import org.booklore.service.moonsync.position.epub.MoonChapterText;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.Failure;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * Positions in books made for one rule each. That they are right in real books is what {@code MoonCfiConverterDeviceTest}
 * (positions from a phone) and {@code MobiRoundTripTest} check.
 */
class SyncedMobiTest {

    @TempDir
    private Path folder;

    /** A book with its Moon+ side, to look positions up by their text. */
    private record Read(SyncedMobi book, MoonCfiConverter converter, MoonChapterAssembly assembly) {

        static Read of(SyncedMobi book) {
            return new Read(book, new MoonCfiConverter(book, MoonRenderMode.DEFAULT), MoonChapterAssembly.of(book.moonFiles()));
        }

        String moonText(int chapter) {
            return MoonChapterText.of(assembly.chapter(chapter).orElseThrow(), book.moonFiles(), MoonRenderMode.DEFAULT).rendered(0).text();
        }

        long chapters() {
            return IntStream.iterate(0, i -> assembly.chapter(i).isPresent(), i -> i + 1).count();
        }

        /** The CFI of the place where Moon+ has a text, after checking that the reader has it there, and the way back. */
        String cfiOf(int chapter, String text) {
            int offset = moonText(chapter).indexOf(text);
            assertThat(offset).as("'%s' in '%s'", text, moonText(chapter)).isNotNegative();
            ReaderPosition reader = converter.toCfi(chapter, 0, offset).orElseThrow();
            assertThat(reader.exact()).isTrue();
            assertThat(reader.href()).isEmpty();
            assertThat(readerText(reader.cfi())).startsWith(text);
            assertThat(converter.toMoon(reader.cfi(), chapter).map(MoonRange::start)).contains(new MoonPoint(chapter, 0, offset, true));
            return reader.cfi();
        }

        String readerText(String cfi) {
            EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
            ChapterText text = book.section(parsed.spine().getLast().index() / 2 - 1).orElseThrow().text();
            return text.segments().stream().map(segment -> segment.node().getWholeText()).collect(Collectors.joining())
                    .substring(new ChapterCfi(text).offset(parsed.start()).orElseThrow());
        }
    }

    private Read read(byte[] book) {
        return Read.of(SyncedMobi.read(TestMobis.write(folder, book)));
    }

    private static Read read(String book) {
        return Read.of(SyncedMobi.read(TestMobis.path(book)));
    }

    // ---- MOBI6 ----

    @Test
    void theReaderCutsAtPageBreaksWhatIsOneFileInMoon() {
        Read book = read(TestMobis.ofText("<p>One two</p><mbp:pagebreak/><p>Three</p><p>Four five</p>"));
        assertThat(book.chapters()).isEqualTo(1);
        assertThat(book.cfiOf(0, "two")).isEqualTo("epubcfi(/6/2!/4/2/1:4)");
        assertThat(book.cfiOf(0, "Three")).isEqualTo("epubcfi(/6/4!/4/2/1:0)");
        assertThat(book.cfiOf(0, "five")).isEqualTo("epubcfi(/6/4!/4/4/1:5)");
    }

    @Test
    void anchorsThatTheReaderPutsInCountAsElements() {
        String text = "<p><a filepos=0000000000>x</a></p><mbp:pagebreak/><p>Before</p><p>The middle of it</p>";
        int middle = text.indexOf("middle");
        Read book = read(TestMobis.ofText(text.replace("0000000000", "%010d".formatted(middle))));
        assertThat(book.cfiOf(0, "The")).isEqualTo("epubcfi(/6/4!/4/4/1:0)");
        assertThat(book.cfiOf(0, "middle")).isEqualTo("epubcfi(/6/4!/4/4/3:0)");
    }

    @Test
    void characterReferencesAndLongCharactersAreOneCharacter() {
        Read book = read(TestMobis.ofText("<p>\u201CQuotes\u201D &amp; &#8212; more \uD83D\uDE00 text</p><mbp:pagebreak/><p>\u00E9t\u00E9 here</p>"));
        assertThat(book.cfiOf(0, "more")).isEqualTo("epubcfi(/6/2!/4/2/1:13)");
        assertThat(book.cfiOf(0, "text")).isEqualTo("epubcfi(/6/2!/4/2/1:21)");
        assertThat(book.cfiOf(0, "here")).isEqualTo("epubcfi(/6/4!/4/2/1:4)");
    }

    /** The reader parses its HTML twice, and each time takes a line break off the start. */
    @Test
    void textThatOnlyOneOfThemKeepsMovesNothingElse() {
        Read book = read(TestMobis.ofText("<pre>\n\nA line</pre><p>After it</p>"));
        assertThat(book.cfiOf(0, "A line")).isEqualTo("epubcfi(/6/2!/4/2/1:0)");
        assertThat(book.cfiOf(0, "After")).isEqualTo("epubcfi(/6/2!/4/4/1:0)");
    }

    /** {@code trySplitChapters}: a book with one chapter is cut at the targets of its links, when these are enough. */
    @Test
    void aBookWithoutContentsHasTheChaptersThatItLinksTo() {
        StringBuilder text = new StringBuilder("<h1>Title</h1>");
        List<String> names = List.of("First", "Second", "Third", "Fourth");
        names.forEach(name -> text.append("<p><a filepos=%s>%s</a></p>".formatted(name.repeat(2).substring(0, 2) + "00000000", name)));
        names.forEach(name -> text.append("<mbp:pagebreak/><h2>").append(name).append(" chapter</h2><p>")
                .append("Text of it. ".repeat(100)).append("End of ").append(name).append("</p>"));
        String filled = names.stream().reduce(text.toString(), (all, name) -> all.replace(name.substring(0, 2) + "00000000",
                "%010d".formatted(text.indexOf("<h2>" + name))));
        Read book = read(TestMobis.ofText(filled));
        assertThat(book.chapters()).isEqualTo(5);
        assertThat(book.cfiOf(3, "Third chapter")).startsWith("epubcfi(/6/8!/4/");
        assertThat(book.cfiOf(4, "End of Fourth")).startsWith("epubcfi(/6/10!/4/");
    }

    @Test
    void theEdgeCaseBooksPlacesAreThoseTheReaderHasThem() {
        // As in the capture of the reader itself (reader/edge-cases-mobi6-valid.mobi.json).
        Read book = read(TestMobis.EDGE_CASES_MOBI6_VALID);
        assertThat(book.cfiOf(2, "One")).isEqualTo("epubcfi(/6/6!/4/4/1:0)");
        assertThat(book.cfiOf(3, "middle of a sentence")).isEqualTo("epubcfi(/6/6!/4/8/5:0)");
        assertThat(book.cfiOf(3, "written in another way")).isEqualTo("epubcfi(/6/6!/4/8/6/1:0)");
    }

    // ---- KF8 ----

    /** The edge cases without the bytes that are no characters, for which there are no positions. */
    private static byte[] validKf8() {
        byte[] book = TestMobis.bytes(TestMobis.EDGE_CASES_KF8);
        return replaced(book, "\u00ED\u00A0\u0080 \u00E2\u0082 \u00C0\u00AF \u00F5 \u00E2\u0082", "xxx xx xx x xx");
    }

    private static byte[] replaced(byte[] book, String bytes, String with) {
        String all = new String(book, StandardCharsets.ISO_8859_1);
        assertThat(all).contains(bytes);
        assertThat(with).hasSameSizeAs(bytes);
        return all.replace(bytes, with).getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void filesOfAKf8BookAreTheReadersSections() {
        Read book = read(validKf8());
        assertThat(book.book().sectionCount()).isEqualTo(7);
        assertThat(book.cfiOf(2, "The first \u2013")).isEqualTo("epubcfi(/6/4!/4/2/2[a]/1:0)");
        assertThat(book.cfiOf(2, "The third.")).isEqualTo("epubcfi(/6/4!/4/2/4/4/1:0)");
    }

    @Test
    void theContentsNameAnIdInAnyScript() {
        byte[] book = replaced(validKf8(), "id=\"open\"", "id=\"op\u00C3\u00A0\""); // UTF-8
        assertThat(read(book).book().moonFiles().navPoints().orElseThrow().get(1).fragment()).isEqualTo("op\u00E0");
    }

    /** What Android's XML parser makes of such contents isn't known: Moon+ numbers the chapters by them, or by the files. */
    @Test
    void aBookWhoseContentsArentXmlHasNoPositions() {
        assertThat(read(validKf8()).assembly().unsupportedReason()).isEmpty();
        Read book = read(replaced(validKf8(), "\u0088Drawings", "\u0088Dra\u0001ings"));
        assertThat(book.assembly().unsupportedReason()).isPresent();
        assertThat(book.converter().toCfi(0, 0, 0)).isEmpty();
        assertThat(book.converter().toMoon("epubcfi(/6/2!/4/4/1:0)")).isEmpty();
    }

    @Test
    void aSectionTheReaderCantShowHasNoPlaces() {
        assertThat(read(validKf8()).book().hasPlaces(0)).isTrue();
        assertThat(read(validKf8()).book().hasPlaces(4)).as("without content").isFalse();
        assertThat(read(validKf8()).converter().toMoon("epubcfi(/6/10!/4/2/1:0)")).isEmpty();

        Read withoutPicture = read(replaced(validKf8(), "A picture: <img src=\"kindle:embed:0001", "A picture: <img src=\"kindle:embed:00VV"));
        assertThat(withoutPicture.book().hasPlaces(0)).isFalse();
        assertThat(withoutPicture.book().hasPlaces(1)).isTrue();
        assertThat(withoutPicture.converter().toMoon("epubcfi(/6/2!/4/4/1:0)")).isEmpty();
        assertThat(withoutPicture.converter().toCfi(0, 0, 0)).isEmpty();
    }

    @Test
    void aBookWithAFixedLayoutHasNoPlaces() {
        // Its title (EXTH 503) replaced by "this book has a fixed layout" (EXTH 122), followed by one that says nothing.
        byte[] book = validKf8();
        int exth = new String(book, StandardCharsets.ISO_8859_1).indexOf("EXTH");
        ByteBuffer buffer = ByteBuffer.wrap(book);
        int length = buffer.getInt(exth + 16);
        assertThat(buffer.getInt(exth + 12)).isEqualTo(503);
        buffer.putInt(exth + 8, 2).putInt(exth + 12, 122).putInt(exth + 16, 12).put(exth + 20, "true".getBytes(StandardCharsets.US_ASCII))
                .putInt(exth + 24, 9999).putInt(exth + 28, length - 12);
        Read fixed = read(book);
        assertThat(IntStream.range(0, 7).filter(fixed.book()::hasPlaces)).isEmpty();
        assertThat(fixed.converter().toCfi(0, 0, 0)).isEmpty();
        assertThat(new MoonHighlightFinder(fixed.converter()).find(inMoon(fixed, fixed.moonText(0).strip().substring(0, 5))).failure()).isEqualTo(Failure.NO_PLACE);
    }

    // ---- What isn't converted ----

    /** Also not by their text, which would say where they are: what comes from such a section can't be sent back to it. */
    @Test
    void highlightsInASectionWithoutPlacesAreLeftOutBothWays() {
        Read book = read(TestMobis.ofText("<p>One two three</p><noscript>x</noscript><mbp:pagebreak/><p>Four five six</p>"));
        assertThat(book.book().hasPlaces(0)).isFalse();
        MoonHighlightFinder finder = new MoonHighlightFinder(book.converter());

        assertThat(finder.find(inMoon(book, "two")).failure()).isEqualTo(Failure.NO_PLACE);
        assertThat(finder.findInMoon("epubcfi(/6/2!/4/2,/1:4,/1:7)", "two").failure()).isEqualTo(Failure.NO_PLACE);

        String five = finder.find(inMoon(book, "five")).place().cfi();
        assertThat(five).isEqualTo("epubcfi(/6/4!/4/2,/1:5,/1:9)");
        assertThat(finder.findInMoon(five, "five").passage().offset()).isEqualTo(book.moonText(0).indexOf("five"));
    }

    /** Moon+ has a single file, but the reader cuts it there. */
    @Test
    void aHighlightOverAPageBreakIsLeftOut() {
        Read book = read(TestMobis.ofText("<p>One two</p><mbp:pagebreak/><p>Three four</p>"));
        String shown = book.moonText(0);
        String over = shown.substring(shown.indexOf("two"), shown.indexOf("Three") + 5);
        assertThat(new MoonHighlightFinder(book.converter()).find(inMoon(book, over)).failure()).isEqualTo(Failure.NO_PLACE);
    }

    private static MoonAnnotationRecord inMoon(Read book, String text) {
        return new MoonAnnotationRecord("1", "A", "/a", "/a", 0, 0, book.moonText(0).indexOf(text), text.length(), 1, 1, "", "", "", "0", "0", "0").withHighlightedText(text);
    }

    @Test
    void positionsAndCfisThatLeadNowhereAreUnresolvable() {
        Read book = read(TestMobis.ofText("<p>One</p><mbp:pagebreak/><p>Two</p>"));
        assertThat(book.converter().toCfi(1, 0, 0)).as("chapter").isEmpty();
        assertThat(book.converter().toCfi(-1, 0, 0)).as("chapter").isEmpty();
        assertThat(book.converter().toCfi(0, 1, 0)).as("split").isEmpty();
        assertThat(book.converter().toCfi(0, 0, -1)).as("offset").isEmpty();
        for (String cfi : List.of("epubcfi(/6/6!/4/2/1:0)", "epubcfi(/6/4!/4/8/1:0)", "epubcfi(/6/4!/4/2/1:99)", "filepos:0000000001", "")) {
            assertThat(book.converter().toMoon(cfi)).as(cfi).isEmpty();
        }
    }

    @Test
    void aBookWhoseTextInMoonIsntKnownIsRefused() {
        assertThatThrownBy(() -> SyncedMobi.read(TestMobis.path(TestMobis.EDGE_CASES_MOBI6))).as("bytes that are no characters")
                .isInstanceOf(MobiContentException.class);
        assertThatThrownBy(() -> SyncedMobi.read(TestMobis.write(folder, "not a real mobi file".getBytes(StandardCharsets.US_ASCII))))
                .isInstanceOf(MobiContentException.class);
        MoonCfiConverter kf8 = read(TestMobis.EDGE_CASES_KF8).converter();
        assertThat(kf8.toCfi(0, 0, 0)).as("a KF8 book with such bytes in one of its files").isEmpty();
        assertThat(kf8.toMoon("epubcfi(/6/2!/4/2/1:0)")).isEmpty();
    }

    @Test
    void theShareOfTheBookBeforeAPlaceIsCountedInBytes() {
        // Sections of 10 and 31 bytes, the second with the page break.
        Read book = read(TestMobis.ofText("<p>One</p><mbp:pagebreak/><p>12345678</p>"));
        assertThat(book.converter().fraction("epubcfi(/6/2!/4/2/1:0)")).hasValue(0);
        assertThat(book.converter().fraction("epubcfi(/6/4!/4/2/1:0)")).hasValue(10.0 / 41);
        assertThat(book.converter().fraction("epubcfi(/6/4!/4/2/1:4)")).hasValue((10 + 31 / 2.0) / 41);
    }

    // ---- readsync's tests (test_moon_mobi_util.py, mobi_cfi.test.js) on its fixture ----
    // Not here, as there is nothing like it: a .po without a chapter (a PDF's), and a negative length for the CFI to cover
    // (readsync's charSpan). A range from the anchor at 70819 on isn't made here either; one is read below. A KF8 book, and a
    // book without contents, are unresolvable in readsync; here they are resolved, as the tests above show. A file that is no
    // MOBI book is above, too.

    private static Read hitchhikersGuide() {
        String fixtures = System.getenv("MOON_READSYNC_FIXTURES");
        assumeThat(fixtures).as("readsync's hitchhikers_guide.mobi (set MOON_READSYNC_FIXTURES)").isNotBlank();
        return Read.of(SyncedMobi.read(Path.of(fixtures, "hitchhikers_guide.mobi")));
    }

    /**
     * {@code real_fixture_resolves_canonical_chapter_index_to_filepos_sample} and {@code generateMobiCfi resolves the real
     * fixture filepos to a stable point CFI}: {@code 39@0#0}, whose heading is "34", in section 40. readsync gives the start
     * of the section, {@code /4}.
     */
    @Test
    void readsyncsRealPositionLeadsToItsChapter() {
        Read book = hitchhikersGuide();
        assertThat(book.moonText(39).strip()).startsWith("34");
        ReaderPosition reader = book.converter().toCfi(39, 0, 0).orElseThrow();
        assertThat(reader.cfi()).startsWith("epubcfi(/6/82!/4/");
        assertThat(book.readerText(reader.cfi())).startsWith("34");
        MoonPoint back = book.converter().toMoon(reader.cfi()).orElseThrow().start();
        assertThat(book.moonText(39).substring(0, back.offset())).isBlank();
        assertThat(back.chapter()).isEqualTo(39);
        assertThat(book.readerText("epubcfi(/6/82!/4)").replaceFirst("^[\\s\u00A0]+", "")).as("where readsync's CFI leads").startsWith("34");
    }

    /** {@code real_fixture_chapter_list_matches_known_entry_count_and_sample}, and the fixture's count of sections. */
    @Test
    void readsyncsRealBookHasItsChaptersAndSections() {
        Read book = hitchhikersGuide();
        assertThat(book.chapters()).isEqualTo(201);
        assertThat(book.book().sectionCount()).isEqualTo(248);
        assertThat(book.book().moonFiles().navPoints().orElseThrow().get(39).fragment()).isEqualTo("0000351781");
    }

    /**
     * {@code real_fixture_offset_is_added_to_chapter_base_filepos}, with offset 5 in chapter 0: here an offset counts Moon+'s
     * characters, not bytes [device: {@code alice-mobi.json}].
     */
    @Test
    void readsyncsRealOffsetCountsFromTheChaptersStart() {
        Read book = hitchhikersGuide();
        String text = book.moonText(0);
        assertThat(book.readerText(book.converter().toCfi(0, 0, 5).orElseThrow().cfi())).startsWith(text.substring(5, text.indexOf('\n', 5)));
    }

    /** {@code generateMobiCfi with a charSpan produces a range CFI covering that many characters}: read, not made, here. */
    @Test
    void aRangeInReadsyncsRealBookIsReadAtBothEnds() {
        Read book = hitchhikersGuide();
        String from = book.cfiOf(39, "The aircar");
        String to = book.cfiOf(39, "rocketed them");
        String parent = "/6/82!/4";
        String range = "epubcfi(" + parent + "," + from.substring(("epubcfi(" + parent).length(), from.length() - 1) + ","
                + to.substring(("epubcfi(" + parent).length(), to.length() - 1) + ")";
        MoonRange moon = book.converter().toMoon(range).orElseThrow();
        assertThat(book.moonText(39).substring(moon.start().offset(), moon.end().offset())).isEqualTo("The aircar ");
    }

    /** {@code generateMobiCfi resolves a real anchor-backed filepos to the exact anchor position}: 70819, in section 10. */
    @Test
    void readsyncsRealAnchorLeadsToMoonsCharacterThere() {
        Read book = hitchhikersGuide();
        MoonRange moon = book.converter().toMoon("epubcfi(/6/22!/4/32/4)").orElseThrow();
        assertThat(book.converter().toCfi(moon.start().chapter(), moon.start().split(), moon.start().offset()).orElseThrow().cfi())
                .startsWith("epubcfi(/6/22!/4/32/4/");
    }

    /**
     * {@code real_fixture_out_of_range_chapter_index}, {@code negative_offset}, {@code nonzero_sub_index} (here: of a chapter
     * that isn't split) and {@code rejects a filepos beyond the end of the book}.
     */
    @Test
    void readsyncsUnresolvablePositionsAreUnresolvable() {
        Read book = hitchhikersGuide();
        assertThat(book.converter().toCfi(999_999, 0, 0)).isEmpty();
        assertThat(book.converter().toCfi(0, 0, -1)).isEmpty();
        assertThat(book.converter().toCfi(39, 1, 0)).isEmpty();
        assertThat(book.converter().toMoon("epubcfi(/6/498!/4/2/1:0)")).isEmpty();
    }
}
