package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.booklore.service.moonsync.position.mobi.SyncedMobi;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Moon+ positions all over MOBI books, as CFIs and back. The CFI leads to the text Moon+ has there, and comes back to the
 * same position, or to another one with nothing but blanks, pictures and Moon+'s own lines in between: a CFI starts at a
 * character that Grimmory's reader shows. That goes for a position whose CFI isn't exact as well, as behind a table that Moon+
 * pads: how much it pads isn't known, but here both ways count with the same width. No CFI has only one with no more text after it, or in a chapter that is nothing but the title Moon+ gives it; which
 * these are is told by Moon+'s text and HTML alone, not by where they lead.
 *
 * <p>Books that aren't committed run when {@code MOON_READER_CAPTURES} names a folder with them.
 */
class MobiRoundTripTest {

    /** Of each book, as many chapters at most, chunks of each, and positions in each chunk, evenly spread. */
    private static final int CHAPTERS = 25;
    private static final int CHUNKS = 4;
    private static final int POSITIONS = 12;
    /** How much of the text at a position is compared. */
    private static final int COMPARED = 25;
    private static final int READ = 1000;
    /** Text that a stylesheet hides can come first where the position is on a blank before it. */
    private static final int HIDDEN = 40;
    /** {@code ifContentEmpty}, and a chapter whose id isn't found ({@link MoonChapterAssembly}). */
    private static final Pattern ONLY_TITLE = Pattern.compile("(<center>)?<h2>[^<]*</h2>(</center>)?");

    /** In the edge cases' section that says it is in Windows-1252 ({@code docs/moon-sync/mobi-decoding.md}, "Known gaps"). */
    private static final Map<String, Integer> WITHOUT_CFI = Map.of("edge-cases-mobi6-valid.mobi", 2);

    private record Result(int positions, int inexact, List<MoonPoint> withoutCfi, List<String> problems) {
    }

    @TestFactory
    Stream<DynamicTest> positionsLeadToTheirTextAndBack() throws IOException {
        List<Path> books = new ArrayList<>(List.of(TestEpubs.resource("moonsync/books/alice-azw.azw"),
                TestEpubs.resource("moonsync/books/edge-cases-mobi6-valid.mobi")));
        String folder = System.getenv("MOON_READER_CAPTURES");
        if (folder != null && !folder.isBlank()) {
            try (Stream<Path> files = Files.list(Path.of(folder))) {
                files.filter(file -> file.toString().matches("(?i).*\\.(?:mobi|azw3?)") && !file.toString().contains("edge-cases"))
                        .sorted().forEach(books::add);
            }
        }
        Map<Path, Result> results = books.parallelStream().collect(Collectors.toConcurrentMap(Function.identity(), MobiRoundTripTest::check));
        return books.stream().map(book -> DynamicTest.dynamicTest(book.getFileName().toString(), () -> {
            Result result = results.get(book);
            assertThat(result.problems()).as("%d positions", result.positions()).isEmpty();
            assertThat(result.withoutCfi()).hasSize(WITHOUT_CFI.getOrDefault(book.getFileName().toString(), 0));
            assertThat(result.positions()).isGreaterThan(result.inexact());
        }));
    }

    private static Result check(Path path) {
        return new Trip(SyncedMobi.read(path)).result();
    }

    private static final class Trip {

        private final SyncedMobi book;
        private final MoonCfiConverter converter;
        private final Map<Integer, SyncedBook.Section> sections = new HashMap<>();
        private final List<String> problems = new ArrayList<>();
        private int positions;
        private int inexact;
        private final List<MoonPoint> withoutCfi = new ArrayList<>();

        Trip(SyncedMobi book) {
            this.book = book;
            this.converter = new MoonCfiConverter(book, MoonRenderMode.DEFAULT);
        }

        Result result() {
            MoonChapterAssembly assembly = MoonChapterAssembly.of((SyncedBook) book);
            int chapters = (int) IntStream.iterate(0, i -> assembly.chapter(i).isPresent(), i -> i + 1).count();
            for (int number = 0; number < chapters; number += Math.max(1, chapters / CHAPTERS)) {
                MoonChapterAssembly.ChapterHtml html = assembly.chapter(number).orElseThrow();
                check(number, ONLY_TITLE.matcher(html.html()).matches(), MoonChapterText.of(html, book.moonFiles(), MoonRenderMode.DEFAULT,
                        section -> section(section).written()));
            }
            return new Result(positions, inexact, withoutCfi, problems);
        }

