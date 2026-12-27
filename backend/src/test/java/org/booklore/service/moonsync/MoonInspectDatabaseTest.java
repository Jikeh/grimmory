package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonInspection;
import org.booklore.model.dto.moonsync.MoonInspection.Conversion;
import org.booklore.model.dto.moonsync.MoonInspection.Position;
import org.booklore.model.dto.moonsync.MoonInspection.RenderMode;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.mobi.Mobi6Half;
import org.booklore.service.moonsync.position.epub.MoonPlaceTrace.Failure;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.security.access.AccessDeniedException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.DeflaterOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;

/** Looking at both sides of a book, and at each step between them, without changing anything. */
@DatabaseTest
class MoonInspectDatabaseTest extends MoonSyncDatabaseTest {

    private static final String NOTES = "Ulysses.epub.an";

    @BeforeEach
    void asAnAdmin() {
        signIn(userId, true);
    }

    // ---- What there is ----

    @Test
    void showsMoonsFilesAsTheyAreAndEachStepToThePlaceInGrimmory() {
        moonIsAt(PLACE, 33.8, NOW);
        link();

        MoonInspection inspection = inspectOne();

        assertThat(inspection.fileName()).isEqualTo("Ulysses.epub");
        assertThat(inspection.moonFileName()).isEqualTo("Ulysses.epub");
        assertThat(inspection.problem()).isNull();
        assertThat(inspection.positionFile().name()).isEqualTo("Ulysses.epub.po");
        assertThat(inspection.positionFile().text()).isEqualTo("1738611943423*15@0#24956:33.8%");
        assertThat(inspection.positionFile().modifiedAt()).isEqualTo(NOW);
        assertThat(inspection.positionFile().md5()).isEqualTo(store.find("Ulysses.epub.po").orElseThrow().md5());
        assertThat(inspection.position()).isEqualTo(new Position("1738611943423", 15, 0, 24956L, null, "33.8", null, false));
        assertThat(inspection.notesFile()).as("Moon+ has none").isNull();
        assertThat(inspection.bookError()).isNull();
        assertThat(inspection.renderMode()).isEqualTo(new RenderMode(true, false, false));
        assertThat(inspection.conversion().steps().failure()).isNull();
        assertThat(inspection.conversion().steps().place()).isEqualTo(converter.toCfi(15, 0, 24956).orElseThrow());
        assertThat(inspection.conversion().percent()).isCloseTo(percent(PLACE), within(0.06));
        assertThat(inspection.state()).as("never synced").isNull();
        assertThat(inspection.grimmory().file()).as("never read").isNull();
    }

