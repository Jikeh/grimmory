package org.booklore.model.dto.moonsync;

import java.util.List;

/**
 * Part of the Moon+ sync history, newest first.
 *
 * @param next what to ask the next page with, or null after the last
 */
public record MoonSyncHistoryPage(List<MoonSyncHistoryEntry> entries, Long next) {

    public static final MoonSyncHistoryPage EMPTY = new MoonSyncHistoryPage(List.of(), null);
}
