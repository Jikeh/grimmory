package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Books made to take far more memory or time than their size: they are refused, or read as quickly as others. */
@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD) // a search through a text takes no notice of an interrupt
class MobiLimitsTest {

    @TempDir
    private Path folder;

    private MobiBook read(byte[] book) {
        return MobiBook.read(TestMobis.write(folder, book));
    }

    /** Tables in which each byte is the code of a phrase: 0xFF of the first, 0xFE of the second… */
    private static byte[] tables() {
        ByteBuffer huff = ByteBuffer.allocate(24 + 1024 + 256).put("HUFF".getBytes(StandardCharsets.US_ASCII))
                .putInt(24).putInt(24).putInt(24 + 1024).position(24);
        for (int i = 0; i < 256; i++) {
            huff.putInt(0xFF << 8 | 0x80 | 8);
        }
        return huff.array();
    }

    /** @param phrases plain text, or for an {@code int[]} the numbers of the phrases it is made of */
    private static byte[] dictionary(Object... phrases) {
        ByteBuffer cdic = ByteBuffer.allocate(16 + 1024).put("CDIC".getBytes(StandardCharsets.US_ASCII))
                .putInt(16).putInt(phrases.length).putInt(8);
        int at = 2 * phrases.length;
        for (int i = 0; i < phrases.length; i++) {
            byte[] stored = phrases[i] instanceof int[] numbers ? codes(numbers) : ((String) phrases[i]).getBytes(StandardCharsets.UTF_8);
            cdic.putShort(16 + 2 * i, (short) at);
            cdic.putShort(16 + at, (short) (stored.length | (phrases[i] instanceof String ? 0x8000 : 0)));
            cdic.put(18 + at, stored);
            at += 2 + stored.length;
        }
        return cdic.array();
    }

    private static byte[] codes(int... numbers) {
        ByteArrayOutputStream codes = new ByteArrayOutputStream();
        Arrays.stream(numbers).forEach(number -> codes.write(0xFF - number));
        return codes.toByteArray();
    }

    @Test
    void phrasesOfPhrasesAreRead() {
        byte[] book = TestMobis.ofRecords(TestMobis.header(MobiHeader.HUFF_CDIC, 1, 2), codes(2, 0), tables(),
                dictionary("one ", "two ", new int[] {0, 1, 1}));
        assertThat(read(book).sections()).singleElement().extracting(MobiSection::html).isEqualTo("one two two one ");
    }

    @Test
    void aPhraseThatContainsItselfIsRefused() {
        for (Object[] circle : new Object[][] {{new int[] {0}}, {new int[] {2}, "x", new int[] {0}}, {new int[] {1}, new int[] {0}}}) {
            byte[] book = TestMobis.ofRecords(TestMobis.header(MobiHeader.HUFF_CDIC, 1, 2), codes(circle.length - 1), tables(), dictionary(circle));
            assertThatThrownBy(() -> read(book)).isInstanceOf(MobiContentException.class).hasMessageContaining("contain each other");
        }
    }

    /** Each phrase is the one before it twice: 21 of them make a megabyte. */
    private static Object[] doubled(int phrases) {
        return IntStream.range(0, phrases).mapToObj(i -> i == 0 ? "x" : (Object) new int[] {i - 1, i - 1}).toArray();
    }

    @Test
    void aRecordOfMoreThanAMegabyteIsRefused() {
        byte[] book = TestMobis.ofRecords(TestMobis.header(MobiHeader.HUFF_CDIC, 1, 2), codes(24), tables(), dictionary(doubled(25)));
        assertThatThrownBy(() -> read(book)).isInstanceOf(MobiContentException.class).hasMessageContaining("a record of more than");
    }

    @Test
    void smallRecordsThatTogetherMakeGigabytesAreRefused() {
        byte[][] records = new byte[3003][];
        Arrays.fill(records, codes(20));
        records[0] = TestMobis.header(MobiHeader.HUFF_CDIC, 3000, 2);
        records[3001] = tables();
        records[3002] = dictionary(doubled(21));
        assertThatThrownBy(() -> read(TestMobis.ofRecords(records))).isInstanceOf(MobiContentException.class)
                .hasMessage("the book has too much text");
    }

    @Test
    void recordsThatShareBytesAreRefused() {
        byte[] book = TestMobis.ofRecords(TestMobis.header(1, 2, 0), new byte[100], new byte[100]);
        ByteBuffer.wrap(book).putInt(78 + 16, TestMobis.start(book, 1) - 1);
        assertThatThrownBy(() -> read(book)).isInstanceOf(MobiContentException.class).hasMessageContaining("before the one before it");
    }

