package org.booklore.service.moonsync.position.epub;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

/**
 * Where Moon+ cuts an oversized chapter into chunks (the {@code split} of a {@code .po}), two ways:
 *
 * <ul>
 *   <li>{@link #moonChunks}: Moon+'s own {@code A.createSplitHtmls} (decompiled 10.8, confirmed on the device by
 *       Ulysses' chunk boundaries, the {@code >} cut included), which positions use. A chapter's HTML longer than
 *       {@value #SPLIT_TRIGGER} characters is cut at the next {@code <p} from {@value #SPLIT_TRIGGER} on (then
 *       {@code <P}, {@code <div}, {@code <DIV}, each tried only when the previous one appears nowhere after that
 *       point); if the one found is more than {@value #SPLIT_SEARCH_WINDOW} characters further on, right after the
 *       next {@code >}. The next search starts {@value #SPLIT_TRIGGER} after the cut. Each chunk is cleaned
 *       ({@code A.cleanHtml}); one shorter than {@value #EMPTY_CHUNK} characters without visible text is dropped (and
 *       not numbered). A chunk whose last {@code <div …>} (searched up to the search start) has no later
 *       {@code </div} hands that tag to the next chunk; a chunk without any {@code <div} keeps handing on the previous
 *       one. Every chunk but the last ends with a {@code [n/N]} marker when the chapter is under
 *       {@value #PART_LABEL_LIMIT} characters.</li>
 *   <li>{@link #rawBoundaries}: readsync's {@code cfi_bridge/lib/moon_split.js} ({@code splitRawHtmlBoundaries}),
 *       ported as is for the chapter map's single-chunk guard and the differential harness. It differs from Moon+:
 *       the carried tag shifts its search start, it takes whichever of {@code <p} and {@code <div} comes first, it
 *       works on a file's {@code <body>} content, and it never drops a chunk.</li>
 * </ul>
 */
public final class MoonSplit {

    static final int SPLIT_TRIGGER = 100_000;
    static final int SPLIT_SEARCH_WINDOW = 20_000;
    /** {@code createSplitHtmls}: a chunk longer than five times the trigger is cut to twice the trigger. */
    private static final int OVERSIZED_CHUNK = SPLIT_TRIGGER * 5;
    private static final int OVERSIZED_CHUNK_KEPT = SPLIT_TRIGGER * 2;
    /** A chunk this short with no visible text is dropped. */
    static final int EMPTY_CHUNK = 200;
    /** Chapters this long get no {@code [n/N]} markers. */
    static final int PART_LABEL_LIMIT = 2_000_000;
    /** {@code A.deleteEndBreak} leaves longer text alone. */
    private static final int DELETE_END_BREAK_LIMIT = 100_000;
    private static final char SOFT_HYPHEN = '\u00AD';
    private static final String BREAK = "<br>";

    /**
     * One chunk Moon+ renders: {@code [rawStart, rawEnd)} of the chapter's HTML, the {@code <div …>} tag carried into
     * it, and its {@code [n/N]} label ({@code null} for the last chunk, an unsplit chapter and one of
     * {@value #PART_LABEL_LIMIT} characters or more). {@link #html()} is what it renders before cleaning: the carried
     * tag, then the slice (cut short for an oversized chunk, as Moon+ does).
     */
    public record Chunk(int rawStart, int rawEnd, String carried, @Nullable String partLabel, String html) {
    }

    private MoonSplit() {
    }

