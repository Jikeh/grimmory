package org.booklore.service.moonsync.store;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Moon+'s own folder, as far as tests may touch it: the files of the phone's test books. The others are the user's reading, so
 * they aren't listed, and reading or writing one fails. Of a test book, only the position is written.
 */
public final class TestBooksStore implements MoonStore {

    private final MoonStore folder;
    private final Set<String> testBooks;

    /** @param testBooks file names, as in {@code tools/moon-device/test_books.txt} */
    public TestBooksStore(MoonStore folder, Set<String> testBooks) {
        this.folder = folder;
        this.testBooks = testBooks;
    }

    @Override
    public List<MoonFile> list() {
        return folder.list().stream().filter(file -> isOfTestBook(file.name())).toList();
    }

    @Override
    public Optional<MoonFile> find(String name) {
        return folder.find(checked(name));
    }

    @Override
    public Optional<byte[]> read(String name) {
        return folder.read(checked(name));
    }

    @Override
    public MoonFile write(String name, byte[] content) {
        return folder.write(checkedPosition(name), content);
    }

    @Override
    public Optional<MoonFile> writeIfUnchanged(String name, byte[] content, Optional<MoonFile> lastSeen) {
        return folder.writeIfUnchanged(checkedPosition(name), content, lastSeen);
    }

    @Override
    public int spareFiles() {
        return folder.spareFiles();
    }

    private boolean isOfTestBook(String name) {
        return MoonFile.bookFileName(name).filter(testBooks::contains).isPresent();
    }

    private String checked(String name) {
        if (!isOfTestBook(name)) {
            throw new IllegalArgumentException(name + " is not a test book's");
        }
        return name;
    }

    private String checkedPosition(String name) {
        if (!MoonFile.isPosition(name)) {
            throw new IllegalArgumentException(name + " is not a position");
        }
        return checked(name);
    }
}
