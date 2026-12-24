package org.booklore.service.moonsync.position.mobi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The sections Grimmory's reader makes of a KF8 text. Each is a file of the book as it was made: a skeleton, which has the
 * file's outer tags, and the fragments that go into it, one after the other. After the files come the "flows":
 * stylesheets, and the drawings (SVG) that were in a file.
 */
final class Kf8Sections {

    private static final int SKELETON_FRAGMENTS = 1;
    private static final int PLACE = 6;
    private static final Pattern DRAWING = Pattern.compile("kindle:flow:(\\w+)\\?mime=image/svg\\+xml(?![-+.\\w])");

    /** Of bytes that make room for a fragment, which in real books are the few after the place it goes to. */
    private static final long MAX_MOVED = 1L << 32;

    private record Range(int start, int end) {
    }

    private final byte[] text;
    private final MobiTextDecoder decoder;
    private final List<Range> flows;
    private final Map<Integer, String> decodedFlows = new HashMap<>();
    private final MobiBudget decoded = new MobiBudget("text in its files", 2L * MobiBudget.TEXT);
    private final MobiBudget moved = new MobiBudget("in pieces", MAX_MOVED);

    private Kf8Sections(byte[] text, MobiTextDecoder decoder, List<Range> flows) {
        this.text = text;
        this.decoder = decoder;
        this.flows = flows;
    }

    static List<MobiSection> of(byte[] text, MobiTextDecoder decoder, MobiRecords records, MobiHeader.Kf8 header) {
        Kf8Sections sections = new Kf8Sections(text, decoder, flows(records, header.flows()));
        // The reader decodes a book from both ends, and works out from this where the records at its end belong.
        if (!sections.flows.isEmpty() && sections.flows.getLast().end() != text.length) {
            throw new MobiContentException("the text has " + text.length + " bytes, not the " + sections.flows.getLast().end() + " it says");
        }
        return sections.all(MobiIndex.read(records, header.skeletons()), MobiIndex.read(records, header.fragments()));
    }

    /** Where the parts of the text are: first all files, then each flow. The reader only needs it for a file that refers to a
     * flow, and fails to open that one without it. */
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

    private List<MobiSection> all(List<MobiIndex.Entry> skeletons, List<MobiIndex.Entry> fragments) {
        List<MobiSection> sections = new ArrayList<>();
        int fragment = 0;
        for (MobiIndex.Entry skeleton : skeletons) {
            int end = Math.min(fragments.size(), fragment + skeleton.value(SKELETON_FRAGMENTS, 0));
            sections.add(section(sections.size(), skeleton, fragments.subList(fragment, end)));
            fragment = end;
        }
        return sections;
    }

    private MobiSection section(int index, MobiIndex.Entry skeleton, List<MobiIndex.Entry> fragments) {
        if (fragments.isEmpty()) {
            return MobiSection.skipped(index);
        }
        int start = skeleton.value(PLACE, 0);
        int skeletonLength = skeleton.value(PLACE, 1);
        long all = skeletonLength + fragments.stream().mapToLong(fragment -> fragment.value(PLACE, 1)).sum();
        if (start + all > text.length) {
            throw new MobiContentException("section " + index + " ends after the text");
        }
        int size = (int) all;
        decoded.spend(size);
        byte[] raw = MobiBytes.slice(text, start, start + size);
        byte[] file = Arrays.copyOf(raw, size);
        int length = skeletonLength;
        for (MobiIndex.Entry fragment : fragments) {
            int from = Math.min(size, skeletonLength + fragment.value(PLACE, 0));
            int count = Math.min(size - from, fragment.value(PLACE, 1));
            if (insertPosition(fragment) < start) {
                throw new MobiContentException("a fragment of section " + index + " goes before its start");
            }
            int at = Math.min(insertPosition(fragment) - start, length);
            moved.spend(length - at);
            System.arraycopy(file, at, file, at + count, length - at);
            System.arraycopy(raw, from, file, at, count);
            length += count;
        }
        String html = decoder.decode(Arrays.copyOf(file, length));
        return MobiSection.xhtml(index, html, size, drawings(html));
    }

    /** A fragment's name is the place in the text it goes to, counted with the fragments before it. */
    private static int insertPosition(MobiIndex.Entry fragment) {
        try {
            return Integer.parseInt(fragment.name().strip());
        } catch (NumberFormatException e) {
            throw new MobiContentException("a fragment's name isn't a place: " + fragment.name());
        }
    }

    /** The drawings a file refers to, by the address it has for them. */
    private Map<String, String> drawings(String html) {
        Map<String, String> drawings = new HashMap<>();
        Matcher reference = DRAWING.matcher(html);
        while (reference.find()) {
            long flow;
            try {
                flow = Long.parseLong(reference.group(1), 32);
            } catch (NumberFormatException e) {
                continue;
            }
            if (flow < flows.size()) {
                String drawing = decodedFlows.computeIfAbsent((int) flow, this::flow);
                if (drawings.put(reference.group(), drawing) == null) {
                    // Each address of a flow puts a copy of the drawing into the section's tree.
                    decoded.spend(drawing.length());
                }
            }
        }
        return drawings;
    }

    private String flow(int number) {
        Range range = flows.get(number);
        return decoder.decode(MobiBytes.slice(text, range.start(), range.end()));
    }
}
