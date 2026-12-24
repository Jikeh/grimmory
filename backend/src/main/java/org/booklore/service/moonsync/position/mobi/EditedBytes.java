package org.booklore.service.moonsync.position.mobi;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Bytes made from others by replacing some of them, which still know where each came from. Grimmory's reader and Moon+'s
 * library each make their own HTML of the same text of a book; this is how a place in one is found in the other.
 *
 * @param bytes  one character for each byte
 * @param copies what of it is as in the original, in order: neither overlaps nor goes back in either of them
 */
record EditedBytes(String bytes, List<Copy> copies) {

    private static final String BYTE_ORDER_MARK = "\u00EF\u00BB\u00BF";

    /** {@code length} bytes at {@code at} that are those of the original from {@code from} on. */
    record Copy(int at, int from, int length) {

        int end() {
            return at + length;
        }

        int originalEnd() {
            return from + length;
        }
    }

    /** Puts {@code replacement} in the place of {@code [from, to)}, or only inserts it. */
    record Edit(int from, int to, String replacement) {

        static Edit insert(int at, String inserted) {
            return new Edit(at, at, inserted);
        }

        static Edit remove(int from, int to) {
            return new Edit(from, to, "");
        }
    }

    /** {@code original[from, to)}, unchanged. */
    static EditedBytes of(String original, int from, int to) {
        return new EditedBytes(original.substring(from, to), from == to ? List.of() : List.of(new Copy(0, from, to - from)));
    }

    static EditedBytes of(byte[] original) {
        return of(new String(original, StandardCharsets.ISO_8859_1), 0, original.length);
    }

    /** @param edits of {@link #bytes}, in order and without overlaps */
    EditedBytes with(List<Edit> edits) {
        if (edits.isEmpty()) {
            return this;
        }
        StringBuilder out = new StringBuilder(bytes.length());
        List<Copy> kept = new ArrayList<>();
        int next = 0; // the first copy that isn't wholly behind
        int at = 0;
        for (Edit edit : edits) {
            next = keep(at, edit.from(), next, out, kept);
            out.append(edit.replacement());
            at = edit.to();
        }
        keep(at, bytes.length(), next, out, kept);
        return new EditedBytes(out.toString(), kept);
    }

    private int keep(int from, int to, int firstCopy, StringBuilder out, List<Copy> kept) {
        int i = firstCopy;
        for (; i < copies.size(); i++) {
            Copy copy = copies.get(i);
            int start = Math.max(from, copy.at());
            int end = Math.min(to, copy.end());
            if (start < end) {
                kept.add(new Copy(out.length() + start - from, copy.from() + start - copy.at(), end - start));
            }
            if (copy.end() > to) {
                break;
            }
        }
        out.append(bytes, from, to);
        return i;
    }

    /** Without the mark at its start that says it is UTF-8, which a browser drops as it decodes. */
    EditedBytes withoutByteOrderMark() {
        return bytes.startsWith(BYTE_ORDER_MARK) ? with(List.of(Edit.remove(0, BYTE_ORDER_MARK.length()))) : this;
    }

    /**
     * Where what was at a place of the original starts: after all that comes from before it, so in front of what was inserted
     * there.
     */
    int startOf(int original) {
        int start = 0;
        for (Copy copy : copies) {
            if (copy.from() >= original) {
                break;
            }
            start = copy.at() + Math.min(copy.length(), original - copy.from());
        }
        return start;
    }

    byte[] toBytes() {
        return bytes.getBytes(StandardCharsets.ISO_8859_1);
    }
}
