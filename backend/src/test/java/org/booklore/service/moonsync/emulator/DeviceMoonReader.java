package org.booklore.service.moonsync.emulator;

import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Moon+ itself, on a real phone: each action is a command of {@code tools/moon-device}, and what Moon+ uploaded is read from its
 * own folder on Google Drive. It only opens the driver's test books.
 *
 * <p>Unlike the emulator it can't go to an exact place. It turns whole pages, so look in the folder for where it is.
 */
public final class DeviceMoonReader implements MoonReader {

    /** Two points on a calibrated page between which a passage is selected. {@code tools/moon-device/README.md} says how to measure them. */
    public record Line(int x1, int y1, int x2, int y2) {
    }

    /** The first page of a chapter, where two passages can be highlighted. */
    public record KnownPage(MoonPassage first, MoonPassage second) {

        public MoonPage page() {
            return MoonPage.of(first.chapter(), 0, 0, 0);
        }
    }

    /** On page 1 of Chapter 2 of "TEST - Pride Prejudice.epub", which has to be open there. */
    public static final MoonPassage LIZZY = new MoonPassage(2, 0, 396, "I hope Mr. Bingley will like it, Lizzy.");
    /** On the same page. */
    public static final MoonPassage FORTNIGHT = new MoonPassage(2, 0, 1346, "To-morrow fortnight.");

    private static final MoonPassage FIVE_AND_SEVEN = new MoonPassage(12, 0, 361, "Five and Seven said nothing, but looked at Two.");
    private static final MoonPassage PROCESSION = new MoonPassage(12, 0, 1474, "When the procession came opposite to Alice");

    private static final MoonPassage TIRED = new MoonPassage(1, 0, 24, "Alice was beginning to get very tired");
    private static final MoonPassage CONSIDERING = new MoonPassage(1, 0, 326, "So she was considering in her own mind");

    public static final KnownPage PRIDE_PAGE = new KnownPage(LIZZY, FORTNIGHT);
    /** In "TEST - Alices Adventures in Wonderland AZW.azw". */
    public static final KnownPage ALICE_AZW_PAGE = new KnownPage(FIVE_AND_SEVEN, PROCESSION);
    /** In "TEST - Alices Adventures in Wonderland MOBI.mobi". */
    public static final KnownPage ALICE_MOBI_PAGE = new KnownPage(TIRED, CONSIDERING);

    private static final int FIRST_COLOR = 2;
    private static final int SECOND_COLOR = 3;
    private static final Map<MoonPassage, Line> CALIBRATED = Map.of(LIZZY, new Line(110, 618, 687, 618), FORTNIGHT, new Line(110, 1624, 450, 1624),
            FIVE_AND_SEVEN, new Line(130, 707, 909, 707), PROCESSION, new Line(130, 1738, 821, 1738),
            TIRED, new Line(130, 276, 683, 276), CONSIDERING, new Line(111, 541, 748, 541));

    /**
     * In characters: about what a page has with the phone's display settings (Ulysses XII: page 13 starts at 24,956, page
     * 18 at 35,533).
     */
    private static final int PAGE = 2000;
    /** In pages of a PDF before its first chapter. */
    private static final int LONGEST_FRONT_MATTER = 20;
    /** Mostly it takes a few seconds, but not always. */
    private static final Duration UPLOAD = Duration.ofSeconds(25);
    private static final Duration BETWEEN_LOOKS = Duration.ofSeconds(2);

    private final MoonDriver driver;
    private final MoonStore folder;
    private final Set<String> testBooks;
    private final IntFunction<String> chapterTitles;
    private final Map<MoonPassage, Line> lines;
    private final Duration uploadWait;

    private @Nullable MoonBook book;
    private boolean notesChanged;
    /** The last one of Moon+'s five that each passage was given. */
    private final Map<MoonPassage, Integer> colors = new HashMap<>();

