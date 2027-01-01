package org.booklore.service.moonsync;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.booklore.exception.APIException;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.request.PdfAnnotationChanges;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.repository.MoonPdfHighlightRepository;
import org.booklore.service.book.PdfAnnotationService;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonPdfNote;
import org.booklore.service.moonsync.position.pdf.PdfBook;
import org.booklore.service.moonsync.position.pdf.PdfPage;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/** Highlights of a PDF through the facade, with a database, and a Moon+ folder in memory. The rules one by one are in {@link MoonPdfHighlightPlanTest}. */
@DatabaseTest
class MoonPdfHighlightDatabaseTest extends MoonSyncDatabaseTest {

    private static final int BLUE = 0x7700AAFF;
    private static final String NOTES = "Short.pdf.an";
    /** Of Moon+'s name for a download of the book, which has no author. */
    private static final String DOWNLOADED = "Ulysses -.pdf";
    private static final String DOWNLOADED_NOTES = DOWNLOADED + ".an";

    @Autowired
    private PdfAnnotationService pdfAnnotationService;
    @Autowired
    private MoonPdfHighlightRepository pdfHighlightRepository;
    @Autowired
    private MoonSyncService moonSync;
    @Autowired
    private ObjectMapper objectMapper;

    @Override
    String bookFileName() {
        return "Short.pdf";
    }

