package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPassage;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.Found;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.FoundInMoon;
import org.booklore.service.moonsync.position.epub.PlaceResults.Outcome;
import org.booklore.service.moonsync.position.epub.PlaceResults.ReaderPlace;
import org.booklore.service.moonsync.position.epub.PlaceResults.Way;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.position.mobi.MobiContentException;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.stream.IntStream;

/**
 * Random places and highlights all over one book, brought from each side to the other. What is written at both ends is compared by
 * {@link Passages}, which looks both up without the converter.
 */
final class RandomPlaces {

    /** What is under test, so that a test can put an error into it. */
    interface Conversions {

        Optional<ReaderPosition> toReader(int chapter, int split, int offset);

        Optional<MoonPoint> toMoon(String cfi);

        Found toReader(MoonAnnotationRecord highlight);

        FoundInMoon toMoon(String cfi, String text);
    }

    /** As the sync does it. */
    record Real(MoonCfiConverter converter, MoonHighlightFinder finder) implements Conversions {

        Real(SyncedBook book) {
            this(new MoonCfiConverter(book, MoonRenderMode.DEFAULT));
        }

        private Real(MoonCfiConverter converter) {
            this(converter, new MoonHighlightFinder(converter));
        }

        @Override
        public Optional<ReaderPosition> toReader(int chapter, int split, int offset) {
            return converter.toCfi(chapter, split, offset);
        }

        @Override
        public Optional<MoonPoint> toMoon(String cfi) {
            return converter.startInMoon(cfi, MoonCfiConverter.NO_CHAPTER);
        }

        @Override
        public Found toReader(MoonAnnotationRecord highlight) {
            return finder.find(highlight);
        }

        @Override
        public FoundInMoon toMoon(String cfi, String text) {
            return finder.findInMoon(cfi, text);
        }
    }

    /** In characters: a passage is looked for this far around, to say how wrong a place is. */
    private static final int AROUND = 3000;
    /** Of visible text after a place, so that there is something to compare. */
    private static final int ENOUGH = 40;
    private static final int TRIES = 20;
    /** Of a highlight, in characters. Half of them are shorter than {@link #SHORT}. */
    private static final int LONGEST = 800;
    private static final int SHORT = 60;

    private final SyncedBook book;
    private final Passages passages;
    private final Conversions conversions;
    private final PlaceResults results;
    /** Only to say why something isn't as it should be. */
    private final MoonCfiConverter reasons;

    RandomPlaces(SyncedBook book, Passages passages, Conversions conversions, PlaceResults results) {
        this.book = book;
        this.passages = passages;
        this.conversions = conversions;
        this.results = results;
        this.reasons = new MoonCfiConverter(book, MoonRenderMode.DEFAULT);
    }

    /** @param count of places and of highlights, each way */
    static PlaceResults check(Path path, int count, long seed) {
        PlaceResults results = new PlaceResults(path.getFileName().toString());
        try {
            SyncedBook book = SyncedBooks.read(path);
            new RandomPlaces(book, Passages.of(path), new Real(book), results).check(count, new Random(seed * 31 + results.toString().hashCode()));
        } catch (MobiContentException | EpubContentException e) {
            results.unsupported(e.getMessage());
        } catch (RuntimeException e) {
            results.failed("the book", e);
        }
        return results;
    }

    void check(int count, Random random) {
        Optional<String> unsupported = passages.unsupportedReason();
        if (unsupported.isPresent()) {
            results.unsupported(unsupported.get());
            return;
        }
        fromMoon(count, random);
        fromGrimmory(count, random);
    }

    private record Chunk(int chapter, int split, String text) {
    }

    private void fromMoon(int count, Random random) {
        List<Chunk> chunks = IntStream.range(0, passages.chapterLimit()).boxed().flatMap(chapter -> passages.chapter(chapter).stream()
                .flatMap(text -> IntStream.range(0, text.chunkCount()).mapToObj(split -> new Chunk(chapter, split, text.rendered(split).text())))).toList();
        List<String> texts = chunks.stream().map(Chunk::text).toList();
        for (int i = 0; i < count; i++) {
            int[] place = randomPlace(texts, random);
            if (place != null) {
                Chunk chunk = chunks.get(place[0]);
                attempt(at(chunk, place[1]), () -> placeToReader(chunk, place[1]));
            }
            int[] start = randomPlace(texts, random);
            if (start != null) {
                Chunk chunk = chunks.get(start[0]);
                int end = randomEnd(chunk.text(), start[1], random);
                attempt("highlight " + at(chunk, start[1]), () -> highlightToReader(chunk, start[1], end));
            }
        }
    }

    private static String at(Chunk chunk, int offset) {
        return chunk.chapter() + "@" + chunk.split() + "#" + offset;
    }

