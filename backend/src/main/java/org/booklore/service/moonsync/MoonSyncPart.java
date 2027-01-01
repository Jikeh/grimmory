package org.booklore.service.moonsync;

import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.enums.BookFileType;

import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;

/** What Moon+ sync can do for every book, each behind a switch. */
enum MoonSyncPart {
    PROGRESS,
    HIGHLIGHTS_TO_GRIMMORY,
    HIGHLIGHTS_TO_MOON,
    HIGHLIGHT_FILES,
    DELETE_IN_GRIMMORY,
    DELETE_IN_MOON,
    PDF_HIGHLIGHTS_TO_MOON;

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
        }
        if (MoonHighlightService.makesFiles(settings)) {
            on.add(HIGHLIGHT_FILES);
        }
        if (MoonHighlightService.deletesHere(settings)) {
            on.add(DELETE_IN_GRIMMORY);
        }
        if (MoonHighlightService.deletesInMoon(settings)) {
            on.add(DELETE_IN_MOON);
        }
        if (settings.getHighlights().isToMoon() && settings.getHighlights().isPdfToMoon()) {
            on.add(PDF_HIGHLIGHTS_TO_MOON);
        }
        return on;
    }

    /** Whether a sync of every book can write to Moon+, as things are now. */
    static boolean writesToMoon(MoonSyncSettings settings) {
        return MoonBookLinkService.isActive(settings) && !settings.getRunning().isDryRun()
                && (settings.getHighlights().isToMoon() || !sentFormats(settings).isEmpty());
    }

    /** The formats that Grimmory's positions are sent in, if sync is on. */
    static Set<BookFileType> sentFormats(MoonSyncSettings settings) {
        return MoonBookLinkService.SYNCABLE.stream().filter(type -> MoonProgressService.isSent(type, settings)).collect(Collectors.toSet());
    }
}
