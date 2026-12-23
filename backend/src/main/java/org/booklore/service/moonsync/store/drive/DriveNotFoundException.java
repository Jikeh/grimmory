package org.booklore.service.moonsync.store.drive;

import org.booklore.service.moonsync.store.MoonStoreException;

/** Drive's 404. What it means depends on what was asked for, so {@link GoogleDriveMoonStore} handles it. */
final class DriveNotFoundException extends MoonStoreException {

    DriveNotFoundException(String message) {
        super(Problem.UNEXPECTED, message);
    }
}
