package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonChapterText.ChunkPosition;
import org.booklore.service.moonsync.position.epub.MoonChapterText.SpinePosition;
import org.booklore.service.moonsync.position.epub.MoonPlaceTrace.Excerpt;
import org.booklore.service.moonsync.position.epub.MoonPlaceTrace.Failure;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Between Moon+'s positions in an EPUB or MOBI-family book (chapter, split, offset) and the CFIs of Grimmory's reader, both
 * ways.
 *
 * <p>A Moon+ position goes through the chapter Moon+ assembled to the same character in a section of Grimmory's reader, in an
 * EPUB a spine file ({@link MoonChapterText} over {@link SyncedBook.Section}), and from there to its steps
 * ({@link ChapterCfi}); a CFI goes the same way back. A picture has no character in the file. A page of either app that starts with
 * one is at its element ({@link #toCfi}, {@link #startInMoon}); {@link #toMoon} takes it for the text after it.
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
     * @param href  the spine file's path from the zip root, empty in a MOBI-family book
     * @param exact false where Moon+'s text isn't certain (see {@link MoonRendered}), or the reader's ({@link ReaderText}),
     *              so the place may be a bit off
     */
    public record ReaderPosition(String cfi, String href, boolean exact) {
    }

    /**
     * A passage in Grimmory's reader: what a highlight is stored as.
     *
     * @param section the reader's, in an EPUB the spine file, counted from 0
     * @param start   of its first character in the section's text
     * @param end     after its last one
     * @param exact   as in {@link ReaderPosition}
     */
    public record ReaderSelection(String cfi, int section, int start, int end, boolean exact) {

        public boolean overlaps(ReaderSelection other) {
            return section == other.section && start < other.end && other.start < end;
        }

        ReaderSelection inexact() {
            return new ReaderSelection(cfi, section, start, end, false);
        }
    }

    /** A Moon+ position; {@code exact} as in {@link ReaderPosition}. */
    public record MoonPoint(int chapter, int split, int offset, boolean exact) {
    }

    /**
     * A passage in Moon+: what a highlight is stored as there.
     *
     * @param offset of its first character in the part of the chapter
     * @param text   as Moon+ shows it, with its line breaks; as long as the passage
     * @param exact  as in {@link ReaderPosition}
     */
    public record MoonPassage(int chapter, int split, int offset, String text, boolean exact) {
    }

    /**
     * What a CFI covers. The reader's progress is the visible text, from its first character to the one after its last.
     * So {@code end} is the position of the character at the end, not of the last one covered: at the end of a paragraph
     * or chunk it can be past the line break, or in the next chunk or chapter. For a CFI of one place, both are that place.
     */
    public record MoonRange(MoonPoint start, MoonPoint end) {
    }

    /** In characters. A page is longer. */
    private static final int HIDDEN_AT_START = 100;

    /** Between two chapters. More would take long to go through, in a file that Moon+ shows nothing of. */
    private static final int MOST_LOOKED_AT = 100;

    /** For a book without a known Moon+ position. */
    public static final int NO_CHAPTER = -1;

    /** What doesn't depend on how Moon+ shows the book. */
    private record Content(SyncedBook book, MoonChapterAssembly assembly, Map<Integer, Optional<SyncedBook.Section>> sections) {

        static Content of(SyncedBook book) {
            return new Content(book, MoonChapterAssembly.of(book), new HashMap<>());
        }

        Optional<SyncedBook.Section> section(int number) {
            return sections.computeIfAbsent(number, book::section);
        }

        Optional<SyncedBook.Section> sectionWithPlaces(int number) {
            return book.hasPlaces(number) ? section(number) : Optional.empty();
        }
    }

    private final Content content;
    private final SyncedBook book;
    private final MoonRenderMode mode;
    private final Map<Integer, Optional<MoonChapterText>> chapters = new HashMap<>();
    /** Why a chapter isn't in {@link #chapters}. */
    private final Map<Integer, String> unreadable = new HashMap<>();
    /** Whether a highlight confirmed {@link #mode}. */
    private boolean calibrated;

    public MoonCfiConverter(EpubPackage epub, MoonRenderMode mode) {
        this(new SyncedEpub(epub), mode);
    }

    public MoonCfiConverter(SyncedBook book, MoonRenderMode mode) {
        this(Content.of(book), mode);
    }

    private MoonCfiConverter(Content content, MoonRenderMode mode) {
        this.content = content;
        this.book = content.book();
        this.mode = mode;
    }

    /** For a book that can't be read: neither side has a place in it. */
    public static MoonCfiConverter withoutPlaces() {
        return new MoonCfiConverter(EpubPackage.empty(), MoonRenderMode.DEFAULT);
    }

    /**
     * With the render mode that one of the book's highlights in Moon+ confirms ({@link MoonRenderModeInference}), or else
     * the default one.
     *
     * @param records of the book's {@code .an}
     */
    public static MoonCfiConverter calibrated(EpubPackage epub, List<MoonAnnotationRecord> records, Instant now) {
        return calibrated(new SyncedEpub(epub), records, now);
    }

    /** As {@link #calibrated(EpubPackage, List, Instant)}, for any book. */
    public static MoonCfiConverter calibrated(SyncedBook book, List<MoonAnnotationRecord> records, Instant now) {
        Content content = Content.of(book);
        Map<MoonRenderMode, MoonCfiConverter> byMode = new HashMap<>();
        MoonRenderMode.CANDIDATES.forEach(mode -> byMode.put(mode, new MoonCfiConverter(content, mode)));
        MoonRenderModeInference.Result found = MoonRenderModeInference.infer(records, (chapter, split, mode) -> byMode.get(mode).chapter(chapter)
                .map(text -> text.rendered(split).text()), now);
        MoonCfiConverter converter = byMode.get(found.mode());
        converter.calibrated = found.calibrated();
        return converter;
    }

    /** How Moon+ is taken to show the book, and whether one of its highlights confirmed that. */
    public MoonRenderModeInference.Result renderMode() {
        return new MoonRenderModeInference.Result(mode, calibrated);
    }

    /**
     * The place in Grimmory's reader of a Moon+ position: the first character or picture shown from there on, or
     * else the end of the file's text. An offset past the chunk's text is the text's end, not exact.
     */
    public Optional<ReaderPosition> toCfi(int chapter, int split, int offset) {
        return Optional.ofNullable(trace(chapter, split, offset).place());
    }

    /** {@link #toCfi} with what each of its steps comes to. */
    public MoonPlaceTrace trace(int chapter, int split, int offset) {
        MoonChapterAssembly.ChapterHtml html = content.assembly().chapter(chapter).orElse(null);
        if (html == null) {
            return content.assembly().whyMissing(chapter);
        }
        MoonChapterText text = chapter(chapter).orElse(null);
        MoonPlaceTrace.Chapter found = new MoonPlaceTrace.Chapter(chapterTitle(chapter).orElse(null), filesOf(html), text == null ? 0 : text.chunkCount());
        if (text == null) {
            return new MoonPlaceTrace(found, null, null, null, Failure.CHAPTER_UNREADABLE, unreadable.get(chapter));
        }
        if (split < 0 || split >= text.chunkCount() || offset < 0) {
            return new MoonPlaceTrace(found, null, null, null, Failure.NO_CHUNK, null);
        }
        MoonPlaceTrace.Chunk chunk = null;
        try {
            chunk = text.trace(split, offset);
            SpinePosition inFile = text.toSpine(split, offset).map(place -> withoutHidden(text, split, offset, place)).orElse(null);
            return trace(found, chunk, inFile, inFile == null ? null : readerPosition(text, split, offset, inFile).orElse(null));
        } catch (EpubContentException e) {
            return new MoonPlaceTrace(found, chunk, null, null, Failure.CHAPTER_UNREADABLE, e.getMessage());
        }
    }

    private MoonPlaceTrace trace(MoonPlaceTrace.Chapter chapter, MoonPlaceTrace.Chunk chunk, @Nullable SpinePosition inFile,
                                        @Nullable ReaderPosition place) {
        if (inFile == null) {
            return new MoonPlaceTrace(chapter, chunk, null, null, Failure.NOT_IN_BOOK, null);
        }
        MoonPlaceTrace.Section section = new MoonPlaceTrace.Section(inFile.spineIndex(), book.href(inFile.spineIndex()), inFile.offset(), inFile.exact(),
                excerpt(inFile));
        return new MoonPlaceTrace(chapter, chunk, section, place, place == null ? Failure.NO_CFI : null, null);
    }

    /** Where each section first comes in the chapter: Moon+ takes comments out, which leaves several pieces of one. */
    private List<MoonPlaceTrace.File> filesOf(MoonChapterAssembly.ChapterHtml chapter) {
        Map<Integer, MoonPlaceTrace.File> files = new LinkedHashMap<>();
        chapter.pieces().stream().filter(piece -> !piece.synthetic()).forEach(piece -> files.putIfAbsent(piece.spineIndex(),
                new MoonPlaceTrace.File(piece.spineIndex(), book.href(piece.spineIndex()), piece.sourceStart())));
        return List.copyOf(files.values());
    }

    private Excerpt excerpt(SpinePosition place) {
        return Excerpt.of(content.section(place.spineIndex()).orElseThrow().written().text(), place.offset());
    }

    /** The text where a CFI starts; empty when that is no certain place. */
    public Optional<Excerpt> textAt(String cfi) {
        return startPlace(cfi).map(this::excerpt);
    }

    /** What Moon+'s table of contents calls a chapter, if that is known. */
    public Optional<String> chapterTitle(int chapter) {
        return content.assembly().title(chapter);
    }

    /** Chapters read their files when a place in them is asked for: by then the book may be gone from where it was. */
    private static <T> Optional<T> ifReadable(Supplier<Optional<T>> conversion) {
        try {
            return conversion.get();
        } catch (EpubContentException e) {
            return Optional.empty();
        }
    }

    private Optional<ReaderPosition> readerPosition(MoonChapterText chapter, int split, int offset, SpinePosition place) {
        // A player has no place of its own here.
        boolean atPicture = offset < chapter.rendered(split).text().length() && chapter.startsWithPicture(split, offset);
        return chapter.pictureFrom(split, offset).flatMap(picture -> atPicture(picture, chapter.rendered(split).isExactCharacter(picture.moonOffset())))
                .or(() -> readerPosition(atPicture ? new SpinePosition(place.spineIndex(), place.offset(), false) : place));
    }

    /** A page can start with a line break or a line that Moon+ adds. What the file has next can be hidden, or nothing, and then it is what Moon+ shows next. */
    private SpinePosition withoutHidden(MoonChapterText chapter, int split, int offset, SpinePosition place) {
        return chapter.firstShownInFile(split, offset).filter(shown -> {
            String text = sectionText(place.spineIndex()).orElseThrow();
            boolean sameFile = shown.spineIndex() == place.spineIndex();
            return !sameFile || shown.offset() > place.offset()
                    && text.substring(place.offset(), shown.offset()).chars().anyMatch(c -> HighlightText.isVisible((char) c));
        }).orElse(place);
    }

    private Optional<ReaderPosition> atPicture(MoonChapterText.PictureOfFile picture, boolean exact) {
        int section = picture.spineIndex();
        return content.sectionWithPlaces(section).flatMap(file -> new ChapterCfi(file.text()).picture(picture.number(), MoonChapterText.pictureTags(file.written().html()).length)
                .map(steps -> new ReaderPosition(EpubCfi.write(book.cfi(section), steps), book.href(section),
                        exact && file.exact() && MoonChapterText.staysInOrder(file.written().html()))));
    }

    private Optional<ReaderPosition> readerPosition(SpinePosition place) {
        int section = place.spineIndex();
        return content.sectionWithPlaces(section).flatMap(file -> new ChapterCfi(file.text()).point(place.offset())
                .map(steps -> new ReaderPosition(EpubCfi.write(book.cfi(section), steps), book.href(section),
                        place.exact() && file.exact())));
    }

    /**
     * The passage in Grimmory's reader that Moon+ has at a position, with the CFI that the reader gives it when someone selects
     * it. Empty when nothing of it is in the book, or it goes over two files, which a CFI can't.
     */
    public Optional<ReaderSelection> toSelection(int chapter, int split, int offset, int length) {
        return ifReadable(() -> chapter(chapter).flatMap(text -> text.toSpine(split, offset, length))
                .filter(ends -> ends.getFirst().spineIndex() == ends.getLast().spineIndex()).flatMap(ends -> selection(ends.getFirst(), ends.getLast())));
    }

    private Optional<ReaderSelection> selection(SpinePosition first, SpinePosition last) {
        int section = first.spineIndex();
        return content.sectionWithPlaces(section).flatMap(file -> new ChapterCfi(file.text()).selection(first.offset(), last.offset())
                .map(steps -> new ReaderSelection(EpubCfi.write(book.cfi(section), steps), section, first.offset(), last.offset() + 1, file.exact())));
    }

    /** The passage that a CFI covers. Empty for one of a single place, or that leads nowhere. */
    Optional<ReaderSelection> selection(@Nullable String cfi) {
        return ifReadable(() -> EpubCfi.parse(cfi).filter(EpubCfi::range).flatMap(range -> place(range.spine(), range.start())
                .flatMap(start -> place(range.spine(), range.end()).filter(end -> end.offset() > start.offset())
                        .map(end -> new ReaderSelection(cfi, start.spineIndex(), start.offset(), end.offset(), start.exact())))));
    }

    /** What Moon+ shows of a part of a chapter; empty when it has no such part, or that can't be read. */
    Optional<String> textInMoon(int chapter, int split) {
        return ifReadable(() -> chapter(chapter).filter(text -> split >= 0 && split < text.chunkCount()).map(text -> text.rendered(split).text()));
    }

    /** Whether the text that Moon+ shows up to an offset is certain. False when it has no such part. */
    boolean isCertainInMoon(int chapter, int split, int offset) {
        return ifReadable(() -> chapter(chapter).filter(text -> split >= 0 && split < text.chunkCount()).map(text -> text.rendered(split).isExactCharacter(offset))).orElse(false);
    }

    /** Whether the reader's text of a section is certain. */
    boolean isCertainInReader(int section) {
        return content.section(section).filter(SyncedBook.Section::exact).isPresent();
    }

    String textOf(ReaderSelection passage) {
        return sectionText(passage.section()).orElseThrow().substring(passage.start(), passage.end());
    }

    /** All text of a section of the reader; empty when that can't be read. */
    Optional<String> sectionText(int section) {
        return content.section(section).map(file -> file.written().text());
    }

    /**
     * The passage that Moon+ has at one in Grimmory's reader, from its first visible character to its last one: a selection can take
     * in the blank after a paragraph, which is another character in Moon+, or none. Empty when Moon+ doesn't have both of these
     * in one part of a chapter, as a highlight can't go further there.
     */
    Optional<MoonPassage> toMoon(ReaderSelection passage) {
        return ifReadable(() -> {
            HighlightText text = HighlightText.inReader(textOf(passage));
            if (text.visible().isEmpty()) {
                return Optional.empty();
            }
            SpinePosition start = new SpinePosition(passage.section(), passage.start() + text.placeOf(0), passage.exact());
            SpinePosition last = new SpinePosition(passage.section(), passage.start() + text.placeOf(text.visible().length() - 1), passage.exact());
            // When it goes on in the next chapter, there can be another one that has the file once more.
            return moonPoint(start, NO_CHAPTER).flatMap(from -> passage(from, moonPoint(last, from.chapter())))
                    .or(() -> content.assembly().chaptersWith(passage.section()).stream().filter(number -> holds(number, start) && holds(number, last))
                            .flatMap(number -> moonPoint(number, start).flatMap(from -> passage(from, moonPoint(number, last))).stream()).findFirst());
        });
    }

    private Optional<MoonPassage> passage(MoonPoint from, Optional<MoonPoint> end) {
        return end.filter(to -> to.chapter() == from.chapter() && to.split() == from.split() && to.offset() >= from.offset()).map(to -> passage(from, to));
    }

    /**
     * Whether a passage of Moon+'s has the first and the last visible character of one in the reader, and only characters of it, in their order, but for
     * what Moon+ adds: the line of an {@code <hr>}, a print page number, the text of a script, a drop cap for the second time. What it doesn't have in between is text that Moon+ hides, as a stylesheet says.
     */
    boolean isAllThatIsShownOf(ReaderSelection place, MoonPassage passage) {
        HighlightText wanted = HighlightText.inReader(textOf(place));
        MoonChapterText chapter = chapter(passage.chapter()).orElseThrow();
        MoonRendered shown = chapter.rendered(passage.split());
        String text = sectionText(place.section()).orElseThrow();
        int first = place.start() + wanted.placeOf(0);
        int last = place.start() + wanted.placeOf(wanted.visible().length() - 1);
        int before = -1;
        for (int i = passage.offset(); i < passage.offset() + passage.text().length(); i++) {
            char c = shown.text().charAt(i);
            if (!HighlightText.isVisible(c)) {
                continue;
            }
            if (!shown.isFromSource(i) || shown.isShownAgain(i)) {
                if (shown.isMisread(i)) {
                    return false;
                }
                continue;
            }
            int at = chapter.toSpine(passage.split(), i).filter(there -> there.spineIndex() == place.section())
                    .map(SpinePosition::offset).orElse(-1);
            if (at <= before || before < 0 && at != first || text.charAt(at) != c) {
                return false;
            }
            before = at;
        }
        return before == last;
    }

    /** Text that Moon+ doesn't show, as that of a hidden element, is at the character after it, which at the end is none. */
    private MoonPassage passage(MoonPoint from, MoonPoint to) {
        String shown = chapter(from.chapter()).orElseThrow().rendered(from.split()).text();
        String text = shown.substring(from.offset(), Math.min(to.offset() + 1, shown.length()));
        return new MoonPassage(from.chapter(), from.split(), from.offset(), text, from.exact() && to.exact());
    }

    /** The section that a CFI is in, if there are places in it. */
    Optional<Integer> sectionWithPlacesOf(@Nullable String cfi) {
        OptionalInt section = namedFile(cfi);
        return section.isPresent() && book.hasPlaces(section.getAsInt()) ? Optional.of(section.getAsInt()) : Optional.empty();
    }

    /**
     * The Moon+ positions of a CFI's start and end, if both have one. Several chapters can hold the same text, as Moon+
     * appends files that no chapter starts in to the last chapter in reading order: the one that starts closest before
     * the place is meant. One that ends right there only counts when no other has the text after it.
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

    /**
     * The Moon+ position a CFI starts at, whether or not its end has one: the top of a page of Grimmory's reader. Mostly that of
     * {@link #toMoon(String, int)}, which goes by the text. But the reader names what the page starts with: a picture, or an element or a blank after
     * one. {@code toMoon} takes such a blank for the picture, as that is the place that a picture gets here. The reader's page is a range, and that place isn't.
     */
    public Optional<MoonPoint> startInMoon(String cfi, int lastChapter) {
        Optional<EpubCfi> page = EpubCfi.parse(cfi).filter(parsed -> parsed.range() || parsed.startsAtElement());
        return startPlace(cfi).flatMap(place -> ifReadable(() -> page.flatMap(parsed -> firstShownInMoon(parsed, place, lastChapter))
                .or(() -> atFirstText(page.flatMap(_ -> firstTextFrom(place)).orElse(place), lastChapter))));
    }

    /** The first picture or text of a page that Moon+ shows: it hides some, as a stylesheet says. */
    private Optional<MoonPoint> firstShownInMoon(EpubCfi page, SpinePosition place, int lastChapter) {
        for (ChapterCfi.Thing thing : new ChapterCfi(textOf(place.spineIndex())).thingsFrom(page.start(), MOST_LOOKED_AT)) {
            Optional<MoonPoint> shown = shownInMoon(thing, place, lastChapter);
            // One that no chapter has can be in a chapter that can't be read here. Asked last, as it can take all chapters of the file.
            if (shown.isPresent() || thing.picture() == null && !isInAChapter(new SpinePosition(place.spineIndex(), thing.offset(), place.exact()))) {
                return shown;
            }
        }
        return Optional.empty();
    }

    /** Not certain where no chapter has a text that is there: this is the end of the one before it, then. */
    private Optional<MoonPoint> atFirstText(SpinePosition place, int lastChapter) {
        String text = sectionText(place.spineIndex()).orElseThrow();
        boolean isText = place.offset() < text.length() && HighlightText.isVisible(text.charAt(place.offset()));
        return moonPoint(place, lastChapter).map(point -> !isText || holds(point.chapter(), place) || isInAChapter(place) ? point
                : new MoonPoint(point.chapter(), point.split(), point.offset(), false));
    }

    private boolean isInAChapter(SpinePosition place) {
        return content.assembly().chaptersWith(place.spineIndex()).stream().anyMatch(number -> holds(number, place));
    }

    /** @param place in the same file */
    private Optional<MoonPoint> shownInMoon(ChapterCfi.Thing thing, SpinePosition place, int lastChapter) {
        SpinePosition start = new SpinePosition(place.spineIndex(), thing.offset(), place.exact());
        if (thing.picture() != null) {
            return pictureInMoon(start, thing.picture(), lastChapter);
        }
        boolean isShown = Stream.of(start, new SpinePosition(place.spineIndex(), thing.last(), place.exact())).anyMatch(there -> pointAt(there, lastChapter)
                .filter(point -> chapter(point.chapter()).orElseThrow().toSpine(point.split(), point.offset())
                        .filter(at -> at.spineIndex() == there.spineIndex() && at.offset() == there.offset()).isPresent()
                        && point.offset() < chapter(point.chapter()).orElseThrow().rendered(point.split()).text().length()
                        && isShown(chapter(point.chapter()).orElseThrow().rendered(point.split()), point.offset(), false)).isPresent());
        return isShown ? moonPoint(start, lastChapter) : Optional.empty();
    }

    /** The first visible character from a place on. Empty when the file has none. */
    private Optional<SpinePosition> firstTextFrom(SpinePosition place) {
        String text = sectionText(place.spineIndex()).orElseThrow();
        return textsFrom(place).filter(there -> HighlightText.isVisible(text.charAt(there.offset()))).findFirst();
    }

    /**
     * Where a chapter ends or starts with pictures, they can be in either of two, and in others next to them that have nothing but pictures. One that has the
     * text after them, too, has the file once more.
     */
    private Optional<MoonPoint> pictureInMoon(SpinePosition place, ChapterCfi.Picture picture, int lastChapter) {
        List<Integer> withFile = content.assembly().chaptersWith(place.spineIndex());
        Optional<Integer> chapter = pointAt(place, lastChapter).map(MoonPoint::chapter);
        List<Integer> nearest = withFile.stream().sorted(Comparator.comparingInt(number -> Math.abs(number - chapter.orElse(lastChapter)))).toList();
        String html = content.section(place.spineIndex()).orElseThrow().written().html();
        boolean sameTags = MoonChapterText.pictureTags(html).length == picture.total();
        Optional<PictureInChapter> known = nearest.stream().filter(_ -> sameTags).flatMap(number -> pictureOfFile(number, place.spineIndex(), picture.number()).stream()).findFirst();
        if (known.isPresent()) {
            return known.filter(there -> there.picture().moonOffset() >= 0).map(there -> new MoonPoint(there.chapter(), there.split(), there.picture().moonOffset(),
                    place.exact() && MoonChapterText.staysInOrder(html) && chapter(there.chapter()).orElseThrow().rendered(there.split()).isExactCharacter(there.picture().moonOffset())));
        }
        // By the text after it. Moon+ can have left some out, and then it can be the one next to it.
        List<MoonPoint> there = nearest.stream().filter(number -> chapter.isPresent() && Math.abs(number - chapter.get()) <= 1)
                .filter(number -> chapter.get().equals(number) || !holds(number, place)).flatMap(number -> picturesAt(number, place)).toList();
        return there.isEmpty() ? Optional.empty() : Optional.of(there.get(Math.min(picture.index(), there.size() - 1)))
                .map(found -> new MoonPoint(found.chapter(), found.split(), found.offset(), false));
    }

    private record PictureInChapter(int chapter, int split, MoonChapterText.PictureOfFile picture) {
    }

    private Optional<PictureInChapter> pictureOfFile(int number, int file, int picture) {
        return chapter(number).flatMap(chapter -> IntStream.range(0, chapter.chunkCount()).boxed().flatMap(split -> chapter.pictures(split).stream()
                .filter(each -> each.spineIndex() == file && each.number() == picture).map(each -> new PictureInChapter(number, split, each))).findFirst());
    }

    /** The pictures that a chapter has right before the text at an offset. */
    private Stream<MoonPoint> picturesAt(int number, SpinePosition place) {
        return chapter(number).stream().flatMap(chapter -> IntStream.range(0, chapter.chunkCount()).boxed().flatMap(split -> {
            String text = chapter.rendered(split).text();
            return IntStream.range(0, text.length()).filter(i -> text.charAt(i) == MoonRender.OBJECT_REPLACEMENT).boxed()
                    .flatMap(i -> chapter.toSpine(split, i).filter(at -> at.spineIndex() == place.spineIndex() && at.offset() == place.offset())
                            .map(at -> new MoonPoint(number, split, i, at.exact() && place.exact())).stream());
        }));
    }

    private Optional<MoonRange> moonRange(EpubCfi cfi, int lastChapter) {
        Optional<MoonPoint> start = moonPoint(cfi.spine(), cfi.start(), lastChapter);
        Optional<MoonPoint> end = cfi.range() ? moonPoint(cfi.spine(), cfi.end(), lastChapter) : start;
        return start.flatMap(from -> end.map(to -> new MoonRange(from, to)));
    }

    /**
     * How much of the book, from 0 to 1, comes before the place a CFI starts at, as Grimmory's reader counts it: whole
     * files by their size. Within a file it is the share of its text; the reader takes that of its pages, which depends on
     * the screen. Empty when the CFI leads nowhere.
     */
    public OptionalDouble fraction(@Nullable String cfi) {
        Optional<SpinePosition> place = startPlace(cfi);
        double total = IntStream.range(0, book.sectionCount()).mapToLong(book::size).sum();
        if (place.isEmpty() || total == 0) {
            return OptionalDouble.empty();
        }
        int spineIndex = place.get().spineIndex();
        int length = textOf(spineIndex).length();
        double inFile = length == 0 ? 0 : (double) place.get().offset() / length;
        double before = IntStream.range(0, spineIndex).mapToLong(book::size).sum();
        return OptionalDouble.of((before + inFile * book.size(spineIndex)) / total);
    }

    /**
     * Whether a CFI starts where Grimmory's reader opens a book that wasn't read yet: at the start of its first file. Blanks
     * come before the first thing that a page shows, and maybe a heading that a stylesheet hides.
     *
     * @return empty when the CFI can't tell: it leads to no certain place, or to an element, which can be another one than
     * KOReader was at. A cover can be such a place, but so can a page far on in a book that is a single file. A picture in a later file isn't.
     */
    public Optional<Boolean> isAtStart(String cfi) {
        boolean isLaterPicture = EpubCfi.parse(cfi).filter(EpubCfi::isElement).flatMap(parsed -> startPlace(cfi)
                .filter(place -> place.spineIndex() > 0 && new ChapterCfi(textOf(place.spineIndex())).isPicture(parsed.start()))).isPresent();
        return isLaterPicture ? Optional.of(false) : EpubCfi.parse(cfi).filter(parsed -> !parsed.isElement()).flatMap(_ -> startPlace(cfi))
                .map(place -> place.spineIndex() == 0 && textOf(0).visibleBefore(place.offset()) <= HIDDEN_AT_START);
    }

    /** Whether the place where a CFI starts is known. Otherwise all there is to go by is the percentage that comes with it. */
    public boolean leadsToAPlace(String cfi) {
        return startPlace(cfi).isPresent();
    }

    private OptionalInt namedFile(@Nullable String cfi) {
        return EpubCfi.parse(cfi).map(parsed -> spineIndex(parsed.spine())).orElse(OptionalInt.empty());
    }

    private Optional<SpinePosition> startPlace(@Nullable String cfi) {
        return ifReadable(() -> EpubCfi.parse(cfi).flatMap(this::start));
    }

    /**
     * Grimmory's reader names a single element for a page that only shows a picture. When that is larger than the window, it
     * names the whole body ({@code /4}), wherever in the file the picture is: with text or another picture in there, this is no place. Neither is a
     * paragraph from KOReader sync, which can be another one than KOReader was at ({@link EpubCfi#isFromKoreader}).
     */
    private Optional<SpinePosition> start(EpubCfi cfi) {
        return place(cfi.spine(), cfi.start()).filter(place -> cfi.range()
                || !new ChapterCfi(textOf(place.spineIndex())).isElementWithSeveralPlaces(cfi.start()));
    }

    private ChapterText textOf(int spineIndex) {
        return content.section(spineIndex).orElseThrow().text();
    }

    /**
     * Whether a page of Grimmory's reader shows the place where {@code cfi} starts. The reader opens a place at the page
     * that holds it and then saves that page, so this is how to tell that nobody has read on since.
     *
     * <p>The end of a page is the character after it. Mostly that is the first one of the next page, and isn't shown. But a
     * place at a blank where the line and the page break is one that the reader opens at the page before (tried in Chromium).
     *
     * <p>A page of a book with a fixed layout is a whole file, and so is one in a file that only has pictures. But
     * for a place or a page that starts with a picture, it has to have that one.
     *
     * @param page the CFI of the text on the page, as the reader saves it
     */
    public boolean covers(@Nullable String page, @Nullable String cfi) {
        OptionalInt file = namedFile(page);
        if (file.isPresent() && file.equals(namedFile(cfi))) {
            Optional<Boolean> hasPicture = ifReadable(() -> hasPicture(page, cfi, file.getAsInt()));
            if (hasPicture.isPresent()) {
                return hasPicture.get();
            }
            if (isOnePage(page, file.getAsInt())) {
                return true;
            }
        }
        return ifReadable(() -> EpubCfi.parse(page).flatMap(shown -> EpubCfi.parse(cfi).flatMap(there ->
                start(shown).flatMap(from -> place(shown.spine(), shown.end()).flatMap(to ->
                        start(there).map(at -> at.spineIndex() == from.spineIndex() && at.offset() >= from.offset()
                                && !new ChapterCfi(textOf(at.spineIndex())).isAfterElement(there.start(), shown.end())
                                && (at.offset() < to.offset() || at.offset() == to.offset()
                                && (from.offset() == to.offset() || isShownAtEnd(at, there.range()))))))))).orElse(false);
    }

    /** The reader names a whole file, or its body, for what can be anywhere in there. */
    private static boolean isPage(EpubCfi cfi, ChapterCfi places) {
        return cfi.range() || !cfi.isWholeFile() && !places.isElementWithSeveralPlaces(cfi.start());
    }

    /** Whether a page has the picture that a CFI starts with. Empty when it starts with none, or one of them is a whole file. */
    private Optional<Boolean> hasPicture(@Nullable String page, @Nullable String cfi, int file) {
        return content.sectionWithPlaces(file).map(section -> new ChapterCfi(section.text())).flatMap(places -> EpubCfi.parse(page).flatMap(shown -> EpubCfi.parse(cfi)
                .filter(there -> isPage(shown, places) && isPage(there, places)).flatMap(there -> places.hasPictureOf(there.start(), shown.start(), shown.end()))));
    }

    private boolean isOnePage(@Nullable String page, int file) {
        return EpubCfi.parse(page).filter(EpubCfi::isWholeFile).isPresent()
                || ifReadable(() -> content.sectionWithPlaces(file)).filter(section -> section.text().visibleBefore(section.text().length()) == 0).isPresent();
    }

    private boolean isShownAtEnd(SpinePosition end, boolean ofPage) {
        ChapterText text = textOf(end.spineIndex());
        return !ofPage && text.isBlankAt(end.offset()) || text.visibleBefore(text.length()) == text.visibleBefore(end.offset());
    }

    private Optional<SpinePosition> place(List<EpubCfi.Step> spine, List<EpubCfi.Step> steps) {
        OptionalInt spineIndex = spineIndex(spine);
        return spineIndex.isEmpty() ? Optional.empty() : place(spineIndex.getAsInt(), steps);
    }

    private Optional<SpinePosition> place(int spineIndex, List<EpubCfi.Step> steps) {
        return content.sectionWithPlaces(spineIndex).flatMap(file -> new ChapterCfi(file.text()).offset(steps)
                .map(offset -> new SpinePosition(spineIndex, offset, file.exact())));
    }

    private OptionalInt spineIndex(List<EpubCfi.Step> steps) {
        StringBuilder path = new StringBuilder();
        steps.forEach(step -> path.append('/').append(step.index()));
        return IntStream.range(0, book.sectionCount()).filter(i -> book.cfi(i).contentEquals(path)).findFirst();
    }

    private Optional<MoonPoint> moonPoint(List<EpubCfi.Step> spine, List<EpubCfi.Step> steps, int lastChapter) {
        return place(spine, steps).flatMap(place -> moonPoint(place, lastChapter));
    }

    /**
     * The reader names the first element on a page, which can be an empty or hidden paragraph above a heading. Where that is the end of a chapter, Moon+
     * would show the chapter's last page. So what comes after it is meant, which starts the next one.
     */
    private Optional<MoonPoint> moonPoint(SpinePosition place, int lastChapter) {
        Optional<MoonPoint> point = pointAt(place, lastChapter);
        if (point.isEmpty() && textOf(place.spineIndex()).isBlankAt(place.offset())) {
            return firstTextFrom(place).flatMap(text -> pointAt(text, lastChapter));
        }
        if (point.filter(this::isAfterAllThatIsShown).isEmpty()) {
            return point;
        }
        List<SpinePosition> texts = textsFrom(place).toList();
        return texts.stream().flatMap(text -> pointAt(text, lastChapter).stream()).filter(next -> !isAfterAllThatIsShown(next)).findFirst()
                // After as many as that, there can still be some that Moon+ shows.
                .or(() -> texts.size() < MOST_LOOKED_AT ? point : point.map(at -> new MoonPoint(at.chapter(), at.split(), at.offset(), false)));
    }

    private boolean isAfterAllThatIsShown(MoonPoint point) {
        MoonRendered text = chapter(point.chapter()).orElseThrow().rendered(point.split());
        return IntStream.range(point.offset(), text.text().length()).noneMatch(i -> isShown(text, i, true));
    }

    private static boolean isShown(MoonRendered text, int offset, boolean picturesToo) {
        return picturesToo ? text.isPictureOrTextOfTheBook(offset) : text.isTextOfTheBook(offset);
    }

    /**
     * Where the next few texts in the file start, without the blanks before them. A blank one counts as well, as it can be all there is after the
     * picture of a chapter. A chapter starts with an element, so with a text of its own.
     */
    private Stream<SpinePosition> textsFrom(SpinePosition place) {
        return textOf(place.spineIndex()).segments().stream().filter(segment -> segment.end() > place.offset()).flatMapToInt(segment -> {
            String text = segment.node().getWholeText();
            return IntStream.range(Math.max(place.offset(), segment.start()), segment.end()).filter(i -> HighlightText.isVisible(text.charAt(i - segment.start())) || i == segment.end() - 1).limit(1);
        }).limit(MOST_LOOKED_AT).mapToObj(offset -> new SpinePosition(place.spineIndex(), offset, place.exact()));
    }

    /** That very character's place, also where it is a blank at the end of a chapter: {@link #moonPoint(SpinePosition, int)} goes on from there. */
    private Optional<MoonPoint> pointAt(SpinePosition place, int lastChapter) {
        // One chapter after the other: preparing all of a file with hundreds takes seconds.
        List<Integer> withFile = content.assembly().chaptersWith(place.spineIndex());
        if (withFile.contains(lastChapter) && holds(lastChapter, place)) {
            return moonPoint(lastChapter, place);
        }
        Optional<MoonPoint> closest = withFile.stream().flatMap(number -> moonPoint(number, place).stream()).findFirst();
        // Where a chapter's text ends, another one can go on that started earlier. At the end of the file none does.
        boolean atEnd = closest.isPresent() && place.offset() < content.section(place.spineIndex()).orElseThrow().text().length()
                && !holds(closest.get().chapter(), place);
        return atEnd ? withFile.stream().filter(number -> holds(number, place)).findFirst().flatMap(number -> moonPoint(number, place)).or(() -> closest)
                : closest;
    }

    private boolean holds(int chapter, SpinePosition place) {
        return chapter(chapter).filter(text -> text.holds(place.spineIndex(), place.offset())).isPresent();
    }

    private Optional<MoonPoint> moonPoint(int number, SpinePosition place) {
        String text = sectionText(place.spineIndex()).orElseThrow();
        return chapter(number).flatMap(chapter -> chapter.toMoon(place.spineIndex(), place.offset())
                .map(at -> new MoonPoint(number, at.split(), pictureBefore(chapter, at, place, text).orElse(at.offset()),
                        at.exact() && place.exact())));
    }

    /**
     * A place in the blank text after a picture (a cover page has no other) means the picture, not the text after it,
     * which can be another page's. Empty when there is no picture right before it, or a text in between, also one that Moon+ hides.
     *
     * @param inReader the text of the place's file
     */
    private static OptionalInt pictureBefore(MoonChapterText chapter, ChunkPosition at, SpinePosition place, String inReader) {
        String text = chapter.rendered(at.split()).text();
        for (int i = at.offset(); i >= 0; i--) {
            // Of a picture, or of a line break Moon+ added: that of the text after it.
            int from = chapter.toSpine(at.split(), i).filter(there -> there.spineIndex() == place.spineIndex())
                    .map(SpinePosition::offset).orElse(Integer.MAX_VALUE);
            boolean picture = i < text.length() && text.charAt(i) == MoonRender.OBJECT_REPLACEMENT;
            if (picture && from <= place.offset()) {
                String between = inReader.substring(from, Math.min(place.offset() + 1, inReader.length()));
                return between.chars().noneMatch(c -> HighlightText.isVisible((char) c)) ? OptionalInt.of(i) : OptionalInt.empty();
            }
            boolean placeItself = i == at.offset();
            boolean shown = placeItself ? from == place.offset() : !picture && !Character.isWhitespace(text.charAt(i));
            if (shown) {
                return OptionalInt.empty();
            }
        }
        return OptionalInt.empty();
    }

    private Optional<MoonChapterText> chapter(int number) {
        return chapters.computeIfAbsent(number, n -> content.assembly().chapter(n).flatMap(chapter -> {
            try {
                return Optional.of(MoonChapterText.of(chapter, book.moonFiles(), mode, i -> content.section(i)
                        .orElseThrow(() -> new EpubContentException("can't read section " + i)).written()));
            } catch (IllegalArgumentException | EpubContentException e) {
                unreadable.put(n, e.getMessage());
                return Optional.empty(); // Moon+ would fail to split it
            }
        }));
    }
}
