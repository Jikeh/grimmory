package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.MoonHtml;
import org.jsoup.nodes.Element;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalLong;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/**
 * The sections Grimmory's reader makes of a MOBI6 text: it cuts the bytes at each {@code <mbp:pagebreak>}, and puts an
 * empty {@code <a id="filepos…">} at each place a link in the book points to. A link gives its target as a place in the
 * bytes of the text ({@code filepos}).
 *
 * <p>Two sections don't get these anchors, since the reader reads them, and keeps what it read, before it looks for the
 * links: the first one, where it looks for the book's guide, and the one with the table of contents, if the guide names
 * one. An anchor is an element, so it counts in a CFI.
 */
final class Mobi6Sections {

    /** What {@code \s} is in JavaScript, of which only the first line can be in bytes taken for characters. */
    private static final String SPACE = "[\\t\\n\\x0B\\f\\r \\u00A0"
            + "\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]";
    private static final Pattern PAGE_BREAK = Pattern.compile("<" + SPACE + "*(?:mbp:)?pagebreak[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK = Pattern.compile("<[^<>]+filepos=['\"]?([0-9]+)[^<>]*>", Pattern.CASE_INSENSITIVE);

    /** A link's target: as written, which is its anchor's id, and the place it means. */
    private record Target(String filepos, long place) {
    }

    private final byte[] text;
    private final MobiTextDecoder decoder;
    /** Where each section starts, and at the end the text's length. */
    private final int[] starts;

    private Mobi6Sections(byte[] text, MobiTextDecoder decoder, int[] starts) {
        this.text = text;
        this.decoder = decoder;
        this.starts = starts;
    }

    static List<MobiSection> of(byte[] text, MobiTextDecoder decoder) {
        String bytes = new String(text, StandardCharsets.ISO_8859_1); // one character per byte
        List<Integer> starts = new ArrayList<>(List.of(0));
        PAGE_BREAK.matcher(bytes).results().map(MatchResult::start).forEach(starts::add);
        starts.add(text.length);
        return new Mobi6Sections(text, decoder, starts.stream().mapToInt(Integer::intValue).toArray()).all(targets(bytes));
    }

    private static List<Target> targets(String bytes) {
        return LINK.matcher(bytes).results().map(link -> link.group(1)).distinct()
                .flatMap(filepos -> place(filepos).stream().mapToObj(place -> new Target(filepos, place)))
                .sorted(Comparator.comparingLong(Target::place)).toList();
    }

    private List<MobiSection> all(List<Target> targets) {
        String first = html(0, List.of());
        int contents = contents(first);
        List<MobiSection> sections = new ArrayList<>();
        for (int i = 0; i < starts.length - 1; i++) {
            int start = starts[i];
            int end = starts[i + 1];
            String html = i == 0 ? first : html(i, i == contents ? List.of()
                    : targets.stream().filter(target -> target.place() >= start && target.place() < end).toList());
            sections.add(MobiSection.html(i, html, end - start));
        }
        return sections;
    }

    private String html(int section, List<Target> targets) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int from = starts[section];
        for (Target target : targets) {
            int place = (int) target.place();
            bytes.write(text, from, place - from);
            bytes.writeBytes(("<a id=\"filepos" + target.filepos() + "\"></a>").getBytes(StandardCharsets.US_ASCII));
            from = place;
        }
        bytes.write(text, from, starts[section + 1] - from);
        return PAGE_BREAK.matcher(decoder.decode(bytes.toByteArray())).replaceAll("");
    }

    /** The section the guide in the first one says the table of contents is in; {@code -1} when it names none. */
    private int contents(String first) {
        for (Element reference : MoonHtml.parse(first).getElementsByTag("reference")) {
            if (Arrays.asList(reference.attr("type").split(SPACE, -1)).contains("toc")) {
                OptionalLong place = place(reference.attr("filepos"));
                for (int i = 0; place.isPresent() && i < starts.length - 1; i++) {
                    if (starts[i + 1] > place.getAsLong()) {
                        return i;
                    }
                }
                return -1;
            }
        }
        return -1;
    }

    /** Empty for what isn't a number, or is too large to be a place in a book. */
    private static OptionalLong place(String filepos) {
        try {
            return OptionalLong.of(Long.parseLong(filepos.strip()));
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }
}
