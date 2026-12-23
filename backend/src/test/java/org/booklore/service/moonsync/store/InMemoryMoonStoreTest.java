package org.booklore.service.moonsync.store;

import org.booklore.service.moonsync.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class InMemoryMoonStoreTest {

    private static final Instant START = Instant.parse("2026-11-20T20:00:00Z");

    private final MutableClock clock = new MutableClock(START);
    private final MoonStore store = new InMemoryMoonStore(clock);

    @Test
    void aMissingFileIsEmpty() {
        assertThat(store.find("Book.epub.po")).isEmpty();
        assertThat(store.read("Book.epub.po")).isEmpty();
        assertThat(store.list()).isEmpty();
    }

    @Test
    void reportsContentModifiedTimeAndChecksum() {
        MoonFile written = store.write("Book.epub.po", "abc".getBytes(UTF_8));

        assertThat(written).isEqualTo(new MoonFile("Book.epub.po", START, "900150983cd24fb0d6963f7d28e17f72"));
        assertThat(store.find("Book.epub.po")).contains(written);
        assertThat(store.list()).containsExactly(written);
        assertThat(store.read("Book.epub.po")).hasValueSatisfying(bytes -> assertThat(bytes).asString(UTF_8).isEqualTo("abc"));
    }

    @Test
    void writingTheSameContentStillMovesTheModifiedTime() {
        MoonFile first = store.write("Book.epub.po", "abc".getBytes(UTF_8));
        clock.advance(Duration.ofMinutes(1));
        MoonFile second = store.write("Book.epub.po", "abc".getBytes(UTF_8));

        assertThat(second.modifiedAt()).isEqualTo(START.plusSeconds(60));
        assertThat(second.md5()).isEqualTo(first.md5());
        assertThat(store.list()).containsExactly(second);
    }

    @Test
    void contentIsCopiedInAndOut() {
        byte[] content = "abc".getBytes(UTF_8);
        store.write("Book.epub.po", content);
        content[0] = 'x';
        store.read("Book.epub.po").orElseThrow()[1] = 'x';

        assertThat(store.read("Book.epub.po").orElseThrow()).asString(UTF_8).isEqualTo("abc");
    }
}
