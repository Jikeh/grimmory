package org.booklore.model.dto.moonsync;

import org.booklore.model.enums.MoonSyncDirection;

import java.time.Instant;
import java.util.List;

/**
 * A book's highlights that sync deleted in the last 30 days, the last one first.
 *
 * @param restorable whether they can be brought back now: not in a dry run
 */
public record MoonDeletedHighlights(boolean restorable, List<Highlight> highlights) {

    public static final MoonDeletedHighlights NONE = new MoonDeletedHighlights(false, List.of());

    /**
     * @param direction where sync deleted it: in Moon+ when someone had deleted it here
     * @param note      null without one
     * @param deletedAt when sync did
     * @param keptUntil how long it can be brought back
     */
    public record Highlight(long id, MoonSyncDirection direction, String text, String color, String style, String note, String chapterTitle, Instant deletedAt,
                            Instant keptUntil) {
    }
}