    private void placeToReader(Chunk chunk, int offset) {
        ReaderPosition place = conversions.toReader(chunk.chapter(), chunk.split(), offset).orElse(null);
        if (place == null) {
            results.noPlace(Way.PLACE_TO_GRIMMORY, whyNot(chunk), at(chunk, offset) + describe(chunk, offset));
            return;
        }
        results.opensAt(new ReaderPlace(place.cfi(), passages.beforeOnPhone(chunk.chapter(), chunk.split(), offset),
                passages.onPhone(chunk.chapter(), chunk.split(), offset), null, place.exact()));
        compare(Way.PLACE_TO_GRIMMORY, place.cfi(), new MoonPoint(chunk.chapter(), chunk.split(), offset, place.exact()));
    }

    private void highlightToReader(Chunk chunk, int start, int end) {
        MoonAnnotationRecord highlight = record(chunk.chapter(), chunk.split(), start, chunk.text().substring(start, end));
        Found found = conversions.toReader(highlight);
        if (found.place() == null) {
            results.noPlace(Way.HIGHLIGHT_TO_GRIMMORY, found.failure() + whyNot(chunk, start, end - 1), at(chunk, start) + "+" + (end - start) + describe(chunk, start));
            return;
        }
        results.opensAt(new ReaderPlace(found.place().cfi(), null, null, passages.onPhone(chunk.chapter(), chunk.split(), start, end - start),
                found.place().exact()));
        compareHighlight(Way.HIGHLIGHT_TO_GRIMMORY, found.place().cfi(), new MoonPassage(chunk.chapter(), chunk.split(), start, highlight.highlightedText(), found.place().exact()));
    }

    /** As Moon+ writes it. */
    static MoonAnnotationRecord record(int chapter, int split, int offset, String text) {
        return new MoonAnnotationRecord("1", "Book", "/a.epub", "/a.epub", chapter, split, offset, text.length(), 1996532479, 1700000000000L, "", "", "", "0", "0", "0")
                .withHighlightedText(text);
    }

    private void compareHighlight(Way way, String cfi, MoonPassage passage) {
        String here = visible(passages.covered(cfi));
        String there = passages.onPhone(passage.chapter(), passage.split(), passage.offset(), passage.text().length());
        OptionalInt start = passages.distance(cfi, passage.chapter(), passage.split(), passage.offset(), AROUND);
        boolean startsThere = !isOff(start) || passages.isSameWithoutHidden(cfi, passage.chapter(), passage.split(), passage.offset());
        if (startsThere && (isOff(start) || !here.equals(there)) && hasOnlyHiddenMore(here, there)) {
            results.is(way, Outcome.SAME_WITHOUT_HIDDEN, cfi + " \"" + here + "\" | \"" + there + "\"");
            return;
        }
        // One that starts at the right place can still end at the wrong one.
        OptionalInt distance = here.equals(there) ? start : start.stream().filter(d -> d != 0).findFirst();
        results.compared(way, distance, passage.exact(), whyUncertain(passage.chapter(), passage.split(), passage.offset() + passage.text().length() - 1),
                describe(cfi, passage.chapter(), passage.split(), passage.offset()) + " \"" + here + "\" | \"" + there + "\"");
    }

    /** Whether a text has all of another one, from its first to its last character, and maybe something in between. */
    private static boolean hasOnlyHiddenMore(String text, String shown) {
        if (shown.isEmpty() || text.isEmpty() || text.charAt(text.length() - 1) != shown.charAt(shown.length() - 1)) {
            return false;
        }
        int found = 0;
        for (int i = 0; i < text.length() && found < shown.length(); i++) {
            found += text.charAt(i) == shown.charAt(found) ? 1 : 0;
        }
        return found == shown.length();
    }

