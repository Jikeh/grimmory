package org.booklore.service.moonsync.position.mobi;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One of a book's indexes ({@code INDX} records): a list of named entries, each with numbers under tags. KF8 lists the
 * pieces of its text in two of them, and a table of contents is one with {@link Labels}.
 */
final class MobiIndex {

    record Entry(String name, Map<Integer, List<Integer>> tags) {

        int value(int tag, int number) {
            List<Integer> values = tags.getOrDefault(tag, List.of());
            if (number >= values.size()) {
                throw new MobiContentException("index entry " + name + " has no value " + number + " under tag " + tag);
            }
            return values.get(number);
        }

        /** The first value under a tag, {@code null} without one. */
        @Nullable Integer optional(int tag) {
            List<Integer> values = tags.getOrDefault(tag, List.of());
            return values.isEmpty() ? null : values.getFirst();
        }
    }

    /**
     * The texts that entries of an index refer to by their place ({@code CNCX}). There can be several records of them, of
     * which this is the first: Moon+'s library doesn't look at the others.
     */
    record Labels(byte[] record, MobiTextDecoder decoder) {

        /** Up to the first zero byte, if it has one; nothing when there is no such place. */
        String at(int place) {
            int length = 0;
            int at = place;
            for (boolean last = false; !last && at < record.length && at < place + 4; at++) {
                length = length << 7 | record[at] & 0x7F;
                last = (record[at] & 0x80) != 0;
            }
            byte[] label = at + (long) length > record.length ? new byte[0] : MobiBytes.slice(record, at, at + length);
            int end = 0;
            while (end < label.length && label[end] != 0) {
                end++;
            }
            return decoder.decode(MobiBytes.slice(label, 0, end));
        }
    }

    /** What the entries of an index can have, and which bits of an entry's control bytes say whether it does. */
    private record Tag(int tag, int valuesEach, int mask, boolean endsControlByte) {
    }

    /** Of a tag in an entry: {@code count} times its values, or {@code bytes} bytes of them ({@code -1}: not said). */
    private record Present(Tag tag, int count, int bytes) {
    }

    /** Numbers and characters: a book with 325 files has 40,000 in its two indexes. */
    private static final int MAX_SIZE = 8_000_000;
    /** What an entry takes besides, counted in the same way. */
    private static final int ENTRY_OVERHEAD = 16;
    /** The number of the code page. */
    private static final long UTF_8 = 65001;

    private MobiIndex() {
    }

    static List<Entry> read(MobiRecords records, long index) {
        byte[] header = indx(records.record(index));
        int tagx = MobiBytes.size(header, 4);
        if (!MobiBytes.hasMagic(header, tagx, "TAGX")) {
            throw new MobiContentException("no TAGX section");
        }
        int controlBytes = MobiBytes.size(header, tagx + 8);
        List<Tag> tags = new ArrayList<>();
        for (int at = tagx + 12; at < tagx + MobiBytes.size(header, tagx + 4); at += 4) {
            tags.add(new Tag(MobiBytes.uint8(header, at), MobiBytes.uint8(header, at + 1), MobiBytes.uint8(header, at + 2),
                    (MobiBytes.uint8(header, at + 3) & 1) != 0));
        }
        MobiBudget budget = new MobiBudget("in an index", MAX_SIZE);
        List<Entry> entries = new ArrayList<>();
        long recordCount = MobiBytes.uint32(header, 24);
        for (long i = 1; i <= recordCount; i++) {
            byte[] record = indx(records.record(index + i));
            int offsets = MobiBytes.size(record, 20) + 4;
            long entryCount = MobiBytes.uint32(record, 24);
            for (int j = 0; j < entryCount; j++) {
                entries.add(entry(record, MobiBytes.uint16(record, offsets + 2 * j), controlBytes, tags, budget));
            }
        }
        return entries;
    }

    /** {@code null} for an index without labels. */
    static @Nullable Labels labels(MobiRecords records, long index) {
        byte[] header = indx(records.record(index));
        if (MobiBytes.uint32(header, 52) == 0) {
            return null;
        }
        return new Labels(records.record(index + 1 + MobiBytes.uint32(header, 24)),
                MobiBytes.uint32(header, 28) == UTF_8 ? MobiTextDecoder.UTF_8 : MobiTextDecoder.WINDOWS_1252);
    }

    private static byte[] indx(byte[] record) {
        if (!MobiBytes.hasMagic(record, 0, "INDX")) {
            throw new MobiContentException("no INDX record");
        }
        return record;
    }

    private static Entry entry(byte[] record, int start, int controlBytes, List<Tag> tags, MobiBudget budget) {
        int nameEnd = start + 1 + MobiBytes.uint8(record, start);
        budget.spend(ENTRY_OVERHEAD + tags.size() + nameEnd - start);
        String name = MobiTextDecoder.UTF_8.decode(MobiBytes.slice(record, start + 1, nameEnd));
        Numbers numbers = new Numbers(record, nameEnd + controlBytes, budget);
        List<Present> present = new ArrayList<>();
        int controlByte = nameEnd;
        for (Tag tag : tags) {
            if (tag.endsControlByte()) {
                controlByte++;
                continue;
            }
            int bits = MobiBytes.uint8(record, controlByte) & tag.mask();
            if (bits == tag.mask() && Integer.bitCount(bits) > 1) {
                present.add(new Present(tag, -1, numbers.next()));
            } else {
                present.add(new Present(tag, bits == tag.mask() ? 1 : bits >> Integer.numberOfTrailingZeros(tag.mask()), -1));
            }
        }
        Map<Integer, List<Integer>> values = new HashMap<>();
        for (Present each : present) {
            List<Integer> found = new ArrayList<>();
            int end = numbers.at + each.bytes();
            while (each.bytes() >= 0 ? numbers.at < end : found.size() < each.count() * each.tag().valuesEach()) {
                found.add(numbers.next());
            }
            values.put(each.tag().tag(), found);
        }
        return new Entry(name, values);
    }

    /** Numbers of 7 bits per byte, up to four bytes, whose last byte has the highest bit set. */
    private static final class Numbers {

        private final byte[] record;
        private final MobiBudget budget;
        private int at;

        private Numbers(byte[] record, int at, MobiBudget budget) {
            this.record = record;
            this.at = at;
            this.budget = budget;
        }

        private int next() {
            budget.spend(1);
            int value = 0;
            for (int length = 1; length <= 4; length++) {
                int part = MobiBytes.uint8(record, at++);
                value = value << 7 | part & 0x7F;
                if ((part & 0x80) != 0) {
                    break;
                }
            }
            return value;
        }
    }
}
