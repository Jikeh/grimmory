package org.booklore.service.moonsync.position.epub;

import java.util.Optional;

/**
 * The text Moon+ renders for one chunk, and the map between its offsets and the chunk's plain-text offsets
 * ({@link ChapterText}'s convention: every text node, script and style excluded).
 *
 * <p>Characters Moon+ adds itself (line breaks, image placeholders, the {@code [n/N]} marker) have no plain offset;
 * plain characters it drops (collapsed whitespace, soft hyphens) have no rendered one. Under Moon+'s rules a plain
 * offset maps to the rendered position of that character (past anything Moon+ inserted before it), and a rendered
 * offset to the plain character it shows, or to the next one for an inserted character.
 *
 * <p>Under readsync's rules ({@link MoonRender.Rules#READSYNC}) the map is readsync's {@code table}
 * ({@code moon_render.js}): {@code table[s]} is the rendered length once {@code s} plain characters have been read,
 * so a paragraph's first character maps to the line break before it, and back to the plain offset after it.
 *
 * <p>Some markup makes Moon+'s text depend on things this library can't know (the screen's font metrics or width, a
 * setting, Moon+'s version). The text is then only exact up to {@link #exactLength()}, and
 * {@link #inexactReason()} says why.
 */
public final class MoonRendered {

    private final String text;
    private final int sourceLength;
    /** READSYNC: readsync's table. MOON: per rendered character, twice its plain offset, minus one if Moon+ inserted it. */
    private final int[] map;
    private final boolean readsyncTable;
    private final int exactLength;
    private final int misreadFrom;
    private final Optional<String> inexactReason;
    private final Optional<int[]> pictures;

    private MoonRendered(String text, int sourceLength, int[] map, boolean readsyncTable, int exactLength,
                         int misreadFrom, Optional<String> inexactReason, Optional<int[]> pictures) {
        this.text = text;
        this.sourceLength = sourceLength;
        this.map = map;
        this.readsyncTable = readsyncTable;
        this.exactLength = exactLength;
        this.misreadFrom = misreadFrom;
        this.inexactReason = inexactReason;
        this.pictures = pictures;
    }

    /** By readsync's rules, which leave nothing uncertain. */
    static MoonRendered withTable(String text, int[] table) {
        return new MoonRendered(text, table.length - 1, table, true, text.length(), Integer.MAX_VALUE, Optional.empty(), Optional.empty());
    }

    /**
     * @param misreadFrom from where on the plain offsets aren't certain: Moon+'s parser and the plain text's read different characters
     * @param pictures    see {@link #pictures()}
     */
    static MoonRendered withKeys(String text, int sourceLength, int[] keys, int exactLength, int misreadFrom,
                                 Optional<String> inexactReason, Optional<int[]> pictures) {
        return new MoonRendered(text, sourceLength, keys, false, exactLength, misreadFrom, inexactReason, pictures);
    }

    /**
     * Where the picture of each {@code <img>} and {@code <image>} is, in their order, or -1 for one that Moon+ hides. A picture is no plain text, so its plain
     * offset is that of others next to it, too.
     *
     * @return empty when that can't be told
     */
    Optional<int[]> pictures() {
        return pictures;
    }

    /** The rendered text, marker included. */
    public String text() {
        return text;
    }

    /** How many plain characters the chunk has. */
    public int sourceLength() {
        return sourceLength;
    }

    /** How much of {@link #text()} is certainly Moon+'s: all of it unless {@link #inexactReason()} is present. */
    public int exactLength() {
        return exactLength;
    }

    public Optional<String> inexactReason() {
        return inexactReason;
    }

    /** Whether the character at {@code moonOffset} is certainly there: Moon+ may insert text at the inexact end. */
    boolean isExactCharacter(int moonOffset) {
        return moonOffset < exactLength || inexactReason.isEmpty();
    }

    /**
     * Whether {@link #toSource} is certain. It still is right at the inexact end when Moon+ may insert text there: the
     * next plain character is the same. It isn't when Moon+'s parser and the plain text's read different characters.
     */
    boolean isExactPlainOffset(int moonOffset) {
        return isExactCharacter(moonOffset) || moonOffset == exactLength && !isMisread(moonOffset);
    }

    /** Whether the character at {@code moonOffset} can be one of the book that the plain text has in another place. */
    boolean isMisread(int moonOffset) {
        return moonOffset >= misreadFrom;
    }

    /** Whether the character at {@code moonOffset} is one of the plain text, not one that Moon+ inserted. Not for readsync's rules. */
    boolean isFromSource(int moonOffset) {
        return moonOffset < map.length && map[moonOffset] % 2 == 0;
    }

    /** Whether the character at {@code moonOffset} is one of the plain text that can be seen. */
    boolean isTextOfTheBook(int moonOffset) {
        return isFromSource(moonOffset) && HighlightText.isVisible(text.charAt(moonOffset));
    }

    /** Whether it is something that a page can start with: also a picture, or a player. */
    boolean isPictureOrTextOfTheBook(int moonOffset) {
        return text.charAt(moonOffset) == MoonRender.OBJECT_REPLACEMENT || isTextOfTheBook(moonOffset);
    }

    /** Whether Moon+ shows the character at {@code moonOffset} for the second time: that of a drop cap that it took back ({@code removeFloatInSameLine}). */
    boolean isShownAgain(int moonOffset) {
        return moonOffset > 0 && isFromSource(moonOffset) && isFromSource(moonOffset - 1) && map[moonOffset] == map[moonOffset - 1];
    }

    /**
     * The rendered offset of plain offset {@code sourceOffset}, clamped to the end of the plain text (where the
     * text Moon+ adds after it, the marker included, starts).
     *
     * @throws IllegalArgumentException for a negative offset
     */
    public int toMoon(int sourceOffset) {
        if (sourceOffset < 0) {
            throw new IllegalArgumentException("sourceOffset must be >= 0, got " + sourceOffset);
        }
        if (readsyncTable) {
            return map[Math.min(sourceOffset, map.length - 1)];
        }
        // The first character at or after the plain character, skipping what Moon+ inserted before it; at the end,
        // before what it added after the last one.
        int key = sourceOffset >= sourceLength ? 2 * sourceLength - 1 : 2 * sourceOffset;
        return firstAtLeast(key);
    }

    /** The first index of the (ascending) map whose value is at least {@code value}, its length without one. */
    private int firstAtLeast(int value) {
        int lo = 0;
        int hi = map.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (map[mid] < value) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /**
     * The plain offset of rendered offset {@code moonOffset}: the plain character shown there, the next one for a
     * character Moon+ inserted, the plain length past the end.
     *
     * @throws IllegalArgumentException for a negative offset
     */
    public int toSource(int moonOffset) {
        if (moonOffset < 0) {
            throw new IllegalArgumentException("moonOffset must be >= 0, got " + moonOffset);
        }
        if (!readsyncTable) {
            return moonOffset >= map.length ? sourceLength : (map[moonOffset] + 1) / 2;
        }
        // readsync's mapMoonOffsetToSourceOffset: the smallest plain offset whose table entry reaches it.
        return Math.min(firstAtLeast(moonOffset), sourceLength);
    }
}