    /**
     * Moon+'s chunks of a chapter ({@code A.adjustChapterHtml} / {@code createSplitHtmls}).
     *
     * @param html the chapter's HTML as Moon+ assembles it ({@link MoonChapterAssembly}), not cleaned
     * @throws IllegalArgumentException where Moon+ itself fails: every chunk dropped, or a carried {@code <div} without
     *                                  a closing {@code >}
     */
    public static List<Chunk> moonChunks(String html, MoonRenderMode mode) {
        int length = html.length();
        if (length <= SPLIT_TRIGGER) {
            return List.of(new Chunk(0, length, "", null, html));
        }
        record Kept(int start, int end, String carried, String slice) {
        }
        List<Kept> kept = new ArrayList<>();
        String carry = "";
        int searchFrom = SPLIT_TRIGGER;
        int start = 0;
        while (true) {
            int cut = searchFrom <= length - 1 ? moonCut(html, searchFrom) : length;
            String slice = html.substring(start, cut);
            if (slice.length() > OVERSIZED_CHUNK) {
                slice = slice.substring(0, OVERSIZED_CHUNK_KEPT);
            }
            String cleaned = cleanHtml(slice, mode);
            if (cleaned.length() >= EMPTY_CHUNK || !MoonRender.isEmptyText(html2Text(cleaned))) {
                kept.add(new Kept(start, cut, carry, slice));
                String lower = lowerCaseIfSameLength(cleaned);
                int open = lower.lastIndexOf("<div", searchFrom);
                if (open >= 0) {
                    if (lower.lastIndexOf("</div") < open) {
                        int close = cleaned.indexOf('>', open);
                        if (close < 0) {
                            throw new IllegalArgumentException("Moon+ fails on a chunk ending in an unclosed <div");
                        }
                        carry = cleaned.substring(open, close + 1);
                    } else {
                        carry = "";
                    }
                }
            }
            if (cut >= length) {
                break;
            }
            searchFrom = SPLIT_TRIGGER + cut;
            start = cut;
        }
        if (kept.isEmpty()) {
            throw new IllegalArgumentException("Moon+ fails on a chapter whose every chunk is blank");
        }
        if (kept.size() == 1) {
            Kept only = kept.getFirst();
            return List.of(new Chunk(only.start(), only.end(), "", null, only.slice()));
        }
        boolean labelled = length < PART_LABEL_LIMIT;
        List<Chunk> chunks = new ArrayList<>();
        for (int i = 0; i < kept.size(); i++) {
            Kept chunk = kept.get(i);
            String label = labelled && i < kept.size() - 1 ? "[" + (i + 1) + "/" + kept.size() + "]" : null;
            chunks.add(new Chunk(chunk.start(), chunk.end(), chunk.carried(), label, chunk.carried() + chunk.slice()));
        }
        return List.copyOf(chunks);
    }

    /** Where {@code createSplitHtmls} cuts, searching from {@code from}. */
    private static int moonCut(String html, int from) {
        int cut = -1;
        for (String needle : new String[]{"<p", "<P", "<div", "<DIV"}) {
            cut = html.indexOf(needle, from);
            if (cut >= 0) {
                break;
            }
        }
        if (cut < 0 || cut > SPLIT_SEARCH_WINDOW + from) {
            int gt = html.indexOf('>', from);
            cut = gt >= 0 ? gt + 1 : html.length();
        }
        return cut;
    }

    /** {@code A.cleanHtml} for HTML content. */
    static String cleanHtml(String html, MoonRenderMode mode) {
        int[] kept = clean(html, IntStream.range(0, html.length()).toArray(), mode);
        StringBuilder cleaned = new StringBuilder(kept.length);
        for (int position : kept) {
            cleaned.append(html.charAt(position));
        }
        return cleaned.toString();
    }

    /**
     * The positions in {@link Chunk#html()} that Moon+ keeps. It cleans twice: {@code createSplitHtmls} the slice alone,
     * then {@code BaseEBook} the whole, with the carried tag before it and the {@code [n/N]} label after it.
     */
    static int[] keptByCleaning(Chunk chunk, MoonRenderMode mode) {
        String html = chunk.html();
        int carried = chunk.carried().length();
        int[] slice = clean(html, IntStream.range(carried, html.length()).toArray(), mode);
        int[] whole = IntStream.concat(IntStream.range(0, carried), Arrays.stream(slice)).toArray();
        if (chunk.partLabel() == null) {
            return clean(html, whole, mode);
        }
        if (!mode.trimBlankSpace()) {
            return whole;
        }
        int[] kept = withoutNewlinesAtTags(html, whole);
        return Arrays.copyOf(kept, withoutTrailingNewlines(html, kept, kept.length)); // the label starts with a tag
    }

    /**
     * Which of these positions {@code A.cleanHtml} keeps: soft hyphens go; with trimming, so do the newlines right
     * after a {@code >} and right before a {@code <}; and {@code deleteEndBreak}'s blanks and breaks.
     */
    private static int[] clean(String html, int[] positions, MoonRenderMode mode) {
        int[] kept = Arrays.stream(positions).filter(i -> html.charAt(i) != SOFT_HYPHEN).toArray();
        return deleteEndBreak(html, mode.trimBlankSpace() ? withoutNewlinesAtTags(html, kept) : kept);
    }

