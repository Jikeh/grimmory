package org.booklore.model.dto.moonsync;

import java.util.List;

/**
 * What someone can decide about a book's sync, by the entry of the history that says what was done. One per book file at
 * most in each.
 *
 * @param skipped  Moon+'s positions that were left alone, until someone chooses a side or reads on in either
 * @param undoable the last positions taken over from Moon+ that weren't undone
 */
public record MoonSyncChoices(List<MoonSyncHistoryEntry> skipped, List<MoonSyncHistoryEntry> undoable) {

    public static final MoonSyncChoices NONE = new MoonSyncChoices(List.of(), List.of());
}
