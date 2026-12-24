package org.booklore.service.moonsync.position.mobi;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

/** From a text record to characters: what is cut off its end, PalmDOC compression and decoding. */
class MobiTextTest {

    private static byte[] hex(String hex) {
        return HexFormat.of().parseHex(hex);
    }

    private static String latin(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    // ---- Decoding: expected values from Chromium's TextDecoder ----

    @ParameterizedTest
    @CsvSource({
            "41C3A9E28093F09F9880, A\u00E9\u2013\uD83D\uDE00",
            "EFBBBF41, A", // a byte-order mark at the start
            "41EFBBBF, A\uFEFF",
            "EDA080, \uFFFD\uFFFD\uFFFD", // a surrogate
            "C0AF, \uFFFD\uFFFD", // overlong
            "E282, \uFFFD", // cut off
            "E28241, \uFFFDA",
            "F0908041, \uFFFDA",
            "F490808041, \uFFFD\uFFFD\uFFFD\uFFFDA", // past the last character
            "F541, \uFFFDA"})
    void utf8IsDecodedAsBrowsersDo(String bytes, String text) {
        assertThat(MobiTextDecoder.UTF_8.decode(hex(bytes))).isEqualTo(text);
    }

    @Test
    void windows1252HasControlsWhereItHasNoCharacters() {
        assertThat(MobiTextDecoder.of(1252).decode(hex("93419481E9"))).isEqualTo("\u201CA\u201D\u0081\u00E9");
    }

    @Test
    void otherCodePagesAreTakenForUtf8() {
        assertThat(MobiTextDecoder.of(65001)).isEqualTo(MobiTextDecoder.UTF_8);
        assertThat(MobiTextDecoder.of(1251)).isEqualTo(MobiTextDecoder.UTF_8);
    }

    // ---- PalmDOC ----

    @Test
    void palmDocCopiesWhatCameBefore() {
        assertThat(latin(PalmDoc.decompress(hex("6162638019")))).as("three back, four characters").isEqualTo("abcabca");
        assertThat(latin(PalmDoc.decompress(hex("61800F")))).as("over what it copies").isEqualTo("a" + "a".repeat(10));
        assertThat(latin(PalmDoc.decompress(hex("02C3A9E1")))).as("two as they are, a space and a letter").isEqualTo("\u00C3\u00A9 a");
    }

    @Test
    void damagedPalmDocGivesWhatFoliateDoes() {
        assertThat(PalmDoc.decompress(hex("61801A"))).as("from before the start").isEqualTo(hex("610000610000"));
        assertThat(PalmDoc.decompress(hex("0361"))).as("fewer than it says").isEqualTo(hex("61"));
    }

    // ---- Trailing entries ----

    @Test
    void entriesAndTheRestOfACharacterAreCutOff() {
        // "ab", one byte of a character and its count, an entry of three bytes.
        byte[] record = hex("6162C301010283");
        assertThat(latin(MobiTextRecords.withoutTrailingEntries(record, 0b11))).isEqualTo("ab");
        assertThat(MobiTextRecords.withoutTrailingEntries(record, 0b10)).isEqualTo(hex("6162C301"));
        assertThat(MobiTextRecords.withoutTrailingEntries(record, 0)).isEqualTo(record);
    }

    @Test
    void anEntryOfNoLengthTakesTheWholeRecordAsInFoliate() {
        assertThat(MobiTextRecords.withoutTrailingEntries(hex("616280"), 0b10)).isEmpty();
        assertThat(MobiTextRecords.withoutTrailingEntries(hex("616289"), 0b10)).as("longer than the record").isEmpty();
    }
}
