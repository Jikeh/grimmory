package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPassage;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.Found;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.FoundInMoon;
import org.booklore.service.moonsync.position.epub.Passages.Part;
import org.booklore.service.moonsync.position.epub.PlaceResults.Outcome;
import org.booklore.service.moonsync.position.epub.PlaceResults.ReaderPlace;
import org.booklore.service.moonsync.position.epub.PlaceResults.Way;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.position.mobi.MobiContentException;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.stream.Collectors;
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
    /** One place in so many is at the start or the end of a file or of a part of Moon+'s, however short that is. */
    private static final int EDGES = 5;
    /** For so many places also one start of a page without a text, of each kind. */
    private static final int STARTS = 3;
    private static final String TITLE = "the title from the table of contents, which Moon+ shows for a chapter without a text";
    static final String WITHOUT_PLACES = "the library knows no places of the reader's in the file";
    /** Of a highlight, in characters. Half of them are shorter than {@link #SHORT}. */
    private static final int LONGEST = 800;
    private static final int SHORT = 60;

    private final SyncedBook book;
    private final Passages passages;
    private final Conversions conversions;
    private final PlaceResults results;
    /** The library itself, whichever conversions are checked: for why something isn't as it should be, and for {@link #staysInItsChapter}. */
    private final MoonCfiConverter library;

    RandomPlaces(SyncedBook book, Passages passages, Conversions conversions, PlaceResults results) {
        this.book = book;
        this.passages = passages;
        this.conversions = conversions;
        this.results = results;
        this.library = new MoonCfiConverter(book, MoonRenderMode.DEFAULT);
    }

    /** @param count of places and of highlights, each way */
    static PlaceResults check(Path path, int count, long seed) {
        PlaceResults results = new PlaceResults(path);
        try {
            SyncedBook book = SyncedBooks.read(path);
            RandomPlaces places = new RandomPlaces(book, Passages.of(path), new Real(book), results);
            Random random = new Random(seed * 31 + results.toString().hashCode());
            places.check(count, random);
            places.startsWithoutText(count / STARTS, random);
        } catch (MobiContentException | EpubContentException e) {
            results.unsupported(e.getMessage());
        } catch (RuntimeException e) {
            results.failed(Way.PLACE_TO_GRIMMORY, "the book", e);
        }
        return results;
    }

    void check(int count, Random random) {
        Optional<String> unsupported = passages.unsupportedReason();
        if (unsupported.isPresent()) {
            results.unsupported(unsupported.get());
            return;
        }
        IntStream.range(0, passages.chapterLimit()).filter(chapter -> passages.chapter(chapter).isEmpty())
                .forEach(chapter -> results.leftOut("a chapter of Moon+'s, " + passages.whyMissing(chapter)));
        IntStream.range(0, book.sectionCount()).filter(section -> book.section(section).isEmpty()).forEach(_ -> results.leftOut("a file that can't be read"));
        fromMoon(count, random);
        fromGrimmory(count, random);
    }

    private record Chunk(int chapter, int split, MoonRendered shown) {

        /** With blanks for what Moon+ adds itself, which is nowhere in the book. */
        String ofTheBook() {
            return IntStream.range(0, shown.text().length()).mapToObj(i -> shown.isFromSource(i) ? shown.text().substring(i, i + 1) : " ").collect(Collectors.joining());
        }

        /** Whether a character of the book is what Moon+ shows next, and not a picture. */
        boolean nextIsText(int offset) {
            String text = shown.text();
            return IntStream.range(offset, text.length()).filter(i -> text.charAt(i) == MoonRender.OBJECT_REPLACEMENT || shown.isFromSource(i) && Passages.isVisible(text.charAt(i)))
                    .limit(1).anyMatch(i -> text.charAt(i) != MoonRender.OBJECT_REPLACEMENT);
        }
    }

    /** A page of Moon+'s can also start with a picture, and with a line break or a line that Moon+ adds itself. */
    void startsWithoutText(int count, Random random) {
        List<Chunk> chunks = passages.unsupportedReason().isPresent() ? List.of() : chunks();
        for (int i = 0; i < count && !chunks.isEmpty(); i++) {
            Chunk chunk = chunks.get(random.nextInt(chunks.size()));
            int[] added = IntStream.range(0, chunk.shown().text().length()).filter(at -> !chunk.shown().isFromSource(at) && chunk.nextIsText(at)).toArray();
            if (added.length > 0) {
                int start = added[random.nextInt(added.length)];
                attempt(Way.PLACE_TO_GRIMMORY, at(chunk, start), () -> placeToReader(chunk, start));
            }
            if (chunk.shown().pictures().isEmpty() && chunk.shown().text().indexOf(MoonRender.OBJECT_REPLACEMENT) >= 0) {
                results.notTried("a picture, as it can't be told which one it is");
            }
            int[] pictures = chunk.shown().pictures().stream().flatMapToInt(Arrays::stream).filter(at -> at >= 0).toArray();
            if (pictures.length > 0) {
                int picture = pictures[random.nextInt(pictures.length)];
                attempt(Way.PLACE_TO_GRIMMORY, at(chunk, picture), () -> pictureToReader(chunk, picture));
            }
        }
    }

    private List<Chunk> chunks() {
        return IntStream.range(0, passages.chapterLimit()).boxed().flatMap(chapter -> passages.chapter(chapter).stream()
                .flatMap(text -> IntStream.range(0, text.chunkCount()).mapToObj(split -> new Chunk(chapter, split, text.rendered(split))))).toList();
    }

    private void fromMoon(int count, Random random) {
        List<Chunk> chunks = chunks();
        List<String> texts = chunks.stream().map(Chunk::ofTheBook).toList();
        for (int i = 0; i < count; i++) {
            int[] place = randomPlace(texts, random);
            if (place == null) {
                results.notTried("a part of Moon+'s without a text");
            } else {
                Chunk chunk = chunks.get(place[0]);
                attempt(Way.PLACE_TO_GRIMMORY, at(chunk, place[1]), () -> placeToReader(chunk, place[1]));
            }
            int[] start = randomPlace(texts, random);
            if (start == null) {
                results.notTried("a highlight in a part of Moon+'s without a text");
            } else {
                Chunk chunk = chunks.get(start[0]);
                int end = randomEnd(texts.get(start[0]), start[1], random);
                attempt(Way.HIGHLIGHT_TO_GRIMMORY, at(chunk, start[1]), () -> highlightToReader(chunk, start[1], end));
            }
        }
    }

    private static String at(Chunk chunk, int offset) {
        return chunk.chapter() + "@" + chunk.split() + "#" + offset;
    }

    private void placeToReader(Chunk chunk, int offset) {
        ReaderPosition place = conversions.toReader(chunk.chapter(), chunk.split(), offset).orElse(null);
        if (place == null && offset < passages.titleEnd(chunk.chapter(), chunk.split())) {
            results.noPlace(Way.PLACE_TO_GRIMMORY, TITLE, at(chunk, offset) + describe(chunk, offset));
            return;
        }
        if (place == null) {
            // All else that Moon+ shows of the book is in the reader's file, too.
            results.wrong(Way.PLACE_TO_GRIMMORY, "no place (" + whyNot(chunk, offset) + "): " + at(chunk, offset) + describe(chunk, offset));
            return;
        }
        results.opensAt(ReaderPlace.of(place.cfi(), passages, chunk.chapter(), chunk.split(), offset, place.exact()));
        // The reader doesn't open a place in a text that is hidden, or it shows a picture that isn't there on the phone.
        if (!passages.isShownStart(place.cfi(), chunk.chapter(), chunk.split(), offset)) {
            results.compared(Way.PLACE_TO_GRIMMORY, OptionalInt.empty(), place.exact(), whyUncertain(chunk.chapter(), chunk.split(), offset),
                    "at a hidden text or a picture, " + describe(place.cfi(), chunk.chapter(), chunk.split(), offset));
            return;
        }
        compare(Way.PLACE_TO_GRIMMORY, place.cfi(), new MoonPoint(chunk.chapter(), chunk.split(), offset, place.exact()));
    }

    /** A page of Moon+'s that starts with a picture. */
    private void pictureToReader(Chunk chunk, int offset) {
        ReaderPosition place = conversions.toReader(chunk.chapter(), chunk.split(), offset).orElse(null);
        if (place == null) {
            OptionalInt section = passages.sectionOfPicture(chunk.chapter(), chunk.split(), offset);
            noPlace(Way.PLACE_TO_GRIMMORY, section.isEmpty() || passages.knowsPlacesIn(section.getAsInt()), WITHOUT_PLACES, at(chunk, offset) + ", a picture");
            return;
        }
        boolean right = passages.isPictureAt(place.cfi(), chunk.chapter(), chunk.split(), offset);
        results.compared(Way.PLACE_TO_GRIMMORY, right ? OptionalInt.of(0) : OptionalInt.empty(), place.exact(), whyUncertain(chunk.chapter(), chunk.split(), offset),
                at(chunk, offset) + " is a picture, and in Grimmory " + place.cfi());
        if (right) {
            results.opensAt(ReaderPlace.ofPicture(place.cfi(), passages.numberOfPicture(place.cfi()), place.exact()));
        }
    }

    private void highlightToReader(Chunk chunk, int start, int end) {
        MoonAnnotationRecord highlight = record(chunk.chapter(), chunk.split(), start, chunk.shown().text().substring(start, end));
        Found found = conversions.toReader(highlight);
        if (found.place() == null) {
            String what = at(chunk, start) + "+" + (end - start) + describe(chunk, start);
            if (end <= passages.titleEnd(chunk.chapter(), chunk.split())) {
                results.noPlace(Way.HIGHLIGHT_TO_GRIMMORY, TITLE, what);
            } else if (passages.goesOverTwoFiles(chunk.chapter(), chunk.split(), start, end - 1)) {
                results.noPlace(Way.HIGHLIGHT_TO_GRIMMORY, found.failure() + ", as it goes over two files", what);
            } else {
                results.wrong(Way.HIGHLIGHT_TO_GRIMMORY, "no place (" + found.failure() + "): " + what);
            }
            return;
        }
        // It can start in the title, but not in Grimmory.
        int from = Math.max(start, passages.titleEnd(chunk.chapter(), chunk.split()));
        results.opensAt(ReaderPlace.ofHighlight(found.place().cfi(), passages.onPhone(chunk.chapter(), chunk.split(), from, end - from), found.place().exact()));
        compareHighlight(Way.HIGHLIGHT_TO_GRIMMORY, found.place().cfi(), new MoonPassage(chunk.chapter(), chunk.split(), from, chunk.shown().text().substring(from, end),
                found.place().exact()));
    }

    /** As Moon+ writes it. */
    static MoonAnnotationRecord record(int chapter, int split, int offset, String text) {
        return new MoonAnnotationRecord("1", "Book", "/a.epub", "/a.epub", chapter, split, offset, text.length(), 1996532479, 1700000000000L, "", "", "", "0", "0", "0")
                .withHighlightedText(text);
    }

    private void compareHighlight(Way way, String cfi, MoonPassage passage) {
        String here = visible(passages.covered(cfi));
        String there = passages.onPhone(passage.chapter(), passage.split(), passage.offset(), passage.text().length());
        // Not only whether the finder is certain: it also says that it isn't when the texts differ, which is an error here.
        boolean certain = passage.exact() || passages.isCertain(cfi, passage.chapter(), passage.split(), passage.offset(), passage.text().length());
        String why = whyUncertain(passage.chapter(), passage.split(), passage.offset() + passage.text().length() - 1);
        OptionalInt start = passages.distance(cfi, passage.chapter(), passage.split(), passage.offset(), AROUND);
        boolean startsThere = !isOff(start) || passages.isSameWithoutHidden(cfi, passage.chapter(), passage.split(), passage.offset());
        if (startsThere && (isOff(start) || !here.equals(there)) && passages.coveredInMoon(cfi).equals(there)) {
            results.right(way, Outcome.SAME_WITHOUT_HIDDEN, certain, why, cfi + " \"" + here + "\" | \"" + there + "\"");
            return;
        }
        // One that starts at the right place can still end at the wrong one.
        results.compared(way, start, here.equals(there), certain, why,
                describe(cfi, passage.chapter(), passage.split(), passage.offset()) + " \"" + here + "\" | \"" + there + "\"");
    }

    private static String visible(String text) {
        return text.chars().filter(c -> Passages.isVisible((char) c)).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    private void fromGrimmory(int count, Random random) {
        List<ChapterText> sections = passages.sections();
        List<String> texts = sections.stream().map(Passages::textOf).toList();
        for (int i = 0; i < count; i++) {
            int[] place = randomPlace(texts, random);
            if (place == null) {
                results.notTried("a file without a text");
            } else {
                String cfi = EpubCfi.write(book.cfi(place[0]), new ChapterCfi(sections.get(place[0])).point(place[1]).orElseThrow());
                attempt(Way.PLACE_TO_MOON, cfi, () -> placeToMoon(cfi));
            }
            int[] start = randomPlace(texts, random);
            if (start == null) {
                results.notTried("a highlight in a file without a text");
            } else {
                int end = randomEnd(texts.get(start[0]), start[1], random);
                String cfi = EpubCfi.write(book.cfi(start[0]), new ChapterCfi(sections.get(start[0])).selection(start[1], end - 1).orElseThrow());
                attempt(Way.HIGHLIGHT_TO_MOON, cfi, () -> highlightToMoon(cfi, texts.get(start[0]).substring(start[1], end)));
            }
        }
    }

    private void placeToMoon(String cfi) {
        MoonPoint point = conversions.toMoon(cfi).orElse(null);
        if (point == null) {
            noPlace(Way.PLACE_TO_MOON, passages.isStartInMoon(cfi), whyNot(cfi), cfi + " \"" + passages.inReader(cfi) + "\"");
            return;
        }
        if (passages.isBeforePictures(cfi, point.chapter(), point.split(), point.offset())) {
            // It is at a visible character.
            results.compared(Way.PLACE_TO_MOON, OptionalInt.empty(), point.exact(), whyUncertain(point.chapter(), point.split(), point.offset()),
                    "at a picture before it, " + describe(cfi, point.chapter(), point.split(), point.offset()));
            return;
        }
        compare(Way.PLACE_TO_MOON, cfi, point);
        staysInItsChapter(Way.PLACE_TO_MOON, cfi);
    }

    /** As the sync asks for it, with the chapter that Moon+ was in the last time. */
    void staysInItsChapter(Way way, String cfi) {
        Optional<MoonPoint> first = library.startInMoon(cfi, MoonCfiConverter.NO_CHAPTER);
        Optional<MoonPoint> again = first.flatMap(point -> library.startInMoon(cfi, point.chapter()));
        if (!again.equals(first)) {
            results.wrong(way, cfi + " is " + first + ", and " + again + " when Moon+ is there");
        }
    }

    private void compare(Way way, String cfi, MoonPoint point) {
        OptionalInt distance = passages.distance(cfi, point.chapter(), point.split(), point.offset(), AROUND);
        int section = library.sectionWithPlacesOf(cfi).orElseThrow();
        // Moon+ can hide all of a file, as one with only the number of a page: then it is where the file would be.
        boolean isHidden = isOff(distance) && (passages.isSameWithoutHidden(cfi, point.chapter(), point.split(), point.offset())
                || passages.isAtSectionWithoutText(section, point.chapter(), point.split(), point.offset()) && passages.isHidden(section));
        if (isHidden) {
            results.right(way, Outcome.SAME_WITHOUT_HIDDEN, point.exact(), whyUncertain(point.chapter(), point.split(), point.offset()),
                    describe(cfi, point.chapter(), point.split(), point.offset()));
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
            if (!passages.hasPlaces(cfi)) {
                noPlace(Way.HIGHLIGHT_TO_MOON, !passages.isKnownOrUncertain(cfi), "the reader's text of the file isn't certain", cfi + " \"" + visible(text) + "\"");
                return;
            }
            boolean hasEnds = passages.isStartInMoon(cfi) && passages.isEndInMoon(cfi);
            Optional<Part> part = passages.partWithBothEnds(cfi);
            boolean certain = part.filter(there -> passages.isCertain(cfi, there.chapter(), there.split(), there.offset(), there.length())).isPresent();
            noPlace(Way.HIGHLIGHT_TO_MOON, certain, found.failure() + (!hasEnds ? ", as Moon+ doesn't show one of its ends"
                    : part.isEmpty() ? ", as it goes over two chapters or parts of Moon+'s" : ", where a text isn't certain"), cfi + " \"" + visible(text) + "\"");
            return;
        }
        compareHighlight(Way.HIGHLIGHT_TO_MOON, cfi, found.passage());
    }

    void noPlace(Way way, boolean shouldHave, String why, String what) {
        if (shouldHave) {
            results.wrong(way, "no place (" + why + "), though both sides show it: " + what);
        } else {
            results.noPlace(way, why, what);
        }
    }

    void attempt(Way way, String what, Runnable conversion) {
        try {
            conversion.run();
        } catch (RuntimeException e) {
            results.failed(way, what, e);
        }
    }

    /** As {@link Passages#randomPlace}, but some of them where most errors would be. */
    private static int @Nullable [] randomPlace(List<String> texts, Random random) {
        if (texts.isEmpty() || random.nextInt(EDGES) > 0) {
            return Passages.randomPlace(texts, 0, random);
        }
        int text = random.nextInt(texts.size());
        int[] visible = IntStream.range(0, texts.get(text).length()).filter(i -> Passages.isVisible(texts.get(text).charAt(i))).toArray();
        return visible.length == 0 ? null : new int[]{text, visible[random.nextBoolean() ? 0 : visible.length - 1]};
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

    /** Of a place on the phone. */
    private String whyNot(Chunk chunk, int offset) {
        return String.valueOf(library.trace(chunk.chapter(), chunk.split(), offset).failure());
    }

    private String whyNot(String cfi) {
        return passages.isInAChapter(cfi) ? "Moon+ doesn't show the text in the file's chapters" : "Moon+ has the file in no chapter";
    }


    private String describe(Chunk chunk, int offset) {
        return " \"" + passages.onPhone(chunk.chapter(), chunk.split(), offset) + "\"";
    }

    private String describe(String cfi, int chapter, int split, int offset) {
        return "%s \"%s\" | %d@%d#%d \"%s\"".formatted(cfi, passages.inReader(cfi), chapter, split, offset, passages.onPhone(chapter, split, offset));
    }
}
