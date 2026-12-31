package org.booklore.service.moonsync;

import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;

/**
 * The scenarios with Moon+ itself, on a real phone and with its own folder on Google Drive: {@code just api test-moon-phone}.
 * It takes about two minutes for each, in which nobody can use the phone.
 */
@DatabaseTest
@EnabledIfEnvironmentVariable(named = RealPhone.DRIVER, matches = ".+")
@ParameterizedClass(name = "{0}")
@MethodSource("books")
class PhoneMoonScenariosDatabaseTest extends MoonScenariosDatabaseTest {

    /** In characters: at most a page to turn from the start of a chapter. */
    private static final int NEAR_START_OF_CHAPTER = 2500;

    private RealPhone real;

    static Stream<ScenarioBook> books() throws IOException {
        RealPhone real = RealPhone.connect();
        return RealPhone.chosenBooks().stream().map(name -> ScenarioBook.of(real.fileOf(name), NEAR_START_OF_CHAPTER).verified());
    }

    @Override
    MoonStore folder() throws IOException {
        real = RealPhone.connect();
        return real.folder();
    }

    @Override
    MoonReader phone() {
        if (book.isPdf()) {
            return real.reader(ScenarioBook.titlesByPage(book.path())::get);
        }
        return real.reader(chapter -> converter.chapterTitle(chapter).or(() -> RealPhone.titleOfFrontMatter(bookFileName()))
                .orElseThrow(() -> new IllegalStateException("What does Moon+ call chapter " + chapter + " of " + book + "? Add it to RealPhone")));
    }

    /** Google's clock and this one can be a bit apart, and Grimmory keeps the time of reading in whole seconds. */
    @Override
    void timePasses() {
        sleep(Duration.ofSeconds(3));
    }

    @Override
    Instant now() {
        return Instant.now();
    }

    @Override
    boolean isOnPhone(String moonFileName) {
        return real.testBooks().contains(moonFileName);
    }

    @Override
    int tolerance() {
        return ONE_LINE;
    }
}
