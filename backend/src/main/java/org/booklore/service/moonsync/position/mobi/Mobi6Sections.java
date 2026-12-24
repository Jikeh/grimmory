package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.MoonHtml;
import org.booklore.service.moonsync.position.mobi.EditedBytes.Edit;
import org.jsoup.nodes.Element;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import java.util.regex.Matcher;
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
    // The reader looks for "<\s*(?:mbp:)?pagebreak[^>]*>" and "<[^<>]+filepos=['\"]?(\d+)[^<>]*>". Where a text has many starts
    // of these and no end, that takes time squared, so here the ends are looked for apart from the patterns.
    private static final Pattern PAGE_BREAK = Pattern.compile("<" + SPACE + "*(?:mbp:)?pagebreak", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK_TARGET = Pattern.compile("filepos=['\"]?([0-9]++)", Pattern.CASE_INSENSITIVE);

    /** Of the books at hand, the one with the most has 327. */
    private static final int MAX_SECTIONS = 100_000;

    /** A link's target: as written, which is its anchor's id, and the place it means. */
    private record Target(String filepos, long place) {
    }

    private record Range(int start, int end) {
    }

    /** One character per byte. */
    private final String text;
    private final MobiTextDecoder decoder;
    /** Where each section starts, and at the end the text's length. */
    private final int[] starts;

    private Mobi6Sections(String text, MobiTextDecoder decoder, int[] starts) {
        this.text = text;
        this.decoder = decoder;
        this.starts = starts;
    }

    static List<MobiSection> of(byte[] text, MobiTextDecoder decoder) {
        String bytes = new String(text, StandardCharsets.ISO_8859_1);
        List<Integer> starts = new ArrayList<>(List.of(0));
        pageBreaks(bytes).forEach(pageBreak -> starts.add(pageBreak.start()));
        if (starts.size() > MAX_SECTIONS) {
            throw new MobiContentException("the book has " + starts.size() + " sections");
        }
        starts.add(text.length);
        return new Mobi6Sections(bytes, decoder, starts.stream().mapToInt(Integer::intValue).toArray()).all(targets(bytes));
    }

    private static List<Range> pageBreaks(String text) {
        List<Range> found = new ArrayList<>();
        Matcher matcher = PAGE_BREAK.matcher(text);
        for (int from = 0; matcher.find(from); from = found.getLast().end()) {
            int last = text.indexOf('>', matcher.end());
            if (last < 0) {
                break;
            }
            found.add(new Range(matcher.start(), last + 1));
        }
        return found;
    }

    /** What the links in the text point to, as written. In a tag that has two, the last one counts. */
    private static Set<String> links(String text) {
        Set<String> links = new LinkedHashSet<>();
        Matcher target = LINK_TARGET.matcher(text);
        int next;
        int end = 0;
        for (int tag = text.indexOf('<'); tag >= 0; tag = next) {
            next = text.indexOf('<', tag + 1);
            end = end > tag ? end : text.indexOf('>', tag + 1);
            if (end < 0) {
                break;
            }
            if (next >= 0 && next < end) {
                continue;
            }
            String last = null;
            // At least one character comes before it.
            target.region(Math.min(tag + 2, end), end);
            while (target.find()) {
                last = target.group(1);
            }
            if (last != null) {
                links.add(last);
            }
        }
        return links;
    }

    private static List<Target> targets(String bytes) {
        return links(bytes).stream()
                .flatMap(filepos -> place(filepos).stream().mapToObj(place -> new Target(filepos, place)))
                .sorted(Comparator.comparingLong(Target::place)).toList();
    }

    private List<MobiSection> all(List<Target> targets) {
        List<MobiSection> sections = new ArrayList<>();
        sections.add(section(0, List.of()));
        int contents = contents(sections.getFirst().html());
        int target = 0;
        while (target < targets.size() && targets.get(target).place() < starts[1]) {
            target++;
        }
        for (int i = 1; i < starts.length - 1; i++) {
            int from = target;
            while (target < targets.size() && targets.get(target).place() < starts[i + 1]) {
                target++;
            }
            sections.add(section(i, i == contents ? List.of() : targets.subList(from, target)));
        }
        return sections;
    }

    private MobiSection section(int section, List<Target> targets) {
        int start = starts[section];
        EditedBytes bytes = EditedBytes.of(text, start, starts[section + 1]).with(targets.stream()
                .map(target -> Edit.insert((int) target.place() - start, "<a id=\"filepos" + target.filepos() + "\"></a>")).toList());
        String html = decoder.decode(bytes.toBytes());
        List<Edit> removed = new ArrayList<>();
        TextBytes places = new TextBytes(html, decoder);
        StringBuilder kept = new StringBuilder(html.length());
        int at = 0;
        for (Range pageBreak : pageBreaks(html)) {
            kept.append(html, at, pageBreak.start());
            at = pageBreak.end();
            int from = places.positionOf(pageBreak.start());
            removed.add(Edit.remove(from, places.positionOf(pageBreak.end())));
        }
        kept.append(html, at, html.length());
        return MobiSection.html(section, kept.toString(), starts[section + 1] - start, decoder.decoded(bytes).with(removed).copies());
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
