package org.booklore.service.moonsync.position.epub;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.stream.IntStream;

import static org.jsoup.parser.Parser.unescapeEntities;

/**
 * The plain text ({@link ChapterText}) of some HTML, together with where in the HTML each stretch of it is written.
 * The two don't always come in the same order: an HTML parser moves the text of a table that is outside its cells in
 * front of the table. So a cut in the HTML isn't one cut in the text, and the text before it can't tell its place.
 *
 * <p>Positions are those of the newline-normalized HTML ({@link #position}).
 */
final class WrittenText {

    /** A piece of the plain text, where it is written, and where it is in the plain text. */
    record Stretch(MoonHtml.TextRun run, int plainStart) {

        int start() {
            return run.start();
        }

        int end() {
            return run.end();
        }

        int length() {
            return run.text().length();
        }
    }

    /** Where each {@code \r\n}, one character of {@link #html}, starts in the HTML as it was given. */
    private final int[] windowsLineEnds;
    private final String html;
    private final String text;
    /** By start, without the text jsoup gives no place (it can't be found again in another HTML). */
    private final NavigableMap<Integer, Stretch> stretches = new TreeMap<>();

    /** The plain text of the tree {@link MoonHtml} makes of {@code raw}. */
    WrittenText(String raw) {
        this(raw, MoonHtml.textRuns(raw));
    }

    /** @param runs another parser's text of {@code raw}, in its order */
    WrittenText(String raw, List<MoonHtml.TextRun> runs) {
        this.windowsLineEnds = IntStream.range(0, raw.length() - 1).filter(i -> raw.startsWith("\r\n", i)).toArray();
        this.html = MoonHtml.normalizeNewlines(raw);
        StringBuilder plain = new StringBuilder();
        for (MoonHtml.TextRun run : runs) {
            if (run.start() >= 0) {
                stretches.putIfAbsent(run.start(), new Stretch(run, plain.length()));
            }
            plain.append(run.text());
        }
        this.text = plain.toString();
    }

    String text() {
        return text;
    }

    /** Where a position of the HTML as it was given is in the newline-normalized one. */
    int position(int rawPosition) {
        int before = Arrays.binarySearch(windowsLineEnds, rawPosition - 1);
        return rawPosition - (before < 0 ? -before - 1 : before);
    }

    /** The stretches written in {@code [from, to)}, wholly or in part. */
    List<Stretch> writtenIn(int from, int to) {
        if (from >= to) {
            return List.of();
        }
        Integer first = stretches.floorKey(from);
        return stretches.subMap(first == null ? from : first, to).values().stream()
                .filter(stretch -> stretch.end() > from).toList();
    }

    /** The plain offset of what is written at {@code position}, which is in the stretch or its end. */
    int plainOffset(Stretch stretch, int position) {
        int length = stretch.length();
        if (position >= stretch.end()) {
            return stretch.plainStart() + length;
        }
        boolean asWritten = stretch.end() - stretch.start() == length; // no character references in it
        int before = asWritten ? position - stretch.start()
                : unescapeEntities(html.substring(stretch.start(), position), false).length();
        return stretch.plainStart() + Math.min(before, length);
    }

    /** The plain offset of the first text written at or after {@code position}, the text's end without one. */
    int plainOffsetFrom(int position) {
        Map.Entry<Integer, Stretch> next = stretches.ceilingEntry(position);
        return next == null ? text.length() : next.getValue().plainStart();
    }
}
