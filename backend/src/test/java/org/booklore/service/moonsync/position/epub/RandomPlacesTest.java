package org.booklore.service.moonsync.position.epub;

import org.booklore.model.enums.BookFileType;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Random places all over many books, both ways: what is written at the place that a position is converted to has to be what is written at
 * the position, by {@link Passages}, which looks both up without the converter. With Ulysses and Alice, and every EPUB and MOBI-family
 * book under the folder {@code MOON_RANDOM_BOOKS}, if that is set: {@code just api test-moon-random}.
 *
 * <p>It says nothing about whether Moon+ shows a chapter as {@link MoonChapterText} has it. Only a phone does.
 */
class RandomPlacesTest {

    /** In characters: a passage is looked for this far around, to say how wrong a place is. */
    private static final int AROUND = 3000;
    /** Of visible text after a place, so that there is something to compare. */
    private static final int ENOUGH = 40;
    private static final int TRIES = 20;

    private enum Outcome {
        SAME,
        /** The converter said itself that it isn't certain, and is at the passage. */
        SAME_THOUGH_UNCERTAIN,
        /** The converter said that it isn't certain. */
        OFF_BUT_UNCERTAIN,
        NO_PLACE,
        /** The converter was certain. */
        WRONG,
        ERROR
    }

    private record Book(String name, String kind, String unsupported, Map<Outcome, Integer> toGrimmory, Map<Outcome, Integer> toMoon, List<String> notes) {
    }

    @Test
    void randomPlacesAreAtTheSamePassageOnBothSides() throws IOException {
        List<Path> paths = books();
        List<Book> books = paths.parallelStream().map(path -> check(path, places())).toList();

        String report = report(books);
        Files.writeString(Files.createDirectories(Path.of("build", "reports", "moon-random")).resolve("report.txt"), report, UTF_8);
        System.out.println(report.lines().limit(60).reduce("", (a, b) -> a + b + "\n"));
        assertThat(books).allSatisfy(book -> assertThat(count(book, Outcome.WRONG) + count(book, Outcome.ERROR)).as(book.name()).isZero());
    }

    private static List<Path> books() throws IOException {
        List<Path> books = new ArrayList<>(List.of(TestEpubs.resource("moonsync/books/ulysses.epub"), TestEpubs.resource("moonsync/books/alice-azw.azw")));
        String folder = System.getenv("MOON_RANDOM_BOOKS");
        if (folder != null && !folder.isBlank()) {
            try (Stream<Path> files = Files.walk(Path.of(folder))) {
                files.filter(file -> file.toString().toLowerCase(Locale.ROOT).matches(".*\\.(epub|mobi|azw3?)")).sorted().forEach(books::add);
            }
        }
        return books;
    }

    private static int places() {
        return Integer.parseInt(Optional.ofNullable(System.getenv("MOON_RANDOM_PLACES")).filter(value -> !value.isBlank()).orElse("50"));
    }

    private static long seed() {
        return Long.parseLong(Optional.ofNullable(System.getenv("MOON_RANDOM_SEED")).filter(value -> !value.isBlank()).orElse("1"));
    }

    private static Book check(Path path, int places) {
        String name = path.getFileName().toString();
        Book result = new Book(name, kind(name), null, new EnumMap<>(Outcome.class), new EnumMap<>(Outcome.class), new ArrayList<>());
        try {
            SyncedBook book = SyncedBooks.read(path);
            Passages passages = Passages.of(path);
            Optional<String> unsupported = passages.unsupportedReason();
            if (unsupported.isPresent()) {
                return new Book(name, result.kind(), unsupported.get(), Map.of(), Map.of(), List.of());
            }
            MoonCfiConverter converter = new MoonCfiConverter(book, MoonRenderMode.DEFAULT);
            Random random = new Random(seed() * 31 + name.hashCode());
            fromMoon(passages, converter, random, places, result);
            fromGrimmory(book, passages, converter, random, places, result);
        } catch (RuntimeException e) {
            result.toGrimmory().merge(Outcome.ERROR, 1, Integer::sum);
            result.notes().add("ERROR " + e);
        }
        return result;
    }

    private record Chunk(int chapter, int split, String text) {
    }

    private static void fromMoon(Passages passages, MoonCfiConverter converter, Random random, int places, Book result) {
        List<Chunk> chunks = IntStream.range(0, passages.chapterLimit()).boxed().flatMap(chapter -> passages.chapter(chapter).stream()
                .flatMap(text -> IntStream.range(0, text.chunkCount()).mapToObj(split -> new Chunk(chapter, split, text.rendered(split).text())))).toList();
        for (int i = 0; i < places; i++) {
            int[] at = randomPlace(chunks.stream().map(Chunk::text).toList(), random);
            if (at == null) {
                return;
            }
            Chunk chunk = chunks.get(at[0]);
            note(result, result.toGrimmory(), "Moon+ -> Grimmory", chunk.chapter() + "@" + chunk.split() + "#" + at[1], () -> {
                ReaderPosition place = converter.toCfi(chunk.chapter(), chunk.split(), at[1]).orElse(null);
                return place == null ? null : new Pair(place.cfi(), chunk.chapter(), chunk.split(), at[1], place.exact());
            }, passages);
        }
    }

