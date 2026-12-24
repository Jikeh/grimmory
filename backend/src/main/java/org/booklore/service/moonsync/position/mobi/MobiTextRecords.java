package org.booklore.service.moonsync.position.mobi;

import java.io.ByteArrayOutputStream;
import java.util.function.UnaryOperator;

/** The decompressed bytes of a book's text, which all places in it are counted in. */
final class MobiTextRecords {

    private MobiTextRecords() {
    }

    static byte[] read(MobiRecords records, MobiHeader header) {
        UnaryOperator<byte[]> decompress = switch (header.compression()) {
            case MobiHeader.NOT_COMPRESSED -> UnaryOperator.identity();
            case MobiHeader.PALM_DOC -> PalmDoc::decompress;
            case MobiHeader.HUFF_CDIC -> new HuffCdic(records, header.huffman())::decompress;
            default -> throw new MobiContentException("unknown compression " + header.compression());
        };
        MobiBudget budget = new MobiBudget("text", MobiBudget.TEXT);
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        for (int i = 1; i <= header.textRecords(); i++) {
            byte[] decompressed = decompress.apply(withoutTrailingEntries(records.record(i), header.trailingFlags()));
            budget.spend(decompressed.length);
            text.writeBytes(decompressed);
        }
        return text.toByteArray();
    }

    /**
     * Each flag but the lowest says that an entry follows the compressed text, which ends with its own length. The lowest
     * says that the rest of a character does that the next record starts in the middle of; both records have it.
     */
    static byte[] withoutTrailingEntries(byte[] record, long flags) {
        int length = record.length;
        for (int entries = Long.bitCount(flags >> 1); entries > 0; entries--) {
            length = shortened(length, lengthAtEnd(record, length));
        }
        if ((flags & 1) != 0) {
            length = shortened(length, (length > 0 ? record[length - 1] & 3 : 0) + 1);
        }
        return MobiBytes.slice(record, 0, length);
    }

    /** foliate takes {@code subarray(0, -entry)}, which is nothing at all for an entry of no length. */
    private static int shortened(int length, int entry) {
        return entry == 0 ? 0 : Math.max(0, length - entry);
    }

    /** A number of 7 bits per byte, up to four bytes back from the end, whose first byte has the highest bit set. */
    private static int lengthAtEnd(byte[] record, int end) {
        int value = 0;
        for (int i = Math.max(0, end - 4); i < end; i++) {
            if ((record[i] & 0x80) != 0) {
                value = 0;
            }
            value = value << 7 | record[i] & 0x7F;
        }
        return value;
    }
}