    private static int[] withoutNewlinesAtTags(String html, int[] positions) {
        int[] kept = new int[positions.length];
        int size = 0;
        for (int i = 0; i < positions.length; i++) {
            char c = html.charAt(positions[i]);
            if (c == '<') {
                size = withoutTrailingNewlines(html, kept, size);
            } else if (size > 0 && html.charAt(kept[size - 1]) == '>') {
                boolean pair = c == '\r' && i + 1 < positions.length && html.charAt(positions[i + 1]) == '\n';
                if (c == '\n' || pair) {
                    i += pair ? 1 : 0;
                    continue;
                }
            }
            kept[size++] = positions[i];
        }
        return Arrays.copyOf(kept, size);
    }

    private static int withoutTrailingNewlines(String html, int[] kept, int size) {
        int end = size;
        while (end > 0 && html.charAt(kept[end - 1]) == '\n') {
            end--;
            if (end > 0 && html.charAt(kept[end - 1]) == '\r') {
                end--;
            }
        }
        return end;
    }

    /** {@code A.deleteEndBreak}: trimmed, without trailing {@code <br>}, ideographic or no-break spaces. */
    private static int[] deleteEndBreak(String html, int[] kept) {
        if (kept.length > DELETE_END_BREAK_LIMIT) {
            return kept;
        }
        int from = 0;
        int to = kept.length;
        while (from < to && html.charAt(kept[from]) <= ' ') {
            from++;
        }
        while (to > from && html.charAt(kept[to - 1]) <= ' ') {
            to--;
        }
        while (to > from) {
            char last = html.charAt(kept[to - 1]);
            if (last == '\u3000' || last == '\u00A0') {
                to--;
            } else if (endsWithBreak(html, kept, from, to)) {
                to -= BREAK.length();
            } else {
                break;
            }
        }
        return Arrays.copyOfRange(kept, from, to);
    }

