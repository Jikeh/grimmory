package org.booklore.service.moonsync;

import org.booklore.service.moonsync.emulator.DeviceMoonReader;
import org.booklore.service.moonsync.emulator.MoonPage;
import org.booklore.service.moonsync.emulator.MoonPassage;
import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.util.DigestUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * The scenarios with Moon+ itself, on a real phone and with its own folder on Google Drive: {@code just api test-moon-phone-highlights}.
 * On the one page where the driver knows the places of two sentences.
 */
@DatabaseTest
@EnabledIfEnvironmentVariable(named = RealPhone.DRIVER, matches = ".+")
class PhoneMoonHighlightScenariosDatabaseTest extends MoonHighlightScenariosDatabaseTest {

    private static final String BOOK = RealPhone.chosen().orElse("TEST - Pride Prejudice.epub");
    /** The checksum of Pride and Prejudice, and so of any copy of it. */
    private static final String CONTENT = "b52fcdc76be669ae496db119754e9ee5";
    private static final int CHAPTER = 2;

    @Override
    Path book() {
        return connect().fileOf(BOOK);
    }

    /** The user agreed on 2026-12-28 that the highlight file of Pride and Prejudice is written there. A copy of it needs their OK, too, before it is named. */
    @Override
    MoonStore folder() {
        try {
            if (!DigestUtils.md5DigestAsHex(Files.readAllBytes(book())).equals(CONTENT)) {
                throw new IllegalStateException(BOOK + " is no copy of Pride and Prejudice");
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return connect().folder().withHighlightsOf(BOOK);
    }

    @Override
    MoonReader phone() {
        return connect().reader(chapter -> converter.chapterTitle(chapter).orElseThrow());
    }

    private static RealPhone connect() {
        try {
            return RealPhone.connect();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Google's clock and this one can be a bit apart, and Grimmory keeps the time of a change in whole seconds. */
    @Override
    void timePasses() {
        MoonScenariosDatabaseTest.sleep(Duration.ofSeconds(3));
    }

    @Override
    MoonPassage first() {
        return DeviceMoonReader.LIZZY;
    }

    @Override
    MoonPassage second() {
        return DeviceMoonReader.FORTNIGHT;
    }

    @Override
    MoonPage page() {
        return MoonPage.of(CHAPTER, 0, 0, 0);
    }
}
