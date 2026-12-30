package org.booklore.service.moonsync;

import org.booklore.model.dto.settings.MoonSyncSettings;

import java.util.EnumSet;
import java.util.Set;

/** What Moon+ sync can do for every book, each behind a switch. */
enum MoonSyncPart {
    PROGRESS,
    HIGHLIGHTS_TO_GRIMMORY,
    HIGHLIGHTS_TO_MOON,
    HIGHLIGHT_FILES,
    DELETE_IN_GRIMMORY,
    DELETE_IN_MOON;

    /** Those that are on, as things are now: none while sync is off. */
    static Set<MoonSyncPart> on(MoonSyncSettings settings) {
        Set<MoonSyncPart> on = EnumSet.noneOf(MoonSyncPart.class);
        if (!MoonBookLinkService.isActive(settings)) {
            return on;
        }
        if (settings.getProgress().isEnabled()) {
            on.add(PROGRESS);
        }
        if (settings.getHighlights().isToGrimmory()) {
            on.add(HIGHLIGHTS_TO_GRIMMORY);
        }
        if (settings.getHighlights().isToMoon()) {
            on.add(HIGHLIGHTS_TO_MOON);
            if (settings.getHighlights().isCreateMoonFiles()) {
                on.add(HIGHLIGHT_FILES);
            }
        }
        if (MoonHighlightService.deletesHere(settings)) {
            on.add(DELETE_IN_GRIMMORY);
        }
        if (MoonHighlightService.deletesInMoon(settings)) {
            on.add(DELETE_IN_MOON);
        }
        return on;
    }
}
