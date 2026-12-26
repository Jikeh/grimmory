package org.booklore.service.moonsync;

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
 * book, and every EPUB in the folder {@code MOON_SCENARIO_BOOKS}, if that is set.
 */
@DatabaseTest
@ParameterizedClass(name = "{0}")
@MethodSource("books")
class EmulatedMoonScenariosDatabaseTest extends EmulatedPhoneScenariosDatabaseTest {

    static Stream<ScenarioBook> books() throws URISyntaxException, IOException {
        Path ulysses = Path.of(EmulatedMoonScenariosDatabaseTest.class.getResource("/moonsync/books/ulysses.epub").toURI());
        ScenarioBook madeUp = ScenarioBook.madeUp(Files.createTempDirectory("moon-scenarios"));
        String chosen = System.getenv("MOON_SCENARIO_BOOKS");
        Stream<Path> more = chosen == null || chosen.isBlank() ? Stream.empty() : ScenarioBook.in(Path.of(chosen)).stream();
        return Stream.concat(Stream.of(ScenarioBook.of(ulysses).verified(), madeUp), more.map(ScenarioBook::ofChosen));
    }
}
