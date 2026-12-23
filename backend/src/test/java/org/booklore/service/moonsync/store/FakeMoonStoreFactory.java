package org.booklore.service.moonsync.store;

/** One folder for every connection. Set a failure and nothing can be read. */
public final class FakeMoonStoreFactory implements MoonStoreFactory {

    public MoonStore store;
    public MoonStoreException.Problem failure;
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
    public FolderInfo inspect(MoonConnection connection) {
        failIfAsked();
        return new FolderInfo("sync@example.iam.gserviceaccount.com", connection.folderId(), true, store.list().size(), 0);
    }

    private void failIfAsked() {
        if (failure != null) {
            throw new MoonStoreException(failure, "The test asked for " + failure);
        }
    }
}
