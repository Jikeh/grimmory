package org.booklore.service.moonsync;

import org.booklore.model.enums.BookFileType;
import org.booklore.service.moonsync.position.epub.MadeUpEpub;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonChapterText;
import org.booklore.service.moonsync.position.epub.MoonChapterText.SpinePosition;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.epub.MoonRendered;
import org.booklore.service.moonsync.position.epub.Passages;
import org.booklore.service.moonsync.position.epub.SyncedBooks;
import org.grimmory.pdfium4j.PdfDocument;
import org.grimmory.pdfium4j.model.Bookmark;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * An EPUB, MOBI-family book or PDF that the scenarios are played with, and the places in it that they go to: Moon+'s
 * {@code chapter@split#offset}, or the page of a PDF.
 */
final class ScenarioBook {

    /** In characters: what a page of Grimmory's reader shows, about. */
    static final int PAGE = 1000;
    /** In characters of a chunk that a place has after it, so that the pages around it are in the same file. */
    private static final int ROOM = 2 * PAGE;
    private static final int STEP = 500;
    private static final int ANYWHERE = Integer.MAX_VALUE;
    /** Percentages that scenarios go between, and how far apart the places nearest to them have to be, in percentage points. */
    private static final int[][] APART = {{20, 60}, {20, 70}, {30, 80}};
    private static final double FAR_ENOUGH = 20;
    private static final int SPREAD = 17;

    /** @param percent how much of the book is before it, as Grimmory's reader counts */
    private record Place(String key, double percent) {
    }

    private final Path path;
    /** Null for a PDF. */
    private final @Nullable Passages passages;
    private final List<Place> places;
    private final @Nullable String unsuitable;

    private ScenarioBook(Path path, @Nullable Passages passages, List<Place> places) {
        this.path = path;
        this.passages = passages;
        this.places = places;
        this.unsuitable = findProblem();
    }

    /** One that can't even be read. */
    private ScenarioBook(Path path, RuntimeException problem) {
        this.path = path;
        this.passages = null;
        this.places = List.of();
        this.unsuitable = problem.toString();
    }

    /** One that someone chose: whatever is wrong with it, the other books are still used. */
    static ScenarioBook ofChosen(Path path) {
        try {
            return of(path);
        } catch (RuntimeException e) {
            return new ScenarioBook(path, e);
        }
    }

    static ScenarioBook of(Path path) {
        return of(path, ANYWHERE);
    }

    private static ScenarioBook ofPdf(Path path, boolean anywhere) {
        PdfPlaces pdf = PdfPlaces.read(path);
        Map<Integer, String> titles = titlesByPage(path);
        List<Place> pages = new ArrayList<>();
        for (int page = 0; pdf.percent(pageInGrimmory(page)).isPresent(); page++) {
            if (anywhere || titles.containsKey(page)) {
                pages.add(new Place(String.valueOf(page), pdf.percent(pageInGrimmory(page)).getAsDouble()));
            }
        }
        return new ScenarioBook(path, null, pages);
    }

    private static String pageInGrimmory(int page) {
        return String.valueOf(page + 1);
    }

    /**
     * What a PDF's table of contents calls the pages that its parts and chapters start on, counted from 0. Only pages with a single entry,
     * whose name no other entry has: Moon+ says on the page which one it is in, and is sent there by the name.
     */
    static Map<Integer, String> titlesByPage(Path pdf) {
        try (PdfDocument document = PdfDocument.open(pdf)) {
            List<Bookmark> all = document.bookmarks().stream().flatMap(ScenarioBook::withSections).filter(entry -> entry.title() != null).toList();
            Map<Integer, Long> onPage = all.stream().collect(Collectors.groupingBy(Bookmark::pageIndex, Collectors.counting()));
            Map<String, Long> named = all.stream().collect(Collectors.groupingBy(entry -> entry.title().strip(), Collectors.counting()));
            return document.bookmarks().stream().flatMap(part -> Stream.concat(Stream.of(part), part.children().stream()))
                    .filter(entry -> entry.title() != null && entry.pageIndex() >= 0 && onPage.get(entry.pageIndex()) == 1 && named.get(entry.title().strip()) == 1)
                    .collect(Collectors.toMap(Bookmark::pageIndex, entry -> entry.title().strip()));
        }
    }

    private static Stream<Bookmark> withSections(Bookmark entry) {
        return Stream.concat(Stream.of(entry), entry.children().stream().flatMap(ScenarioBook::withSections));
    }

    static ScenarioBook madeUp(Path directory) {
        return of(MadeUpEpub.write(directory)).verified();
    }

    /**
     * @param intoChapter how many characters into a chapter a place may be: turning to it takes a phone a while. In a PDF any limit means
     *                    that only pages in its table of contents are used
     */
    static ScenarioBook of(Path path, int intoChapter) {
        if (SyncedBooks.typeOf(path) == BookFileType.PDF) {
            return ofPdf(path, intoChapter == ANYWHERE);
        }
        Passages passages = Passages.of(path);
        MoonCfiConverter converter = new MoonCfiConverter(SyncedBooks.read(path), MoonRenderMode.DEFAULT);
        List<Place> places = new ArrayList<>();
        // By file, how far the chapters so far go: Moon+ can show a file again in a later one.
        Map<Integer, Integer> shown = new HashMap<>();
        for (int chapter = 0; chapter < passages.chapterLimit(); chapter++) {
            MoonChapterText text = passages.chapter(chapter).orElse(null);
            if (text == null) {
                continue;
            }
            Map<Integer, Integer> before = Map.copyOf(shown);
            for (int split = 0; split < text.chunkCount(); split++) {
                MoonRendered chunk = text.rendered(split);
                for (int from = 0; from + ROOM < chunk.exactLength(); from += STEP) {
                    int offset = nextWord(chunk.text(), from);
                    SpinePosition start = text.toSpine(split, offset).orElse(null);
                    SpinePosition end = text.toSpine(split, from + ROOM).orElse(null);
                    if (start == null || end == null || start.spineIndex() != end.spineIndex() || !start.exact()
                            || start.offset() < before.getOrDefault(start.spineIndex(), 0)) {
                        continue;
                    }
                    shown.merge(start.spineIndex(), end.offset(), Math::max);
                    if (intoChapter == ANYWHERE || split == 0 && offset <= intoChapter) {
                        addPlace(places, converter, chapter, split, offset);
                    }
                }
            }
        }
        return new ScenarioBook(path, passages, places);
    }

    private static void addPlace(List<Place> places, MoonCfiConverter converter, int chapter, int split, int offset) {
        converter.toCfi(chapter, split, offset).ifPresent(at -> places.add(
                new Place(key(chapter, split, offset), converter.fraction(at.cfi()).orElseThrow() * 100)));
    }

    /** The first character of a word, which is what a line starts with. */
    private static int nextWord(String text, int from) {
        int at = from;
        while (at > 0 && !Character.isWhitespace(text.charAt(at - 1))) {
            at++;
        }
        while (!Character.isLetterOrDigit(text.charAt(at))) {
            at++;
        }
        return at;
    }

    /** The EPUBs, MOBI-family books and PDFs in a folder that someone chose for them. */
    static List<Path> in(Path folder) {
        try (Stream<Path> files = Files.list(folder)) {
            List<Path> books = files.filter(file -> file.getFileName().toString().toLowerCase(Locale.ROOT).matches(".*\\.(epub|mobi|azw3?|pdf)")).sorted().toList();
            if (books.isEmpty()) {
                throw new IllegalArgumentException("There is no EPUB, MOBI book or PDF in " + folder + "; its subfolders aren't searched");
            }
            return books;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String key(int chapter, int split, long offset) {
        return chapter + "@" + split + "#" + offset;
    }

    Path path() {
        return path;
    }

    /** Not for a PDF. */
    Passages passages() {
        return Objects.requireNonNull(passages);
    }

    boolean isPdf() {
        return passages == null;
    }

    /** Of any page of a PDF. */
    double percentOfPage(String place) {
        return PdfPlaces.read(path).percent(pageInGrimmory(Integer.parseInt(place))).orElseThrow();
    }

    /** For a book that the scenarios always use: one that isn't suitable any more mustn't only be skipped. */
    ScenarioBook verified() {
        if (unsuitable != null) {
            throw new IllegalStateException(this + ": " + unsuitable);
        }
        return this;
    }

    /** Why the scenarios can't be played with this book; null when they can. */
    @Nullable String unsuitable() {
        return unsuitable;
    }

    private @Nullable String findProblem() {
        if (passages != null && passages.unsupportedReason().isPresent()) {
            return passages.unsupportedReason().get();
        }
        if (afterFirstPages().size() < SPREAD) {
            return "too few pages with enough text";
        }
        for (int[] apart : APART) {
            double distance = nearest(apart[1]).percent() - nearest(apart[0]).percent();
            if (distance < FAR_ENOUGH) {
                return "the places nearest to %d%% and %d%% are only %.1f%% apart".formatted(apart[0], apart[1], distance);
            }
        }
        return null;
    }

    /** A place about so far into the book. */
    String at(double percent) {
        return nearest(percent).key();
    }

    /** {@value #SPREAD} places from all over the book, but not from its first pages. */
    List<String> spread() {
        List<String> all = afterFirstPages();
        return IntStream.range(0, SPREAD).mapToObj(i -> all.get(i * (all.size() - 1) / (SPREAD - 1))).toList();
    }

    private List<String> afterFirstPages() {
        return places.stream().filter(place -> place.percent() > 2).sorted(Comparator.comparingDouble(Place::percent)).map(Place::key).toList();
    }

    private Place nearest(double percent) {
        return places.stream().min(Comparator.comparingDouble(place -> Math.abs(place.percent() - percent))).orElseThrow();
    }

    @Override
    public String toString() {
        return path.getFileName().toString();
    }
}
