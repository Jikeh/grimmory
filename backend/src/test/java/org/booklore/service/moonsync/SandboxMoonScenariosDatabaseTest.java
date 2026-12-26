package org.booklore.service.moonsync;

import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The scenarios with the emulated Moon+ and a real folder on Google Drive, the one of {@code GoogleDriveSandboxTest}:
 * {@code just api test-moon-scenarios-drive-sandbox}. Never Moon+'s own folder: it stops when it finds any other file.
 */
@DatabaseTest
@EnabledIfEnvironmentVariable(named = "MOON_SANDBOX_FOLDER_ID", matches = ".+")
@ParameterizedClass(name = "{0}")
@MethodSource("oneBook")
class SandboxMoonScenariosDatabaseTest extends EmulatedMoonScenariosDatabaseTest {

    static Stream<ScenarioBook> oneBook() throws IOException {
        return Stream.of(ScenarioBook.madeUp(Files.createTempDirectory("moon-sandbox")));
    }

    /** Google lets a service account change this file, which the folder's owner made, but not add one. */
    @Override
    String bookFileName() {
        return "SANDBOX.epub";
    }

    @Override
    MoonStore folder() {
        MoonStore sandbox = RealPhone.onDrive(System.getenv("MOON_SANDBOX_KEY_FILE"), System.getenv("MOON_SANDBOX_FOLDER_ID"));
        assertThat(sandbox.list()).as("the files of the sandbox folder").extracting(MoonFile::name).containsExactly(positionName());
        return sandbox;
    }

    /** Google's clock and this one can be a bit apart, and Grimmory keeps the time of reading in whole seconds. */
    @Override
    void timePasses() {
        super.timePasses();
        sleep(Duration.ofSeconds(3));
    }

    @Override
    Instant now() {
        return Instant.now();
    }
}
