package org.booklore.service.moonsync.position.mobi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The parts of a KF8 text. First come the files of the book as it was made, each a skeleton, which has the file's outer
 * tags, and the fragments that go into it, one after the other. After the files come the "flows": stylesheets, and the
 * drawings (SVG) that were in a file.
 *
 * @param flows     where the parts of the text are: first all files, then each flow
 * @param fragments of all files, which the book's links count through
 */
record Kf8Text(byte[] text, List<Range> flows, List<File> files, List<MobiIndex.Entry> fragments) {

    /** The tags of a skeleton: how many fragments it has; where it is in the text, and its length. */
    private static final int SKELETON_FRAGMENTS = 1;
    /** Of a fragment, only its length is the second value: the first one is its place among the file's fragments. */
    static final int PLACE = 6;

    /** Of bytes that make room for a fragment, which in real books are the few after the place it goes to. */
    private static final long MAX_MOVED = 1L << 32;

    record Range(int start, int end) {

        int length() {
            return end - start;
        }
    }

    /**
     * @param start          where it starts in the text
     * @param skeletonLength how much of it is the skeleton, which comes first
     * @param size           of the skeleton and all fragments
     * @param fragments      none for a file without content, which the reader skips
     */
    record File(int start, int skeletonLength, int size, List<MobiIndex.Entry> fragments) {
    }

    static Kf8Text of(byte[] text, MobiRecords records, MobiHeader.Kf8 header) {
        List<Range> flows = flows(records, header.flows());
        // The reader decodes a book from both ends, and works out from this where the records at its end belong.
        if (!flows.isEmpty() && flows.getLast().end() != text.length) {
            throw new MobiContentException("the text has " + text.length + " bytes, not the " + flows.getLast().end() + " it says");
        }
        List<MobiIndex.Entry> skeletons = MobiIndex.read(records, header.skeletons());
        List<MobiIndex.Entry> fragments = MobiIndex.read(records, header.fragments());
        List<File> files = new ArrayList<>();
        int fragment = 0;
        for (MobiIndex.Entry skeleton : skeletons) {
            int end = Math.min(fragments.size(), fragment + skeleton.value(SKELETON_FRAGMENTS, 0));
            files.add(file(files.size(), skeleton, fragments.subList(fragment, end), text.length));
            fragment = end;
        }
        return new Kf8Text(text, flows, files, fragments);
    }

    /** The reader only needs them for a file that refers to a flow, and fails to open that one without them. */
    private static List<Range> flows(MobiRecords records, long record) {
        try {
            byte[] fdst = records.record(record);
            if (!MobiBytes.hasMagic(fdst, 0, "FDST")) {
                return List.of();
            }
            List<Range> flows = new ArrayList<>();
            long count = MobiBytes.uint32(fdst, 8);
            for (int i = 0; i < count; i++) {
                flows.add(new Range(MobiBytes.size(fdst, 12 + 8 * i), MobiBytes.size(fdst, 16 + 8 * i)));
            }
            return flows;
        } catch (MobiContentException e) {
            return List.of();
        }
    }

    private static File file(int index, MobiIndex.Entry skeleton, List<MobiIndex.Entry> fragments, int textLength) {
        int start = skeleton.value(PLACE, 0);
        int skeletonLength = skeleton.value(PLACE, 1);
        long size = skeletonLength + fragments.stream().mapToLong(fragment -> fragment.value(PLACE, 1)).sum();
        if (start + size > textLength) {
            throw new MobiContentException("section " + index + " ends after the text");
        }
        return new File(start, skeletonLength, (int) size, fragments);
    }

    /** Room for what {@link #assembled} moves in all files of a book. */
    static MobiBudget budget() {
        return new MobiBudget("in pieces", MAX_MOVED);
    }

    /** The file as it was before it was taken apart. */
    byte[] assembled(int index, MobiBudget moved) {
        File file = files.get(index);
        byte[] raw = MobiBytes.slice(text, file.start(), file.start() + file.size());
        byte[] whole = Arrays.copyOf(raw, file.size());
        int length = file.skeletonLength();
        for (MobiIndex.Entry fragment : file.fragments()) {
            int from = Math.min(file.size(), file.skeletonLength() + fragment.value(PLACE, 0));
            int count = Math.min(file.size() - from, fragment.value(PLACE, 1));
            if (insertPosition(fragment) < file.start()) {
                throw new MobiContentException("a fragment of section " + index + " goes before its start");
            }
            int at = Math.min(insertPosition(fragment) - file.start(), length);
            moved.spend(length - at);
            System.arraycopy(whole, at, whole, at + count, length - at);
            System.arraycopy(raw, from, whole, at, count);
            length += count;
        }
        return Arrays.copyOf(whole, length);
    }

    /** A fragment's name is the place in the text it goes to, counted with the fragments before it. */
    static int insertPosition(MobiIndex.Entry fragment) {
        try {
            return Integer.parseInt(fragment.name().strip());
        } catch (NumberFormatException e) {
            throw new MobiContentException("a fragment's name isn't a place: " + fragment.name());
        }
    }

    byte[] flow(int number) {
        return MobiBytes.slice(text, flows.get(number).start(), flows.get(number).end());
    }
}
