package org.booklore.service.moonsync.position.epub;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** What became of the places in one book that were brought from one side to the other, and a report over many books. */
final class PlaceResults {

    enum Way {
        PLACE_TO_GRIMMORY("place Moon+ -> Grimmory"),
        PLACE_TO_MOON("place Grimmory -> Moon+"),
        PAGE_TO_MOON("page of the reader -> Moon+"),
        HIGHLIGHT_TO_GRIMMORY("highlight Moon+ -> Grimmory"),
        HIGHLIGHT_TO_MOON("highlight Grimmory -> Moon+");

        private final String text;

        Way(String text) {
            this.text = text;
        }
    }

    enum Outcome {
        SAME,
        /** The same but for text that Moon+ hides. */
        SAME_WITHOUT_HIDDEN,
        /** The converter said itself that it isn't certain, and is at the passage. */
        SAME_THOUGH_UNCERTAIN,
        /** The converter said that it isn't certain. */
        OFF_BUT_UNCERTAIN,
        /** A page with nothing but pictures, or none. It is in the right file. */
        NO_TEXT,
        /** The browser shows a text at the start of a page that Moon+ hides, as this library has it. Someone has to look whether that is so. */
        HIDDEN_IN_MOON,
        /** It has no place, and says so. */
        NO_PLACE,
        /** It was certain: the converter for a place, the library's two texts for a highlight. */
        WRONG,
        ERROR
    }

    private final String name;
    private final String kind;
    private final Map<Way, Map<Outcome, Integer>> counts = new EnumMap<>(Way.class);
    /** Of the book, that can't be tried. */
    private int leftOut;
    /** Why places are uncertain, or there are none, with how many. */
    private final Map<String, Integer> reasons = new TreeMap<>();
    private final List<String> notes = new ArrayList<>();
    private final List<String> problems = new ArrayList<>();
    /** In Grimmory's reader, for that to open. */
    private final List<ReaderPlace> readerPlaces = new ArrayList<>();
    private @Nullable String unsupported;

    /**
     * A CFI made from a place in Moon+, and what Moon+ has there, without blanks. {@code tools/reader-cfi} opens it.
     *
     * @param text       of a highlight; null for a place, which is at a picture or has {@code before} and {@code after} it, as far as Moon+'s chapter has them
     * @param startsFile whether the file has no more than {@code before}
     * @param endsFile   whether it has no more than {@code after}
     * @param withoutHidden whether the browser shows some more there, such as the number of a page, that Moon+ hides
     * @param picture    which of the file's {@code <img>} and {@code <image>} tags it is at, from 0
     * @param exact      as in {@link MoonCfiConverter.ReaderPosition}
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ReaderPlace(String cfi, @Nullable String before, @Nullable String after, boolean startsFile, boolean endsFile, boolean withoutHidden,
                       @Nullable String text, @Nullable Integer picture, boolean exact) {

        static ReaderPlace of(String cfi, Passages passages, int chapter, int split, int offset, boolean exact) {
            boolean withoutHidden = !passages.distance(cfi, chapter, split, offset, 0).equals(OptionalInt.of(0)) && passages.isSameWithoutHidden(cfi, chapter, split, offset);
            return new ReaderPlace(cfi, passages.beforeOnPhone(chapter, split, offset), passages.onPhone(chapter, split, offset),
                    passages.startsFileOnPhone(chapter, split, offset), passages.endsFileOnPhone(chapter, split, offset), withoutHidden, null, null, exact);
        }

        static ReaderPlace ofHighlight(String cfi, String text, boolean exact) {
            return new ReaderPlace(cfi, null, null, false, false, false, text, null, exact);
        }

        static ReaderPlace ofPicture(String cfi, int picture, boolean exact) {
            return new ReaderPlace(cfi, null, null, false, false, false, null, picture, exact);
        }
    }

    PlaceResults(Path book) {
        this.name = book.getFileName().toString();
        this.kind = BookFormats.of(book);
    }

    void unsupported(String reason) {
        unsupported = reason;
    }

    /** One place less than was asked for, as nothing can be drawn there. */
    void notTried(String why) {
        reasons.merge("not tried: " + why, 1, Integer::sum);
    }

    /** Chapters of Moon+'s, or files. */
    void leftOut(String why) {
        leftOut++;
        reasons.merge("left out: " + why, 1, Integer::sum);
    }

    /**
     * @param distance as {@link Passages#distance}
     * @param why      it isn't certain, if it isn't
     * @param what     both places, for someone to look at
     */
    void compared(Way way, OptionalInt distance, boolean exact, String why, String what) {
        compared(way, distance, true, exact, why, what);
    }

    /** @param sameText false when a highlight has another end, wherever it starts */
    void compared(Way way, OptionalInt distance, boolean sameText, boolean exact, String why, String what) {
        boolean same = sameText && distance.isPresent() && distance.getAsInt() == 0;
        Outcome outcome = same ? exact ? Outcome.SAME : Outcome.SAME_THOUGH_UNCERTAIN : exact ? Outcome.WRONG : Outcome.OFF_BUT_UNCERTAIN;
        add(way, outcome);
        if (!exact) {
            uncertain(same, why);
        }
        if (!same) {
            note(outcome, "%s: %s off: %s".formatted(way.text, distance.isEmpty() ? "far" : distance.getAsInt() != 0 ? distance.getAsInt() : "only its end", what));
        }
    }

