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
    HIGHLIGHTS_FAILED,
    /** Grimmory's highlights couldn't be written. Until they are, or there is nothing to send any more. */
    HIGHLIGHTS_NOT_SENT,
    /** Grimmory's highlights wait for Moon+ to make its highlight file of the book. Until it has, or Grimmory may make it, or there are none any more. */
    HIGHLIGHTS_WAITING,
    /** A highlight can't be sent because of a bookmark or another highlight that starts there in Moon+. Until none is in the way. */
    HIGHLIGHT_BLOCKED;

    /** Whether it is about every book, not one. */
    public boolean isGeneral() {
        return this == FOLDER_UNAVAILABLE || this == SYNC_ALL_FAILED;
    }

    /** Whether it is about sending Grimmory's position, or highlights. */
    public boolean isAboutSending() {
        return this == PUSH_FAILED || this == PUSH_SKIPPED || isAboutHighlights() && this != HIGHLIGHTS_FAILED;
    }

    /** Whether it is about highlights, not progress. */
    public boolean isAboutHighlights() {
        return this == HIGHLIGHTS_FAILED || this == HIGHLIGHTS_NOT_SENT || this == HIGHLIGHTS_WAITING || this == HIGHLIGHT_BLOCKED;
    }
}
