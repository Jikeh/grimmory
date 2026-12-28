package org.booklore.service.moonsync.store;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** The files in Moon+'s folder, remembered for a few minutes so that opening a page doesn't list it each time. */
@Component
@RequiredArgsConstructor
public class MoonFolderListing {

    private static final Duration KEEP = Duration.ofMinutes(3);
    /** A failure takes a while to happen, with all its retries: pages opened right after don't wait for it again. */
    private static final Duration KEEP_FAILURE = Duration.ofSeconds(30);


    private record Listing(List<MoonFile> files, MoonStoreException failure, Instant readAt) {
    }

    private final MoonStoreFactory storeFactory;

    private final Cache<MoonConnection, Listing> listings = Caffeine.newBuilder()
            .maximumSize(1)
            .expireAfter(Expiry.<MoonConnection, Listing>writing((_, listing) -> listing.failure() == null ? KEEP : KEEP_FAILURE))
            .build();

    private final Cache<MoonConnection, MoonStoreException> spareFailures = Caffeine.newBuilder().maximumSize(1).expireAfterWrite(KEEP_FAILURE).build();

    /** The files as they are now. */
    public List<MoonFile> refresh(MoonConnection connection) {
        Listing listing = load(connection);
        listings.put(connection, listing);
        return filesOf(listing);
    }

    /** The files as they were at most a few minutes ago. */
    public List<MoonFile> recent(MoonConnection connection) {
        return filesOf(listings.get(connection, this::load));
    }

    /** {@link #recent}, but as they were no longer ago than this. A failure is remembered as there. */
    public List<MoonFile> notOlderThan(Duration age, MoonConnection connection) {
        Listing known = listings.getIfPresent(connection);
        boolean isGoodEnough = known != null && (known.failure() != null || known.readAt().isAfter(Instant.now().minus(age)));
        return isGoodEnough ? filesOf(known) : refresh(connection);
    }

    /** To be read again, as a file was added. */
    public void forget() {
        listings.invalidateAll();
    }

    /** {@link MoonStore#spareFiles}, as they are now. Only a failure is remembered, as that of {@link #recent}. */
    public int spareFiles(MoonConnection connection) {
        MoonStoreException failure = spareFailures.getIfPresent(connection);
        if (failure != null) {
            throw new MoonStoreException(failure.getProblem(), failure.getMessage(), failure);
        }
        try {
            return storeFactory.open(connection).spareFiles();
        } catch (MoonStoreException e) {
            spareFailures.put(connection, e);
            throw e;
        }
    }

    private Listing load(MoonConnection connection) {
        Instant now = Instant.now();
        try {
            return new Listing(List.copyOf(storeFactory.open(connection).list()), null, now);
        } catch (MoonStoreException e) {
            return new Listing(List.of(), e, now);
        }
    }

    private static List<MoonFile> filesOf(Listing listing) {
        if (listing.failure() != null) {
            throw new MoonStoreException(listing.failure().getProblem(), listing.failure().getMessage(), listing.failure());
        }
        return listing.files();
    }
}