    /**
     * @param testBooks     file names, as in the driver's {@code test_books.txt}
     * @param chapterTitles what Moon+'s chapter list calls a chapter; of a PDF, the chapter that starts on a page, or null when none does
     * @param lines         where the passages are that can be highlighted
     */
    DeviceMoonReader(MoonDriver driver, MoonStore folder, Set<String> testBooks, IntFunction<String> chapterTitles, Map<MoonPassage, Line> lines,
                     Duration uploadWait) {
        this.driver = driver;
        this.folder = folder;
        this.testBooks = testBooks;
        this.chapterTitles = chapterTitles;
        this.lines = lines;
        this.uploadWait = uploadWait;
    }

    /** The phone behind {@code moon_device.py serve-for}. */
    public static DeviceMoonReader at(URI driver, String token, MoonStore folder, Set<String> testBooks, IntFunction<String> chapterTitles) {
        return new DeviceMoonReader(MoonDriver.at(driver, token), folder, testBooks, chapterTitles, CALIBRATED, UPLOAD);
    }

    @Override
    public void open(MoonBook newBook) {
        if (!testBooks.contains(newBook.fileName())) {
            throw new IllegalArgumentException(newBook.fileName() + " is not one of the driver's test books");
        }
        run("open", newBook.fileName());
        book = newBook;
    }

    @Override
    public void close() {
        MoonBook open = requireBook();
        awaitUpload(open, () -> run("close"));
        book = null;
    }

    @Override
    public void forceStop() {
        run("force-stop");
        book = null;
        notesChanged = false;
    }

    @Override
    public void pause() {
        MoonBook open = requireBook();
        awaitUpload(open, () -> run("pause", open.fileName()));
    }

    @Override
    public void resume() {
        run("resume", requireBook().fileName());
    }

    @Override
    public void readTo(MoonPage page) {
        if (requireBook().isPdf()) {
            readToPage((int) page.offset());
            return;
        }
        if (page.split() != 0) {
            throw new UnsupportedOperationException("Too many pages to turn to a later part of a chapter");
        }
        run("read-to", requireBook().fileName(), chapterTitles.apply(page.chapter()), String.valueOf(Math.round((double) page.offset() / PAGE)));
    }

    /** From the start of its chapter, or, before the first chapter, back from that. */
    private void readToPage(int page) {
        String name = requireBook().fileName();
        OptionalInt before = IntStream.iterate(page, from -> from >= 0, from -> from - 1).filter(from -> chapterTitles.apply(from) != null).findFirst();
        if (before.isPresent()) {
            run("read-to", name, chapterTitles.apply(before.getAsInt()), String.valueOf(page - before.getAsInt()), String.valueOf(before.getAsInt() + 1));
            return;
        }
        int after = IntStream.range(page, page + LONGEST_FRONT_MATTER).filter(from -> chapterTitles.apply(from) != null).findFirst()
                .orElseThrow(() -> new UnsupportedOperationException("No chapter near page " + page + " to turn to it from"));
        run("read-to", name, chapterTitles.apply(after), "0", String.valueOf(after + 1));
        run("turn", name, String.valueOf(after - page), "prev");
    }

    @Override
    public void turn(TurnDirection direction, MoonPage page) {
        run("turn", requireBook().fileName(), "1", direction.name().toLowerCase(Locale.ROOT));
    }

    @Override
    public void addHighlight(MoonPassage passage, String note) {
        Line line = lineOf(passage);
        run("add-highlight", requireBook().fileName(), text(line.x1()), text(line.y1()), text(line.x2()), text(line.y2()), note);
        notesChanged = true;
    }

    /** Highlights whatever text is between two points. Only the {@code .an} says what that was. */
    public void highlightBetween(Line line) {
        run("add-highlight", requireBook().fileName(), text(line.x1()), text(line.y1()), text(line.x2()), text(line.y2()));
        notesChanged = true;
    }

    /** Turns pages, wherever that leads. */
    public void turn(int pages) {
        run("turn", requireBook().fileName(), text(pages), "next");
    }

