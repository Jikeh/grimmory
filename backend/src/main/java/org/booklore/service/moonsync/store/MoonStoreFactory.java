package org.booklore.service.moonsync.store;

/** Opens Moon+'s folder. Opening asks nothing of the other side, so it can't fail; using the store can. */
public interface MoonStoreFactory {

    MoonStore open(MoonConnection connection);

    /**
     * Who opens the folder: the address it must be shared with. Known without asking the other side.
     *
     * @throws MoonStoreException when there are no usable credentials
     */
    String account(MoonConnection connection);

    /**
     * Tries the connection from scratch, with nothing remembered from earlier.
     *
     * @throws MoonStoreException when it doesn't work
     */
    FolderInfo inspect(MoonConnection connection);

    /**
     * @param writable whether the account may change files
     */
    record FolderInfo(String folderName, boolean writable, int positionFiles, int notesFiles) {
    }
}
