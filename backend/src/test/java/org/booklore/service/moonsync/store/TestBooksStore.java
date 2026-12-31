package org.booklore.service.moonsync.store;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Moon+'s own folder, as far as tests may touch it: the files of the phone's test books. The others are the user's reading, so
 * they aren't listed, and reading or writing one fails. Of a test book, only the position is written, and its highlights if a test says so.
 */
public final class TestBooksStore implements MoonStore {

    private final MoonStore folder;
    private final Set<String> testBooks;
    private final Set<String> highlighted;

    /** @param testBooks file names, as in {@code tools/moon-device/test_books.txt} */
    public TestBooksStore(MoonStore folder, Set<String> testBooks) {
        this(folder, testBooks, Set.of());
    }

    private TestBooksStore(MoonStore folder, Set<String> testBooks, Set<String> highlighted) {
        this.folder = folder;
        this.testBooks = testBooks;
        this.highlighted = highlighted;
    }

    /** The same folder, where the highlight file of one test book may be written, too. */
    public TestBooksStore withHighlightsOf(String testBook) {
        return new TestBooksStore(folder, testBooks, Set.of(testBook));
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
        return folder.write(checkedForWriting(name), content);
    }

    @Override
    public Optional<MoonFile> writeIfUnchanged(String name, byte[] content, Optional<MoonFile> lastSeen) {
        return folder.writeIfUnchanged(checkedForWriting(name), content, lastSeen);
    }

    @Override
    public Optional<MoonFile> renameIfUnchanged(MoonFile lastSeen, String name, byte[] content) {
        checkedForWriting(lastSeen.name());
        return folder.renameIfUnchanged(lastSeen, checkedForWriting(name), content);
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

    private String checkedForWriting(String name) {
        if (!MoonFile.isPosition(name) && highlighted.stream().noneMatch(book -> MoonFile.notesName(book).equals(name))) {
            throw new IllegalArgumentException(name + " is not a position");
        }
        return checked(name);
    }
}
