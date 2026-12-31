package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.entity.UserBookFileProgressEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncNote;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.ReadStatus;
import org.booklore.service.moonsync.position.epub.Passages;
import org.booklore.service.moonsync.position.mobi.Mobi6Half;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;

/**
 * MOBI-family books through the facade, in both of their formats. The places are those of a phone's highlights
 * ({@code moonsync/device/alice-azw.json}); reading by turns is in the scenarios.
 */
@DatabaseTest
@ParameterizedClass(name = "{0}")
@EnumSource(MoonMobiDatabaseTest.Format.class)
class MoonMobiDatabaseTest extends MoonSyncDatabaseTest {

    /** Alice in each of them. */
    enum Format {
        AZW3("Alice.azw") {
            @Override
            byte[] bytes() throws IOException {
                try (InputStream book = MoonMobiDatabaseTest.class.getResourceAsStream("/moonsync/books/alice-azw.azw")) {
                    return book.readAllBytes();
                }
            }
        },
        MOBI6("Alice.mobi") {
            @Override
            byte[] bytes() {
                return Mobi6Half.bytes();
            }
        };

        final String fileName;

        Format(String fileName) {
            this.fileName = fileName;
        }

        abstract byte[] bytes() throws IOException;
    }

    private static final String TIRED = "5@0#24";
    private static final String REMARKABLE = "5@0#616";
    private static final String REMARKABLE_END = "5@0#2000";

    @Parameter
    private Format format;

    @Override
    String bookFileName() {
        return format.fileName;
    }

    @Override
    void restoreBook() throws IOException {
        Files.write(file, format.bytes());
    }

    // ---- From Moon+ ----

