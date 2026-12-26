package org.booklore.service.moonsync.store;

import lombok.Getter;

/** Moon+'s folder couldn't be used. The message is for the log; {@link Problem} is what the user is told. */
@Getter
public class MoonStoreException extends RuntimeException {

    public enum Problem {
        /** No service-account file is set, neither in the settings nor in the environment. */
        CREDENTIALS_NOT_SET,
        /** The service-account file isn't there or can't be read. */
        CREDENTIALS_NOT_FOUND,
        /** The file isn't a service account's key. */
        CREDENTIALS_INVALID,
        /** Google doesn't accept the key. */
        CREDENTIALS_REJECTED,
        FOLDER_NOT_SET,
        /** There is no such folder, or it isn't shared with the service account: Google doesn't say which. */
        FOLDER_NOT_SHARED,
        /** The id is a file's. */
        NOT_A_FOLDER,
        /** The service account may read but not write. */
        READ_ONLY,
        /** There is no spare file left to make a new one from, see {@link MoonStore#spareFiles}. */
        NO_SPARE_FILES,
        /** Only in old entries of the history, from before there were spare files: a service account can't add files. */
        NO_STORAGE,
        /** The service account's Google Cloud project doesn't have the Drive API turned on. */
        DRIVE_API_DISABLED,
        RATE_LIMITED,
        /** Google can't be reached, or keeps failing. */
        UNREACHABLE,
        UNEXPECTED;

        /** Whether no book can be synced then, not only the one at hand. */
        public boolean affectsEveryBook() {
            return switch (this) {
                case CREDENTIALS_NOT_SET, CREDENTIALS_NOT_FOUND, CREDENTIALS_INVALID, CREDENTIALS_REJECTED, FOLDER_NOT_SET, FOLDER_NOT_SHARED,
                     NOT_A_FOLDER, DRIVE_API_DISABLED, RATE_LIMITED, UNREACHABLE -> true;
                case READ_ONLY, NO_SPARE_FILES, NO_STORAGE, UNEXPECTED -> false;
            };
        }
    }

    private final Problem problem;

    public MoonStoreException(Problem problem, String message) {
        this(problem, message, null);
    }

    public MoonStoreException(Problem problem, String message, Throwable cause) {
        super(message, cause);
        this.problem = problem;
    }
}
