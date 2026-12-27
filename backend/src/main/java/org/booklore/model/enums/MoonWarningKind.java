package org.booklore.model.enums;

/** What is wrong with Moon+ sync, by what puts it right. */
public enum MoonWarningKind {
    /** Moon+'s folder can't be used. Until it can. */
    FOLDER_UNAVAILABLE,
    /** Syncing all books broke off for another reason, which the log has. Until that works. */
    SYNC_ALL_FAILED,
    /** Moon+'s position couldn't be looked at. Until it can. */
    PULL_FAILED,
    /** Moon+'s position was left alone. Until someone chooses a side, or reads on. */
    POSITION_SKIPPED,
    /** Grimmory's position couldn't be written. Until it is, or there is nothing to send any more. */
    PUSH_FAILED,
    /** Grimmory's position can't be given in Moon+. Until one can be sent, or there is nothing to send any more. */
    PUSH_SKIPPED,
    /** Moon+'s highlights couldn't be looked at. Until they can. */
    HIGHLIGHTS_FAILED;

    /** Whether it is about every book, not one. */
    public boolean isGeneral() {
        return this == FOLDER_UNAVAILABLE || this == SYNC_ALL_FAILED;
    }

    /** Whether it is about sending Grimmory's position. */
    public boolean isAboutSending() {
        return this == PUSH_FAILED || this == PUSH_SKIPPED;
    }

    /** Whether it is about highlights, not progress. */
    public boolean isAboutHighlights() {
        return this == HIGHLIGHTS_FAILED;
    }
}
