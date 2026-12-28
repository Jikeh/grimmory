package org.booklore.service.moonsync;

import org.booklore.model.enums.BookFileType;
import org.booklore.service.moonsync.emulator.DeviceMoonReader;
import org.booklore.service.moonsync.emulator.DeviceMoonReader.Line;
import org.booklore.service.moonsync.emulator.MoonReader.PromptAnswer;
import org.booklore.service.moonsync.position.epub.CampaignSettings;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderSelection;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.epub.MoonRendered;
import org.booklore.service.moonsync.position.epub.Passages;
import org.booklore.service.moonsync.position.epub.SyncedBook;
import org.booklore.service.moonsync.position.epub.SyncedBooks;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonFile;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Random places in many books on a phone: {@code just api test-moon-phone-places}. Unlike {@code RandomPlacesTest} this shows whether Moon+ has the
 * text that {@link Passages} says it has. A highlight tells: Moon+ writes down its place and its text.
 *
 * <p>For each place, Moon+ opens the book at a place of Grimmory's and highlights what is at the top of that page. Then it turns some pages, highlights
 * there, and closes the book. A minute a place, in which nobody can use the phone. The highlights stay in the books, so give it copies. In a PDF, whose
 * text neither app counts, it compares the numbers of the pages.
 */
@EnabledIfEnvironmentVariable(named = RealPhone.DRIVER, matches = ".+")
class PhoneRandomPlacesTest {

    /** Any number that isn't the phone's own. */
    private static final String GRIMMORY = "1700000000000";
    /** The lines of a page, counted from 1, that a highlight starts in: lower down for when there is a picture or a heading at the top. It has four lines. */
    private static final List<Integer> LINES = List.of(3, 15, 27);
    /** On the screen (tools/moon-device/README.md, "Calibration"). */
    private static final int FIRST_LINE = 247;
    private static final int LINE_HEIGHT = 53;
    /** In characters: a page of 40 lines has about 2,100. Lines that aren't full, as at the end of a paragraph, only make it less. */
    private static final int LONGEST_FULL_LINE = 75;
    private static final int NONE = -1;
    private static final int ROOM = 400;
    private static final int MOST_PAGES = 4;
    private static final int TRIES = 50;
    /** Until Moon+ has uploaded what was just made. An upload that was still under way when the book was closed comes first. */
    private static final Duration UPLOAD = Duration.ofSeconds(60);

    private final List<String> report = new ArrayList<>();
    /** In the book. */
    private int checked;

    @TestFactory
    Stream<DynamicTest> eachPlaceIsWhereItShouldBe() throws IOException {
        RealPhone real = RealPhone.connect();
        DeviceMoonReader phone = real.reader(_ -> "");
        return RealPhone.chosenBooks().stream().map(name -> DynamicTest.dynamicTest(name, () -> {
            List<String> problems = new ArrayList<>();
            checked = 0;
            try {
                Path file = real.fileOf(name);
                start(real, phone, name);
                Random random = new Random(CampaignSettings.number("MOON_RANDOM_SEED", 1) * 31L + name.hashCode());
                for (int i = 0; i < CampaignSettings.number("MOON_PHONE_PLACES", 5); i++) {
                    problems.addAll(SyncedBooks.typeOf(file) == BookFileType.PDF ? checkPdf(real, phone, name, random) : new Ebook(real, phone, name).check(random));
                }
            } finally {
                report.add("%s: %d places checked".formatted(name, checked));
                Files.write(Files.createDirectories(Path.of("build", "reports", "moon-random")).resolve("phone.txt"), report, UTF_8);
            }
            assertThat(problems).isEmpty();
            assertThat(checked).as("places that were checked").isEqualTo(CampaignSettings.number("MOON_PHONE_PLACES", 5));
        }));
    }

    /**
     * Moon+ has to make the files of a book that was never open. The sync would take one of the files that it keeps in Moon+'s folder for such books,
     * and those are for the real ones.
     */
    private static void start(RealPhone real, DeviceMoonReader phone, String name) {
        if (real.folder().find(MoonFile.positionName(name)).isEmpty()) {
            phone.open(RealPhone.onPhone(name));
            phone.turn(1);
            phone.close();
            assertThat(real.folder().find(MoonFile.positionName(name))).as("the place that Moon+ uploads when a book is closed").isPresent();
        }
    }

