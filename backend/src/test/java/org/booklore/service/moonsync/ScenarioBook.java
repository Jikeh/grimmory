package org.booklore.service.moonsync;

import org.booklore.service.moonsync.position.epub.MadeUpEpub;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonChapterText;
import org.booklore.service.moonsync.position.epub.MoonChapterText.SpinePosition;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.epub.MoonRendered;
import org.booklore.service.moonsync.position.epub.Passages;
import org.booklore.service.moonsync.position.epub.SyncedBooks;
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
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * An EPUB or MOBI-family book that the scenarios are played with, and the places in it that they go to: Moon+'s
 * {@code chapter@split#offset}.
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
    private final Passages passages;
    private final List<Place> places;
    private final @Nullable String unsuitable;

    private ScenarioBook(Path path, Passages passages, List<Place> places) {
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

    static ScenarioBook madeUp(Path directory) {
        return of(MadeUpEpub.write(directory)).verified();
    }

    /** @param intoChapter how many characters into a chapter a place may be: turning to it takes a phone a while */
    static ScenarioBook of(Path path, int intoChapter) {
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

    /** The EPUBs and MOBI-family books in a folder that someone chose for them. */
    static List<Path> in(Path folder) {
        try (Stream<Path> files = Files.list(folder)) {
            List<Path> books = files.filter(file -> file.getFileName().toString().toLowerCase(Locale.ROOT).matches(".*\\.(epub|mobi|azw3?)")).sorted().toList();
            if (books.isEmpty()) {
                throw new IllegalArgumentException("There is no EPUB or MOBI book in " + folder + "; its subfolders aren't searched");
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

    Passages passages() {
        return passages;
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
        if (passages.unsupportedReason().isPresent()) {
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