    /** Each makes the reader's own patterns look through the whole rest of the text from every place. */
    @ParameterizedTest
    @CsvSource({"'<pagebreak'", "'<a filepos=1 '", "'<a filepos=1 filepos=1'", "'1'", "'<'", "'< '", "'<a>filepos=1'"})
    void aTextWithoutEndsIsReadInOneGo(String repeated) {
        String text = "<p>x</p><a filepos=" + repeated.repeat(Math.min(400_000, 2_000_000 / repeated.length()));
        assertThat(read(TestMobis.ofText(text)).sections()).isNotEmpty();
    }

    /** What follows the body is searched for text, which belongs into it. */
    @ParameterizedTest
    @ValueSource(strings = {"<!--", "<!-- -->"})
    void theEndOfASectionIsReadInOneGo(String repeated) {
        String text = "<html><body><p>x</p></body>" + repeated.repeat(400_000 / (int) repeated.chars().filter(c -> c == '<').count());
        assertThat(read(TestMobis.ofText(text)).sections()).isNotEmpty();
    }

    @Test
    void aSectionThatGoesOnAfterManyEndsIsRefused() {
        assertThat(read(TestMobis.ofText("<body><p>x</p>" + "</body><p>y</p>".repeat(200))).sections()).isNotEmpty();
        assertThatThrownBy(() -> read(TestMobis.ofText("<body><p>x</p>" + "</body><p>y</p>".repeat(100_000))))
                .isInstanceOf(MobiContentException.class).hasMessageContaining("too many ends");
    }

    @Test
    void aPositionInAChapterOfManySectionsIsFoundInOneGo() {
        byte[] book = TestMobis.ofText("<p>x</p><mbp:pagebreak/>".repeat(60_000));
        MoonCfiConverter converter = new MoonCfiConverter(SyncedMobi.read(TestMobis.write(folder, book)), MoonRenderMode.DEFAULT);
        assertThat(converter.toCfi(0, 0, 0)).map(MoonCfiConverter.ReaderPosition::cfi).contains("epubcfi(/6/2!/4/2/1:0)");
    }

    @Test
    void tooManySectionsAreRefused() {
        assertThat(read(TestMobis.ofText("<pagebreak>".repeat(99_999))).sections()).hasSize(100_000);
        assertThatThrownBy(() -> read(TestMobis.ofText("<pagebreak>".repeat(100_000)))).isInstanceOf(MobiContentException.class)
                .hasMessageContaining("sections");
    }

    // ---- KF8 ----

    /**
     * A KF8 book of these files. Each is a skeleton of no length with one fragment, which is all of it.
     *
     * @param drawing flow 1
     */
    private static byte[] kf8(String drawing, String... files) {
        return kf8(drawing, 1, files);
    }

    /** @param flows how many flows are that drawing */
    private static byte[] kf8(String drawing, int flows, String... files) {
        String text = String.join("", files);
        int start = 0;
        List<byte[]> skeletonEntries = new ArrayList<>();
        List<byte[]> fragmentEntries = new ArrayList<>();
        for (String file : files) {
            int length = file.getBytes(StandardCharsets.UTF_8).length;
            skeletonEntries.add(entry("SKEL", 1, start, 0));
            fragmentEntries.add(entry("%010d".formatted(start), 0, 0, length));
            start += length;
        }
        byte[] all = (text + drawing).getBytes(StandardCharsets.UTF_8);
        ByteBuffer fdst = ByteBuffer.allocate(20 + 8 * flows).put("FDST".getBytes(StandardCharsets.US_ASCII)).putInt(12)
                .putInt(1 + flows).putInt(0).putInt(start);
        for (int i = 0; i < flows; i++) {
            fdst.putInt(start).putInt(all.length);
        }
        byte[] header = ByteBuffer.allocate(300).put(TestMobis.header(1, 1, 0)).putInt(20, 248).putInt(36, 8).putInt(128, 0x40)
                .putInt(192, 6).putInt(248, 4).putInt(252, 2)
                .put(264, "EXTH".getBytes(StandardCharsets.US_ASCII)).putInt(268, 12).putInt(272, 0).array();
        return TestMobis.ofRecords(header, all, indexHeader(1), index(skeletonEntries), indexHeader(1), index(fragmentEntries), fdst.array());
    }

