package org.booklore.service.moonsync;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.booklore.model.dto.request.PdfAnnotationChanges;
import org.booklore.service.book.PdfAnnotationService;
import org.booklore.service.moonsync.emulator.EmulatedMoonPdf;
import org.booklore.service.moonsync.emulator.EmulatedMoonPdf.Shown;
import org.booklore.service.moonsync.position.pdf.PdfBook;
import org.booklore.service.moonsync.position.pdf.PdfPage;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Highlighting a PDF by turns on an emulated phone and in Grimmory: both are to show the same in the end. */
@DatabaseTest
class EmulatedMoonPdfScenariosDatabaseTest extends MoonSyncDatabaseTest {

    private static final int PAGES = 2;
    private static final int LINES = 6;
    private static final int BLUE = 0x00AAFF;
    private static final String COPIED = "Short.pdf";
    /** Moon+'s name for a download of the book, which has no author. */
    private static final String DOWNLOADED = "Ulysses -.pdf";

    @Autowired
    private PdfAnnotationService annotationService;
    @Autowired
    private MoonSyncService moonSync;
    @Autowired
    private ObjectMapper objectMapper;

    private EmulatedMoonPdf phone;
    private String onPhone;
    private int copies;
    private String lastDeleted;
    private Random haste;

    @Override
    String bookFileName() {
        return COPIED;
    }

