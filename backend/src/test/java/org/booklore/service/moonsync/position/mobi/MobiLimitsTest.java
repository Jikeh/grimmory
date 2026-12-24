package org.booklore.service.moonsync.position.mobi;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Books made to take far more memory or time than their size: they are refused, or read as quickly as others. */
@Timeout(20)
class MobiLimitsTest {

    private static final int HUFFMAN = 17480;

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
        byte[] book = TestMobis.ofRecords(TestMobis.header(HUFFMAN, 1, 2), codes(2, 0), tables(),
                dictionary("one ", "two ", new int[] {0, 1, 1}));
        assertThat(read(book).sections()).singleElement().extracting(MobiSection::html).isEqualTo("one two two one ");
    }

    @Test
    void aPhraseThatContainsItselfIsRefused() {
        for (Object[] circle : new Object[][] {{new int[] {0}}, {new int[] {2}, "x", new int[] {0}}, {new int[] {1}, new int[] {0}}}) {
            byte[] book = TestMobis.ofRecords(TestMobis.header(HUFFMAN, 1, 2), codes(circle.length - 1), tables(), dictionary(circle));
            assertThatThrownBy(() -> read(book)).isInstanceOf(MobiContentException.class).hasMessageContaining("contain each other");
        }
    }

    /** Each phrase is the one before it twice: 21 of them make a megabyte. */
    private static Object[] doubled(int phrases) {
        return IntStream.range(0, phrases).mapToObj(i -> i == 0 ? "x" : (Object) new int[] {i - 1, i - 1}).toArray();
    }

    @Test
    void aRecordOfMoreThanAMegabyteIsRefused() {
        byte[] book = TestMobis.ofRecords(TestMobis.header(HUFFMAN, 1, 2), codes(24), tables(), dictionary(doubled(25)));
        assertThatThrownBy(() -> read(book)).isInstanceOf(MobiContentException.class).hasMessageContaining("a record of more than");
    }

    @Test
    void smallRecordsThatTogetherMakeGigabytesAreRefused() {
        byte[][] records = new byte[3003][];
        Arrays.fill(records, codes(20));
        records[0] = TestMobis.header(HUFFMAN, 3000, 2);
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
    @CsvSource({"'<pagebreak'", "'<a filepos=1 '", "'<a filepos=1 filepos=1'", "'1'", "'<'", "'< '", "'<a>filepos=1'", "'<pagebreak>'"})
    void aTextWithoutEndsIsReadInOneGo(String repeated) {
        String text = "<p>x</p><a filepos=" + repeated.repeat(2_000_000 / repeated.length());
        assertThat(read(TestMobis.ofText(text)).sections()).isNotEmpty();
    }
}