    /** One value under tag 1 and two under tag 6. */
    private static byte[] entry(String name, int one, int... two) {
        ByteBuffer entry = ByteBuffer.allocate(2 + name.length() + 12).put((byte) name.length())
                .put(name.getBytes(StandardCharsets.US_ASCII)).put((byte) 3);
        for (int value : new int[] {one, two[0], two[1]}) {
            entry.put((byte) (value >> 21 & 0x7F)).put((byte) (value >> 14 & 0x7F)).put((byte) (value >> 7 & 0x7F))
                    .put((byte) (value & 0x7F | 0x80));
        }
        return entry.array();
    }

    private static byte[] indexHeader(int records) {
        return ByteBuffer.allocate(192 + 24).put("INDX".getBytes(StandardCharsets.US_ASCII)).putInt(192).putInt(24, records)
                .put(192, "TAGX".getBytes(StandardCharsets.US_ASCII)).putInt(196, 24).putInt(200, 1)
                .put(204, new byte[] {1, 1, 1, 0, 6, 2, 2, 0, 0, 0, 0, 1}).array();
    }

    private static byte[] index(List<byte[]> entries) {
        int size = entries.stream().mapToInt(entry -> entry.length).sum();
        ByteBuffer index = ByteBuffer.allocate(192 + size + 4 + 2 * entries.size()).put("INDX".getBytes(StandardCharsets.US_ASCII))
                .putInt(20, 192 + size).putInt(24, entries.size()).position(192);
        int[] places = new int[entries.size()];
        for (int i = 0; i < places.length; i++) {
            places[i] = index.position();
            index.put(entries.get(i));
        }
        index.position(192 + size + 4);
        Arrays.stream(places).forEach(place -> index.putShort((short) place));
        return index.array();
    }

    private static String xhtml(String declaration, String body) {
        return declaration + "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title></head><body>" + body + "</body></html>";
    }

    private static final String IMAGE = "<img src=\"kindle:flow:0001?mime=image/svg+xml\"/>";
    private static final String DRAWING = "<svg xmlns=\"http://www.w3.org/2000/svg\"><image/>%s</svg>";

    @Test
    void aSmallKf8BookIsRead() {
        MobiBook book = read(kf8(DRAWING.formatted("<text>Drawn</text>"), xhtml("", "<p>one" + IMAGE + "</p>"), xhtml("", "<p>two</p>")));
        assertThat(book.sections()).hasSize(2).allMatch(MobiSection::xml).allMatch(book::isExact);
        assertThat(book.sections().getFirst().text().document().select("p").text()).isEqualTo("oneDrawn");
    }

    @Test
    void aDamagedDrawingIsNotExactInHtmlEither() {
        MobiBook book = read(kf8(DRAWING.formatted("<broken>"), xhtml("", "<p>one<br>" + IMAGE + "</p>"), xhtml("", "<p>two</p>")));
        assertThat(book.sections()).extracting(MobiSection::xml).containsExactly(false, true);
        assertThat(book.sections()).extracting(book::isExact).containsExactly(false, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd\">"
                    + "<svg xmlns=\"http://www.w3.org/2000/svg\"><image/><text>a&nbsp;b</text></svg>",
            "<!DOCTYPE svg [<!ENTITY ns_svg \"http://www.w3.org/2000/svg\">]><svg xmlns=\"&ns_svg;\"><image/><text>Drawn</text></svg>"})
    void aDrawingWithOtherTextInTheBrowserIsNotExact(String drawing) {
        MobiBook book = read(kf8(drawing, xhtml("", "<p>one" + IMAGE + "</p>"), xhtml("", "<p>two</p>")));
        assertThat(book.sections()).extracting(book::isExact).containsExactly(false, true);
    }

    @Test
    void aDrawingThatIsAFileOfItsOwnIsNotExact() {
        String embedded = IMAGE.replace("flow", "embed");
        MobiBook book = read(kf8("", xhtml("", embedded), xhtml("", embedded.replace("svg+xml", "png"))));
        assertThat(book.sections()).extracting(book::isExact).containsExactly(false, true);
    }

    @Test
    void anAddressTheReaderReplacesInTheTextIsNotExact() {
        MobiBook book = read(kf8(DRAWING.formatted("<text>kindle:flow:0001</text>"), xhtml("", "<p>see kindle:embed:0001</p>"),
                xhtml("", IMAGE), xhtml("", "<p>kindle:embed, <a href=\"kindle:pos:fid:0001:off:0000000000\">kindle:pos:fid:0001</a></p>"
                        + "<img src=\"kindle:embed:0001?mime=image/png\"/>")));
        assertThat(book.sections()).extracting(book::isExact).containsExactly(false, false, true);
    }

