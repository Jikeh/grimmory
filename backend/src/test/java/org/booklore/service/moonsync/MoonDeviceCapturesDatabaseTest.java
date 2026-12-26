package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.service.moonsync.position.epub.DeviceCaptures;
import org.booklore.service.moonsync.position.epub.Passages;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * Every position that Moon+ on a real phone wrote in a MOBI-family book, brought to Grimmory and sent back. The MOBI6 book isn't
 * committed: it is used when {@code MOON_LOCAL_BOOKS} has it.
 */
@DatabaseTest
@ParameterizedClass(name = "{0}")
@MethodSource("books")
class MoonDeviceCapturesDatabaseTest extends MoonSyncDatabaseTest {

    /** In both books, and none of the captures: 30% into them. */
    private static final String ELSEWHERE = "7@0#1000";

    @Parameter
    private DeviceCaptures phone;

    static Stream<DeviceCaptures> books() {
        return Stream.of("alice-azw", "alice-mobi").map(DeviceCaptures::of);
    }

    @Override
    String bookFileName() {
        return phone.bookName();
    }

    @Override
    void restoreBook() throws IOException {
        Files.copy(phone.book(), file);
    }

    @BeforeEach
    @Override
    void setUp() throws IOException {
        assumeThat(phone.book()).as("%s (not committed; set MOON_LOCAL_BOOKS to a folder holding it)", phone).isNotNull();
        super.setUp();
        setExact(settings.getProgress().getExactToMoon(), true);
        saveSettings();
    }

    @AfterEach
    @Override
    void cleanUp() {
        if (phone.book() != null) {
            super.cleanUp();
        }
    }

    @Test
    void whatThePhoneWroteComesHereAndGoesBack() {
        assertThat(phone.positions()).hasSizeGreaterThanOrEqualTo(3);
        Passages passages = Passages.of(phone.book());
        Instant at = NOW;
        for (DeviceCaptures.Position captured : phone.positions()) {
            MoonPosition.Epub moon = captured.parsed();
            String place = MoonPlace.keyOf(moon);
            neverRead();
            at = at.plus(Duration.ofHours(1));
            drive.advance(Duration.between(drive.instant(), at));
            store.write(positionName(), captured.raw().getBytes(UTF_8));
            link();

            assertThat(pull()).as(captured.id()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                    .containsExactly(tuple(MoonSyncResult.APPLIED, null));
            String here = progress().getPositionData();
            assertThat(passages.distance(here, moon.chapter(), moon.split(), moon.offset(), 0)).as("%s is at \"%s\"", captured.id(), passages.inReader(here))
                    .isPresent();
            float percent = progress().getProgressPercent();

            send(ELSEWHERE, cfi(ELSEWHERE), percent(ELSEWHERE), at.plusSeconds(60));
            send(place, here, percent, at.plusSeconds(120));
            assertThat(inMoon().percent() == 100).as("%s is the end of the book", captured.id()).isEqualTo(moon.percent() == 100);
        }
    }

    private void send(String place, String cfi, float percent, Instant at) {
        grimmoryIsAt(cfi, percent, at);
        assertThat(sync()).as(place).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, null));
        assertThat(MoonPlace.keyOf(inMoon())).isEqualTo(place);
    }

    private void neverRead() {
        historyRepository.deleteAll();
        progressRepository.deleteAll();
        bookProgressRepository.deleteAll();
        forgetState();
    }

    private String positionName() {
        return MoonFile.positionName(bookFileName());
    }

    private MoonPosition.Epub inMoon() {
        return (MoonPosition.Epub) MoonPosition.parse(new String(store.read(positionName()).orElseThrow(), UTF_8));
    }
}