    @Override
    public void editNote(MoonPassage passage, String note) {
        Line line = lineOf(passage);
        run("edit-note", requireBook().fileName(), text(middle(line)), text(line.y1()), note);
        notesChanged = true;
    }

    @Override
    public void changeColor(MoonPassage passage) {
        Line line = lineOf(passage);
        // Moon+ uploads nothing when the highlight has the colour already.
        int preset = colors.merge(passage, FIRST_COLOR, (last, _) -> last == FIRST_COLOR ? SECOND_COLOR : FIRST_COLOR);
        run("change-color", requireBook().fileName(), text(middle(line)), text(line.y1()), text(preset));
        notesChanged = true;
    }

    @Override
    public void deleteHighlight(MoonPassage passage, DeleteWay way) {
        Line line = lineOf(passage);
        run("delete-highlight", requireBook().fileName(), text(middle(line)), text(line.y1()), way == DeleteWay.TRASH_BIN ? "trash" : "note-popup");
        notesChanged = true;
    }

    @Override
    public void addBookmark(String name) {
        run("add-bookmark", requireBook().fileName(), name);
        notesChanged = true;
    }

    @Override
    public void editBookmark(String name, String newName) {
        throw new UnsupportedOperationException("The driver has no command for it");
    }

    @Override
    public void deleteListed(String text) {
        run("delete-listed", requireBook().fileName(), text);
        notesChanged = true;
    }

    @Override
    public void syncUp() {
        MoonBook open = requireBook();
        awaitUpload(open, () -> run("sync-up", open.fileName()));
    }

    @Override
    public void syncDown(SyncDownMode mode) {
        MoonBook open = requireBook();
        if (mode == SyncDownMode.FORCED) {
            run("sync-down", open.fileName(), "forced");
        } else {
            close();
            open(open);
        }
    }

    /** Waits a while before it says no: the question comes once Moon+ has downloaded the position. */
    @Override
    public boolean isPromptShown() {
        return run("prompt", requireBook().fileName()).hasNonNull("prompt");
    }

    @Override
    public void answerPrompt(PromptAnswer answer) {
        run("answer-prompt", requireBook().fileName(), answer.name().toLowerCase(Locale.ROOT));
    }

    /**
     * Moon+ uploads in the background. It doesn't upload a place again within 5 minutes, so nothing may come; then this waits
     * in vain.
     */
    private void awaitUpload(MoonBook open, Runnable action) {
        String notes = MoonFile.notesName(open.fileName());
        List<String> expected = Stream.concat(Stream.of(MoonFile.positionName(open.fileName())), notesChanged ? Stream.of(notes) : Stream.empty()).toList();
        List<Optional<MoonFile>> before = expected.stream().map(folder::find).toList();
        action.run();
        notesChanged = false;
        Instant until = Instant.now().plus(uploadWait);
        for (int i = 0; i < expected.size(); i++) {
            while (folder.find(expected.get(i)).equals(before.get(i)) && Instant.now().isBefore(until)) {
                sleep(uploadWait.compareTo(BETWEEN_LOOKS) < 0 ? uploadWait : BETWEEN_LOOKS);
            }
        }
    }

    private static void sleep(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private JsonNode run(String command, String... arguments) {
        JsonNode result = driver.run(command, List.of(arguments));
        if (!result.path("ok").asBoolean(false)) {
            throw new MoonDriver.DriverException(command + " failed: " + result.path("error").asString("no reason given")
                    + " (screen: " + result.path("failure_capture").asString("not captured") + ")");
        }
        return result;
    }

    private Line lineOf(MoonPassage passage) {
        Line line = lines.get(passage);
        if (line == null) {
            throw new IllegalArgumentException("Nobody measured where \"" + passage.text() + "\" is on the phone's screen");
        }
        return line;
    }

    private static int middle(Line line) {
        return (line.x1() + line.x2()) / 2;
    }

    private static String text(int number) {
        return String.valueOf(number);
    }

    private MoonBook requireBook() {
        if (book == null) {
            throw new IllegalStateException("No book is open");
        }
        return book;
    }
}
