package org.booklore.service.moonsync.store.drive;

import org.booklore.service.moonsync.store.MoonStoreException;

/** Drive's 409: a file with the new file's id exists already. */
final class DriveConflictException extends MoonStoreException {

    DriveConflictException(String message) {
        super(Problem.UNEXPECTED, message);
    }
}