    private List<String> checkPdf(RealPhone real, DeviceMoonReader phone, String name, Random random) {
        PdfPlaces pdf = PdfPlaces.read(real.fileOf(name));
        int pages = IntStream.iterate(1, i -> i + 1).filter(i -> pdf.percent(String.valueOf(i)).isEmpty()).findFirst().orElseThrow() - 1;
        int page = 1 + random.nextInt(pages);
        int turned = Math.min(1 + random.nextInt(MOST_PAGES), pages - page);
        send(real, name, String.valueOf(page - 1), pdf.percentInMoon(new GrimmoryPlace(String.valueOf(page), 0f, null)));
        openAtSentPlace(phone, name);
        if (turned > 0) {
            phone.turn(turned);
        }
        phone.close();
        MoonPosition last = position(real, name);
        String there = last.serialize();
        if (last.deviceId().equals(GRIMMORY)) {
            report.add(name + ": not checked, as Moon+ didn't upload its place");
            return List.of("not checked, as Moon+ didn't upload its place");
        }
        String wanted = MoonPlace.positionAt(String.valueOf(page + turned - 1), last.deviceId(), pdf.percentInMoon(
                new GrimmoryPlace(String.valueOf(page + turned), 0f, null))).serialize();
        checked++;
        report.add("%s: page %d sent, %d turned, Moon+ is at %s".formatted(name, page, turned, there));
        return there.equals(wanted) ? List.of() : List.of("Moon+ is at " + there + " and not " + wanted);
    }

    private static void send(RealPhone real, String name, String key, double percent) {
        real.folder().write(MoonFile.positionName(name), MoonPlace.positionAt(key, GRIMMORY, percent).serialize().getBytes(UTF_8));
    }

    private static void openAtSentPlace(DeviceMoonReader phone, String name) {
        phone.open(RealPhone.onPhone(name));
        phone.answerPrompt(PromptAnswer.OK);
    }

    private static MoonPosition position(RealPhone real, String name) {
        return MoonPosition.parse(new String(real.folder().read(MoonFile.positionName(name)).orElseThrow(), UTF_8));
    }

    private static List<MoonAnnotationRecord> highlights(RealPhone real, String name) {
        return real.folder().read(MoonFile.notesName(name)).map(content -> MoonAnnotationFile.parse(content).highlights()).orElse(List.of());
    }

    private final class Ebook {

        private final RealPhone real;
        private final DeviceMoonReader phone;
        private final String name;
        private final SyncedBook book;
        private final Passages passages;
        private final MoonCfiConverter converter;
        private final MoonHighlightFinder finder;
        private final List<String> problems = new ArrayList<>();

        private Ebook(RealPhone real, DeviceMoonReader phone, String name) {
            this.real = real;
            this.phone = phone;
            this.name = name;
            this.book = SyncedBooks.read(real.fileOf(name));
            this.passages = Passages.of(real.fileOf(name));
            this.converter = new MoonCfiConverter(book, MoonRenderMode.DEFAULT);
            this.finder = new MoonHighlightFinder(converter);
        }

        private List<String> check(Random random) {
            // Moon+ doesn't show all that is in the files.
            String cfi = Stream.generate(() -> passages.randomCfi(ROOM, random)).limit(TRIES).flatMap(Optional::stream).filter(passages::isStartInMoon).findFirst().orElse(null);
            if (cfi == null) {
                notChecked("no text");
                return problems;
            }
            MoonPoint sent = converter.startInMoon(cfi, MoonCfiConverter.NO_CHAPTER).orElse(null);
            if (sent == null) {
                expect(false, true, cfi + " has no place in Moon+");
                return problems;
            }
            Map<String, Long> before = highlights(real, name).stream().collect(Collectors.toMap(PhoneRandomPlacesTest::key, MoonAnnotationRecord::time, Math::max));
            send(real, name, MoonPlace.keyOf(sent), converter.fraction(cfi).orElseThrow() * 100);
            openAtSentPlace(phone, name);
            int first = highlight();
            phone.turn(1 + random.nextInt(MOST_PAGES));
            int second = highlight();
            phone.close();

            int expected = (first == NONE ? 0 : 1) + (second == NONE ? 0 : 1);
            List<MoonAnnotationRecord> made = newHighlights(before.keySet());
            for (Instant until = Instant.now().plus(UPLOAD); made.size() < expected && Instant.now().isBefore(until); made = newHighlights(before.keySet())) {
                sleep();
            }
            report.add("%s: %s \"%s\" sent as %s%s".formatted(name, cfi, passages.inReader(cfi), MoonPlace.keyOf(sent), sent.exact() ? "" : ", uncertain"));
            expect(passages.distance(cfi, sent.chapter(), sent.split(), sent.offset(), 0).isPresent(), sent.exact(), "at the place sent is \"%s\"".formatted(
                    passages.onPhone(sent.chapter(), sent.split(), sent.offset())));
            made.forEach(this::checkHighlight);
            MoonPosition.Epub last = (MoonPosition.Epub) position(real, name);
            boolean isMoons = !last.deviceId().equals(GRIMMORY);
            if (isMoons) {
                checkPosition(last);
            }
            // With one missing, nobody knows which page the other is on.
            if (!isMoons || first == NONE || second == NONE || made.size() != 2) {
                notChecked("Moon+ uploaded " + made.size() + " new highlights and " + (isMoons ? "its place" : "no place"));
                return problems;
            }
            expect(isInLine(first, sent.chapter(), sent.split(), sent.offset(), made.getFirst(), shown(sent.chapter(), sent.split())), sent.exact(), "the page that opens has in line " + first + " " + describe(made.getFirst()));
            expect(isInLine(second, last.chapter(), last.split(), last.offset(), made.getLast(), shown(last.chapter(), last.split())), true, "the last page has in line " + second + " " + describe(made.getLast()));
            checked++;
            return problems;
        }

