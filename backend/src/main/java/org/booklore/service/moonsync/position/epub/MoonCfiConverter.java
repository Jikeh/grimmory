package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonChapterAssembly.ChapterHtml;
import org.booklore.service.moonsync.position.epub.MoonChapterText.ChunkPosition;
import org.booklore.service.moonsync.position.epub.MoonChapterText.SpinePosition;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.IntStream;

/**
 * Between Moon+'s positions in an EPUB (chapter, split, offset) and the CFIs of Grimmory's reader, both ways.
 *
 * <p>A Moon+ position goes through the chapter Moon+ assembled to the same character in a spine file, as Grimmory's
 * reader has the file ({@link MoonChapterText} over {@link ReaderText}), and from there to its steps
 * ({@link ChapterCfi}); a CFI goes the same way back. A picture has no character in the file: its place is the text
 * after it.
 *
 * <p>What can't be converted is empty, whatever is wrong with it, and never throws: a caller falls back to the percent
 * (into Grimmory) or leaves Moon+ alone.
 *
 * <p>Grimmory's other CFI code ({@code org.booklore.util.koreader}) stays that of KOReader and Kobo sync: it works element
 * by element, for KOReader's own pointers, and isn't exact to the character
 * ({@code docs/adr/0001-separate-cfi-code-for-moon-sync.md}).
 *
 * <p>Not thread-safe: chapters and files are read on first use and kept.
 */
public final class MoonCfiConverter {

    /**
     * A place in Grimmory's reader: what its EPUB progress is stored as.
     *
     * @param href  the spine file's path from the zip root
     * @param exact false where Moon+'s text isn't certain (see {@link MoonRendered}), or the reader's ({@link ReaderText}),
     *              so the place may be a bit off
     */
    public record ReaderPosition(String cfi, String href, boolean exact) {
    }

    /** A Moon+ position; {@code exact} as in {@link ReaderPosition}. */
    public record MoonPoint(int chapter, int split, int offset, boolean exact) {
    }

    /**
     * What a CFI covers. The reader's progress is the visible text, from its first character to the one after its last.
     * So {@code end} is the position of the character at the end, not of the last one covered: at the end of a paragraph
     * or chunk it can be past the line break, or in the next chunk or chapter. For a CFI of one place, both are that place.
     */
    public record MoonRange(MoonPoint start, MoonPoint end) {
    }

    private static final int NO_CHAPTER = -1;
    private static final String SVG = "image/svg+xml";

    private final EpubPackage epub;
    private final MoonRenderMode mode;
    private final MoonChapterAssembly assembly;
    private final Map<Integer, Optional<MoonChapterText>> chapters = new HashMap<>();
    private final Map<Integer, Optional<ReaderText>> files = new HashMap<>();

    public MoonCfiConverter(EpubPackage epub, MoonRenderMode mode) {
        this.epub = epub;
        this.mode = mode;
        this.assembly = MoonChapterAssembly.of(epub);
    }

    /**
     * The place in Grimmory's reader of a Moon+ position: the first character shown from there on. An offset past the
     * chunk's text is the text's end, not exact.
     */
    public Optional<ReaderPosition> toCfi(int chapter, int split, int offset) {
        return ifReadable(() -> chapter(chapter).flatMap(text -> text.toSpine(split, offset)).flatMap(this::readerPosition));
    }

    /** Chapters read their files when a place in them is asked for: by then the book may be gone from where it was. */
    private static <T> Optional<T> ifReadable(Supplier<Optional<T>> conversion) {
        try {
            return conversion.get();
        } catch (EpubContentException e) {
            return Optional.empty();
        }
    }

    private Optional<ReaderPosition> readerPosition(SpinePosition place) {
        int spineIndex = place.spineIndex();
        return fileWithPlaces(spineIndex).flatMap(file -> new ChapterCfi(file.text()).point(place.offset())
                .map(steps -> new ReaderPosition(EpubCfi.write(epub.spineCfi(spineIndex), steps), epub.spinePath(spineIndex),
                        place.exact() && file.exact())));
    }

    /**
     * The Moon+ positions of a CFI's start and end, if both have one. Several chapters can hold the same text, as Moon+
     * appends files that no chapter starts in to the last chapter in reading order: the one that starts closest before
     * the place is meant.
     */
    public Optional<MoonRange> toMoon(String cfi) {
        return toMoon(cfi, NO_CHAPTER);
    }

    /**
     * As {@link #toMoon(String)}, but staying in {@code lastChapter} where that has the text too.
     *
     * @param lastChapter the chapter of the book's last known Moon+ position
     */
    public Optional<MoonRange> toMoon(String cfi, int lastChapter) {
        return ifReadable(() -> EpubCfi.parse(cfi).flatMap(parsed -> moonRange(parsed, lastChapter)));
    }

    private Optional<MoonRange> moonRange(EpubCfi cfi, int lastChapter) {
        OptionalInt spineIndex = spineIndex(cfi.spine());
        if (spineIndex.isEmpty()) {
            return Optional.empty();
        }
        Optional<MoonPoint> start = moonPoint(spineIndex.getAsInt(), cfi.start(), lastChapter);
        Optional<MoonPoint> end = cfi.range() ? moonPoint(spineIndex.getAsInt(), cfi.end(), lastChapter) : start;
        return start.flatMap(from -> end.map(to -> new MoonRange(from, to)));
    }

