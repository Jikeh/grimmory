package org.booklore.service.moonsync.emulator;

import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * A test double of Moon+ Reader's cloud sync. Each rule names the class and method of the decompiled Moon+ 10.8 it
 * comes from (10.6 and 11.0 are the same), or the device run that showed it; {@code EmulatedMoonReaderTest} has a test per rule.
 * None of Moon+'s code is here.
 *
 * <p>Simplifications:
 * <ul>
 * <li>Uploads and downloads finish at once and never fail. A file deleted from the folder is gone at once, where Moon+
 *     remembers its Drive id until it hasn't used it for 10 minutes.
 * <li>The app is never paused within 1.5 seconds of resuming (Moon+ then skips the upload) or of a tap on the text
 *     selection's buttons (Moon+ then skips the upload and the next download).
 * <li>Pages have no layout. Jumping to a position shows a page that starts exactly there, where Moon+ shows the line it
 *     is in.
 * <li>The book's length isn't known, so a percent is only as good as the page it came with. After taking a cloud
 *     position the emulator keeps the cloud's percent, where Moon+ works out its own on the next save; where that
 *     matters, read to the page with its real percent after answering. The chapter start saved on turning back into a
 *     chapter has the percent of the page shown, where Moon+ writes the chapter start's.
 * <li>A PDF saves every page it shows, where Moon+ does so at most every 10 seconds ({@code PDFReader.afterPageChanged})
 *     and on pausing or closing. Only a forced sync up or a force-stop right after turning can tell.
 * <li>With page numbers for the whole book on, Moon+ writes an EPUB's percent rounded to a whole number. That setting
 *     isn't emulated.
 * <li>In WebView mode, a second "Sync from cloud" while the reader bar stays open asks again, where Moon+ still has the
 *     cloud's scroll offset from the first and takes over the cloud's chapter without asking.
 * <li>It asks once at a time, where Moon+ puts a second question on top of the first when another position arrives
 *     meanwhile.
 * </ul>
 */
public final class EmulatedMoonReader implements MoonReader {

    private static final int PROMPT_DISTANCE = 80;
    private static final int SHORTEST_NOTES = 10;
    private static final Duration REPEATED_UPLOAD_PAUSE = Duration.ofMinutes(5);

    private final MoonStore store;
    private final Clock clock;
    private final String deviceId;
    private MoonSettings settings;

    // Kept on the phone: A.POSITION_FILE (the position and, under keys of their own, the WebView scroll offset and a PDF's
    // page) and the notes table.
    private final Map<String, String> savedPositions = new HashMap<>();
    private final Map<String, Integer> savedScrolls = new HashMap<>();
    private final Map<String, MoonPage> savedPdfPages = new HashMap<>();
    private final MoonNotes notes;

    // Lost when the app ends: Sync.lastUploadedText and lastUploadedTime, A.hasNewNoteForUpload.
    private @Nullable String lastUploaded;
    private Instant lastUploadedAt = Instant.MIN;
    private boolean notesChanged;

    // The open book. While Moon+ asks, cloudPage is the position it offers.
    private @Nullable MoonBook book;
    private MoonPage page = MoonPage.of(0, 0, 0, 0);
    private @Nullable MoonPage cloudPage;
    private boolean paused;

    public EmulatedMoonReader(MoonStore store, Clock clock, String deviceId, MoonSettings settings) {
        this.store = store;
        this.clock = clock;
        this.deviceId = deviceId;
        this.settings = settings;
        this.notes = new MoonNotes(clock);
    }

    public void changeSettings(MoonSettings newSettings) {
        settings = newSettings;
    }

    /** The page on screen. */
    public MoonPage page() {
        requireBook();
        return page;
    }

    /** The open book's highlights as Moon+ shows them. */
    public List<MoonNote> highlights() {
        requireBook();
        return notes.highlights();
    }

    public List<MoonNote> bookmarks() {
        requireBook();
        return notes.bookmarks();
    }