        private void check(int number, boolean onlyTitle, MoonChapterText chapter) {
            for (int split = 0; split < chapter.chunkCount(); split += Math.max(1, chapter.chunkCount() / CHUNKS)) {
                String text = chapter.rendered(split).text();
                // Moon+ ends each chunk but the last with its number.
                String shown = text.substring(0, split == chapter.chunkCount() - 1 ? text.length() : text.lastIndexOf('['));
                for (int offset = 0; offset < shown.length(); offset += Math.max(1, shown.length() / POSITIONS)) {
                    positions++;
                    MoonPoint point = new MoonPoint(number, split, offset, true);
                    ReaderPosition reader = converter.toCfi(number, split, offset).orElse(null);
                    boolean hasText = !onlyTitle && (split < chapter.chunkCount() - 1 || !visible(shown.substring(offset)).isEmpty());
                    if (reader == null && hasText) {
                        withoutCfi.add(point);
                    }
                    if (reader != null && !reader.exact()) {
                        inexact++;
                    }
                    String problem = reader == null ? null : problemWith(chapter, point, reader, shown);
                    if (problem != null) {
                        problems.add(point + ": " + problem);
                    }
                }
            }
        }

        private @Nullable String problemWith(MoonChapterText chapter, MoonPoint point, ReaderPosition reader, String shown) {
            String here = visible(shown.substring(point.offset(), Math.min(shown.length(), point.offset() + READ)));
            String there = visible(textAt(reader));
            // The chapter can end before the section, or the section before the chapter.
            int compared = Math.min(COMPARED, Math.min(here.length(), there.length()));
            int at = there.indexOf(here.substring(0, compared));
            if (at < 0 || at > (isBlank(shown.charAt(point.offset())) ? HIDDEN : 0)) {
                return reader.cfi() + " is '" + there.substring(0, Math.min(COMPARED, there.length())) + "', not '" + here.substring(0, compared) + "'";
            }
            MoonPoint back = converter.toMoon(reader.cfi(), point.chapter()).map(MoonCfiConverter.MoonRange::start).orElse(null);
            return back != null && isNear(point, back, shown, point.split() == chapter.chunkCount() - 1) ? null : reader.cfi() + " is " + back;
        }

        private SyncedBook.Section section(int number) {
            return sections.computeIfAbsent(number, i -> book.section(i).orElseThrow());
        }

        private String textAt(ReaderPosition reader) {
            int section = IntStream.range(0, book.sectionCount()).filter(i -> reader.cfi().startsWith("epubcfi(" + book.cfi(i) + "!"))
                    .findFirst().orElseThrow();
            return textFrom(section, new ChapterCfi(section(section).text())
                    .offset(EpubCfi.parse(reader.cfi()).orElseThrow().start()).orElseThrow());
        }

        private String textFrom(int section, int from) {
            StringBuilder rest = new StringBuilder();
            for (ChapterText.Segment segment : section(section).text().segments()) {
                if (segment.end() > from && rest.length() < READ) {
                    rest.append(segment.node().getWholeText().substring(Math.max(0, from - segment.start())));
                }
            }
            return rest.toString();
        }
    }

    private static boolean isNear(MoonPoint from, MoonPoint back, String shown, boolean lastChunk) {
        if (back.chapter() == from.chapter() && back.split() == from.split()) {
            return visible(shown.substring(Math.min(from.offset(), back.offset()), Math.max(from.offset(), back.offset()))).isEmpty();
        }
        // The text after the end of a chunk is the next one's first, or that of a chapter further on: one can have no text.
        boolean next = lastChunk ? back.chapter() > from.chapter() && back.split() == 0
                : back.chapter() == from.chapter() && back.split() == from.split() + 1;
        return next && visible(shown.substring(from.offset())).isEmpty() && back.offset() == 0;
    }

    private static boolean isBlank(char c) {
        return Character.isWhitespace(c) || c == '\u00A0' || c == '\uFFFC';
    }

    /** Without blanks, pictures, characters that neither app shows, and what Moon+ draws lines and fills tables with. */
    private static String visible(String text) {
        return text.replaceAll("[\\s\u00A0\uFEFF\u200A\u200B\u00AD\uFFFC\u2500\u3000]", "");
    }
}
