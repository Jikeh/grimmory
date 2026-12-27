package org.booklore.service.moonsync;

import org.booklore.service.moonsync.emulator.DeviceMoonReader;
import org.booklore.service.moonsync.emulator.MoonPage;
import org.booklore.service.moonsync.emulator.MoonPassage;
import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.TestBooksStore;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The scenarios with Moon+ itself, on a real phone and with its own folder on Google Drive: {@code just api test-moon-phone-highlights}.
 * On the one page where the driver knows the places of two sentences.
 */
@DatabaseTest
@EnabledIfEnvironmentVariable(named = RealPhone.DRIVER, matches = ".+")
class PhoneMoonHighlightScenariosDatabaseTest extends MoonHighlightScenariosDatabaseTest {

    private static final int CHAPTER = 2;

    @Override
    Path book() {
        return connect().fileOf("TEST - Pride Prejudice.epub");
    }

    @Override
    MoonStore folder() {
        return connect().folder();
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

    /** The tests may only write positions to Moon+'s own folder ({@link TestBooksStore}). */
    @Override
    void sendToMoon() {
        assumeTrue(false, "Would write the test book's highlight file in Moon+'s own folder");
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
