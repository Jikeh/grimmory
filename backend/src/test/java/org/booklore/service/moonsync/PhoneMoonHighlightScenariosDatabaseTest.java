package org.booklore.service.moonsync;

import org.booklore.service.moonsync.emulator.DeviceMoonReader.KnownPage;
import org.booklore.service.moonsync.emulator.MoonPage;
import org.booklore.service.moonsync.emulator.MoonPassage;
import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;

/**
 * The scenarios with Moon+ itself, on a real phone and with its own folder on Google Drive: {@code just api test-moon-phone-highlights}.
 * On the one page of the book where the driver knows the places of two passages.
 */
@DatabaseTest
@EnabledIfEnvironmentVariable(named = RealPhone.DRIVER, matches = ".+")
class PhoneMoonHighlightScenariosDatabaseTest extends MoonHighlightScenariosDatabaseTest {

    private static final String BOOK = RealPhone.chosen().orElse("TEST - Pride Prejudice.epub");

    @Override
    Path book() {
        return connect().fileOf(BOOK);
    }

    @Override
    MoonStore folder() throws IOException {
        return connect().withHighlightsOf(BOOK);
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
        return knownPage().first();
    }

    @Override
    MoonPassage second() {
        return knownPage().second();
    }

    @Override
    MoonPage page() {
        return knownPage().page();
    }

    private static KnownPage knownPage() {
        try {
            return connect().knownPageOf(BOOK);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