    /**
     * {@code ActivityTxt.initExtras}, then {@code loadNotes}; a PDF goes to its own saved page first
     * ({@code pdfLoadLastPositionHandler}).
     */
    @Override
    public void open(MoonBook newBook) {
        if (book != null) {
            throw new IllegalStateException("Close " + book.fileName() + " first");
        }
        notes.clearDeleted();
        book = newBook;
        page = savedPdfPages.getOrDefault(newBook.key(), savedPage(newBook, -1));
        notes.load(newBook);
        if (!settings.syncManually()) {
            download(newBook, false);
        }
    }

    /** {@code ActivityTxt.doFinish}, then {@code onPause}. */
    @Override
    public void close() {
        MoonBook open = requireNoPrompt();
        savePosition(open);
        if (!settings.syncManually()) {
            upload(open, false);
        }
        book = null;
    }

    @Override
    public void forceStop() {
        book = null;
        paused = false;
        cloudPage = null;
        lastUploaded = null;
        lastUploadedAt = Instant.MIN;
        notesChanged = false;
        notes.clearDeleted();
    }

    /** {@code ActivityTxt.onPause}; works while Moon+ asks. */
    @Override
    public void pause() {
        MoonBook open = requireBook();
        savePosition(open);
        if (!settings.syncManually()) {
            upload(open, false);
        }
        paused = true;
    }

    /** {@code ActivityTxt.onResume}. */
    @Override
    public void resume() {
        if (!paused) {
            throw new IllegalStateException("Moon+ isn't paused");
        }
        paused = false;
        if (!settings.syncManually()) {
            download(requireBook(), false);
        }
    }

    /**
     * Device: a jump by the chapter list isn't saved until a page is turned or the reader pauses. In WebView mode a turned
     * page isn't either ({@code ActivityTxt.webViewPageDown}).
     */
    @Override
    public void readTo(MoonPage newPage) {
        MoonBook open = requireNoPrompt();
        show(newPage);
        if (open.isPdf() || !isWebView(open) && !newPage.startsChapter()) {
            savePosition(open);
        }
    }

    /** Device: turning back into another chapter saves that chapter's start, not the page shown. */
    @Override
    public void turn(TurnDirection direction, MoonPage newPage) {
        MoonBook open = requireNoPrompt();
        boolean entersEarlierChunk = direction == TurnDirection.PREV && !page.isInSameChunkAs(newPage);
        show(newPage);
        if (isWebView(open)) {
            return;
        }
        if (entersEarlierChunk) {
            savePosition(open, page.withOffset(0));
        } else {
            savePosition(open);
        }
    }

    /** {@code ActivityTxt.createDotNoteInfo}, {@code A.addNote}. */
    @Override
    public void addHighlight(MoonPassage passage, String note) {
        MoonBook open = requireNotesBook();
        notes.addHighlight(new MoonNote(0, open.title(), open.path(), passage.chapter(), passage.split(), passage.offset(),
                passage.text().length(), MoonNote.HIGHLIGHT_COLOR, clock.millis(), "", note, passage.text(), false, false, false));
        notesChanged = true;
    }

    /** {@code ActivityTxt.do_edit_note}: nothing happens when the note stays the same. */
    @Override
    public void editNote(MoonPassage passage, String note) {
        requireNotesBook();
        MoonNote highlight = highlightOn(passage);
        if (!highlight.note().equals(note)) {
            notes.change(highlight, highlight.withNote(note));
            notesChanged = true;
        }
    }

    /** {@code ActivityTxt.doHighlight2}, from the colours above the highlight's buttons. */
    @Override
    public void changeColor(MoonPassage passage) {
        requireNotesBook();
        MoonNote highlight = highlightOn(passage);
        notes.change(highlight, highlight.withColor(highlight.color() == MoonNote.OTHER_COLOR ? MoonNote.HIGHLIGHT_COLOR : MoonNote.OTHER_COLOR));
        notesChanged = true;
    }

