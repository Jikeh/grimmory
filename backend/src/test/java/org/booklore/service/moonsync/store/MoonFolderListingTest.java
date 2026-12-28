package org.booklore.service.moonsync.store;

import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MoonFolderListingTest {

    private static final MoonConnection CONNECTION = new MoonConnection("folder", null);

    private final InMemoryMoonStore store = new InMemoryMoonStore(Clock.systemUTC());
    private final FakeMoonStoreFactory factory = new FakeMoonStoreFactory(store);
    private final MoonFolderListing listing = new MoonFolderListing(factory);

    @Test
    void listsTheFolderOnceForPagesOpenedInARow() {
        store.write("A.epub.po", "1".getBytes(UTF_8));

        assertThat(listing.recent(CONNECTION)).hasSize(1);
        store.write("B.epub.po", "1".getBytes(UTF_8));

        assertThat(listing.recent(CONNECTION)).hasSize(1);
        assertThat(factory.opened).isEqualTo(1);
    }

    @Test
    void aRefreshIsSeenByThePagesOpenedAfterIt() {
        listing.recent(CONNECTION);
        store.write("A.epub.po", "1".getBytes(UTF_8));

        assertThat(listing.refresh(CONNECTION)).hasSize(1);
        assertThat(listing.recent(CONNECTION)).hasSize(1);
        assertThat(factory.opened).isEqualTo(2);
    }

    @Test
    void aListingThatIsTooOldIsReadAnew() {
        listing.recent(CONNECTION);
        store.write("A.epub.po", "1".getBytes(UTF_8));

        assertThat(listing.notOlderThan(Duration.ofMinutes(1), CONNECTION)).isEmpty();
        assertThat(listing.notOlderThan(Duration.ZERO, CONNECTION)).hasSize(1);
        assertThat(listing.recent(CONNECTION)).hasSize(1);
        assertThat(factory.opened).isEqualTo(2);
    }

    @Test
    void aFailureIsNotTriedAgainHoweverOldTheListingMayBe() {
        factory.failure = Problem.UNREACHABLE;
        assertThatThrownBy(() -> listing.recent(CONNECTION)).isInstanceOf(MoonStoreException.class);

        assertThatThrownBy(() -> listing.notOlderThan(Duration.ZERO, CONNECTION)).extracting("problem").isEqualTo(Problem.UNREACHABLE);

        assertThat(factory.opened).isEqualTo(1);
    }

    @Test
    void anotherConnectionIsAnotherFolder() {
        listing.recent(CONNECTION);

        listing.recent(new MoonConnection("other", null));

        assertThat(factory.opened).isEqualTo(2);
    }

    @Test
    void aFailureIsNotTriedAgainForEveryPageButARefreshTries() {
        factory.failure = Problem.UNREACHABLE;
        assertThatThrownBy(() -> listing.recent(CONNECTION)).isInstanceOf(MoonStoreException.class);
        assertThatThrownBy(() -> listing.recent(CONNECTION)).extracting("problem").isEqualTo(Problem.UNREACHABLE);
        assertThat(factory.opened).isEqualTo(1);

        factory.failure = null;
        assertThat(listing.refresh(CONNECTION)).isEmpty();
    }

    @Test
    void theSpareFilesAreCountedAnewButAFailureIsNotTriedAgainEachTime() {
        assertThat(listing.spareFiles(CONNECTION)).isEqualTo(100);
        store.spareFiles = 99;
        assertThat(listing.spareFiles(CONNECTION)).isEqualTo(99);

        factory.failure = Problem.UNREACHABLE;
        assertThatThrownBy(() -> listing.spareFiles(CONNECTION)).isInstanceOf(MoonStoreException.class);
        assertThatThrownBy(() -> listing.spareFiles(CONNECTION)).extracting("problem").isEqualTo(Problem.UNREACHABLE);
        assertThat(factory.opened).isEqualTo(3);
    }
}