        private String shown(int chapter, int split) {
            return passages.chapter(chapter).orElseThrow().rendered(split).text();
        }

        /** By the time they were made. */
        private List<MoonAnnotationRecord> newHighlights(Set<String> before) {
            return highlights(real, name).stream().filter(each -> !before.contains(key(each))).sorted(Comparator.comparingLong(MoonAnnotationRecord::time)).toList();
        }

        private void notChecked(String why) {
            report.add("   not checked: " + why);
            problems.add("not checked: " + why);
        }

        /** @return the line in which there was text, or {@link #NONE} */
        private int highlight() {
            for (int line : LINES) {
                int y = FIRST_LINE + (line - 1) * LINE_HEIGHT;
                try {
                    phone.highlightBetween(new Line(300, y, 800, y + 3 * LINE_HEIGHT));
                    return line;
                } catch (RuntimeException e) {
                    report.add("   nothing to highlight in line " + line + ": " + e.getMessage());
                }
            }
            return NONE;
        }

        /** Whether Moon+ has the text at its place that the library says it has, and Grimmory gets the same passage. */
        private void checkHighlight(MoonAnnotationRecord highlight) {
            MoonRendered text = passages.chapter(highlight.chapter()).orElseThrow().rendered(highlight.split());
            int end = (int) highlight.offset() + highlight.length();
            boolean certain = text.inexactReason().isEmpty() || end <= text.exactLength();
            String here = end > text.text().length() ? "nothing" : text.text().substring((int) highlight.offset(), end);
            expect(here.equals(highlight.highlightedText()), certain, "Moon+ has " + describe(highlight) + ", and the library \"" + shorten(here) + "\"");
            ReaderSelection found = finder.find(highlight).place();
            if (found == null) {
                boolean overTwo = passages.goesOverTwoFiles(highlight.chapter(), highlight.split(), (int) highlight.offset(), end - 1);
                expect(overTwo, certain, "in Grimmory it is nowhere" + (overTwo ? ", as it goes over two files" : ""));
                return;
            }
            // Without what only Moon+ shows or only the file has, and not whether the finder is certain: it isn't when it is at another text.
            expect(passages.isSamePassage(found.cfi(), highlight), certain && passages.isCertain(found.cfi(), highlight.chapter(), highlight.split(), highlight.offset(),
                    highlight.length()), "in Grimmory it is " + found.cfi());
        }

        /** Whether Grimmory opens at the passage of the place that Moon+ gives. */
        private void checkPosition(MoonPosition.Epub last) {
            ReaderPosition place = converter.toCfi(last.chapter(), last.split(), (int) last.offset()).orElseThrow();
            report.add("   Moon+ says %s%%, Grimmory %.1f%%".formatted(last.percentText(), converter.fraction(place.cfi()).orElse(Double.NaN) * 100));
            expect(passages.distance(place.cfi(), last.chapter(), last.split(), last.offset(), 0).isPresent(), place.exact(),
                    "%s is \"%s\", in Grimmory %s \"%s\"".formatted(last.serialize(), passages.onPhone(last.chapter(), last.split(), last.offset()), place.cfi(),
                            passages.inReader(place.cfi())));
        }

        private void expect(boolean right, boolean certain, String what) {
            String line = (right ? "right" : certain ? "WRONG" : "off, but uncertain") + ": " + what;
            report.add("   " + line);
            if (!right && certain) {
                problems.add(line);
            }
        }
    }

    /**
     * Whether a highlight can start in a line of the page that has a place in its first line. That line can start before the place. The lines were counted on
     * one book's page, and are one further down in others. A paragraph ends its line in Moon+'s text {@code shown}. A page has 40 lines, so that doesn't let one
     * pass that is a page off.
     */
    private static boolean isInLine(int line, int chapter, int split, long offset, MoonAnnotationRecord highlight, String shown) {
        int end = (int) offset;
        for (int i = 0; i <= line; i++) {
            int lineBreak = shown.indexOf('\n', end);
            end = lineBreak < 0 || lineBreak >= end + LONGEST_FULL_LINE ? end + LONGEST_FULL_LINE : lineBreak + 1;
        }
        return highlight.chapter() == chapter && highlight.split() == split && highlight.offset() > offset - LONGEST_FULL_LINE && highlight.offset() < end;
    }

    private static void sleep() {
        try {
            Thread.sleep(Duration.ofSeconds(2));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String key(MoonAnnotationRecord highlight) {
        return MoonPlace.keyOf(new MoonPoint(highlight.chapter(), highlight.split(), (int) highlight.offset(), true));
    }

    private static String describe(MoonAnnotationRecord highlight) {
        return key(highlight) + "+" + highlight.length() + " \"" + shorten(highlight.highlightedText()) + "\"";
    }

    private static String shorten(String text) {
        String line = text.replace("\n", "\\n");
        return line.length() <= 100 ? line : line.substring(0, 60) + "..." + line.substring(line.length() - 37);
    }
}