    /** Both ways end in {@code ActivityTxt.removeCurrentNote}. */
    @Override
    public void deleteHighlight(MoonPassage passage, DeleteWay way) {
        MoonBook open = requireNotesBook();
        MoonNote highlight = highlightOn(passage);
        if (way == DeleteWay.NOTE_POPUP && highlight.note().isEmpty()) {
            throw new IllegalStateException("The note popup has no Delete button for a highlight without a note");
        }
        if (!notes.removeHighlight(highlight)) {
            notes.rewriteHighlights(open);
        }
        notesChanged = true;
    }

    /**
     * {@code PrefChapters.createBookmarkAndExit}, {@code ActivityTxt.createBookmark}: replaces the page's bookmark if it has
     * one. (Moon+'s shortcuts for a bookmark without a name only remove it.)
     */
    @Override
    public void addBookmark(String name) {
        MoonBook open = requireNotesBook();
        long position = savedOffset(page);
        notes.bookmarks().stream().filter(note -> note.isAt(page.chapter(), page.split(), position)).findFirst()
                .ifPresent(notes::removeBookmark);
        notes.addBookmark(MoonNote.bookmark(open, page.chapter(), page.split(), position, 0, clock.millis(), name));
        notesChanged = true;
    }

    /** {@code PrefChapters}' Edit on a bookmark. */
    @Override
    public void editBookmark(String name, String newName) {
        requireNotesBook();
        MoonNote bookmark = find(notes.bookmarks(), note -> note.bookmark().equals(name), "bookmark \"" + name + "\"");
        notes.renameBookmark(bookmark, newName);
        notesChanged = true;
    }

    /** {@code PrefChapters}' Delete, which calls {@code A.removeNote} without {@code A.refreshNotes}. */
    @Override
    public void deleteListed(String text) {
        requireNotesBook();
        List<MoonNote> highlights = notes.highlights().stream()
                .filter(note -> note.original().contains(text) || note.note().contains(text)).toList();
        List<MoonNote> bookmarks = notes.bookmarks().stream().filter(note -> note.bookmark().contains(text)).toList();
        if (Stream.concat(highlights.stream(), bookmarks.stream()).findAny().isEmpty()) {
            throw new IllegalStateException("Nothing listed contains \"" + text + "\"");
        }
        highlights.forEach(notes::removeHighlight);
        bookmarks.forEach(notes::removeBookmark);
        notesChanged = true;
    }

    /** {@code ActivityTxt.doSyncToCloud}: uploads what was last saved, which isn't always the page shown. */
    @Override
    public void syncUp() {
        upload(requireNoPrompt(), true);
    }

    /** {@code ActivityTxt.doSyncFromCloud}. */
    @Override
    public void syncDown(SyncDownMode mode) {
        MoonBook open = requireNoPrompt();
        if (mode == SyncDownMode.FORCED) {
            download(open, true);
        } else {
            close();
            open(open);
        }
    }

    @Override
    public boolean isPromptShown() {
        return cloudPage != null;
    }

    /**
     * {@code ActivityTxt.showHintForCloudPositionSync}'s buttons. OK in WebView mode shows the chapter from its top
     * ({@code showInWebView}); Cancel leaves the cloud's position saved until the next save.
     */
    @Override
    public void answerPrompt(PromptAnswer answer) {
        MoonBook open = requireBook();
        if (cloudPage == null) {
            throw new IllegalStateException("Moon+ isn't asking anything");
        }
        if (answer == PromptAnswer.OK) {
            page = isWebView(open) ? cloudPage.withScrollY(0) : cloudPage;
        }
        cloudPage = null;
    }

    /** {@code Sync.uploadCloudPositionFile}. */
    private void upload(MoonBook open, boolean forced) {
        String saved = savedPositions.get(open.key());
        if (saved == null) {
            return;
        }
        Integer scroll = savedScrolls.get(open.key());
        String content = deviceId + "*" + saved + (scroll == null ? "" : "|" + scroll);
        String upload = open.path() + content;
        boolean isRecent = lastUploaded != null && Duration.between(lastUploadedAt, clock.instant()).compareTo(REPEATED_UPLOAD_PAUSE) < 0;
        if (forced || !isRecent || !upload.equals(lastUploaded)) {
            lastUploaded = upload;
            lastUploadedAt = clock.instant();
            store.write(MoonFile.positionName(open.fileName()), content.getBytes(UTF_8));
        }
        uploadNotes(open);
    }