    private static void fromGrimmory(SyncedBook book, Passages passages, MoonCfiConverter converter, Random random, int places, Book result) {
        List<ChapterText> sections = IntStream.range(0, book.sectionCount()).mapToObj(i -> book.section(i).map(SyncedBook.Section::text).orElse(null)).toList();
        List<String> texts = sections.stream().map(section -> section == null ? "" : Passages.textOf(section)).toList();
        for (int i = 0; i < places; i++) {
            int[] at = randomPlace(texts, random);
            if (at == null) {
                return;
            }
            note(result, result.toMoon(), "Grimmory -> Moon+", "section " + at[0] + " at " + at[1], () -> {
                String cfi = EpubCfi.write(book.cfi(at[0]), new ChapterCfi(sections.get(at[0])).point(at[1]).orElseThrow());
                MoonPoint point = converter.toMoon(cfi).map(MoonCfiConverter.MoonRange::start).orElse(null);
                return point == null ? null : new Pair(cfi, point.chapter(), point.split(), point.offset(), point.exact());
            }, passages);
        }
    }

    /** @return which text, by their lengths, and where in it: at a visible character with enough after it. Null when there is none */
    private static int[] randomPlace(List<String> texts, Random random) {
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

    private record Pair(String cfi, int chapter, int split, int offset, boolean exact) {
    }

    private interface Conversion {
        Pair convert();
    }

    private static void note(Book book, Map<Outcome, Integer> counts, String way, String from, Conversion conversion, Passages passages) {
        Outcome outcome;
        String what = "";
        try {
            Pair pair = conversion.convert();
            if (pair == null) {
                outcome = Outcome.NO_PLACE;
            } else {
                OptionalInt distance = passages.distance(pair.cfi(), pair.chapter(), pair.split(), pair.offset(), AROUND);
                boolean same = distance.isPresent() && distance.getAsInt() == 0;
                outcome = same ? pair.exact() ? Outcome.SAME : Outcome.SAME_THOUGH_UNCERTAIN : pair.exact() ? Outcome.WRONG : Outcome.OFF_BUT_UNCERTAIN;
                what = same ? "" : " is %s off: %s \"%s\" | %d@%d#%d \"%s\"".formatted(distance.isPresent() ? distance.getAsInt() : "more than " + AROUND,
                        pair.cfi(), passages.inReader(pair.cfi()), pair.chapter(), pair.split(), pair.offset(), passages.onPhone(pair.chapter(), pair.split(), pair.offset()));
            }
        } catch (RuntimeException e) {
            outcome = Outcome.ERROR;
            what = " " + e;
        }
        counts.merge(outcome, 1, Integer::sum);
        if (outcome != Outcome.SAME && outcome != Outcome.SAME_THOUGH_UNCERTAIN) {
            book.notes().add(outcome + " " + way + " " + from + what);
        }
    }

    private static String kind(String name) {
        BookFileType type = SyncedBooks.typeOf(Path.of(name));
        int dash = name.lastIndexOf('-');
        return type + (dash < 0 ? "" : " " + name.substring(dash + 1));
    }

    private static int count(Book book, Outcome outcome) {
        return book.toGrimmory().getOrDefault(outcome, 0) + book.toMoon().getOrDefault(outcome, 0);
    }

    private static String report(List<Book> books) {
        StringBuilder report = new StringBuilder("%d books, %d not supported, seed %d%n".formatted(books.size(), books.stream().filter(book -> book.unsupported() != null).count(), seed()));
        Map<String, Map<Outcome, Integer>> byKind = new TreeMap<>();
        for (Book book : books) {
            book.toGrimmory().forEach((outcome, n) -> byKind.computeIfAbsent(book.kind() + ", Moon+ -> Grimmory", _ -> new EnumMap<>(Outcome.class)).merge(outcome, n, Integer::sum));
            book.toMoon().forEach((outcome, n) -> byKind.computeIfAbsent(book.kind() + ", Grimmory -> Moon+", _ -> new EnumMap<>(Outcome.class)).merge(outcome, n, Integer::sum));
        }
        Map<Outcome, Integer> total = new EnumMap<>(Outcome.class);
        byKind.values().forEach(counts -> counts.forEach((outcome, n) -> total.merge(outcome, n, Integer::sum)));
        report.append("all: ").append(total).append('\n');
        byKind.forEach((kind, counts) -> report.append(kind).append(": ").append(counts).append('\n'));
        books.stream().filter(book -> book.unsupported() != null).forEach(book -> report.append("NOT SUPPORTED ").append(book.name()).append(": ").append(book.unsupported()).append('\n'));
        books.stream().filter(book -> !book.notes().isEmpty()).forEach(book -> {
            report.append("== ").append(book.name()).append(' ').append(book.toGrimmory()).append(' ').append(book.toMoon()).append('\n');
            book.notes().forEach(note -> report.append("   ").append(note).append('\n'));
        });
        return report.toString();
    }
}