    @Test
    void showsWhatWasStoredAtTheLastSyncAndWhereBothSidesAreNow() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);
        String page = page(LATER, EVEN_LATER);
        grimmoryIsAt(page, percent(EVEN_LATER), LATER_ON);

        MoonInspection inspection = inspectOne();

        assertThat(inspection.state().moonPosition()).isEqualTo("1738611943423*15@0#24956:33.8%");
        assertThat(inspection.state().grimmoryPosition()).isEqualTo(cfi(PLACE));
        assertThat(inspection.state().inStep()).isTrue();
        assertThat(inspection.position().offset()).isEqualTo(35533);
        assertThat(inspection.grimmory().file().position()).isEqualTo(page);
        assertThat(inspection.grimmory().file().percent()).isCloseTo(percent(EVEN_LATER), within(0.06f));
        assertThat(inspection.grimmory().book().position()).as("where the reader opens the book").isEqualTo(page);
        assertThat(inspection.grimmory().inMoon()).as("the same place as Moon+'s").isEqualTo(new MoonPoint(15, 0, 35533, true));
        assertThat(inspection.grimmory().text()).isEqualTo(inspection.conversion().steps().section().text());
    }

    /** Moon+'s file has it then, but the phone needn't have been there. */
    @Test
    void saysThatAPositionWasSentByGrimmory() {
        settings.getProgress().getExactToMoon().setEpub(true);
        saveSettings();
        synced(PLACE);
        assertThat(inspectOne().position().sentByGrimmory()).isFalse();
        grimmoryIsAt(cfi(LATER), percent(LATER), LATER_ON);
        controller.syncBook(bookId);

        assertThat(inspectOne().position().offset()).isEqualTo(35533);
        assertThat(inspectOne().position().sentByGrimmory()).isTrue();
    }

    @Test
    void saysThatADryRunTakesNothingOver() {
        settings.getRunning().setDryRun(true);
        saveSettings();
        moonIsAt(PLACE, 33.8, NOW);

        assertThat(inspectNow().dryRun()).isTrue();
    }

    /** As a sync does, see {@code MoonSyncChoicesDatabaseTest.aPlaceFromBeforeFilesHadTheirOwnCounts}. */
    @Test
    void aPlaceFromBeforeFilesHadTheirOwnIsThatOfTheBooksOnlyFile() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        transactionTemplate.executeWithoutResult(_ -> progressRepository.delete(progress()));
        moonIsAt(LATER, 34.3, NOW);

        MoonInspection inspection = inspectNow();

        assertThat(inspection.grimmory().file()).isNotNull().isEqualTo(inspection.grimmory().book());
        assertThat(inspection.grimmory().file().position()).isEqualTo(cfi(PLACE));
        assertThat(inspection.grimmory().inMoon()).isEqualTo(new MoonPoint(15, 0, 24956, true));
        assertThat(inspection.grimmory().text()).isNotNull();
    }

    @Test
    void readsMoonsHighlightsForItsRenderMode() {
        moonIsAt(PLACE, 33.8, NOW);
        String text = inspectNow().conversion().steps().chunk().text().after().substring(0, 20);
        String notes = String.join("\n", "1000", "indent:true", "trim:true", "#", "1", "Ulysses", "/Ulysses.epub", "/ulysses.epub", "15", "0", "24956",
                "20", "1996532479", String.valueOf(Instant.now().toEpochMilli()), "", "", text.replace("\n", "<BR>"), "0", "0", "0", "");
        store.write(NOTES, MoonAnnotationFile.parseText(notes).toBytes());

        MoonInspection inspection = inspectOne();

        assertThat(inspection.notesFile().text()).as("unpacked").isEqualTo(notes);
        assertThat(inspection.notesFile().error()).isNull();
        assertThat(inspection.renderMode().calibrated()).isTrue();
    }

    @Test
    void saysWhetherASyncTakesOverTheExactPlace() {
        moonIsAt(PLACE, 33.8, NOW);
        assertThat(inspectNow().exact()).isTrue();
        assertThat(inspectOne().synced()).isTrue();

        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        assertThat(inspectOne().exact()).isFalse();
        assertThat(inspectOne().conversion().steps().place()).as("found all the same").isNotNull();
    }

    // ---- What can't be worked out ----

    @Test
    void saysWhichStepLeadsNowhere() {
        moonIsAt(NOWHERE, 33.8, NOW);

        MoonInspection inspection = inspectNow();

        assertThat(inspection.conversion().steps().failure()).isEqualTo(Failure.NO_CHAPTER);
        assertThat(inspection.conversion().percent()).as("Moon+'s own").isEqualTo(33.8);
    }

    @Test
    void showsFilesThatCannotBeUnderstoodAndTheRestAllTheSame() {
        store.write("Ulysses.epub.po", "half a pos".getBytes(UTF_8));
        store.write(NOTES, "not a notes file".getBytes(UTF_8));
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);

        MoonInspection inspection = inspectNow();

        assertThat(inspection.positionFile().text()).isEqualTo("half a pos");
        assertThat(inspection.positionFile().error()).contains("half a pos");
        assertThat(inspection.position()).isNull();
        assertThat(inspection.notesFile().text()).isNull();
        assertThat(inspection.notesFile().error()).contains("zlib");
        assertThat(inspection.conversion()).isNull();
        assertThat(inspection.grimmory().inMoon()).isEqualTo(new MoonPoint(15, 0, 24956, true));
    }

    @Test
    void aPositionInAPdfIsNoneInAnEpub() {
        store.write("Ulysses.epub.po", "1738611943423*12:33.8%".getBytes(UTF_8));

        MoonInspection inspection = inspectNow();

        assertThat(inspection.position().page()).isEqualTo(12);
        assertThat(inspection.positionFile().error()).isEqualTo("It is a position in a PDF");
        assertThat(inspection.conversion()).isNull();
    }

    @Test
    void saysThatTheBookCannotBeRead() throws IOException {
        moonIsAt(PLACE, 33.8, NOW);
        Files.writeString(file, "not a book");

        MoonInspection inspection = inspectNow();

        assertThat(inspection.bookError()).isNotBlank();
        assertThat(inspection.position().chapter()).isEqualTo(15);
        assertThat(inspection.conversion()).as("a sync takes Moon+'s percentage").isEqualTo(new Conversion(null, null, 33.8));
    }

    @Test
    void saysWhyMoonsFolderCannotBeReadAndShowsGrimmorysSide() {
        synced(PLACE);
        factory().failure = Problem.UNREACHABLE;

        MoonInspection inspection = inspectOne();

        assertThat(inspection.problem()).isEqualTo(Problem.UNREACHABLE);
        assertThat(inspection.positionFile()).isNull();
        assertThat(inspection.state().moonPosition()).isEqualTo("1738611943423*15@0#24956:33.8%");
        assertThat(inspection.grimmory().inMoon()).isEqualTo(new MoonPoint(15, 0, 24956, true));
    }

    // ---- Every format that can be linked ----

    @ParameterizedTest
    @EnumSource(value = BookFileType.class, names = {"AZW3", "MOBI"})
    void followsThePlaceInAMobiBook(BookFileType type) throws IOException {
        String name = type == BookFileType.MOBI ? "Alice.mobi" : "Alice.azw";
        long fileId = addFile(name, type);
        try (InputStream book = getClass().getResourceAsStream("/moonsync/books/alice-azw.azw")) {
            Files.write(directory.resolve(name), type == BookFileType.MOBI ? Mobi6Half.bytes() : book.readAllBytes());
        }
        // moonsync/device/alice-azw.json, po-chapter-i-start
        moonIsAt(name, "5@0#0", 2.4, NOW);
        link();

        MoonInspection inspection = inspectOne();

        assertThat(inspection.bookFileId()).isEqualTo(fileId);
        assertThat(inspection.conversion().steps().failure()).isNull();
        assertThat(inspection.conversion().steps().chunk().text().after()).startsWith("I\u2014DOWN THE RABBIT-HOLE");
        assertThat(inspection.conversion().steps().section().text().after().strip()).startsWith("I\u2014DOWN THE RABBIT-HOLE");
        assertThat(inspection.conversion().steps().place().cfi()).startsWith("epubcfi(");
        assertThat(inspection.synced()).isTrue();
        assertThat(inspection.exact()).as("the switch for EPUB doesn't matter").isFalse();

        settings.getProgress().getExactToGrimmory().setMobi(true);
        saveSettings();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        MoonInspection synced = inspectOne();
        assertThat(synced.exact()).isTrue();
        assertThat(synced.grimmory().file().position()).isEqualTo(synced.conversion().steps().place().cfi());
        assertThat(synced.grimmory().text().after().strip()).startsWith("I\u2014DOWN THE RABBIT-HOLE");
        assertThat(synced.grimmory().inMoon()).isEqualTo(new MoonPoint(5, 0, 0, true));
    }

    /** Moon+ counts a PDF's pages from 0 (moonsync/device/cs-for-dummies-pdf.json), Grimmory from 1. */
    @Test
    void givesThePageOfAPdf() throws IOException {
        long fileId = addFile("Dummies.pdf", BookFileType.PDF);
        MadeUpPdf.write(directory.resolve("Dummies.pdf"), MadeUpPdf.PAGES);
        store.write("Dummies.pdf.po", "1738611943423*22:6.8%".getBytes(UTF_8));
        store.write("Dummies.pdf.an", packed("4321#A*#22#A1#a highlight"));
        grimmoryIsAt(fileId, "23", 6.8f, NOW);
        link();

        MoonInspection inspection = inspectOne();

        assertThat(inspection.positionFile().error()).isNull();
        assertThat(inspection.notesFile().text()).isEqualTo("4321#A*#22#A1#a highlight");
        assertThat(inspection.notesFile().error()).as("a PDF's highlights have a format of their own").isNull();
        assertThat(inspection.position().page()).isEqualTo(22);
        assertThat(inspection.conversion().page()).isEqualTo(23);
        assertThat(inspection.conversion().steps()).isNull();
        assertThat(inspection.conversion().percent()).isEqualTo(6.8);
        assertThat(inspection.bookError()).isNull();
        assertThat(inspection.grimmory().file().position()).isEqualTo("23");
        assertThat(inspection.grimmory().book()).as("PDFs don't share their place").isNull();
        assertThat(inspection.grimmory().pageInMoon()).isEqualTo(22);
        assertThat(inspection.synced()).isTrue();
        assertThat(inspection.exact()).as("the switch for EPUB doesn't matter").isFalse();
    }

    @Test
    void aPageThatThePdfDoesNotHaveLeadsNowhere() {
        addFile("Dummies.pdf", BookFileType.PDF);
        MadeUpPdf.write(directory.resolve("Dummies.pdf"), 10);
        store.write("Dummies.pdf.po", "1738611943423*22:6.8%".getBytes(UTF_8));
        link();

        assertThat(inspectOne().conversion()).as("a sync takes Moon+'s percentage").isEqualTo(new Conversion(null, null, 6.8));
        assertThat(inspectOne().bookError()).isNull();
    }

    @Test
    void saysThatAPdfCannotBeRead() throws IOException {
        addFile("Dummies.pdf", BookFileType.PDF);
        Files.writeString(directory.resolve("Dummies.pdf"), "not a PDF");
        store.write("Dummies.pdf.po", "1738611943423*22:6.8%".getBytes(UTF_8));
        link();

        assertThat(inspectOne().bookError()).isNotBlank();
        assertThat(inspectOne().conversion()).isEqualTo(new Conversion(null, null, 6.8));
    }

    // ---- Changes nothing ----

    @Test
    void leavesDriveAndGrimmoryUntouched() {
        settings.getProgress().getExactToMoon().setEpub(true);
        saveSettings();
        synced(PLACE);
        // Both sides have news, which any sync would act on.
        moonIsAt(LATER, 34.3, SOON);
        grimmoryIsAt(cfi(EVEN_LATER), percent(EVEN_LATER), LATER_ON);
        clearInvocations(hardcover, messaging, taskScheduler);
        List<Object> before = everything();

        assertThat(inspectOne().conversion()).isNotNull();
        factory().failure = Problem.FOLDER_NOT_SHARED;
        assertThat(inspectOne().problem()).isEqualTo(Problem.FOLDER_NOT_SHARED);
        factory().failure = null;

        assertThat(before.toString()).as("there is something to change").contains(cfi(EVEN_LATER), "15@0#24956");
        assertThat(everything()).isEqualTo(before);
        verifyNoInteractions(hardcover, messaging, taskScheduler);
    }

    /** What a sync could change on either side, or remember of it. */
    private List<Object> everything() {
        Stream<Object> stored = Stream.of("user_book_file_progress", "user_book_progress", "moon_sync_state", "moon_book_match", "moon_sync_history",
                "moon_sync_warning", "app_settings").map(this::rows);
        return Stream.concat(Stream.of(store.list(), store.spareFiles), stored).toList();
    }

    private String rows(String table) {
        List<?> rows = em.createNativeQuery("SELECT * FROM " + table).getResultList();
        assertThat(rows).as(table).isNotNull();
        return Arrays.deepToString(rows.toArray());
    }

    // ---- Who and when ----

    @Test
    void onlyForAdmins() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
        signIn(userId, false);

        assertThatThrownBy(() -> controller.inspectBook(bookId)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void nothingToShowWhileSyncIsOffOrNothingIsLinked() {
        assertThat(inspect()).as("not linked").isEmpty();
        moonIsAt(PLACE, 33.8, NOW);
        link();
        settings.getProgress().setEnabled(false);
        saveSettings();
        assertThat(inspectOne().synced()).as("shown also while progress isn't synced").isFalse();

        settings.getConnection().setEnabled(false);
        saveSettings();
        assertThat(inspect()).isEmpty();
    }

    private List<MoonInspection> inspect() {
        return controller.inspectBook(bookId);
    }

    private MoonInspection inspectOne() {
        List<MoonInspection> inspections = inspect();
        assertThat(inspections).hasSize(1);
        return inspections.getFirst();
    }

    /** Of a book that Moon+ has files of by now. */
    private MoonInspection inspectNow() {
        link();
        return inspectOne();
    }

    private static byte[] packed(String text) throws IOException {
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (DeflaterOutputStream out = new DeflaterOutputStream(packed)) {
            out.write(text.getBytes(UTF_8));
        }
        return packed.toByteArray();
    }
}