    /** {@code Sync.uploadCloudNoteFile}. */
    private void uploadNotes(MoonBook open) {
        if (!notesChanged) {
            return;
        }
        notesChanged = false;
        if (open.isPdf()) {
            return;
        }
        String text = notes.export(open);
        if (text.length() > SHORTEST_NOTES) {
            store.write(MoonFile.notesName(open.fileName()), compress(text));
        }
    }

    /** {@code Sync.downloadCloudPositionFile}, {@code dealDownloadedCloudPosition}, {@code dealDownloadedCloudNote}. */
    private void download(MoonBook open, boolean forced) {
        Optional<byte[]> position = store.read(MoonFile.positionName(open.fileName()));
        if (position.isPresent()) {
            takeCloudPosition(open, new String(position.get(), UTF_8), forced);
        } else {
            notesChanged = true;
        }
        if (!open.isPdf()) {
            store.read(MoonFile.notesName(open.fileName())).filter(content -> content.length > 0)
                    .ifPresent(content -> notes.importText(open, decompress(content)));
        }
    }

    /** {@code Sync.notifyNewCloudPosition}: the cloud's position is saved as the phone's own before Moon+ asks. */
    private void takeCloudPosition(MoonBook open, String content, boolean forced) {
        int deviceEnd = content.indexOf('*');
        if (deviceEnd < 0) {
            return;
        }
        if (!forced && settings.ignoreOwnDeviceId() && content.substring(0, deviceEnd).equals(deviceId)) {
            return;
        }
        int scrollStart = content.indexOf('|', deviceEnd);
        savedPositions.put(open.key(), content.substring(deviceEnd + 1, scrollStart < 0 ? content.length() : scrollStart));
        int scroll = scrollStart < 0 ? -1 : Integer.parseInt(content.substring(scrollStart + 1));
        if (scroll != -1) {
            savedScrolls.put(open.key(), scroll);
        }
        askToJump(open);
    }

    /**
     * {@code ActivityTxt.showHintForCloudPositionSync}. A cloud position at 0/0/0 is ignored. WebView mode compares only
     * the scroll offset, a PDF the page, and everything else asks for more than 80 characters or another chapter or chunk.
     * When it doesn't ask, Moon+ still takes the cloud's chapter, chunk and offset as current. The next save reads the
     * offset from the screen again, except in WebView mode, so there the cloud's place is adopted without a word.
     */
    private void askToJump(MoonBook open) {
        MoonPage local = cloudPage != null ? cloudPage : page;
        MoonPage cloud = savedPage(open, local.scrollY());
        if (cloud.chapter() == 0 && cloud.split() == 0 && cloud.offset() == 0) {
            return;
        }
        long distance = Math.abs(savedOffset(local) - cloud.offset());
        boolean isElsewhere;
        if (isWebView(open)) {
            isElsewhere = local.scrollY() != cloud.scrollY();
        } else {
            isElsewhere = !local.isInSameChunkAs(cloud) || distance > (open.isPdf() ? 0 : PROMPT_DISTANCE);
        }
        if (isElsewhere || cloudPage != null) {
            cloudPage = cloud;
        } else if (isWebView(open)) {
            page = cloud;
        }
    }

    /** In WebView mode only the scroll offset follows the screen; the text offset is set when a chapter opens. */
    private void show(MoonPage newPage) {
        page = isWebView(requireBook()) ? newPage.withOffset(page.isInSameChunkAs(newPage) ? page.offset() : 0) : newPage;
    }

    private void savePosition(MoonBook open) {
        savePosition(open, page);
    }

