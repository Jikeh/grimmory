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
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 *
 * <p>With {@code MOON_PHONE_CFI} it goes there instead: to where a rule of Moon+'s counts that random places hardly meet.
 *
 * <p>It can be stopped at any time. What was found is in the report at once, and the next run goes on with the places that aren't in there yet.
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

    /** At the start of a line of the report about a whole place. */
    private static final String PLACE = "== ";
    /** Which one of the places it drew, as more than one can be drawn until one is checked. */
    private static final String DRAW = ", draw ";
    private static final String CHECKED = ": checked";
    private static final String WRONG = ": WRONG";
    /** Such as a page on which nothing can be highlighted. The next run draws another place. */
    private static final String NOT_CHECKED = ": not checked";
    /** At the start of a line about something that was found at a place. */
    private static final String FOUND = "   ";
    private static final String IS_WRONG = "WRONG";
    private static final Pattern RESULT = Pattern.compile(FOUND + "(right|" + IS_WRONG + "|off)( by -?\\d+)?(?:, (?:though|but) uncertain \\((.+?)\\))?: .*");
    /** In characters: how far a passage is looked for, to say how far off a place is. */
    private static final int AROUND = 3000;

    private final Path reportFile = Path.of("build", "reports", "moon-random", "phone.txt");

    @TestFactory
    Stream<DynamicTest> eachPlaceIsWhereItShouldBe() throws IOException {
        RealPhone real = RealPhone.connect();
        DeviceMoonReader phone = real.reader(_ -> "");
        return RealPhone.chosenBooks().stream().map(name -> DynamicTest.dynamicTest(name, () -> {
            List<String> problems = new ArrayList<>();
            int places = named().isPresent() ? 1 : CampaignSettings.number("MOON_PHONE_PLACES", 5);
            for (int i = 1; i <= places; i++) {
                String place = PLACE + name + (named().isPresent() ? ", at " + named().get() : ", seed %d, place %d".formatted(CampaignSettings.number("MOON_RANDOM_SEED", 1), i));
                if (!reported().contains(place + CHECKED)) {
                    problems.addAll(check(real, phone, name, place));
                }
            }
            report(summary(reported()));
            assertThat(problems).isEmpty();
        }));
    }

    /** In {@code MOON_PHONE_CFI}. */
    private static Optional<String> named() {
        return Optional.ofNullable(System.getenv("MOON_PHONE_CFI")).filter(cfi -> !cfi.isBlank());
    }

    /**
     * Draws another place than a run that was stopped there: the highlights of that one can be in the book already. But one that was wrong is the same again, if
     * {@code MOON_PHONE_AGAIN} is 1, until it is right.
     */
    private List<String> check(RealPhone real, DeviceMoonReader phone, String name, String place) {
        OptionalInt wrong = wrongDraw(reported(), place);
        if (wrong.isPresent() && CampaignSettings.number("MOON_PHONE_AGAIN", 0) == 0) {
            return List.of(place + WRONG + " in an earlier run");
        }
        int draw = wrong.orElse(1 + reported().stream().filter(line -> line.startsWith(place + DRAW)).mapToInt(PhoneRandomPlacesTest::drawOf).max().orElse(0));
        report(place + DRAW + draw);
        Random random = new Random((place + DRAW + draw).hashCode());
        // What is found wrong stays so, whatever fails after it.
        List<String> problems = new ArrayList<>();
        try {
            start(real, phone, name);
            if (SyncedBooks.typeOf(real.fileOf(name)) == BookFileType.PDF) {
                problems.addAll(checkPdf(real, phone, name, random));
            } else {
                new Ebook(real, phone, name, problems).check(random);
            }
        } catch (RuntimeException | AssertionError e) {
            problems.addAll(notChecked(e.toString()));
            phone.forceStop();
        }
        report(place + (problems.isEmpty() ? CHECKED : problems.stream().anyMatch(problem -> problem.startsWith(IS_WRONG)) ? WRONG : NOT_CHECKED));
        return problems;
    }

    private static int drawOf(String line) {
        return Integer.parseInt(line.substring(line.lastIndexOf(DRAW) + DRAW.length()));
    }

    /** What {@link #RESULT} reads, after {@link #FOUND}. */
    static String result(boolean right, @Nullable String whyUncertain, OptionalInt off, String what) {
        String distance = off.isPresent() ? " by " + off.getAsInt() : "";
        return (right ? "right" + (whyUncertain == null ? "" : ", though uncertain (" + whyUncertain + ")")
                : whyUncertain == null ? IS_WRONG + distance : "off" + distance + ", but uncertain (" + whyUncertain + ")") + ": " + what;
    }

    /** The draw of a place that was found wrong, also when the run was stopped right after that, and wasn't right since. */
    static OptionalInt wrongDraw(List<String> report, String place) {
        OptionalInt wrong = OptionalInt.empty();
        OptionalInt draw = OptionalInt.empty();
        for (String line : report) {
            if (line.startsWith(place + DRAW)) {
                draw = OptionalInt.of(drawOf(line));
            } else if (line.startsWith(PLACE)) {
                wrong = line.equals(place + CHECKED) && wrong.equals(draw) ? OptionalInt.empty() : wrong;
                draw = OptionalInt.empty();
            } else if (line.startsWith(FOUND + IS_WRONG) && draw.isPresent()) {
                wrong = draw;
            }
        }
        return wrong;
    }

    /** All runs' so far. */
    private List<String> reported() {
        try {
            return Files.exists(reportFile) ? Files.readAllLines(reportFile, UTF_8) : List.of();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void report(String text) {
        try {
            Files.createDirectories(reportFile.getParent());
            Files.writeString(reportFile, text + "\n", UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private List<String> notChecked(String why) {
        report(FOUND + "not checked: " + why);
        return List.of("not checked: " + why);
    }

    /** How many places, and what became of what was compared there: how much of it was uncertain, why, and how far off. */
    static String summary(List<String> report) {
        Map<String, Integer> counts = new TreeMap<>();
        report.stream().map(RESULT::matcher).filter(Matcher::matches).forEach(line -> counts.merge(line.group(1) + (line.group(2) == null ? "" : line.group(2))
                + (line.group(3) == null ? "" : ", uncertain: " + line.group(3)), 1, Integer::sum));
        long wrong = report.stream().filter(line -> line.startsWith(PLACE) && line.contains(DRAW)).map(line -> line.substring(0, line.lastIndexOf(DRAW))).distinct()
                .filter(place -> wrongDraw(report, place).isPresent()).count();
        return "So far: %d places checked, %d wrong, and %d times one that couldn't be checked. Compared there: %s".formatted(
                report.stream().filter(line -> line.startsWith(PLACE) && line.endsWith(CHECKED)).count(), wrong,
                report.stream().filter(line -> line.startsWith(PLACE) && line.endsWith(NOT_CHECKED)).count(), counts);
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
            return notChecked("Moon+ didn't upload its place");
        }
        String wanted = MoonPlace.positionAt(String.valueOf(page + turned - 1), last.deviceId(), pdf.percentInMoon(
                new GrimmoryPlace(String.valueOf(page + turned), 0f, null))).serialize();
        String line = result(there.equals(wanted), null, OptionalInt.empty(), "page %d sent, %d turned, Moon+ is at %s, wanted %s".formatted(page, turned, there, wanted));
        report(FOUND + line);
        return there.equals(wanted) ? List.of() : List.of(line);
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
        private final List<String> problems;

        /** @param problems where to put them */
        private Ebook(RealPhone real, DeviceMoonReader phone, String name, List<String> problems) {
            this.problems = problems;
            this.real = real;
            this.phone = phone;
            this.name = name;
            this.book = SyncedBooks.read(real.fileOf(name));
            this.passages = Passages.of(real.fileOf(name));
            this.converter = new MoonCfiConverter(book, MoonRenderMode.DEFAULT);
            this.finder = new MoonHighlightFinder(converter);
        }

        private void check(Random random) {
            // Moon+ doesn't show all that is in the files.
            String cfi = named().or(() -> Stream.generate(() -> passages.randomCfi(ROOM, random)).limit(TRIES).flatMap(Optional::stream)
                    .filter(passages::isStartInMoon).findFirst()).orElse(null);
            if (cfi == null) {
                problems.addAll(notChecked("no text"));
                return;
            }
            MoonPoint sent = converter.startInMoon(cfi, MoonCfiConverter.NO_CHAPTER).orElse(null);
            if (sent == null) {
                expect(false, null, OptionalInt.empty(), cfi + " has no place in Moon+");
                return;
            }
            Set<String> before = highlights(real, name).stream().map(PhoneRandomPlacesTest::made).collect(Collectors.toSet());
            send(real, name, MoonPlace.keyOf(sent), converter.fraction(cfi).orElseThrow() * 100);
            openAtSentPlace(phone, name);
            int first = highlight();
            phone.turn(1 + random.nextInt(MOST_PAGES));
            int second = highlight();
            phone.close();

            int expected = (first == NONE ? 0 : 1) + (second == NONE ? 0 : 1);
            List<MoonAnnotationRecord> made = newHighlights(before);
            for (Instant until = Instant.now().plus(UPLOAD); made.size() < expected && Instant.now().isBefore(until); made = newHighlights(before)) {
                sleep();
            }
            report("%s: %s \"%s\" sent as %s%s".formatted(name, cfi, passages.inReader(cfi), MoonPlace.keyOf(sent), sent.exact() ? "" : ", uncertain"));
            String whySent = sent.exact() ? null : whyUncertain(sent.chapter(), sent.split());
            expect(distance(cfi, sent.chapter(), sent.split(), (int) sent.offset()), whySent, "at the place sent is \"%s\"".formatted(
                    passages.onPhone(sent.chapter(), sent.split(), sent.offset())));
            made.forEach(this::checkHighlight);
            MoonPosition.Epub last = (MoonPosition.Epub) position(real, name);
            boolean isMoons = !last.deviceId().equals(GRIMMORY);
            if (isMoons) {
                checkPosition(last);
            }
            // With one missing, nobody knows which page the other is on.
            if (!isMoons || first == NONE || second == NONE || made.size() != 2) {
                problems.addAll(notChecked("Moon+ uploaded " + made.size() + " new highlights and " + (isMoons ? "its place" : "no place")));
                return;
            }
            expect(isInLine(first, sent.chapter(), sent.split(), sent.offset(), made.getFirst(), shown(sent.chapter(), sent.split())), whySent, OptionalInt.empty(),
                    "the page that opens has in line " + first + " " + describe(made.getFirst()));
            // The lines are counted in the library's text.
            String whyLast = isKnown(last.chapter(), last.split()) && last.offset() >= passages.chapter(last.chapter()).orElseThrow().rendered(last.split()).exactLength()
                    ? whyUncertain(last.chapter(), last.split()) : null;
            expect(isKnown(last.chapter(), last.split()) && isInLine(second, last.chapter(), last.split(), last.offset(), made.getLast(), shown(last.chapter(), last.split())), whyLast, OptionalInt.empty(),
                    "the last page has in line " + second + " " + describe(made.getLast()));
        }

        /** 0 also where only text is in between that Moon+ hides, which the reader has in its files. */
        private OptionalInt distance(String cfi, int chapter, int split, int offset) {
            if (passages.isAtOtherPicture(cfi, chapter, split, offset)) {
                return OptionalInt.empty();
            }
            if (passages.namesPicture(cfi)) {
                return OptionalInt.of(0); // there can be no text around it
            }
            OptionalInt distance = passages.distance(cfi, chapter, split, offset, AROUND);
            return !distance.equals(OptionalInt.of(0)) && passages.isSameWithoutHidden(cfi, chapter, split, offset) ? OptionalInt.of(0) : distance;
        }

        /** Whether the library has a part of a chapter that Moon+ gives a place in. */
        private boolean isKnown(int chapter, int split) {
            return passages.chapter(chapter).filter(text -> split < text.chunkCount()).isPresent();
        }

        private String whyUncertain(int chapter, int split) {
            return passages.chapter(chapter).orElseThrow().rendered(split).inexactReason().orElse("the reader's text of the file");
        }

        private String shown(int chapter, int split) {
            return passages.chapter(chapter).orElseThrow().rendered(split).text();
        }

        /** By the time they were made. */
        private List<MoonAnnotationRecord> newHighlights(Set<String> before) {
            return highlights(real, name).stream().filter(each -> !before.contains(made(each))).sorted(Comparator.comparingLong(MoonAnnotationRecord::time)).toList();
        }

        /** @return the line in which there was text, or {@link #NONE} */
        private int highlight() {
            for (int line : LINES) {
                int y = FIRST_LINE + (line - 1) * LINE_HEIGHT;
                try {
                    phone.highlightBetween(new Line(300, y, 800, y + 3 * LINE_HEIGHT));
                    return line;
                } catch (RuntimeException e) {
                    report(FOUND + "nothing to highlight in line " + line + ": " + e.getMessage());
                }
            }
            return NONE;
        }

        /** Whether Moon+ has the text at its place that the library says it has, and Grimmory gets the same passage. */
        private void checkHighlight(MoonAnnotationRecord highlight) {
            if (highlight.offset() < 0 || highlight.length() == 0) {
                report(FOUND + "nothing to compare: Moon+ made an empty highlight at " + highlight.chapter() + "@" + highlight.split() + "#" + highlight.offset());
                return;
            }
            if (!isKnown(highlight.chapter(), highlight.split())) {
                expect(false, null, OptionalInt.empty(), "Moon+ has " + describe(highlight) + ", and the library has no such part of a chapter");
                return;
            }
            MoonRendered text = passages.chapter(highlight.chapter()).orElseThrow().rendered(highlight.split());
            int end = (int) highlight.offset() + highlight.length();
            boolean certain = text.inexactReason().isEmpty() || end <= text.exactLength();
            String why = certain ? null : whyUncertain(highlight.chapter(), highlight.split());
            String here = end > text.text().length() ? "nothing" : text.text().substring((int) highlight.offset(), end);
            expect(here.equals(highlight.highlightedText()) ? OptionalInt.of(0) : nearest(highlight, text.text()), why, "Moon+ has " + describe(highlight) + ", and the library \"" + shorten(here) + "\"");
            ReaderSelection found = finder.find(highlight).place();
            if (found == null && end <= passages.titleEnd(highlight.chapter(), highlight.split())) {
                report(FOUND + "the highlight is in the title from the table of contents, which no file has");
                return;
            }
            if (found == null) {
                boolean overTwo = passages.goesOverTwoFiles(highlight.chapter(), highlight.split(), (int) highlight.offset(), end - 1);
                expect(overTwo, why, OptionalInt.empty(), "in Grimmory it is nowhere" + (overTwo ? ", as it goes over two files" : ""));
                return;
            }
            // Without what only Moon+ shows or only the file has, and not whether the finder is certain: it isn't when it is at another text.
            boolean isFileCertain = passages.isCertain(found.cfi(), highlight.chapter(), highlight.split(), 0, 0);
            boolean isSame = passages.isSamePassage(found.cfi(), highlight) || why != null && passages.covers(found.cfi(), highlight.highlightedText());
            expect(isSame, isFileCertain ? why : "the reader's text of the file", OptionalInt.empty(), "in Grimmory it is " + found.cfi());
        }

        /** How far from its place the library has the text of a highlight. */
        private static OptionalInt nearest(MoonAnnotationRecord highlight, String shown) {
            int offset = (int) highlight.offset();
            return IntStream.of(shown.indexOf(highlight.highlightedText(), offset), shown.lastIndexOf(highlight.highlightedText(), offset)).filter(i -> i >= 0)
                    .map(i -> i - offset).boxed().min(Comparator.comparingInt(Math::abs)).map(OptionalInt::of).orElse(OptionalInt.empty());
        }

        /** Whether Grimmory opens at the passage of the place that Moon+ gives. */
        private void checkPosition(MoonPosition.Epub last) {
            if (isKnown(last.chapter(), last.split()) && last.offset() < passages.titleEnd(last.chapter(), last.split())) {
                report(FOUND + last.serialize() + " is the title from the table of contents, which Moon+ shows for a chapter without a text");
                return;
            }
            ReaderPosition place = converter.toCfi(last.chapter(), last.split(), (int) last.offset()).orElse(null);
            if (place == null || !isKnown(last.chapter(), last.split())) {
                expect(false, null, OptionalInt.empty(), last.serialize() + " has no place in Grimmory");
                return;
            }
            report(FOUND + "Moon+ says %s%%, Grimmory %.1f%%".formatted(last.percentText(), converter.fraction(place.cfi()).orElse(Double.NaN) * 100));
            boolean isShown = passages.isShownStart(place.cfi(), last.chapter(), last.split(), (int) last.offset());
            expect(isShown ? distance(place.cfi(), last.chapter(), last.split(), (int) last.offset()) : OptionalInt.empty(), place.exact() ? null : whyUncertain(last.chapter(), last.split()),
                    "%s is \"%s\", in Grimmory %s \"%s\"".formatted(last.serialize(), passages.onPhone(last.chapter(), last.split(), last.offset()), place.cfi(),
                            passages.inReader(place.cfi())));
        }

        /** @param off by how many characters, 0 when it is right, empty when the text is nowhere near */
        private void expect(OptionalInt off, @Nullable String whyUncertain, String what) {
            expect(off.equals(OptionalInt.of(0)), whyUncertain, off, what);
        }

        /** @param whyUncertain null when the library is certain */
        private void expect(boolean right, @Nullable String whyUncertain, OptionalInt off, String what) {
            String line = result(right, whyUncertain, off, what);
            report(FOUND + line);
            if (!right && whyUncertain == null) {
                problems.add(line);
            }
        }
    }

    /**
     * Whether a highlight can start in a line of the page that has a place in its first line. That line can start before the place. The lines were counted on
     * one book's page, and are one further down in others. A page has 40 lines, so that doesn't let one pass that is a page off. Except to the front, for a
     * highlight in a low line: that is there because of a picture, or of nothing, above it.
     */
    private static boolean isInLine(int line, int chapter, int split, long offset, MoonAnnotationRecord highlight, String shown) {
        return highlight.chapter() == chapter && highlight.split() == split && highlight.offset() > offset - LONGEST_FULL_LINE
                && highlight.offset() < endOfLine(line, (int) offset, shown);
    }

    /** Where a line of the page ends at the latest: in small print, as that of footnotes, there are up to a quarter more down to there. A paragraph ends its line in Moon+'s text {@code shown}, and an empty line has next to no height. */
    static int endOfLine(int line, int offset, String shown) {
        int end = offset;
        for (int i = 0; i < line + line / 4 + 2; i++) {
            int lineBreak = shown.indexOf('\n', end);
            end = lineBreak < 0 || lineBreak >= end + LONGEST_FULL_LINE ? end + LONGEST_FULL_LINE : lineBreak + 1;
            while (end < shown.length() && shown.charAt(end) == '\n') {
                end++;
            }
        }
        return end;
    }

    private static void sleep() {
        try {
            Thread.sleep(Duration.ofSeconds(2));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** One made again at the same place is a new one. */
    private static String made(MoonAnnotationRecord highlight) {
        return key(highlight) + " " + highlight.time();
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
