package org.booklore.service.moonsync.store;

import org.booklore.service.moonsync.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/** What every {@link MoonStore} does, so that tests with the in-memory one say something about Google Drive. */
public abstract class MoonStoreContract {

    protected static final Instant START = Instant.parse("2026-11-20T20:00:00Z");

    protected final MutableClock clock = new MutableClock(START);
    protected MoonStore store;

    protected abstract MoonStore newStore();

    @BeforeEach
    void createStore() {
        store = newStore();
    }

    @Test
    void aMissingFileIsEmpty() {
        assertThat(store.find("Book.epub.po")).isEmpty();
        assertThat(store.read("Book.epub.po")).isEmpty();
        assertThat(store.list()).isEmpty();
    }

    @Test
    void reportsContentModifiedTimeAndChecksum() {
        MoonFile written = store.write("Book.epub.po", bytes("abc"));

        assertThat(written).isEqualTo(new MoonFile("Book.epub.po", START, "900150983cd24fb0d6963f7d28e17f72"));
        assertThat(store.find("Book.epub.po")).contains(written);
        assertThat(store.list()).containsExactly(written);
        assertThat(content("Book.epub.po")).isEqualTo("abc");
    }

    @Test
    void writingTheSameContentStillMovesTheModifiedTime() {
        MoonFile first = store.write("Book.epub.po", bytes("abc"));
        clock.advance(Duration.ofMinutes(1));
        MoonFile second = store.write("Book.epub.po", bytes("abc"));

        assertThat(second.modifiedAt()).isEqualTo(START.plusSeconds(60));
        assertThat(second.md5()).isEqualTo(first.md5());
        assertThat(store.list()).containsExactly(second);
    }

    @Test
    void contentIsCopiedInAndOut() {
        byte[] content = bytes("abc");
        store.write("Book.epub.po", content);
        content[0] = 'x';
        store.read("Book.epub.po").orElseThrow()[1] = 'x';

        assertThat(content("Book.epub.po")).isEqualTo("abc");
    }

    @Test
    void namesAreExact() {
        store.write("It's a \\ book.epub.po", bytes("abc"));

        assertThat(store.find("It's a \\ book.epub.po")).isPresent();
        assertThat(store.find("it's a \\ book.epub.po")).isEmpty();
    }

    @Test
    void writesAFileThatIsAsItWasLastSeen() {
        MoonFile seen = store.write("Book.epub.po", bytes("old"));
        clock.advance(Duration.ofMinutes(1));

        Optional<MoonFile> written = store.writeIfUnchanged("Book.epub.po", bytes("new"), Optional.of(seen));

        assertThat(written).isEqualTo(store.find("Book.epub.po")).isPresent();
        assertThat(content("Book.epub.po")).isEqualTo("new");
    }

    @Test
    void leavesAFileAloneThatMoonChangedInTheMeantime() {
        MoonFile seen = store.write("Book.epub.po", bytes("old"));
        clock.advance(Duration.ofMinutes(1));
        store.write("Book.epub.po", bytes("from Moon+"));

        assertThat(store.writeIfUnchanged("Book.epub.po", bytes("new"), Optional.of(seen))).isEmpty();
        assertThat(content("Book.epub.po")).isEqualTo("from Moon+");
    }

    @Test
    void createsAFileOnlyWhileThereIsNone() {
        assertThat(store.writeIfUnchanged("Book.epub.po", bytes("first"), Optional.empty())).isPresent();
        assertThat(store.writeIfUnchanged("Book.epub.po", bytes("second"), Optional.empty())).isEmpty();
        assertThat(content("Book.epub.po")).isEqualTo("first");
    }

    @Test
    void aFileGetsAnotherNameAndContentAtOnce() {
        MoonFile seen = store.write("Old.epub.po", bytes("old"));
        clock.advance(Duration.ofMinutes(1));

        Optional<MoonFile> renamed = store.renameIfUnchanged(seen, "New.epub.po", bytes("abc"));

        assertThat(renamed).contains(new MoonFile("New.epub.po", START.plusSeconds(60), "900150983cd24fb0d6963f7d28e17f72"));
        assertThat(store.list()).containsExactly(renamed.orElseThrow());
        assertThat(content("New.epub.po")).isEqualTo("abc");
    }

    @Test
    void aFileThatMoonChangedInTheMeantimeKeepsItsName() {
        MoonFile seen = store.write("Old.epub.po", bytes("old"));
        clock.advance(Duration.ofMinutes(1));
        store.write("Old.epub.po", bytes("from Moon+"));

        assertThat(store.renameIfUnchanged(seen, "New.epub.po", bytes("new"))).isEmpty();
        assertThat(store.list()).extracting(MoonFile::name).containsExactly("Old.epub.po");
        assertThat(content("Old.epub.po")).isEqualTo("from Moon+");
    }

    @Test
    void aNameThatIsTakenStaysWithItsFile() {
        MoonFile seen = store.write("Old.epub.po", bytes("old"));
        moonWrites("New.epub.po", "from Moon+");

        assertThat(store.renameIfUnchanged(seen, "New.epub.po", bytes("new"))).isEmpty();
        assertThat(content("Old.epub.po")).isEqualTo("old");
        assertThat(content("New.epub.po")).isEqualTo("from Moon+");
    }

    /** Takes no spare file. */
    protected void moonWrites(String name, String content) {
        store.write(name, bytes(content));
    }

    protected String content(String name) {
        return new String(store.read(name).orElseThrow(), UTF_8);
    }

    protected static byte[] bytes(String text) {
        return text.getBytes(UTF_8);
    }
}