    /**
     * {@code ActivityTxt.saveLastPostion}, {@code pdfSaveLastPosition}: not while Moon+ asks, except for a PDF. There the
     * page shown also replaces the one offered, since both are {@code A.lastPosition}.
     */
    private void savePosition(MoonBook open, MoonPage toSave) {
        if (open.isPdf()) {
            savedPositions.put(open.key(), toSave.offset() + ":" + percentText(toSave.percent()));
            savedPdfPages.put(open.key(), toSave);
            if (cloudPage != null) {
                cloudPage = toSave;
            }
        } else if (cloudPage == null) {
            savedPositions.put(open.key(), toSave.chapter() + "@" + toSave.split() + "#" + savedOffset(toSave) + ":" + percentText(toSave.percent()));
            if (isWebView(open)) {
                page = page.withScrollY(Math.max(page.scrollY(), 0));
                savedScrolls.put(open.key(), page.scrollY());
            }
        }
    }

    /**
     * {@code ActivityTxt.getReadingPosition}: without a position for the path, takes that of any file of the same name.
     *
     * @param currentScroll the scroll offset, which stays when none is saved
     */
    private MoonPage savedPage(MoonBook open, int currentScroll) {
        String saved = savedPositions.getOrDefault(open.key(), savedPositions.entrySet().stream()
                .filter(entry -> entry.getKey().endsWith("/" + open.fileName().toLowerCase(Locale.ROOT)))
                .map(Map.Entry::getValue).findFirst().orElse("0@0#0:0.0%"));
        MoonPage savedPage = switch (MoonPosition.parse(deviceId + "*" + saved)) {
            case MoonPosition.Epub epub -> MoonPage.of(epub.chapter(), epub.split(), epub.offset(), epub.percent());
            case MoonPosition.Pdf pdf -> MoonPage.of(0, 0, pdf.page(), pdf.percent());
        };
        return isWebView(open) ? savedPage.withScrollY(savedScrolls.getOrDefault(open.key(), currentScroll)) : savedPage;
    }

    private boolean isWebView(MoonBook open) {
        return settings.webView() && !open.isPdf();
    }

    private long savedOffset(MoonPage shown) {
        return settings.largeLineSpacing() && shown.secondLineOffset() != null ? shown.secondLineOffset() : shown.offset();
    }

    /** {@code T.getPercentStr}: truncated to one decimal, and {@code 100%} without one. */
    private static String percentText(double percent) {
        String text = BigDecimal.valueOf(percent).setScale(1, RoundingMode.DOWN).toPlainString();
        return (text.equals("100.0") ? "100" : text) + "%";
    }

    private MoonNote highlightOn(MoonPassage passage) {
        return find(notes.highlights(), note -> note.isAt(passage.chapter(), passage.split(), passage.offset())
                && note.original().equals(passage.text()), "highlight on \"" + passage.text() + "\"");
    }

    private static MoonNote find(List<MoonNote> among, Predicate<MoonNote> filter, String what) {
        return among.stream().filter(filter).findFirst().orElseThrow(() -> new IllegalStateException("There is no " + what));
    }

    private MoonBook requireBook() {
        if (book == null) {
            throw new IllegalStateException("No book is open");
        }
        if (paused) {
            throw new IllegalStateException("Another app is in front; resume first");
        }
        return book;
    }

    private MoonBook requireNoPrompt() {
        MoonBook open = requireBook();
        if (cloudPage != null) {
            throw new IllegalStateException("Moon+ is asking whether to jump to the cloud's position; answer it first");
        }
        return open;
    }

    private MoonBook requireNotesBook() {
        MoonBook open = requireNoPrompt();
        if (open.isPdf()) {
            throw new UnsupportedOperationException("PDF notes have their own format, which isn't emulated");
        }
        return open;
    }

    /** As Moon+ packs a highlight file. */
    public static byte[] compress(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(out)) {
            deflater.write(text.getBytes(UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    static String decompress(byte[] content) {
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(content))) {
            return new String(in.readAllBytes(), UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