    @Test
    void takesOverMoonsExactPlace() {
        moonIsAt(REMARKABLE, 2.9, NOW);
        link();

        MoonSyncHistoryEntry entry = pullOne();

        assertThat(entry).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED, null);
        assertThat(textInReader()).startsWith("Therewasnothingsoveryremarkableinthat");
        assertThat(progress().getProgressPercent()).as("as Grimmory's reader counts it").isCloseTo(percent(REMARKABLE), within(0.06f));
        assertThat(bookProgress().getEpubProgress()).as("where the reader opens the book").isEqualTo(progress().getPositionData());
        assertThat(pull()).isEmpty();
    }

    /** The reader opens the book at the percentage then. */
    @Test
    void withItsSwitchOffOnlyThePercentageIsTakenOver() {
        settings.getProgress().getExactToGrimmory().setMobi(false);
        settings.getProgress().getExactToGrimmory().setEpub(true);
        saveSettings();
        moonIsAt(REMARKABLE, 2.9, NOW);
        link();

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note).containsExactly(MoonSyncResult.APPLIED, null);

        assertThat(progress().getPositionData()).isNull();
        assertThat(progress().getProgressPercent()).isCloseTo(percent(REMARKABLE), within(0.06f));
    }

    @Test
    void aPlaceThatIsNotInTheBookGivesThePercentageAndTheHistorySaysSo() {
        moonIsAt(NOWHERE, 47.1, NOW);
        link();

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(MoonSyncResult.APPLIED, MoonSyncNote.PERCENT_ONLY);

        assertThat(progress().getPositionData()).isNull();
        assertThat(progress().getProgressPercent()).isEqualTo(47.1f);
    }

    @Test
    void aBookThatCannotBeReadGivesThePercentage() throws IOException {
        moonIsAt(REMARKABLE, 2.9, NOW);
        link();
        Files.writeString(file, "not a book");

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(MoonSyncResult.APPLIED, MoonSyncNote.PERCENT_ONLY);

        assertThat(progress().getProgressPercent()).isEqualTo(2.9f);
    }

    // ---- To Moon+ ----

    @Test
    void sendsTheTopOfGrimmorysPage() {
        settings.getProgress().getExactToMoon().setMobi(true);
        saveSettings();
        synced(TIRED);
        grimmoryIsAt(page(REMARKABLE, REMARKABLE_END), percent(REMARKABLE_END), SOON);

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, null));

        assertThat(inMoon()).matches("\\d{13}\\*" + REMARKABLE + ":\\d+\\.\\d%").doesNotStartWith("1738611943423");
        assertThat(sync()).isEmpty();
    }

    /** A percentage alone would leave Moon+'s old place in the file. */
    @Test
    void withItsSwitchOffNothingIsSent() {
        settings.getProgress().getExactToMoon().setEpub(true);
        saveSettings();
        synced(TIRED);
        String before = inMoon();
        grimmoryIsAt(cfi(REMARKABLE), percent(REMARKABLE), SOON);

        assertThat(sync()).isEmpty();
        assertThat(inMoon()).isEqualTo(before);

        settings.getProgress().getExactToMoon().setMobi(true);
        saveSettings();
        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APPLIED);
        assertThat(inMoon()).contains("*" + REMARKABLE + ":");
    }

    @Test
    void aPlaceThatIsNotInTheBookIsNotSent() {
        settings.getProgress().getExactToMoon().setMobi(true);
        saveSettings();
        synced(TIRED);
        String before = inMoon();
        grimmoryIsAt("epubcfi(/6/998!/4/2/1:0)", 50, SOON);

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.UNRESOLVABLE));
        assertThat(inMoon()).isEqualTo(before);
    }

    /** Each of a book's files has a place of its own, and goes by the switches for its own format. */
    @Test
    void anEpubOfTheSameBookIsSyncedApartFromIt() throws IOException {
        settings.getProgress().getExactToMoon().setMobi(true);
        saveSettings();
        long epub = addFile("Ulysses.epub", BookFileType.EPUB);
        try (InputStream book = getClass().getResourceAsStream("/moonsync/books/ulysses.epub")) {
            Files.write(directory.resolve("Ulysses.epub"), book.readAllBytes());
        }
        moonIsAt("Ulysses.epub", PLACE, 33.8, YESTERDAY);
        moonIsAt(TIRED, 2.4, NOW);
        link();

        assertThat(pull()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APPLIED, MoonSyncResult.APPLIED);
        assertThat(textInReader()).startsWith("Alicewasbeginningtogetverytired");
        UserBookFileProgressEntity inEpub = progressRepository.findByUserIdAndBookFileId(userId, epub).orElseThrow();
        assertThat(inEpub.getPositionData()).as("exact places are off for EPUB").isNull();
        assertThat(inEpub.getProgressPercent()).isCloseTo(33.8f, within(2f));

        grimmoryIsAt(cfi(REMARKABLE), percent(REMARKABLE), SOON);
        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));
        assertThat(inMoon()).contains("*" + REMARKABLE + ":");
        assertThat(store.read("Ulysses.epub.po")).hasValueSatisfying(untouched ->
                assertThat(new String(untouched, UTF_8)).isEqualTo("1738611943423*" + PLACE + ":33.8%"));
    }

    /** Grimmory only knows its percentage then: the place of the EPUB, which was read last, isn't one in the MOBI book. */
    @Test
    void readingInKoreaderSendsNothing() {
        settings.getProgress().getExactToMoon().setMobi(true);
        saveSettings();
        synced(TIRED);
        String before = inMoon();
        grimmoryIsAt(addAnotherFile(BookFileType.EPUB), "epubcfi(/6/2!/4/2,/1:0,/3:5)", 80, SOON);

        inKoreader("/body/DocFragment[2]/body/p[3]/text().0", 0.5f);

        assertThat(progress().getPositionData()).isNull();
        assertThat(progress().getProgressPercent()).isEqualTo(50);
        sync();
        assertThat(inMoon()).isEqualTo(before);
        assertThat(controller.getWarnings().books()).as("nothing is wrong").isEmpty();
    }

    @Test
    void whatWasReadInKoreaderIsNotUndoneByAnOlderPlaceInMoon() {
        synced(TIRED);
        moonIsAt(REMARKABLE, 2.9, NOW.plusMillis(5));
        inKoreader("/body/DocFragment[2]/body/p[3]/text().0", 1);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);

        assertThat(progress().getProgressPercent()).isEqualTo(100);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
    }

    // ---- Steps ----

    /** Without blanks. */
    private String textInReader() {
        return Passages.of(file).inReader(progress().getPositionData());
    }

    private String inMoon() {
        return new String(store.read(MoonFile.positionName(bookFileName())).orElseThrow(), UTF_8);
    }
}