    /** Two pages with three lines each. The first line has more blanks than PDFium gives. */
    @Override
    void restoreBook() throws IOException {
        try (PDDocument document = new PDDocument()) {
            for (int number = 1; number <= 2; number++) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    int y = 700;
                    for (String line : List.of(number + "     A header", "Some words of page " + number, "and the last line here")) {
                        content.beginText();
                        content.newLineAtOffset(50, y);
                        content.showText(line);
                        content.endText();
                        y -= 30;
                    }
                }
            }
            document.save(file.toFile());
        }
    }

    @BeforeEach
    void onlyHighlights() {
        settings.getProgress().setEnabled(false);
        settings.getHighlights().setToGrimmory(true);
        settings.getHighlights().setDeleteInGrimmory(true);
        saveSettings();
    }

    @Test
    void aHighlightOfMoonsIsInTheReader() {
        moonHas(note("words of", 1, "A note", NOW));
        link();

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result).containsExactly(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED);

        PdfReaderHighlight made = only();
        assertThat(made.page()).isEqualTo(1);
        assertThat(made.text()).isEqualTo("words of");
        assertThat(made.content()).isEqualTo(new MoonHighlightContent("#00AAFF", "highlight", "A note"));
        assertThat(pull()).as("nothing new").isEmpty();
    }

    @Test
    void whatElseIsInTheReaderStays() {
        String ink = "{\"annotation\":{\"id\":\"ink\",\"type\":15,\"pageIndex\":0,\"inkList\":[{\"points\":[{\"x\":1.25,\"y\":2}]}]},\"ctx\":{\"data\":\"AQID\"}}";
        change(new PdfAnnotationChanges(List.of(objectMapper.readTree(ink)), null, null));
        moonHas(note("words of", 0, "", NOW));
        link();
        pullOne();

        assertThat(pdfAnnotationService.annotationsOf(userId, bookId).orElseThrow()).hasSize(2).contains(objectMapper.readTree(ink));
    }

    @Test
    void annotationsInTheOldFormatAreLeftAlone() {
        String old = "[{\"annotationType\":9,\"rect\":[1,2,3,4]}]";
        pdfAnnotationService.saveAnnotations(bookId, old);
        moonHas(note("words of", 0, "", NOW));
        link();

        assertThat(pullOne()).satisfies(entry -> {
            assertThat(entry.result()).isEqualTo(MoonSyncResult.UNRESOLVABLE);
            assertThat(entry.highlights().examples()).extracting(MoonHighlightChanges.LeftOut::problem).containsExactly(MoonHighlightProblem.OLD_FORMAT);
        });
        assertThat(pdfAnnotationService.getAnnotations(bookId)).contains(old);
    }

    @Test
    void whatIsDeletedOnThePhoneIsDeletedHere() {
        MoonPdfNote note = note("words of", 0, "", NOW);
        moonHas(note);
        link();
        pullOne();

        writeNotes("#\n0\n0\n0\n0\n" + note.start() + "\n" + note.end() + "\n0\n0\n0\n" + note.time() + "\n\n\n0\n0\n0\n*DELETED*\n");

        assertThat(pullOne().highlights().deleted()).isEqualTo(1);
        assertThat(here()).isEmpty();
        assertThat(pdfHighlightRepository.findAll()).isEmpty();
    }

    @Test
    void whatIsDeletedHereIsOutdatedOnThePhoneAndStaysDeleted() {
        moonHas(note("words of", 0, "", NOW));
        link();
        pullOne();
        change(new PdfAnnotationChanges(null, null, List.of(only().id())));

        moonHas(note("words of", 0, "", NOW), note("last line", 0, "", NOW));
        pullOne();

        assertThat(here()).extracting(PdfReaderHighlight::text).containsExactly("last line");
        assertThat(outdated()).isEqualTo(1);
    }

    @Test
    void aNewOneGoesToMoonWithMoonsNumbers() {
        sends();
        moonHas(note("last line", 0, "", NOW));
        link();
        pullOne();
        highlightHere("words of", 0, "From here\nin two lines");

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));

        MoonPdfNote sent = inMoon().notes().getLast();
        MoonPdfNote asMoonWouldCount = note("words of", 0, "", NOW);
        assertThat(sent).extracting(MoonPdfNote::start, MoonPdfNote::end, MoonPdfNote::text, MoonPdfNote::note)
                .containsExactly(asMoonWouldCount.start(), asMoonWouldCount.end(), "words of", "From here\nin two lines");
        assertThat(asMoonWouldCount.start()).as("behind blanks that PDFium doesn't count").isEqualTo("1     A header\r\nSome ".length());
        assertThat(sync()).as("nothing new").isEmpty();
        assertThat(outdated()).isZero();
    }

    @Test
    void withoutTheSwitchForPdfsNothingIsSent() {
        settings.getHighlights().setToMoon(true);
        saveSettings();
        moonHas(note("last line", 0, "", NOW));
        link();
        pullOne();
        highlightHere("words of", 0, "");

        assertThat(sync()).isEmpty();
        assertThat(inMoon().notes()).hasSize(1);
    }

    /** The phone wrote its file before it had read Grimmory's. */
    @Test
    void whatMoonOverwroteIsSentAgainUntilThePhoneHasShownIt() {
        sends();
        MoonPdfNote own = note("last line", 0, "", NOW);
        moonHas(own);
        link();
        highlightHere("words of", 0, "");
        sync();
        assertThat(inMoon().notes()).hasSize(2);

        moonHas(own);
        sync();
        assertThat(inMoon().notes()).as("sent again").hasSize(2);

        MoonPdfNote taken = inMoon().notes().getLast();
        moonHas(own, new MoonPdfNote(0, taken.time() + 5000, taken.start(), taken.end(), taken.color(), 0, "", taken.text(), ""));
        sync();
        moonHas(own);
        sync();
        assertThat(inMoon().notes()).as("the phone had it, so this is the phone's doing").hasSize(1);
        assertThat(here()).as("and as another one is still there, it was deleted").hasSize(1);
    }

    @Test
    void anEditHereIsPutRightInMoonsFileButThePhoneIsStillOutdated() {
        sends();
        moonHas(note("words of", 0, "before", NOW));
        link();
        pullOne();
        PdfReaderHighlight one = only();
        change(new PdfAnnotationChanges(null, List.of(one.with(new MoonHighlightContent("#FF0000", "highlight", "after"), NOW.plusSeconds(60))), null));
        sync();

        assertThat(inMoon().notes()).singleElement().satisfies(each -> {
            assertThat(each.note()).isEqualTo("after");
            assertThat(each.color()).isEqualTo(0x77FF0000);
        });
        assertThat(outdated()).isEqualTo(1);

        // The phone doesn't take that, and goes on with its own.
        moonHas(note("words of", 0, "before", NOW), note("last line", 0, "", NOW));
        sync();
        assertThat(here()).filteredOn(each -> each.text().equals("words of")).singleElement()
                .satisfies(each -> assertThat(each.content().note()).isEqualTo("after"));
    }

    @Test
    void whereMoonHasOneAlreadyNoneIsSent() {
        sends();
        moonHas(note("words", 0, "", NOW));
        link();
        pullOne();
        highlightHere("Some words of", 0, "");

        assertThat(sync()).singleElement().extracting(MoonSyncHistoryEntry::result).isEqualTo(MoonSyncResult.UNRESOLVABLE);
        assertThat(inMoon().notes()).hasSize(1);
        assertThat(sync()).as("said once").isEmpty();
    }

    @Test
    void aDryRunOnlySaysWhatItWouldDo() {
        settings.getRunning().setDryRun(true);
        sends();
        moonHas(note("words of", 0, "", NOW));
        link();

        assertThat(pullOne().dryRun()).isTrue();
        assertThat(here()).isEmpty();
        assertThat(pdfHighlightRepository.findAll()).isEmpty();
    }

    // ---- Deletions on the phone ----

    @Test
    void whatWasDeletedOnThePhoneCanBeBroughtBackWithAllItHad() {
        sends();
        moonHas(note("words of", 0, "A note", NOW), note("last line", 0, "", NOW));
        link();
        pullOne();
        PdfReaderHighlight before = hereWith("words of");
        moonHas(note("last line", 0, "", NOW));
        assertThat(pullOne().highlights().deleted()).isEqualTo(1);
        assertThat(here()).hasSize(1);

        var deleted = controller.getDeletedHighlights(bookId).highlights();
        assertThat(deleted).singleElement().satisfies(one -> {
            assertThat(one.text()).isEqualTo("words of");
            assertThat(one.note()).isEqualTo("A note");
        });
        controller.restoreHighlight(bookId, deleted.getFirst().id());

        PdfReaderHighlight again = hereWith("words of");
        assertThat(again.changedAt()).as("newer than Moon+'s record of its deletion").isAfter(before.changedAt());
        assertThat(again.with(again.content(), before.changedAt())).isEqualTo(before.item());
        assertThat(inMoon().notes()).as("a new one for Moon+").extracting(MoonPdfNote::text).contains("words of");
        assertThat(controller.getDeletedHighlights(bookId).highlights()).isEmpty();
    }

    @Test
    void oneThatWasMadeAgainHereIsNotBroughtBack() {
        moonHas(note("words of", 0, "", NOW), note("last line", 0, "", NOW));
        link();
        pullOne();
        moonHas(note("last line", 0, "", NOW));
        pullOne();
        highlightHere("words of", 0, "");

        long deleted = controller.getDeletedHighlights(bookId).highlights().getFirst().id();
        assertThatThrownBy(() -> controller.restoreHighlight(bookId, deleted)).isInstanceOf(APIException.class);
        assertThat(here()).hasSize(2);
    }

    @Test
    void turningOnDeletingAlsoCountsForEarlierDeletions() {
        settings.getHighlights().setDeleteInGrimmory(false);
        saveSettings();
        moonHas(note("words of", 0, "", NOW), note("last line", 0, "", NOW));
        link();
        pullOne();
        moonHas(note("last line", 0, "", NOW));
        pull();
        assertThat(here()).hasSize(2);

        settings.getHighlights().setDeleteInGrimmory(true);
        saveSettings();
        pull();
        assertThat(here()).hasSize(1);
    }

    /** Moon+ still has the first one, so for the database both are the same. */
    @Test
    void oneCanBeDeletedHereAndMadeAnewOnTheSameWords() {
        sends();
        moonHas(note("words of", 0, "", NOW), note("last line", 0, "", NOW));
        link();
        pullOne();
        change(new PdfAnnotationChanges(null, null, List.of(hereWith("words of").id())));
        sync();
        highlightHere("words of", 0, "Again");

        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).doesNotContain(MoonSyncResult.FAILED);
        assertThat(inMoon().notes()).extracting(MoonPdfNote::note).contains("Again");
        assertThat(outdated()).isEqualTo(1);
    }

    // ---- The PDF that Moon+ downloads ----

    /** It isn't linked before Moon+ has written something for it. */
    @Test
    void whatTheFirstDownloadHadIsKnownOnceTheBookIsLinked() throws IOException {
        sends();
        highlightHere("words of", 0, "First");
        highlightHere("last line", 0, "");
        download();
        getPhoneItsPdf();
        change(new PdfAnnotationChanges(null, List.of(hereWith("words of").with(new MoonHighlightContent("#FF0000", "highlight", "Later"), NOW.plusSeconds(60))), List.of(hereWith("last line").id())));

        store.write(DOWNLOADED_NOTES, MoonPdfAnnotationFile.of(2, List.of(note("header", 1, "", Instant.now().plusSeconds(60)))).toBytes());
        link();
        sync();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(outdated()).as("one edited and one deleted").isEqualTo(2);
    }

    /** Moon+ has no highlight file for the book yet. */
    @Test
    void whatCameWithTheDownloadDoesNotWaitForMoonsFile() throws IOException {
        sends();
        store.write("Short.pdf.po", "1767225600000*0@0#0:0.2%".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        link();
        highlightHere("words of", 0, "");
        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.NO_MOON_FILE);

        getPhoneItsPdf();
        assertThat(sync()).as("nothing waits").isEmpty();
        assertThat(moonSync.warnings().books()).isEmpty();

        highlightHere("last line", 0, "");
        assertThat(sync()).singleElement().satisfies(entry -> assertThat(entry.highlights().leftOut()).isEqualTo(1));
    }

    @Test
    void nothingIsAdvisedThatWouldNotHelp() {
        sends();
        moonHas(note("words of", 0, "", NOW));
        link();
        pullOne();
        change(new PdfAnnotationChanges(null, null, List.of(only().id())));
        assertThat(outdated()).isEqualTo(1);

        settings.getRunning().setDryRun(true);
        saveSettings();
        assertThat(outdated()).as("a download has nothing in it in a dry run").isZero();

        settings.getRunning().setDryRun(false);
        settings.getHighlights().setToGrimmory(false);
        saveSettings();
        assertThat(outdated()).as("what was highlighted on the phone would be missing").isZero();
    }

    @Test
    void aDownloadHasTheHighlightsAsTheyAreHereAndSettlesWhatThePhoneLacked() throws IOException {
        sends();
        moonHas(note("words of", 0, "before", NOW), note("last line", 0, "", NOW));
        link();
        pullOne();
        PdfReaderHighlight edited = hereWith("words of");
        change(new PdfAnnotationChanges(null, List.of(edited.with(new MoonHighlightContent("#FF0000", "underline", "after"), NOW.plusSeconds(60))), List.of(hereWith("last line").id())));
        sync();
        highlightHere("header", 1, "");
        assertThat(outdated()).isEqualTo(2);
        byte[] original = Files.readAllBytes(file);

        PdfForPhone download = forPhone().orElseThrow();

        try (PDDocument pdf = Loader.loadPDF(download.file().toFile())) {
            assertThat(pdf.getPage(0).getAnnotations()).singleElement().satisfies(each -> {
                assertThat(each.getSubtype()).isEqualTo("Underline");
                assertThat(each.getContents()).isEqualTo("after");
                assertThat(each.getColor().toRGB()).isEqualTo(0xFF0000);
            });
            assertThat(pdf.getPage(1).getAnnotations()).singleElement()
                    .satisfies(each -> assertThat(each.getAnnotationName()).as("how Moon+ knows it again").isEqualTo(String.valueOf("header".hashCode())));
        }
        assertThat(outdated()).as("until all of it was sent").isEqualTo(2);
        download.arrived().run();
        assertThat(outdated()).isZero();
        assertThat(file).as("the one in the library").hasBinaryContent(original);
        Files.delete(download.file());
    }

    @Test
    void afterADownloadMoonsOldVersionsAreNoNews() throws IOException {
        sends();
        MoonPdfNote before = note("words of", 0, "before", NOW);
        moonHas(before);
        link();
        pullOne();
        change(new PdfAnnotationChanges(null, List.of(only().with(new MoonHighlightContent("#FF0000", "highlight", "after"), NOW.plusSeconds(60))), null));
        getPhoneItsPdf();

        // The database on the phone still has the old one.
        moonHas(before, note("last line", 0, "", NOW));
        sync();
        assertThat(hereWith("words of").content().note()).isEqualTo("after");

        // And one that took it from Grimmory's file says it as its own, even when it was changed here once more.
        MoonPdfNote imported = new MoonPdfNote(0, NOW.plusSeconds(600).toEpochMilli(), before.start(), before.end(), 0x77FF0000, 0, "after", before.text(), "");
        change(new PdfAnnotationChanges(null, List.of(hereWith("words of").with(new MoonHighlightContent("#FF0000", "highlight", "later"), NOW.plusSeconds(120))), null));
        moonHas(imported);
        sync();
        assertThat(hereWith("words of").content().note()).isEqualTo("later");
        assertThat(outdated()).isEqualTo(1);
    }

    @Test
    void whatCannotBeSentComesWithTheDownload() throws IOException {
        sends();
        moonHas(note("words", 0, "", NOW));
        link();
        pullOne();
        highlightHere("Some words of", 0, "");
        sync();
        assertThat(outdated()).isEqualTo(1);

        getPhoneItsPdf();
        assertThat(outdated()).isZero();

        change(new PdfAnnotationChanges(null, null, List.of(hereWith("Some words of").id())));
        assertThat(outdated()).as("the phone has it in its PDF").isEqualTo(1);
    }

    /** Moon+ doesn't draw what is only in its file when the PDF is newer. */
    @Test
    void whatWasHighlightedOnThePhoneSinceIsInTheDownload() throws IOException {
        moonHas(note("words of", 0, "", NOW));
        link();
        pullOne();
        moonHas(note("words of", 0, "", NOW), note("last line", 0, "", NOW));

        PdfForPhone download = forPhone().orElseThrow();

        try (PDDocument pdf = Loader.loadPDF(download.file().toFile())) {
            assertThat(pdf.getPage(0).getAnnotations()).hasSize(2);
        }
        Files.delete(download.file());
    }

    @Test
    void withoutMoonsFolderThereIsStillADownload() throws IOException {
        moonHas(note("words of", 0, "", NOW));
        link();
        pullOne();
        factory().failure = MoonStoreException.Problem.UNREACHABLE;

        PdfForPhone download = forPhone().orElseThrow();
        Files.delete(download.file());
    }

    @Test
    void withoutTheSwitchADownloadOnlyHasWhatMoonHad() throws IOException {
        moonHas(note("words of", 0, "", NOW));
        link();
        pullOne();
        highlightHere("last line", 0, "");

        PdfForPhone download = forPhone().orElseThrow();
        try (PDDocument pdf = Loader.loadPDF(download.file().toFile())) {
            assertThat(pdf.getPage(0).getAnnotations()).hasSize(1);
        }
        Files.delete(download.file());
    }

    @Test
    void onlyMoonOfTheLinkedUserGetsACopy() {
        sends();
        highlightHere("words of", 0, "");

        assertThat(moonSync.pdfForPhone(userId, bookId, bookFileId, "KOReader")).isEmpty();
        assertThat(moonSync.pdfForPhone(userId + 1, bookId, bookFileId, MOON_USER_AGENT)).isEmpty();
        assertThat(forPhone()).as("also when it isn't linked yet").isPresent();
        settings.getRunning().setDryRun(true);
        saveSettings();
        assertThat(forPhone()).as("nothing is changed on the phone in a dry run").isEmpty();
    }

    @Test
    void withoutHighlightsThePdfIsDownloadedAsItIs() {
        sends();
        assertThat(forPhone()).isEmpty();
    }

    @Test
    void whatWasDeletedHereStaysThatInADownloadThatMoonMadeItsOwnFileFor() throws IOException {
        MoonPdfNote[] notes = {note("words of", 0, "", NOW), note("last line", 0, "", NOW)};
        moonHas(notes);
        link();
        pullOne();
        change(new PdfAnnotationChanges(null, null, List.of(hereWith("last line").id())));
        getPhoneItsPdf();
        download();
        store.write(DOWNLOADED_NOTES, MoonPdfAnnotationFile.of(2, List.of(notes)).toBytes());
        link();
        pull();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(here()).extracting(PdfReaderHighlight::text).containsExactly("words of");
        assertThat(outdated()).isZero();
    }

    /** The phone's new copy starts with what the file says. */
    @Test
    void theFileGetsTheNameOfTheDownloadWithEverythingAsItIsHere() throws IOException {
        sends();
        planSyncs();
        moonHas(note("words of", 0, "before", NOW), note("last line", 0, "", NOW));
        link();
        pullOne();
        change(new PdfAnnotationChanges(null, List.of(hereWith("words of").with(new MoonHighlightContent("#FF0000", "highlight", "after"), NOW.plusSeconds(60))),
                List.of(hereWith("last line").id())));
        highlightHere("header", 1, "");
        getPhoneItsPdf();
        downloadAndSync();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(inMoon(DOWNLOADED_NOTES).notes()).extracting(MoonPdfNote::text, MoonPdfNote::note)
                .containsExactly(tuple("words of", "after"), tuple("header", ""));
        assertThat(sync()).as("nothing new").isEmpty();
        assertThat(outdated()).isZero();

        // The phone overwrites it before it has read it.
        store.write(DOWNLOADED_NOTES, MoonPdfAnnotationFile.of(2, List.of(note("words", 1, "", NOW))).toBytes());
        sync();
        assertThat(inMoon(DOWNLOADED_NOTES).notes()).extracting(MoonPdfNote::text).containsExactlyInAnyOrder("words", "words of", "header");
    }

    private Optional<PdfForPhone> forPhone() {
        return moonSync.pdfForPhone(userId, bookId, bookFileId, MOON_USER_AGENT);
    }

    private void getPhoneItsPdf() throws IOException {
        PdfForPhone download = forPhone().orElseThrow();
        download.arrived().run();
        Files.delete(download.file());
    }

    private PdfReaderHighlight hereWith(String text) {
        return here().stream().filter(each -> text.equals(each.text())).findFirst().orElseThrow();
    }

    // ---- Both sides ----

    private void sends() {
        settings.getHighlights().setToMoon(true);
        settings.getHighlights().setPdfToMoon(true);
        saveSettings();
    }

    private List<PdfReaderHighlight> here() {
        return pdfAnnotationService.annotationsOf(userId, bookId).orElseThrow().stream().map(PdfReaderHighlight::of).flatMap(Optional::stream).toList();
    }

    private PdfReaderHighlight only() {
        assertThat(here()).hasSize(1);
        return here().getFirst();
    }

    private void change(PdfAnnotationChanges changes) {
        pdfAnnotationService.changeAnnotations(userId, bookId, changes);
    }

    private void highlightHere(String text, int page, String note) {
        try (PdfBook book = PdfBook.open(file)) {
            PdfPage on = book.page(page).orElseThrow();
            JsonNode made = PdfReaderHighlight.make(objectMapper, "here-" + text, page, on.boxes(on.text().find(text, 0).orElseThrow()),
                    new MoonHighlightContent("#00FF00", "highlight", note), text, NOW);
            change(new PdfAnnotationChanges(List.of(made), null, null));
        }
    }

    private MoonPdfNote note(String text, int page, String note, Instant at) {
        try (PdfBook book = PdfBook.open(file)) {
            var words = book.page(page).orElseThrow().text();
            var range = words.inMoon(words.find(text, 0).orElseThrow()).orElseThrow();
            return new MoonPdfNote(page, at.toEpochMilli(), range.first(), range.last(), BLUE, MoonPdfNote.HIGHLIGHT, note, text, "");
        }
    }

    private void moonHas(MoonPdfNote... notes) {
        List<MoonPdfNote> all = new ArrayList<>(Arrays.asList(notes));
        store.write(NOTES, MoonPdfAnnotationFile.of(2, all).toBytes());
    }

    private void writeNotes(String text) {
        store.write(NOTES, packed(text));
    }

    private static byte[] packed(String text) {
        var out = new java.io.ByteArrayOutputStream();
        try (var zip = new java.util.zip.DeflaterOutputStream(out)) {
            zip.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private MoonPdfAnnotationFile inMoon() {
        return inMoon(NOTES);
    }

    private MoonPdfAnnotationFile inMoon(String notes) {
        return MoonPdfAnnotationFile.parseText(MoonAnnotationFile.unpack(store.read(notes).orElseThrow()));
    }

    private long outdated() {
        return controller.getBookLinks(bookId).getFirst().outdatedHighlights();
    }
}
