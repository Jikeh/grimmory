package org.booklore.service.moonsync.position.mobi;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * MOBI's Huffman compression: codes of up to 32 bits that stand for the phrases of a dictionary, which are mostly
 * compressed with the same codes themselves.
 */
final class HuffCdic {

    /** A phrase in a phrase in a phrase…: real books have a few, a damaged one can go in a circle. */
    private static final int MAX_DEPTH = 32;
    /** A record decompresses to 4 KB; a damaged or made-up dictionary can turn a few bytes into gigabytes. */
    private static final int MAX_TEXT = 1 << 20;
    /** What a phrase takes besides its bytes. */
    private static final int PHRASE_OVERHEAD = 64;

    private static final class Phrase {
        private byte[] bytes;
        private boolean decompressed;

        private Phrase(byte[] bytes, boolean decompressed) {
            this.bytes = bytes;
            this.decompressed = decompressed;
        }
    }

    /** By a code's first byte: how long the code is (at least, for a long one), and its highest value. */
    private final boolean[] isShort = new boolean[256];
    private final int[] lengths = new int[256];
    private final long[] highest = new long[256];
    /** Of the longer codes, by length: the lowest one and the highest value. */
    private final long[] lowestOfLength = new long[33];
    private final long[] highestOfLength = new long[33];
    private final List<Phrase> phrases = new ArrayList<>();
    private final MobiBudget budget = new MobiBudget("in its dictionary", 2L * MobiBudget.TEXT);

    HuffCdic(MobiRecords records, MobiHeader.Huffman huffman) {
        byte[] tables = records.record(huffman.first());
        if (!MobiBytes.hasMagic(tables, 0, "HUFF")) {
            throw new MobiContentException("no HUFF record");
        }
        int byFirstByte = MobiBytes.size(tables, 8);
        for (int i = 0; i < 256; i++) {
            long entry = MobiBytes.uint32(tables, byFirstByte + 4 * i);
            isShort[i] = (entry & 0x80) != 0;
            lengths[i] = (int) (entry & 0x1F);
            highest[i] = entry >> 8;
        }
        int byLength = MobiBytes.size(tables, 12);
        for (int i = 0; i < 32; i++) {
            lowestOfLength[i + 1] = MobiBytes.uint32(tables, byLength + 8 * i);
            highestOfLength[i + 1] = MobiBytes.uint32(tables, byLength + 8 * i + 4);
        }
        for (long i = 1; i < huffman.count(); i++) {
            addPhrases(records.record(huffman.first() + i));
        }
    }

    private void addPhrases(byte[] record) {
        if (!MobiBytes.hasMagic(record, 0, "CDIC")) {
            throw new MobiContentException("no CDIC record");
        }
        int start = MobiBytes.size(record, 4);
        // The count is that of all records together.
        long left = MobiBytes.uint32(record, 8) - phrases.size();
        long here = Math.min(1L << (MobiBytes.uint32(record, 12) & 31), left);
        for (int i = 0; i < here; i++) {
            int at = start + MobiBytes.uint16(record, start + 2 * i);
            int length = MobiBytes.uint16(record, at);
            budget.spend(PHRASE_OVERHEAD + (length & 0x7FFF));
            phrases.add(new Phrase(MobiBytes.slice(record, at + 2, at + 2 + (length & 0x7FFF)), (length & 0x8000) != 0));
        }
    }

    byte[] decompress(byte[] record) {
        return decompress(record, 0);
    }

    private byte[] decompress(byte[] data, int depth) {
        if (depth > MAX_DEPTH) {
            throw new MobiContentException("phrases of the dictionary contain each other");
        }
        ByteArrayOutputStream text = new ByteArrayOutputStream(4096);
        long bits = 8L * data.length;
        for (long at = 0; at < bits; ) {
            long next = bits32(data, at);
            int first = (int) (next >> 24);
            int length = lengths[first];
            long top = highest[first];
            if (!isShort[first]) {
                while (length < 1 || next >> (32 - length) < lowestOfLength[length]) {
                    if (++length > 32) {
                        throw new MobiContentException("unknown Huffman code");
                    }
                }
                top = highestOfLength[length];
            }
            at += length;
            if (length == 0) {
                throw new MobiContentException("Huffman code of no length");
            }
            if (at > bits) {
                break;
            }
            text.writeBytes(phrase(top - (next >> (32 - length)), depth));
            if (text.size() > MAX_TEXT) {
                throw new MobiContentException("a record of more than " + MAX_TEXT + " bytes of text");
            }
        }
        return text.toByteArray();
    }

    private byte[] phrase(long number, int depth) {
        if (number < 0 || number >= phrases.size()) {
            throw new MobiContentException("no phrase " + number + " in the dictionary");
        }
        Phrase phrase = phrases.get((int) number);
        if (!phrase.decompressed) {
            phrase.bytes = decompress(phrase.bytes, depth + 1);
            phrase.decompressed = true;
            budget.spend(phrase.bytes.length);
        }
        return phrase.bytes;
    }

    /** 32 bits from a place counted in bits, zeros after the end. */
    private static long bits32(byte[] data, long from) {
        int start = (int) (from >> 3);
        long bits = 0;
        for (int i = start; i < start + 5; i++) {
            bits = bits << 8 | (i < data.length ? data[i] & 0xFF : 0);
        }
        return bits >> (8 - (from & 7)) & 0xFFFFFFFFL;
    }
}