    @Test
    void aTextWithACarriageReturnIsNotExact() {
        MobiBook book = read(kf8("", xhtml("", "<p>one&#13;\ntwo</p>"), xhtml("", "<p>one</p>&#13;\n<p>two</p>")));
        assertThat(book.sections()).extracting(book::isExact).containsExactly(false, true);
        book = read(kf8(DRAWING.formatted("<text>one&#13;\ntwo</text>"), xhtml("", IMAGE), xhtml("", "<p>two</p>")));
        assertThat(book.sections()).extracting(book::isExact).containsExactly(false, true);
    }

    @Test
    void aDrawingIsInTheEncodingItsSectionSays() {
        String declaration = "<?xml version=\"1.0\" encoding=\"windows-1252\"?>";
        MobiBook book = read(kf8(DRAWING.formatted("<text>Caf\u00E9</text>"), xhtml(declaration, IMAGE), xhtml(declaration, "ASCII")));
        assertThat(book.sections()).extracting(book::isExact).containsExactly(false, true);
    }

    @Test
    void manyAddressesOfOneDrawingAreRefused() {
        String images = IntStream.range(1, 200).mapToObj(i -> IMAGE.replace("0001", "0".repeat(i) + "1")).collect(Collectors.joining());
        byte[] book = kf8(DRAWING.formatted("<text>" + "x".repeat(1_000_000) + "</text>"), xhtml("", images));
        assertThatThrownBy(() -> read(book)).isInstanceOf(MobiContentException.class).hasMessageContaining("too much text in its files");
    }

    @Test
    void manyDrawingsAreInsertedInOneGo() {
        int count = 60_000;
        String images = IntStream.rangeClosed(1, count).mapToObj(i -> IMAGE.replace("0001", Integer.toString(i, 32))).collect(Collectors.joining());
        MobiBook book = read(kf8(DRAWING.formatted(""), count, xhtml("", images)));
        assertThat(book.sections().getFirst().text().document().select("svg")).hasSize(count);
    }

    @Test
    void manyEntriesInOnePlaceOfAnIndexAreRefused() {
        byte[] entry = entry("x".repeat(255), 1, 0, 0);
        int count = 1_000_000;
        ByteBuffer index = ByteBuffer.allocate(192 + entry.length + 4 + 2 * count).put(index(List.of(entry)), 0, 192 + entry.length)
                .putInt(24, count).position(192 + entry.length + 4);
        IntStream.range(0, count).forEach(_ -> index.putShort((short) 192));
        Path file = TestMobis.write(folder, TestMobis.ofRecords(indexHeader(1), index.array()));
        assertThatThrownBy(() -> {
            try (RandomAccessFile open = new RandomAccessFile(file.toFile(), "r")) {
                MobiIndex.read(MobiRecords.of(open), 0);
            }
        }).isInstanceOf(MobiContentException.class).hasMessageContaining("in an index");
    }

    @Test
    void aSectionWithTooManyTagsIsRefused() {
        assertThatThrownBy(() -> read(TestMobis.ofText("<i>".repeat(500_001)))).isInstanceOf(MobiContentException.class)
                .hasMessageContaining("too many tags");
    }

    @Test
    void aLargeSectionIsNotComparedInABookWithDamagedFiles() {
        MobiBook book = read(kf8("", xhtml("", "<p>not<br>well-formed</p>"), xhtml("", "a<br/>".repeat(200_000)), xhtml("", "a<br/>".repeat(5_000))));
        assertThat(book.sections()).extracting(book::isExact).containsExactly(true, false, true);
    }

    /** The CFI of each text has the ids of everything around it. */
    @Test
    void aSectionWithEndlessIdsIsNotComparedInABookWithDamagedFiles() {
        String longId = "<p id=\"" + "i".repeat(1_000_000) + "\">" + "x<br/>".repeat(9_000) + "</p>";
        MobiBook book = read(kf8("", xhtml("", "<p>not<br>well-formed</p>"), xhtml("", longId), xhtml("", longId.replace("x<br/>", ""))));
        assertThat(book.sections()).extracting(book::isExact).containsExactly(true, false, true);
    }
}
