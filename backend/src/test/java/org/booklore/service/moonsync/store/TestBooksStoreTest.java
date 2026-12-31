package org.booklore.service.moonsync.store;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.Optional;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestBooksStoreTest {

    private static final byte[] CONTENT = "position".getBytes(UTF_8);

    private final InMemoryMoonStore folder = new InMemoryMoonStore(Clock.systemUTC());
    private final TestBooksStore store = new TestBooksStore(folder, Set.of("TEST - Book.epub"));

    @BeforeEach
    void fillTheFolder() {
        folder.write("TEST - Book.epub.po", CONTENT);
        folder.write("TEST - Book.epub.an", CONTENT);
        folder.write("Mine.epub.po", CONTENT);
        folder.write("Mine - TEST - Book.epub.po", CONTENT);
    }

    @Test
    void onlyShowsTheTestBooks() {
        assertThat(store.list()).extracting(MoonFile::name).containsExactlyInAnyOrder("TEST - Book.epub.po", "TEST - Book.epub.an");
        assertThat(store.read("TEST - Book.epub.po")).hasValue(CONTENT);
        assertThat(store.find("TEST - Book.epub.an")).isPresent();
    }

    @Test
    void refusesEveryOtherBook() {
        assertThatThrownBy(() -> store.read("Mine.epub.po")).hasMessageContaining("Mine.epub.po");
        assertThatThrownBy(() -> store.find("Mine.epub.po")).hasMessageContaining("Mine.epub.po");
        assertThatThrownBy(() -> store.write("Mine.epub.po", CONTENT)).hasMessageContaining("Mine.epub.po");
        assertThatThrownBy(() -> store.writeIfUnchanged("Mine.epub.po", CONTENT, Optional.empty())).hasMessageContaining("Mine.epub.po");
    }

    @Test
    void onlyWritesPositions() {
        MoonFile seen = store.find("TEST - Book.epub.po").orElseThrow();
        assertThat(store.writeIfUnchanged("TEST - Book.epub.po", "new".getBytes(UTF_8), Optional.of(seen))).isPresent();
        assertThat(folder.read("TEST - Book.epub.po")).hasValue("new".getBytes(UTF_8));

        assertThatThrownBy(() -> store.write("TEST - Book.epub.an", CONTENT)).hasMessageContaining("not a position");
    }

    @Test
    void onlyRenamesATestBooksPositionToAnotherTestBooks() {
        TestBooksStore both = new TestBooksStore(folder, Set.of("TEST - Book.epub", "TEST - Other.epub"));
        MoonFile position = folder.find("TEST - Book.epub.po").orElseThrow();

        assertThatThrownBy(() -> both.renameIfUnchanged(position, "Mine too.epub.po", CONTENT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> both.renameIfUnchanged(folder.write("Mine.epub.po", CONTENT), "TEST - Other.epub.po", CONTENT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(both.renameIfUnchanged(position, "TEST - Other.epub.po", CONTENT)).isPresent();
    }

    @Test
    void writesTheHighlightsOfOneTestBookThatWasNamed() {
        TestBooksStore withHighlights = new TestBooksStore(folder, Set.of("TEST - Book.epub", "TEST - Other.epub")).withHighlightsOf("TEST - Book.epub");

        withHighlights.write("TEST - Book.epub.an", "new".getBytes(UTF_8));

        assertThat(folder.read("TEST - Book.epub.an")).hasValue("new".getBytes(UTF_8));
        assertThatThrownBy(() -> withHighlights.write("TEST - Other.epub.an", CONTENT)).hasMessageContaining("not a position");
        assertThatThrownBy(() -> withHighlights.write("Mine.epub.an", CONTENT)).hasMessageContaining("not a position");
        assertThatThrownBy(() -> new TestBooksStore(folder, Set.of()).withHighlightsOf("Mine.epub").write("Mine.epub.an", CONTENT))
                .hasMessageContaining("not a test book");
    }
}