    private OptionalInt spineIndex(List<EpubCfi.Step> steps) {
        StringBuilder path = new StringBuilder();
        steps.forEach(step -> path.append('/').append(step.index()));
        return IntStream.range(0, epub.spineLength()).filter(i -> epub.spineCfi(i).contentEquals(path)).findFirst();
    }

    private Optional<MoonPoint> moonPoint(int spineIndex, List<EpubCfi.Step> steps, int lastChapter) {
        return fileWithPlaces(spineIndex).flatMap(file -> new ChapterCfi(file.text()).offset(steps)
                .flatMap(offset -> moonPoint(new SpinePosition(spineIndex, offset, file.exact()), lastChapter)));
    }

    private Optional<MoonPoint> moonPoint(SpinePosition place, int lastChapter) {
        Predicate<Integer> holds = number -> chapter(number).orElseThrow().holds(place.spineIndex(), place.offset());
        List<Integer> withFile = chaptersWith(place.spineIndex());
        return Optional.of(lastChapter).filter(withFile::contains).filter(holds)
                .or(() -> withFile.stream().filter(holds).findFirst())
                .flatMap(number -> moonPoint(number, place))
                // The end of a chapter's text, with nothing after it in the file.
                .or(() -> withFile.stream().flatMap(number -> moonPoint(number, place).stream()).findFirst());
    }

    private Optional<MoonPoint> moonPoint(int number, SpinePosition place) {
        MoonChapterText chapter = chapter(number).orElseThrow();
        return chapter.toMoon(place.spineIndex(), place.offset())
                .map(at -> new MoonPoint(number, at.split(), pictureBefore(chapter, at, place).orElse(at.offset()),
                        at.exact() && place.exact()));
    }

    /**
     * A place in the blank text after a picture (a cover page has no other) means the picture, not the text after it,
     * which can be another page's. Empty when there is no picture right before it.
     */
    private static OptionalInt pictureBefore(MoonChapterText chapter, ChunkPosition at, SpinePosition place) {
        String text = chapter.rendered(at.split()).text();
        for (int i = at.offset(); i >= 0; i--) {
            // Of a picture, or of a line break Moon+ added: that of the text after it.
            int from = chapter.toSpine(at.split(), i).filter(there -> there.spineIndex() == place.spineIndex())
                    .map(SpinePosition::offset).orElse(Integer.MAX_VALUE);
            boolean picture = i < text.length() && text.charAt(i) == MoonRender.OBJECT_REPLACEMENT;
            if (picture && from <= place.offset()) {
                return OptionalInt.of(i);
            }
            boolean placeItself = i == at.offset();
            boolean shown = placeItself ? from == place.offset() : !picture && !Character.isWhitespace(text.charAt(i));
            if (shown) {
                return OptionalInt.empty();
            }
        }
        return OptionalInt.empty();
    }

    /** The chapters with text of a spine file, the one that starts last first. */
    private List<Integer> chaptersWith(int spineIndex) {
        int count = Math.max(epub.navPoints().map(List::size).orElse(0), epub.spineLength()) + 1;
        Map<Integer, MappedHtml.Piece> starts = new LinkedHashMap<>();
        for (int number = 0; number < count; number++) {
            List<MappedHtml.Piece> pieces = assembly.chapter(number).map(ChapterHtml::pieces).orElse(List.of())
                    .stream().filter(piece -> !piece.synthetic()).toList();
            if (pieces.stream().anyMatch(piece -> piece.spineIndex() == spineIndex) && chapter(number).isPresent()) {
                starts.put(number, pieces.getFirst());
            }
        }
        Comparator<MappedHtml.Piece> readingOrder = Comparator.comparingInt(MappedHtml.Piece::spineIndex)
                .thenComparingInt(MappedHtml.Piece::sourceStart);
        return starts.entrySet().stream().sorted(Map.Entry.comparingByValue(readingOrder.reversed())).map(Map.Entry::getKey).toList();
    }

    private Optional<MoonChapterText> chapter(int number) {
        return chapters.computeIfAbsent(number, n -> assembly.chapter(n).flatMap(chapter -> {
            try {
                return Optional.of(MoonChapterText.of(chapter, epub, mode, i -> file(i)
                        .orElseThrow(() -> new EpubContentException("can't read spine item " + i)).written()));
            } catch (IllegalArgumentException | EpubContentException e) {
                return Optional.empty(); // Moon+ would fail to split it
            }
        }));
    }

    /** Not an SVG file: the reader's tree of it has no body, so its CFIs are counted in another way. */
    private Optional<ReaderText> fileWithPlaces(int spineIndex) {
        return epub.spineMediaType(spineIndex).filter(SVG::equals).isPresent() ? Optional.empty() : file(spineIndex);
    }

    private Optional<ReaderText> file(int spineIndex) {
        return files.computeIfAbsent(spineIndex, i -> {
            try {
                return Optional.of(ReaderText.of(epub.spineContent(i), epub.spineMediaType(i).orElse(null)));
            } catch (EpubContentException e) {
                return Optional.empty();
            }
        });
    }
}
