package org.booklore.service.moonsync.position.epub;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/** What {@code just api test-moon-random} and {@code test-moon-phone-places} pass on in the environment. */
public final class CampaignSettings {

    private CampaignSettings() {
    }

    public static int number(String variable, int otherwise) {
        String value = System.getenv(variable);
        return value == null || value.isBlank() ? otherwise : Integer.parseInt(value);
    }

    /** The books of some kinds under the folder {@code MOON_RANDOM_BOOKS}; none when that isn't set. */
    public static List<Path> books(String extensions) throws IOException {
        String folder = System.getenv("MOON_RANDOM_BOOKS");
        if (folder == null || folder.isBlank()) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(Path.of(folder))) {
            return files.filter(file -> file.toString().toLowerCase(Locale.ROOT).matches(".*\\.(" + extensions + ")")).sorted().toList();
        }
    }

    /** Where the reports go, and what {@code tools/reader-cfi} reads and writes: {@code MOON_RANDOM_OUT}, if that is set. */
    public static Path out() throws IOException {
        String folder = System.getenv("MOON_RANDOM_OUT");
        return Files.createDirectories(folder == null || folder.isBlank() ? Path.of("build", "reports", "moon-random") : Path.of(folder));
    }
}
