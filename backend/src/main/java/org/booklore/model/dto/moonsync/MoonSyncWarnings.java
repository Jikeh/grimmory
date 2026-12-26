package org.booklore.model.dto.moonsync;

import java.util.List;

/**
 * What is wrong with Moon+ sync right now, newest first.
 *
 * @param general about every book
 * @param books   about one book file each
 */
public record MoonSyncWarnings(List<MoonSyncWarning> general, List<MoonSyncWarning> books) {

    public static final MoonSyncWarnings NONE = new MoonSyncWarnings(List.of(), List.of());
}