    private static String visible(String text) {
        return text.chars().filter(c -> Passages.isVisible((char) c)).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    private void fromGrimmory(int count, Random random) {
        List<ChapterText> sections = IntStream.range(0, book.sectionCount()).mapToObj(i -> book.section(i).map(SyncedBook.Section::text).orElse(null)).toList();
        List<String> texts = sections.stream().map(section -> section == null ? "" : Passages.textOf(section)).toList();
        for (int i = 0; i < count; i++) {
            int[] place = randomPlace(texts, random);
            if (place != null) {
                String cfi = EpubCfi.write(book.cfi(place[0]), new ChapterCfi(sections.get(place[0])).point(place[1]).orElseThrow());
                attempt(cfi, () -> placeToMoon(cfi));
            }
            int[] start = randomPlace(texts, random);
            if (start != null) {
                int end = randomEnd(texts.get(start[0]), start[1], random);
                String cfi = EpubCfi.write(book.cfi(start[0]), new ChapterCfi(sections.get(start[0])).selection(start[1], end - 1).orElseThrow());
                attempt("highlight " + cfi, () -> highlightToMoon(cfi, texts.get(start[0]).substring(start[1], end)));
            }
        }
    }

    private void placeToMoon(String cfi) {
        MoonPoint point = conversions.toMoon(cfi).orElse(null);
        if (point == null) {
            results.noPlace(Way.PLACE_TO_MOON, whyNot(cfi), cfi + " \"" + passages.inReader(cfi) + "\"");
            return;
        }
        compare(Way.PLACE_TO_MOON, cfi, point);
    }

    private void compare(Way way, String cfi, MoonPoint point) {
        OptionalInt distance = passages.distance(cfi, point.chapter(), point.split(), point.offset(), AROUND);
        if (isOff(distance) && passages.isSameWithoutHidden(cfi, point.chapter(), point.split(), point.offset())) {
            results.is(way, Outcome.SAME_WITHOUT_HIDDEN, describe(cfi, point.chapter(), point.split(), point.offset()));
            return;
        }
        results.compared(way, distance, point.exact(), whyUncertain(point.chapter(), point.split(), point.offset()),
                describe(cfi, point.chapter(), point.split(), point.offset()));
    }

    private static boolean isOff(OptionalInt distance) {
        return distance.isEmpty() || distance.getAsInt() != 0;
    }

    void highlightToMoon(String cfi, String text) {
        FoundInMoon found = conversions.toMoon(cfi, text);
        if (found.passage() == null) {
            results.noPlace(Way.HIGHLIGHT_TO_MOON, found.failure() + whyNoPassage(cfi), cfi + " \"" + visible(text) + "\"");
            return;
        }
        compareHighlight(Way.HIGHLIGHT_TO_MOON, cfi, found.passage());
    }

    void attempt(String what, Runnable conversion) {
        try {
            conversion.run();
        } catch (RuntimeException e) {
            results.failed(what, e);
        }
    }

    /** @return which text, by their lengths, and where in it: at a visible character with enough after it. Null when there is none */
    private static int @Nullable [] randomPlace(List<String> texts, Random random) {
        long total = texts.stream().mapToLong(String::length).sum();
        for (int i = 0; total > 0 && i < TRIES; i++) {
            long at = random.nextLong(total);
            int text = 0;
            while (at >= texts.get(text).length()) {
                at -= texts.get(text++).length();
            }
            String rest = texts.get(text).substring((int) at);
            if (Passages.isVisible(rest.charAt(0)) && rest.chars().filter(c -> Passages.isVisible((char) c)).limit(ENOUGH).count() == ENOUGH) {
                return new int[]{text, (int) at};
            }
        }
        return null;
    }

    /** After a visible character, as someone would select it. */
    private static int randomEnd(String text, int start, Random random) {
        int end = Math.min(text.length(), start + 1 + random.nextInt(random.nextBoolean() ? SHORT : LONGEST));
        while (!Passages.isVisible(text.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    // ---- Why ----

    String whyUncertain(int chapter, int split, int offset) {
        MoonRendered text = passages.chapter(chapter).orElseThrow().rendered(split);
        return text.isExactCharacter(offset) ? "the reader's text of the file, or text that only one side has" : text.inexactReason().orElseThrow();
    }

    /** Of text on the phone. Without a file it is Moon+'s own, or in one that the reader doesn't show. */
    private String whyNot(Chunk chunk) {
        return passages.isOfBook(chunk.chapter()) ? "the reader has other text there" : "Moon+'s own text, as the title of an empty chapter";
    }

    private String whyNot(String cfi) {
        return passages.isInAChapter(cfi) ? "Moon+ doesn't show the text in the file's chapters" : "Moon+ has the file in no chapter";
    }

    /** Of a highlight on the phone. */
    private String whyNot(Chunk chunk, int first, int last) {
        Integer from = reasons.toCfi(chunk.chapter(), chunk.split(), first).flatMap(at -> reasons.sectionOf(at.cfi())).orElse(null);
        Integer to = reasons.toCfi(chunk.chapter(), chunk.split(), last).flatMap(at -> reasons.sectionOf(at.cfi())).orElse(null);
        return from != null && to != null && !from.equals(to) ? ", as it goes over two files" : ", but not known why";
    }

    /** Of a highlight in the reader. */
    private String whyNoPassage(String cfi) {
        MoonCfiConverter.MoonRange range = reasons.toMoon(cfi).orElse(null);
        if (range == null) {
            return ", as Moon+ doesn't have one of its ends";
        }
        boolean inOne = range.start().chapter() == range.end().chapter() && range.start().split() == range.end().split();
        return inOne ? ", but not known why" : ", as it goes over two chapters or parts of Moon+'s";
    }

    private String describe(Chunk chunk, int offset) {
        return " \"" + passages.onPhone(chunk.chapter(), chunk.split(), offset) + "\"";
    }

    private String describe(String cfi, int chapter, int split, int offset) {
        return "%s \"%s\" | %d@%d#%d \"%s\"".formatted(cfi, passages.inReader(cfi), chapter, split, offset, passages.onPhone(chapter, split, offset));
    }
}
