package org.booklore.service.moonsync;

import org.booklore.service.moonsync.position.mobi.Mobi6Half;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * The scenarios with the emulated Moon+ and its folder in memory: {@code just api test-moon-scenarios}. With Ulysses, a made-up
 * EPUB, Alice as KF8 and as MOBI6, a made-up PDF, and every EPUB, MOBI-family book and PDF in the folder {@code MOON_SCENARIO_BOOKS}, if
 * that is set.
 */
@DatabaseTest
@ParameterizedClass(name = "{0}")
@MethodSource("books")
class EmulatedMoonScenariosDatabaseTest extends EmulatedPhoneScenariosDatabaseTest {

    static Stream<ScenarioBook> books() throws IOException {
        Path folder = Files.createTempDirectory("moon-scenarios");
        Path mobi6 = Files.write(folder.resolve("alice.mobi"), Mobi6Half.bytes());
        Path pdf = MadeUpPdf.write(folder.resolve("made-up.pdf"), MadeUpPdf.PAGES);
        Stream<ScenarioBook> always = Stream.concat(Stream.of(ScenarioBook.madeUp(folder), ScenarioBook.of(pdf).verified()),
                Stream.of(committed("ulysses.epub"), committed("alice-azw.azw"), mobi6).map(book -> ScenarioBook.of(book).verified()));
        String chosen = System.getenv("MOON_SCENARIO_BOOKS");
        Stream<Path> more = chosen == null || chosen.isBlank() ? Stream.empty() : ScenarioBook.in(Path.of(chosen)).stream();
        return Stream.concat(always, more.map(ScenarioBook::ofChosen));
    }

    private static Path committed(String name) {
        try {
            return Path.of(EmulatedMoonScenariosDatabaseTest.class.getResource("/moonsync/books/" + name).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
