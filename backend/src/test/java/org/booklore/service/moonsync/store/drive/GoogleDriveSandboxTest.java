package org.booklore.service.moonsync.store.drive;

import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The store against Google itself, in a folder made for it: {@code just api test-moon-drive-sandbox}. The folder must
 * hold a file named {@value #FILE}, uploaded by its owner, and nothing else. Never Moon+'s own folder: the tests write,
 * and stop before they do when they find any other file.
 */
@EnabledIfEnvironmentVariable(named = "MOON_SANDBOX_FOLDER_ID", matches = ".+")
class GoogleDriveSandboxTest {

    private static final String FILE = "SANDBOX.epub.po";

    private final GoogleDriveMoonStore store = new GoogleDriveMoonStore(
            new DriveClient(HttpClient.newHttpClient(), JsonMapper.builder().build(), Clock.systemUTC(), Thread::sleep, DriveClient.REQUEST_TIMEOUT,
                    System.getenv("MOON_SANDBOX_KEY_FILE")),
            System.getenv("MOON_SANDBOX_FOLDER_ID"));

    @BeforeEach
    void refuseAnyOtherFolder() {
        assertThat(store.list()).as("the files of the sandbox folder").extracting(MoonFile::name).containsExactly(FILE);
        assertThat(store.folder().writable()).as("the folder is shared as Editor").isTrue();
    }

    @Test
    void replacesTheContentUnderTheSameId() {
        String before = store.idOf(FILE).orElseThrow();
        Instant start = store.find(FILE).orElseThrow().modifiedAt();
        String content = "sandbox " + UUID.randomUUID();

        MoonFile written = store.write(FILE, content.getBytes(UTF_8));

        assertThat(store.idOf(FILE)).hasValue(before);
        assertThat(written.modifiedAt()).isAfter(start);
        assertThat(store.find(FILE)).hasValue(written);
        assertThat(store.list()).containsExactly(written);
        assertThat(store.read(FILE).orElseThrow()).asString(UTF_8).isEqualTo(content);
    }

    @Test
    void theModifiedTimeMovesEvenWhenTheContentIsTheSame() {
        MoonFile first = store.write(FILE, "same".getBytes(UTF_8));

        MoonFile second = store.write(FILE, "same".getBytes(UTF_8));

        assertThat(second.md5()).isEqualTo(first.md5());
        assertThat(second.modifiedAt()).isAfter(first.modifiedAt());
    }

    @Test
    void leavesAFileAloneThatChangedInTheMeantime() {
        MoonFile seen = store.write(FILE, "old".getBytes(UTF_8));
        store.write(FILE, "from Moon+".getBytes(UTF_8));

        assertThat(store.writeIfUnchanged(FILE, "new".getBytes(UTF_8), Optional.of(seen))).isEmpty();

        assertThat(store.read(FILE).orElseThrow()).asString(UTF_8).isEqualTo("from Moon+");
    }

    /**
     * A folder in a personal Google Drive: a service account has no storage for a file of its own. If this fails because Google
     * did take it, delete the file, and tell so in the switches guide.
     */
    @Test
    void cannotAddAFile() {
        assertThatThrownBy(() -> store.writeIfUnchanged("SANDBOX-NEW.epub.po", "new".getBytes(UTF_8), Optional.empty()))
                .isInstanceOfSatisfying(MoonStoreException.class, e -> assertThat(e.getProblem()).isEqualTo(Problem.NO_STORAGE));
    }

    @Test
    void aFileThatIsNotThereIsEmpty() {
        assertThat(store.find("Nothing.epub.po")).isEmpty();
        assertThat(store.read("Nothing.epub.po")).isEmpty();
    }
}
