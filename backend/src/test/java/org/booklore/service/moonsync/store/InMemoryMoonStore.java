package org.booklore.service.moonsync.store;

import org.booklore.service.moonsync.store.MoonStoreException.Problem;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** A {@link MoonStore} without Google Drive, for the Moon+ emulator and the sync tests. */
public final class InMemoryMoonStore implements MoonStore {

    private record Entry(MoonFile file, byte[] content) {
    }

    private final Clock clock;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    /** As on Google Drive, only Moon+ makes files: {@link #write} does that in its name, {@link #writeIfUnchanged} uses one of these up. */
    public int spareFiles = 100;
    /** Whether the folder is shared so that Grimmory may only look at it. */
    public boolean readOnly;

    public InMemoryMoonStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public List<MoonFile> list() {
        return entries.values().stream().map(Entry::file).toList();
    }

    @Override
    public Optional<MoonFile> find(String name) {
        return Optional.ofNullable(entries.get(name)).map(Entry::file);
    }

    @Override
    public Optional<byte[]> read(String name) {
        return Optional.ofNullable(entries.get(name)).map(entry -> entry.content().clone());
    }

    @Override
    public MoonFile write(String name, byte[] content) {
        MoonFile file = new MoonFile(name, clock.instant(), md5(content));
        entries.put(name, new Entry(file, content.clone()));
        return file;
    }

    @Override
    public Optional<MoonFile> writeIfUnchanged(String name, byte[] content, Optional<MoonFile> lastSeen) {
        if (readOnly) {
            throw new MoonStoreException(Problem.READ_ONLY, "The test asked for it");
        }
        if (!find(name).equals(lastSeen)) {
            return Optional.empty();
        }
        if (lastSeen.isEmpty()) {
            if (spareFiles == 0) {
                throw new MoonStoreException(Problem.NO_SPARE_FILES, "The test has none left");
            }
            spareFiles--;
        }
        return Optional.of(write(name, content));
    }

    @Override
    public Optional<MoonFile> renameIfUnchanged(MoonFile lastSeen, String name, byte[] content) {
        if (readOnly) {
            throw new MoonStoreException(Problem.READ_ONLY, "The test asked for it");
        }
        if (!find(lastSeen.name()).equals(Optional.of(lastSeen)) || find(name).isPresent()) {
            return Optional.empty();
        }
        entries.remove(lastSeen.name());
        return Optional.of(write(name, content));
    }

    @Override
    public int spareFiles() {
        return spareFiles;
    }

    /** Removes a file, as someone tidying the Drive folder would. */
    public void remove(String name) {
        entries.remove(name);
    }

    private static String md5(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
