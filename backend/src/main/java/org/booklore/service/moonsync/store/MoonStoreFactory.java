package org.booklore.service.moonsync.store;

/** Opens Moon+'s folder. Opening asks nothing of the other side, so it can't fail; using the store can. */
public interface MoonStoreFactory {

    MoonStore open(MoonConnection connection);

    /**
     * Tries the connection from scratch, with nothing remembered from earlier.
     *
     * @throws MoonStoreException when it doesn't work
     */
    FolderInfo inspect(MoonConnection connection);

    /**
     * @param account  who opens the folder: the address it must be shared with
     * @param writable whether that account may change files
     */
    record FolderInfo(String account, String folderName, boolean writable, int positionFiles, int notesFiles) {
    }
}
