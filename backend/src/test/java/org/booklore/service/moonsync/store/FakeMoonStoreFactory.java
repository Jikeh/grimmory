package org.booklore.service.moonsync.store;

/** One folder for every connection. Set a failure and nothing can be read. */
public final class FakeMoonStoreFactory implements MoonStoreFactory {

    public static final String ACCOUNT = "sync@example.iam.gserviceaccount.com";

    public MoonStore store;
    public MoonStoreException.Problem failure;
    /** The credentials are fine, the folder isn't. */
    public MoonStoreException.Problem folderFailure;
    public int opened;

    public FakeMoonStoreFactory(MoonStore store) {
        this.store = store;
    }

    @Override
    public MoonStore open(MoonConnection connection) {
        opened++;
        failIfAsked();
        return store;
    }

    @Override
    public String account(MoonConnection connection) {
        failIfAsked();
        return ACCOUNT;
    }

    @Override
    public FolderInfo inspect(MoonConnection connection) {
        failIfAsked();
        if (folderFailure != null) {
            throw new MoonStoreException(folderFailure, "The test asked for " + folderFailure);
        }
        return new FolderInfo(connection.folderId(), true, store.list().size(), 0);
    }

    private void failIfAsked() {
        if (failure != null) {
            throw new MoonStoreException(failure, "The test asked for " + failure);
        }
    }
}
