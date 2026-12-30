package org.booklore.service.moonsync;

import org.booklore.config.AppProperties;
import org.booklore.service.moonsync.emulator.DeviceMoonReader;
import org.booklore.service.moonsync.emulator.DeviceMoonReader.KnownPage;
import org.booklore.service.moonsync.emulator.MoonBook;
import org.booklore.service.moonsync.store.MoonConnection;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.TestBooksStore;
import org.booklore.service.moonsync.store.drive.GoogleDriveMoonStoreFactory;
import org.springframework.util.DigestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.stream.Collectors;

/**
 * The phone that {@code just api test-moon-phone} connects to, through the environment, and the folder that its Moon+ syncs to.
 * Of both, only the test books are touched.
 *
 * @param books folder of the test books, the same files as on the phone
 */
record RealPhone(URI driver, String token, TestBooksStore folder, Set<String> testBooks, Path books) {

    /** By the checksum of the book, and so of any copy of it. */
    private static final Map<String, KnownPage> KNOWN_PAGES = Map.of(
            "b52fcdc76be669ae496db119754e9ee5", DeviceMoonReader.PRIDE_PAGE,
            "965b2ed6ca222ac2aba86242bc2ece3a", DeviceMoonReader.ALICE_AZW_PAGE,
            "109e218f83f6f894a741c61976dc19e3", DeviceMoonReader.ALICE_MOBI_PAGE);
    /** Set when there is a phone. */
    static final String DRIVER = "MOON_PHONE_DRIVER";
    private static final Map<String, String> FRONT_MATTER_TITLES = Map.of(
            "TEST - Alices Adventures in Wonderland AZW.azw", "Alice's Adventures in Wonderland",
            "TEST - Alices Adventures in Wonderland MOBI.mobi", "Alice\u2019s Adventures in Wonderland");

    static RealPhone connect() throws IOException {
        Set<String> testBooks;
        try (var lines = Files.lines(Path.of(System.getenv("MOON_PHONE_TEST_BOOKS")))) {
            testBooks = lines.map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("#")).collect(Collectors.toUnmodifiableSet());
        }
        if (!testBooks.stream().allMatch(name -> name.startsWith("TEST - "))) {
            throw new IllegalStateException("Not only test books in " + testBooks);
        }
        return new RealPhone(URI.create(System.getenv(DRIVER)), System.getenv("MOON_PHONE_TOKEN"),
                new TestBooksStore(onDrive(System.getenv("MOON_PHONE_KEY_FILE"), System.getenv("MOON_PHONE_FOLDER_ID")), testBooks), testBooks,
                Path.of(System.getenv("MOON_PHONE_BOOKS")));
    }

    static MoonStore onDrive(String keyFile, String folderId) {
        return new GoogleDriveMoonStoreFactory(HttpClient.newHttpClient(), JsonMapper.builder().build(), new AppProperties())
                .open(new MoonConnection(folderId, keyFile));
    }

    /** Moon+ just started, so that it uploads any place, also the last one. */
    DeviceMoonReader reader(IntFunction<String> chapterTitles) {
        DeviceMoonReader reader = DeviceMoonReader.at(driver, token, folder, testBooks, chapterTitles);
        reader.forceStop();
        return reader;
    }

    /**
     * The folder, where the highlight file of one book may be written, too: one with a {@link #knownPageOf}. The user agreed to that for Pride and Prejudice
     * on 2026-12-28, and for the two Alices on 2026-12-31. A copy of one needs their OK, too, before it is named.
     */
    MoonStore withHighlightsOf(String name) throws IOException {
        knownPageOf(name);
        return folder.withHighlightsOf(name);
    }

    /** Where the driver can highlight in a book. */
    KnownPage knownPageOf(String name) throws IOException {
        KnownPage page = KNOWN_PAGES.get(DigestUtils.md5DigestAsHex(Files.readAllBytes(fileOf(name))));
        if (page == null) {
            throw new IllegalStateException("Nobody measured where there is a passage in " + name);
        }
        return page;
    }

    Path fileOf(String name) {
        return books.resolve(name);
    }

    static MoonBook onPhone(String name) {
        return onPhone(name, 0);
    }

    /** @param sizeBytes only matters for highlights, and only to the emulator */
    static MoonBook onPhone(String name, long sizeBytes) {
        return new MoonBook("/sdcard/Books/MoonReader/TEST/" + name, name, sizeBytes);
    }

    /** What Moon+'s chapter list calls the text before the first chapter: by its captures ({@code moonsync/device}), the book's title. */
    static Optional<String> titleOfFrontMatter(String name) {
        return Optional.ofNullable(FRONT_MATTER_TITLES.get(name));
    }

    /** The EPUBs, MOBI-family books and PDFs to use, by name, separated by {@code |}. */
    static List<String> chosenBooks() {
        return List.of(chosen().orElse("TEST - ULYSSES.epub").split("\\|"));
    }

    /** As it was given, for tests that use one book. */
    static Optional<String> chosen() {
        return Optional.ofNullable(System.getenv("MOON_PHONE_CHOSEN_BOOKS")).filter(chosen -> !chosen.isBlank());
    }
}