    @Override
    void restoreBook() throws IOException {
        try (PDDocument document = new PDDocument()) {
            for (int number = 0; number < PAGES; number++) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    for (int line = 0; line < LINES; line++) {
                        content.beginText();
                        content.newLineAtOffset(50, 700 - 30 * line);
                        content.showText("Before " + words(number, line) + " and  after.");
                        content.endText();
                    }
                }
            }
            document.save(file.toFile());
        }
    }

    private static String words(int page, int line) {
        return "the words of line " + (char) ('A' + page * LINES + line);
    }

    @BeforeEach
    void setUpPhone() {
        settings.getProgress().setEnabled(false);
        settings.getHighlights().setToGrimmory(true);
        settings.getHighlights().setDeleteInGrimmory(true);
        settings.getHighlights().setToMoon(true);
        settings.getHighlights().setPdfToMoon(true);
        saveSettings();
        planSyncs();
        phone = new EmulatedMoonPdf(store);
    }

    /** @param name of the PDF on the phone, which the download may write over or not */
    private void startWith(String name) {
        onPhone = name;
        phone.put(name, file);
        if (name.equals(DOWNLOADED)) {
            download();
        }
        phone.open(name);
        phone.highlight(0, words(0, 0), BLUE, "");
        phone.close();
        link();
        pull();
    }

    @ParameterizedTest
    @ValueSource(strings = {COPIED, DOWNLOADED})
    void highlightsOfBothSidesAreOnBoth(String name) {
        startWith(name);
        highlightHere(1, words(1, 2), "From here");
        sync();
        phone.open(onPhone);
        bothShowTheSame(2);

        phone.editNote(shown(words(1, 2)), "And there");
        phone.close();
        pull();
        assertThat(here(words(1, 2)).content().note()).isEqualTo("And there");

        phone.open(onPhone);
        phone.delete(shown(words(1, 2)));
        phone.close();
        pull();
        phone.open(onPhone);
        bothShowTheSame(1);
        assertThat(outdated()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {COPIED, DOWNLOADED})
    void whatWasChangedAndDeletedHereComesWithTheDownload(String name) {
        startWith(name);
        phone.open(onPhone);
        phone.highlight(0, words(0, 1), BLUE, "To be edited");
        phone.highlight(0, words(0, 2), BLUE, "To be deleted");
        phone.close();
        pull();

        edit(words(0, 1), "#FF0000", "Edited");
        deleteHere(words(0, 2));
        highlightHere(1, words(1, 0), "New");
        sync();
        phone.open(onPhone);
        assertThat(shown(words(0, 1)).note()).as("Moon+ takes no changes from its file").isEqualTo("To be edited");
        assertThat(shown(words(1, 0)).note()).isEqualTo("New");
        phone.close();
        assertThat(outdated()).isEqualTo(2);

        downloadAgain();
        assertThat(outdated()).isZero();
        phone.open(onPhone);
        bothShowTheSame(3);

        // Moon+'s list still has the old ones, if it is the same file, and sends them again.
        phone.highlight(1, words(1, 1), BLUE, "");
        phone.close();
        pull();
        sync();
        phone.open(onPhone);
        bothShowTheSame(4);
        assertThat(here(words(0, 1)).content().note()).isEqualTo("Edited");
        assertThat(outdated()).isZero();
    }

    @Test
    void whatWasHighlightedRightBeforeTheDownloadIsNotLost() {
        startWith(DOWNLOADED);
        phone.open(onPhone);
        phone.highlight(1, words(1, 1), BLUE, "Just now");
        phone.close();

        downloadAgain();

        phone.open(onPhone);
        bothShowTheSame(2);
    }

    /** Seen on the phone on 2027-01-01, and in Moon+'s code ({@code Sync.uploadCloudNoteFile}, {@code BookDb.exportNotesToText}). */
    @ParameterizedTest
    @ValueSource(strings = {COPIED, DOWNLOADED})
    void closingInHasteAfterADeletionDeletesNothingElse(String name) {
        startWith(name);
        phone.open(onPhone);
        phone.highlight(0, words(0, 1), BLUE, "");
        phone.highlight(1, words(1, 1), BLUE, "");
        phone.close();
        pull();

        phone.open(onPhone);
        phone.delete(shown(words(0, 1)));
        phone.closeInHaste();
        pull();
        assertThat(here()).extracting(PdfReaderHighlight::text).containsExactlyInAnyOrder(words(0, 0), words(1, 1));

        phone.open(onPhone);
        phone.editNote(shown(words(1, 1)), "Not uploaded");
        phone.closeInHaste();
        sync();
        phone.open(onPhone);
        phone.editNote(shown(words(0, 0)), "Uploaded");
        phone.close();
        pull();
        phone.open(onPhone);
        bothShowTheSame(2);
        assertThat(here(words(1, 1)).content().note()).isEqualTo("Not uploaded");
        assertThat(outdated()).isZero();
    }

    /** As the book's page advises: its message must not come back. */
    @Test
    void whatWasEditedHereAfterClosingInHasteIsNoNewsAfterTheDownload() {
        startWith(DOWNLOADED);
        phone.open(onPhone);
        phone.highlight(0, words(0, 1), BLUE, "Before");
        phone.highlight(1, words(1, 1), BLUE, "");
        phone.close();
        pull();
        phone.open(onPhone);
        phone.delete(shown(words(1, 1)));
        phone.closeInHaste();
        sync();

        edit(words(0, 1), "#FF0000", "Edited");
        sync();
        assertThat(outdated()).isEqualTo(1);
        downloadAgain();
        assertThat(outdated()).isZero();

        phone.open(onPhone);
        phone.highlight(1, words(1, 2), BLUE, "");
        phone.close();
        sync();
        assertThat(outdated()).isZero();
        phone.open(onPhone);
        bothShowTheSame(3);
        phone.close();

        deleteHere(words(0, 1));
        sync();
        downloadAgain();
        phone.open(onPhone);
        phone.highlight(1, words(1, 3), BLUE, "");
        phone.close();
        sync();
        phone.open(onPhone);
        bothShowTheSame(3);
    }

    /** The phone took it from the file, which its own file never said. */
    @Test
    void whatThePhoneTookInHasteIsStillTheOldVersionThere() {
        startWith(COPIED);
        phone.open(onPhone);
        phone.highlight(1, words(1, 1), BLUE, "");
        phone.close();
        pull();
        takeInHasteAndEditHere(words(1, 2));

        phone.open(onPhone);
        phone.delete(shown(words(1, 1)));
        phone.closeInHaste();
        sync();
        assertThat(outdated()).isEqualTo(1);

        deleteHere(words(1, 2));
        sync();
        uploadAll("Uploaded");
        assertThat(here()).extracting(PdfReaderHighlight::text).containsExactly(words(0, 0));
        assertThat(outdated()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whatThePhoneTookInHasteIsNoNewsAfterADownload(boolean isDeletedHere) {
        startWith(DOWNLOADED);
        takeInHasteAndEditHere(words(1, 2));
        downloadAgain();
        assertThat(outdated()).isZero();
        if (isDeletedHere) {
            deleteHere(words(1, 2));
            sync();
            downloadAgain();
        }

        uploadAll("Uploaded");

        assertThat(outdated()).isZero();
        phone.open(onPhone);
        bothShowTheSame(isDeletedHere ? 1 : 2);
        if (!isDeletedHere) {
            assertThat(here(words(1, 2)).content().note()).isEqualTo("Edited");
            phone.editNote(shown(words(1, 2)), "And there");
            phone.close();
            pull();
            assertThat(here(words(1, 2)).content().note()).isEqualTo("And there");
        }
    }

    /** It is in Moon+'s list, but the downloaded PDF hasn't got it. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aNoteThatWasNotUploadedBeforeTheDownloadComesLaterAndNeedsAnother(boolean isMadeHere) {
        startWith(DOWNLOADED);
        if (isMadeHere) {
            highlightHere(1, words(1, 2), "");
            sync();
        } else {
            phone.open(onPhone);
            phone.highlight(1, words(1, 2), BLUE, "");
            phone.close();
            pull();
        }
        phone.open(onPhone);
        phone.editNote(shown(words(1, 2)), "There");
        phone.closeInHaste();
        downloadAgain();
        assertThat(outdated()).isZero();

        phone.open(onPhone);
        phone.highlight(1, words(1, 1), BLUE, "");
        phone.close();
        sync();
        assertThat(here(words(1, 2)).content().note()).isEqualTo("There");
        assertThat(outdated()).isEqualTo(1);

        downloadAgain();
        assertThat(outdated()).isZero();
        phone.open(onPhone);
        bothShowTheSame(3);
    }

    private void takeInHasteAndEditHere(String text) {
        highlightHere(pageOf(text), text, "");
        sync();
        phone.open(onPhone);
        phone.closeInHaste();
        edit(text, "#00FF00", "Edited");
        sync();
        assertThat(outdated()).isEqualTo(1);
    }

    private void uploadAll(String note) {
        phone.open(onPhone);
        phone.editNote(shown(words(0, 0)), note);
        phone.close();
        sync();
    }

    /** Moon+'s list still has the color from before the download. */
    @Test
    void whatWasDeletedHereAndThenEditedOnThePhoneComesBackAndNeedsADownload() {
        startWith(DOWNLOADED);
        edit(words(0, 0), "#FF0000", "Edited");
        sync();
        downloadAgain();
        deleteHere(words(0, 0));
        sync();

        phone.open(onPhone);
        phone.editNote(shown(words(0, 0)), "There");
        phone.close();
        sync();

        assertThat(here(words(0, 0)).content().note()).isEqualTo("There");
        assertThat(outdated()).isEqualTo(1);
        downloadAgain();
        phone.open(onPhone);
        bothShowTheSame(1);
    }

    /** Moon+ counts a selected blank, as in 4 of 96 records from the phone; Grimmory's highlights begin and end with a letter. None of these began with a blank: that is an assumption. */
    @ParameterizedTest
    @CsvSource({"'', ' '", "' ', ''"})
    void aHighlightWithABlankIsStillTheSameAfterClosingInHaste(String before, String behind) {
        startWith(COPIED);
        phone.open(onPhone);
        phone.highlight(0, before + words(0, 1) + behind, BLUE, "");
        phone.highlight(1, words(1, 1), BLUE, "");
        phone.close();
        pull();
        phone.open(onPhone);
        phone.delete(shown(words(1, 1)));
        phone.closeInHaste();
        sync();

        phone.open(onPhone);
        phone.editNote(shown(words(0, 0)), "Uploaded");
        phone.close();
        pull();
        assertThat(here()).extracting(PdfReaderHighlight::text).containsExactlyInAnyOrder(words(0, 0), words(0, 1));

        phone.open(onPhone);
        phone.delete(shown(words(0, 1)));
        phone.close();
        pull();
        assertThat(here()).extracting(PdfReaderHighlight::text).containsExactly(words(0, 0));
    }

    /**
     * Anything, in any order, and not each time with a sync in between. After a last download both sides have to show the same.
     *
     * @param name    of the PDF on the phone at first
     * @param isHasty whether the book is often closed on the phone so that its highlights aren't uploaded
     */
    @ParameterizedTest
    @CsvSource({COPIED + ", 1, false", COPIED + ", 2, false", COPIED + ", 114, false", COPIED + ", 136, false", DOWNLOADED + ", 4, false", DOWNLOADED + ", 5, false",
            DOWNLOADED + ", 105, false", DOWNLOADED + ", 113, false", COPIED + ", 1, true", COPIED + ", 2, true", DOWNLOADED + ", 3, true", DOWNLOADED + ", 4, true"})
    void anythingInAnyOrder(String name, int seed, boolean isHasty) {
        Random random = new Random(seed);
        haste = isHasty ? new Random(seed) : null;
        List<String> done = new ArrayList<>();
        startWith(name);
        for (int step = 0; step < 25; step++) {
            done.add(random.nextBoolean() ? somethingThere(random, step) : somethingHere(random, step));
            if (random.nextInt(8) == 0) {
                done.add("downloaded");
                downloadAgain();
            }
            if (random.nextInt(4) == 0) {
                Random before = haste;
                haste = null;
                done.add("for a look " + somethingThere(random, 100 + step));
                haste = before;
                theMessageIsRight(done);
            }
        }
        if (isHasty) {
            // A change that is uploaded brings all that wasn't.
            haste = null;
            done.add("at last " + somethingThere(random, 25));
        }
        pull();
        sync();
        downloadAgain();

        phone.open(onPhone);
        assertThat(ofPhone()).as("after %s", done).isEqualTo(ofGrimmory());
        assertThat(outdated()).isZero();
        phone.close();
        pull();
        sync();
        phone.open(onPhone);
        assertThat(ofPhone()).as("and after another sync").isEqualTo(ofGrimmory());
        assertThat(outdated()).as("after %s, and another sync", done).isZero();
    }

    /**
     * After Moon+ uploaded all that it has: without a message on the book's page, the phone shows the same. There can be one without need, as Moon+ doesn't say when a highlight is deleted that only
     * its PDF had. Two things can't be known, and aren't in the orders of this test: what was deleted in an earlier sitting, when the file has only later deletions, and the color of one that was
     * deleted and made again there between two syncs.
     */
    private void theMessageIsRight(List<String> done) {
        pull();
        sync();
        phone.open(onPhone);
        assertThat(outdated() > 0 || ofPhone().equals(ofGrimmory())).as("after %s: %s on the phone, %s here, %s outdated", done, ofPhone(), ofGrimmory(), outdated()).isTrue();
        phone.close();
    }

    private String somethingThere(Random random, int step) {
        phone.open(onPhone);
        List<Shown> all = phone.shown();
        String free = free(random, all.stream().map(Shown::text).toList());
        String done;
        int what = random.nextInt(3);
        if (all.isEmpty() || free != null && what == 0) {
            phone.highlight(pageOf(free), haste != null && haste.nextBoolean() ? free + " " : free, BLUE, "there " + step);
            done = "new there: " + free;
        } else {
            Shown one = all.get(random.nextInt(all.size()));
            if (what == 1) {
                phone.editNote(one, "there " + step);
                done = "edited there: " + one.text();
            } else {
                phone.delete(one);
                lastDeleted = one.text();
                done = "deleted there: " + one.text();
            }
        }
        if (haste != null && haste.nextInt(3) == 0) {
            phone.closeInHaste();
            done += " (in haste)";
        } else {
            phone.close();
        }
        if (random.nextInt(3) > 0) {
            pull();
        }
        return done;
    }

    private String somethingHere(Random random, int step) {
        List<PdfReaderHighlight> all = here();
        String free = free(random, all.stream().map(PdfReaderHighlight::text).toList());
        String done;
        int what = random.nextInt(3);
        if (all.isEmpty() || free != null && what == 0) {
            highlightHere(pageOf(free), free, "here " + step);
            done = "new here: " + free;
        } else {
            String one = all.get(random.nextInt(all.size())).text();
            if (what == 1) {
                edit(one, step % 2 == 0 ? "#FF0000" : "#00FF00", "here " + step);
                done = "edited here: " + one;
            } else {
                deleteHere(one);
                lastDeleted = one;
                done = "deleted here: " + one;
            }
        }
        if (random.nextInt(3) > 0) {
            sync();
        }
        return done;
    }

    /** Often one that there was before. */
    private String free(Random random, List<String> taken) {
        if (lastDeleted != null && !taken.contains(lastDeleted) && random.nextBoolean()) {
            return lastDeleted;
        }
        List<String> all = IntStream.range(0, PAGES * LINES).mapToObj(each -> words(each / LINES, each % LINES)).filter(each -> !taken.contains(each)).toList();
        return all.isEmpty() ? null : all.get(random.nextInt(all.size()));
    }

    private static int pageOf(String words) {
        return (words.charAt(words.length() - 1) - 'A') / LINES;
    }

    // ---- The phone ----

    /** The one in the library when there are no highlights. */
    private void downloadAgain() {
        Optional<PdfForPhone> made = moonSync.pdfForPhone(userId, bookId, bookFileId, MOON_USER_AGENT);
        try {
            Path copy = file.resolveSibling("phone-" + copies++ + ".pdf");
            Files.copy(made.map(PdfForPhone::file).orElse(file), copy);
            if (made.isPresent()) {
                Files.delete(made.get().file());
                made.get().arrived().run();
            }
            downloadAndSync();
            onPhone = DOWNLOADED;
            phone.put(onPhone, copy);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Shown shown(String text) {
        return phone.shown().stream().filter(each -> each.text().equals(text)).findFirst().orElseThrow();
    }

    private void bothShowTheSame(int count) {
        assertThat(ofPhone()).isEqualTo(ofGrimmory()).hasSize(count);
    }

    private Set<String> ofPhone() {
        List<String> all = phone.shown().stream().map(each -> each.page() + " " + each.text() + " " + each.type() + " " + String.format("#%06X", each.color()) + " " + each.note()).toList();
        assertThat(all).doesNotHaveDuplicates();
        return new TreeSet<>(all);
    }

    // ---- Grimmory ----

    private Set<String> ofGrimmory() {
        return new TreeSet<>(here().stream().map(each -> each.page() + " " + each.text() + " " + MoonPdfHighlightPlan.typeInMoon(each.content().style()) + " " + each.content().color() + " " + each.content().note()).toList());
    }

    private List<PdfReaderHighlight> here() {
        return annotationService.annotationsOf(userId, bookId).orElseThrow().stream().map(PdfReaderHighlight::of).flatMap(Optional::stream).toList();
    }

    private PdfReaderHighlight here(String text) {
        return here().stream().filter(each -> text.equals(each.text())).findFirst().orElseThrow();
    }

    private void highlightHere(int page, String text, String note) {
        try (PdfBook book = PdfBook.open(file)) {
            PdfPage on = book.page(page).orElseThrow();
            annotationService.changeAnnotations(userId, bookId, new PdfAnnotationChanges(List.of(PdfReaderHighlight.make(objectMapper, UUID.randomUUID().toString(), page,
                    on.boxes(on.text().find(text, 0).orElseThrow()), new MoonHighlightContent("#00FF00", "highlight", note), text, Instant.now())), null, null));
        }
    }

    private void edit(String text, String color, String note) {
        annotationService.changeAnnotations(userId, bookId, new PdfAnnotationChanges(null, List.of(here(text).with(new MoonHighlightContent(color, "highlight", note), Instant.now())), null));
    }

    private void deleteHere(String text) {
        annotationService.changeAnnotations(userId, bookId, new PdfAnnotationChanges(null, null, List.of(here(text).id())));
    }

    private long outdated() {
        return controller.getBookLinks(bookId).getFirst().outdatedHighlights();
    }
}
