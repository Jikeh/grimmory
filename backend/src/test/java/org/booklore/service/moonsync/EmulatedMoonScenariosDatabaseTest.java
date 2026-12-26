package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.settings.MoonSyncSettings.DeviceId;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.service.moonsync.emulator.EmulatedMoonReader;
import org.booklore.service.moonsync.emulator.MoonPage;
import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.emulator.MoonReader.PromptAnswer;
import org.booklore.service.moonsync.emulator.MoonSettings;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * The scenarios with the emulated Moon+ and its folder in memory: {@code just api test-moon-scenarios}. With Ulysses, a made-up
 * book, and every EPUB in the folder {@code MOON_SCENARIO_BOOKS}, if that is set.
 */
@DatabaseTest
@ParameterizedClass(name = "{0}")
@MethodSource("books")
class EmulatedMoonScenariosDatabaseTest extends MoonScenariosDatabaseTest {

    private static final String PHONE = "1738611943423";

    static Stream<ScenarioBook> books() throws URISyntaxException, IOException {
        Path ulysses = Path.of(EmulatedMoonScenariosDatabaseTest.class.getResource("/moonsync/books/ulysses.epub").toURI());
        ScenarioBook madeUp = ScenarioBook.madeUp(Files.createTempDirectory("moon-scenarios"));
        String chosen = System.getenv("MOON_SCENARIO_BOOKS");
        Stream<Path> more = chosen == null || chosen.isBlank() ? Stream.empty() : ScenarioBook.in(Path.of(chosen)).stream();
        return Stream.concat(Stream.of(ScenarioBook.of(ulysses).verified(), madeUp), more.map(ScenarioBook::of));
    }

    @Override
    MoonStore folder() {
        return store;
    }

    @Override
    MoonReader phone() {
        return new EmulatedMoonReader(folder, drive, PHONE, MoonSettings.likeThePhone());
    }

    /** Less than the 5 minutes for which Moon+ doesn't upload the same place again. */
    @Override
    void timePasses() {
        drive.advance(Duration.ofMinutes(1));
    }

    @Override
    Instant now() {
        return drive.instant();
    }

    /** The emulator goes to the character. */
    @Override
    int tolerance() {
        return 0;
    }

    // ---- What only the emulator can be set up for ----

    /** The other half of the matrix is in the scenarios. A phone was seen to ignore its own ID, so this isn't what to expect. */
    @ParameterizedTest
    @EnumSource(DeviceId.class)
    void aMoonThatDoesNotIgnoreItsOwnDeviceIdAsksEitherWay(DeviceId mode) {
        emulated().changeSettings(MoonSettings.likeThePhone().withIgnoreOwnDeviceId(false));

        assertThatThePhoneAsks(mode, true);
    }

    /** Back and forth, all over the book. */
    @Test
    void readingByTurnsKeepsBothAtTheSamePassage() {
        List<String> places = book.spread(17);
        assertThat(places).hasSize(17);
        bothAt(places.getFirst());
        for (int i = 1; i < places.size(); i += 2) {
            readHere(places.get(i * 5 % 17));
            stopReadingHere();
            assertSamePassage();
            assertThePhoneFollows();

            readOnPhone(places.get((i + 1) * 5 % 17));
            assertTakenOver(sync());
            assertSamePassage();
        }
    }

    /** Where Moon+'s lines are far apart, it gives the second one on the page as its place. */
    @Test
    void thePhoneCanGiveTheNextLineAsItsPlace() {
        emulated().changeSettings(MoonSettings.likeThePhone().withLargeLineSpacing(true));
        String top = book.at(40);
        timePasses();
        phone.open(onPhone);
        phone.readTo(pageOnPhone(top).withSecondLineOffset(offset(top) + 45));
        phone.close();
        link();
        assertThat(placeInMoon()).isEqualTo(after(top, 45));

        assertTakenOver(pull());

        assertSamePassage();
        assertThat(book.passages().distance(progress().getPositionData(), pageOnPhone(top).chapter(), pageOnPhone(top).split(), offset(top), ONE_LINE))
                .as("a line from the top").isPresent();
    }

    /** Sent to a place, Moon+ shows the line that it is in, and says that the line's start is where it is. */
    @Test
    void thePhoneCanGiveTheStartOfTheLineItWasSentToAsItsPlace() {
        bothAt(book.at(20));
        readHere(after(book.at(60), 45));
        stopReadingHere();
        String read = progress().getPositionData();
        timePasses();
        phone.open(onPhone);
        phone.answerPrompt(PromptAnswer.OK);
        MoonPage shown = emulated().page();
        phone.readTo(MoonPage.of(shown.chapter(), shown.split(), shown.offset() - 45, shown.percent()));
        phone.close();

        assertThat(sync()).isEmpty();
        assertThat(openReader()).isEmpty();
        assertThat(progress().getPositionData()).isEqualTo(read);
        assertSamePassage(ONE_LINE);
    }

    /** After more than 5 minutes Moon+ uploads the same place again. */
    @Test
    void thePhoneUploadingItsPlaceAgainIsNoNews() {
        bothAt(book.at(40));
        MoonFile before = folder.find(positionName()).orElseThrow();
        long entries = historyRepository.count();
        drive.advance(Duration.ofMinutes(6));
        phone.open(onPhone);
        phone.close();
        assertThat(folder.find(positionName()).orElseThrow().modifiedAt()).isAfter(before.modifiedAt());

        assertThat(sync()).isEmpty();
        assertThat(openReader()).isEmpty();
        assertThat(historyRepository.count()).isEqualTo(entries);
    }

    /** Moon+ takes the first character of a book for no place at all. A cover comes after it, so there the phone does ask. */
    @Test
    void thePhoneDoesNotAskAboutTheStartOfTheBook() {
        bothAt(book.at(20));
        readHere(book.at(40));
        stopReadingHere();
        assertThePhoneFollows();
        String place = placeInMoon();
        timePasses();
        readPage(userId, bookFileId, cfi(START), 0);
        transactionTemplate.executeWithoutResult(_ -> progress().setLastReadTime(now()));
        stopReadingHere();
        assumeThat(placeInMoon()).as("%s starts with a picture", book).isEqualTo(START);

        timePasses();
        phone.open(onPhone);
        assertThat(phone.isPromptShown()).isFalse();
        assertThat(emulated().page().offset()).isEqualTo(offset(place));
        drive.advance(Duration.ofMinutes(6));
        phone.close();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.STALE));
        assertThat(progress().getProgressPercent()).isCloseTo(0, within(1f));
    }

    private EmulatedMoonReader emulated() {
        return (EmulatedMoonReader) phone;
    }

    private long offset(String place) {
        return pageOnPhone(place).offset();
    }
}
