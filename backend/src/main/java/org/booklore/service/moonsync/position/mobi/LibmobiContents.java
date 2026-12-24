package org.booklore.service.moonsync.position.mobi;

import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * The table of contents (NCX) libmobi writes for a book, from the book's index of it: a port of {@code mobi_build_ncx} in its
 * {@code opf.c} (see {@link LibmobiMarkup}). Moon+ numbers chapters by it. The index has the entries of one level after the
 * other, and says for each where its children are.
 */
final class LibmobiContents {

    /** The tags of an entry. */
    private static final int FILEPOS = 1;
    private static final int LABEL = 3;
    private static final int LEVEL = 4;
    /** Of a KF8 book: a fragment, and a place counted from where it goes. */
    private static final int KF8_PLACE = 6;
    private static final int PARENT = 21;
    private static final int FIRST_CHILD = 22;
    private static final int LAST_CHILD = 23;

    /** An entry is written once for each time another names it as its child, which damaged books can do any number of times. */
    private static final int MAX_WRITTEN = 100_000;
    private static final int MAX_LEVEL = 100;

    private record Entry(String label, String target, int level, @Nullable Integer firstChild, @Nullable Integer lastChild) {
    }

    private final List<Entry> entries;
    private final StringBuilder xml = new StringBuilder();
    private int written;

    private LibmobiContents(List<Entry> entries) {
        this.entries = entries;
    }

    /**
     * @param index where the book's index of its contents is; without one, or without labels, the table is empty
     * @param kf8   where places in a KF8 book are; {@code null} for MOBI6
     * @return UTF-8, one character for each byte, unless the ids in the book are in another encoding: libmobi writes them as they are
     * @throws MobiContentException when libmobi can't write it, and Moon+ can't open the book
     */
    static String xml(MobiRecords records, @Nullable Long index, LibmobiMarkup.@Nullable Kf8Targets kf8) {
        MobiIndex.Labels labels = index == null ? null : MobiIndex.labels(records, index);
        List<Entry> entries = new ArrayList<>();
        if (labels != null) {
            Function<MobiIndex.Entry, String> target = kf8 == null
                    ? entry -> "part00000.html#%010d".formatted(entry.value(FILEPOS, 0))
                    : entry -> target(kf8.place(entry.value(KF8_PLACE, 0), entry.value(KF8_PLACE, 1)));
            List<MobiIndex.Entry> all = MobiIndex.read(records, index);
            for (MobiIndex.Entry entry : all) {
                for (int relative : List.of(PARENT, FIRST_CHILD, LAST_CHILD)) {
                    Integer number = entry.optional(relative);
                    if (number != null && number >= all.size()) {
                        throw new MobiContentException("the table of contents refers to entry " + number + ", which doesn't exist");
                    }
                }
                entries.add(new Entry(bytes(labels.at(entry.value(LABEL, 0))), target.apply(entry), entry.value(LEVEL, 0),
                        entry.optional(FIRST_CHILD), entry.optional(LAST_CHILD)));
            }
            if (entries.isEmpty()) {
                throw new MobiContentException("an empty table of contents");
            }
        }
        return new LibmobiContents(entries).write();
    }

    /** The address of a place as it fits: one byte too many is cut off, and with more the id is left out. */
    static String target(String address) {
        String written = LibmobiMarkup.written(address);
        return written == null ? address.substring(0, address.indexOf('#')) : written;
    }

    private static String bytes(String text) {
        return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    }

    private String write() {
        xml.append("<?xml version=\"1.0\"?>\n<ncx version=\"2005-1\" xmlns=\"http://www.daisy.org/z3986/2005/ncx/\"><navMap>");
        write(0, 0, entries.size() - 1);
        return xml.append("</navMap></ncx>").toString();
    }

    private void write(int level, int from, int to) {
        for (int i = from; i <= to; i++) {
            Entry entry = entries.get(i);
            if (entry.level() != level) {
                continue;
            }
            if (++written > MAX_WRITTEN || level > MAX_LEVEL) {
                throw new MobiContentException("too many entries or levels in the table of contents");
            }
            xml.append("<navPoint id=\"toc-").append(written).append("\" playOrder=\"").append(written).append("\"><navLabel><text>")
                    .append(escaped(entry.label())).append("</text></navLabel><content src=\"").append(escaped(entry.target())).append("\"/>");
            if (entry.firstChild() != null && entry.lastChild() != null) {
                write(level + 1, entry.firstChild(), entry.lastChild());
            }
            xml.append("</navPoint>");
        }
    }

    private static String escaped(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("\r", "&#13;");
    }
}