    private void uncertain(boolean right, String why) {
        reasons.merge((right ? "uncertain, but right: " : "uncertain, and off: ") + why, 1, Integer::sum);
    }

    /** At the passage, but not as {@link #compared} tells. The other arguments are as there. */
    void right(Way way, Outcome outcome, boolean exact, String why, String what) {
        add(way, outcome);
        if (!exact) {
            uncertain(true, why);
        }
        if (outcome != Outcome.SAME) {
            note(outcome, way.text + ": " + what);
        }
    }

    void opensAt(ReaderPlace place) {
        readerPlaces.add(place);
    }

    List<ReaderPlace> readerPlaces() {
        return readerPlaces;
    }

    /** Not at the passage, or without a place though the other side has the text, and nothing says why. */
    void wrong(Way way, String what) {
        add(way, Outcome.WRONG);
        note(Outcome.WRONG, way.text + ": " + what);
    }

    void noPlace(Way way, String why, String what) {
        add(way, Outcome.NO_PLACE);
        reasons.merge("no place: " + why, 1, Integer::sum);
        note(Outcome.NO_PLACE, way.text + " (" + why + "): " + what);
    }

    void failed(Way way, String what, Exception problem) {
        add(way, Outcome.ERROR);
        note(Outcome.ERROR, way.text + ": " + what + ": " + problem);
    }

    private void note(Outcome outcome, String what) {
        String note = outcome + " " + what;
        notes.add(note);
        if (outcome == Outcome.WRONG || outcome == Outcome.ERROR) {
            problems.add(note);
        }
    }

    private void add(Way way, Outcome outcome) {
        counts.computeIfAbsent(way, _ -> new EnumMap<>(Outcome.class)).merge(outcome, 1, Integer::sum);
    }

    int count(Outcome outcome) {
        return counts.values().stream().mapToInt(each -> each.getOrDefault(outcome, 0)).sum();
    }

    int count(Way way, Outcome outcome) {
        return counts.getOrDefault(way, Map.of()).getOrDefault(outcome, 0);
    }

    /** How many are at the same passage, whether or not that is certain. */
    int right(Way way) {
        return Stream.of(Outcome.SAME, Outcome.SAME_WITHOUT_HIDDEN, Outcome.SAME_THOUGH_UNCERTAIN).mapToInt(outcome -> count(way, outcome)).sum();
    }

    int total() {
        return counts.values().stream().flatMap(each -> each.values().stream()).mapToInt(Integer::intValue).sum();
    }

    List<String> problems() {
        return problems;
    }

    @Override
    public String toString() {
        return name;
    }

    static String report(String title, List<PlaceResults> books) {
        StringBuilder report = new StringBuilder("%s: %d books, %d not supported, %d without a place%n".formatted(title, books.size(),
                books.stream().filter(book -> book.unsupported != null).count(), books.stream().filter(book -> book.unsupported == null && book.total() == 0).count()));
        Map<Outcome, Integer> total = new EnumMap<>(Outcome.class);
        Map<String, Map<Outcome, Integer>> byKind = new TreeMap<>();
        Map<String, Integer> reasons = new TreeMap<>();
        for (PlaceResults book : books) {
            book.counts.forEach((way, counts) -> counts.forEach((outcome, n) -> {
                total.merge(outcome, n, Integer::sum);
                byKind.computeIfAbsent(way.text, _ -> new EnumMap<>(Outcome.class)).merge(outcome, n, Integer::sum);
                byKind.computeIfAbsent("  " + book.kind + ", " + way.text, _ -> new EnumMap<>(Outcome.class)).merge(outcome, n, Integer::sum);
            }));
            book.reasons.forEach((reason, n) -> reasons.merge(reason, n, Integer::sum));
        }
        Map<String, Long> formats = books.stream().collect(Collectors.groupingBy(book -> book.kind, TreeMap::new, Collectors.counting()));
        report.append("formats: ").append(formats).append('\n');
        report.append("all: ").append(total).append('\n');
        byKind.forEach((kind, counts) -> report.append(kind).append(": ").append(counts).append('\n'));
        reasons.forEach((reason, n) -> report.append(n).append(" x ").append(reason).append('\n'));
        for (PlaceResults book : books) {
            if (book.unsupported != null) {
                report.append("NOT SUPPORTED ").append(book.name).append(": ").append(book.unsupported).append('\n');
            } else if (book.total() == 0) {
                report.append("WITHOUT A PLACE ").append(book.name).append('\n');
            }
        }
        books.stream().filter(book -> !book.notes.isEmpty() || book.leftOut > 0).forEach(book -> {
            report.append("== ").append(book.name).append(' ').append(book.counts).append(book.leftOut > 0 ? ", " + book.leftOut + " chapters or files left out" : "").append('\n');
            book.notes.forEach(note -> report.append("   ").append(note).append('\n'));
        });
        return report.toString();
    }
}