    private static boolean endsWithBreak(String html, int[] kept, int from, int to) {
        if (to - from < BREAK.length()) {
            return false;
        }
        for (int i = 0; i < BREAK.length(); i++) {
            if (html.charAt(kept[to - BREAK.length() + i]) != BREAK.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /** {@code T.getLowerCaseIfSameLen}: positions in the result are positions in {@code text}. */
    static String lowerCaseIfSameLength(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.length() == text.length() ? lower : text;
    }

    /** {@code T.html2Text}: the trimmed text between each {@code >} and the next {@code <}, comments removed. */
    static String html2Text(String html) {
        String text = deleteHtmlComments(html);
        int from = text.indexOf("<body");
        if (from < 0) {
            from = text.indexOf("<BODY");
        }
        if (from < 0) {
            from = 0;
        }
        StringBuilder out = new StringBuilder();
        int gt = -1;
        int lt = -1;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '>') {
                gt = i;
                lt = -1;
            }
            if (c == '<') {
                lt = i;
            }
            if (gt > 0 && lt > gt + 1) {
                String between = text.substring(gt + 1, lt).trim();
                if (!between.isEmpty()) {
                    out.append(between).append(' ');
                }
                gt = -1;
                lt = -1;
            }
        }
        return out.toString();
    }

    private static String deleteHtmlComments(String html) {
        String text = html;
        int from = 0;
        while (true) {
            from = text.indexOf("<!--", from);
            int end = from < 0 ? -1 : text.indexOf("-->", from);
            if (end < 0) {
                return text;
            }
            text = text.substring(0, from) + text.substring(end + 3);
        }
    }

    /**
     * Chunk boundaries as offsets into {@code html}: {@code 0}, each cut, then {@code html.length()}. One chunk when
     * the chapter isn't split.
     *
     * @throws IllegalArgumentException when the {@code >} fallback finds no {@code >} (readsync throws too)
     */
    public static List<Integer> rawBoundaries(String html) {
        List<Integer> boundaries = new ArrayList<>();
        boundaries.add(0);
        int[] range = bodyContentRange(html);
        String content = html.substring(range[0], range[1]);
        int consumed = 0;
        String carry = "";
        while (consumed < content.length()) {
            String working = carry + content.substring(consumed);
            if (working.length() <= SPLIT_TRIGGER) {
                break;
            }
            int splitAt = findSplitPoint(working);
            String carried = findCarriedDiv(working.substring(0, splitAt));
            int originalChunkLength = splitAt - carry.length();
            if (originalChunkLength <= 0) {
                throw new IllegalArgumentException("moon split produced a non-positive chunk length");
            }
            consumed += originalChunkLength;
            boundaries.add(range[0] + consumed);
            carry = carried;
        }
        boundaries.add(html.length());
        return List.copyOf(boundaries);
    }

    public static int chunkCount(String html) {
        return rawBoundaries(html).size() - 1;
    }

    /** readsync's {@code describeMoonSplitMap}: each chunk's raw bounds and plain-text bounds ({@link ChapterText}). */
    public record SplitMap(int rawLength, int plainLength, boolean hasPartLabels, List<RawChunk> chunks) {
    }

    /** One chunk of a {@link SplitMap}; readsync calls the plain bounds {@code renderedStart}/{@code renderedEnd}. */
    public record RawChunk(int subIndex, int rawStart, int rawEnd, int plainStart, int plainEnd) {
    }

    /**
     * readsync's split map of a spine file: {@link #rawBoundaries}, each measured in plain text by parsing the file
     * up to it ({@code renderedLengthForPrefix}).
     */
    public static SplitMap readsyncSplitMap(String html) {
        List<Integer> boundaries = rawBoundaries(html);
        List<Integer> plain = boundaries.stream()
                .map(b -> b == 0 ? 0 : ChapterText.of(html.substring(0, b)).length()).toList();
        List<RawChunk> chunks = new ArrayList<>();
        for (int i = 0; i < boundaries.size() - 1; i++) {
            chunks.add(new RawChunk(i, boundaries.get(i), boundaries.get(i + 1), plain.get(i), plain.get(i + 1)));
        }
        return new SplitMap(html.length(), plain.getLast(), html.length() < PART_LABEL_LIMIT, List.copyOf(chunks));
    }

    /** {@code [start, end)} of the {@code <body>} content, or the whole text without a usable {@code <body>} tag. */
    static int[] bodyContentRange(String html) {
        int bodyOpen = findBodyOpen(html);
        if (bodyOpen < 0) {
            return new int[]{0, html.length()};
        }
        int bodyTagEnd = html.indexOf('>', bodyOpen);
        if (bodyTagEnd < 0) {
            return new int[]{0, html.length()};
        }
        // Like the JavaScript: the index found in the lower-cased copy is used on the original.
        int bodyClose = html.toLowerCase(Locale.ROOT).lastIndexOf("</body>");
        if (bodyClose < 0 || bodyClose < bodyTagEnd) {
            return new int[]{bodyTagEnd + 1, html.length()};
        }
        return new int[]{bodyTagEnd + 1, bodyClose};
    }

    /** {@code html.search(/<body\b/i)}. */
    private static int findBodyOpen(String html) {
        for (int i = html.indexOf('<'); i >= 0 && i + 5 <= html.length(); i = html.indexOf('<', i + 1)) {
            if (html.regionMatches(true, i + 1, "body", 0, 4)
                    && (i + 5 == html.length() || !isWordChar(html.charAt(i + 5)))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }

    static int findSplitPoint(String html) {
        int searchEnd = Math.min(html.length(), SPLIT_TRIGGER + SPLIT_SEARCH_WINDOW);
        int preferred = findPreferredBoundary(html, SPLIT_TRIGGER, searchEnd);
        if (preferred >= 0) {
            return preferred;
        }
        int nextGt = html.indexOf('>', SPLIT_TRIGGER);
        if (nextGt < 0) {
            throw new IllegalArgumentException("moon split fallback could not find a closing '>' after the split trigger");
        }
        return nextGt + 1;
    }

    static int findPreferredBoundary(String html, int start, int end) {
        int best = -1;
        for (String needle : new String[]{"<p", "<div"}) {
            int idx = html.indexOf(needle, start);
            if (idx >= 0 && idx <= end && (best < 0 || idx < best)) {
                best = idx;
            }
        }
        return best;
    }

    static String findCarriedDiv(String chunk) {
        int open = chunk.lastIndexOf("<div");
        if (open < 0 || chunk.lastIndexOf("</div>") > open) {
            return "";
        }
        int tagEnd = chunk.indexOf('>', open);
        return tagEnd < 0 ? "" : chunk.substring(open, tagEnd + 1);
    }
}
