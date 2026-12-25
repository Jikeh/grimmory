package org.booklore.model.dto.moonsync;

import java.util.List;

/**
 * What came of following Moon+'s position in Grimmory's reader.
 *
 * @param entries what was done or decided
 * @param place   where Grimmory is now, or null when it didn't take over a position
 */
public record MoonJump(List<MoonSyncHistoryEntry> entries, Place place) {

    public static final MoonJump NOWHERE = new MoonJump(List.of(), null);

    /** @param cfi null when only the percentage is known */
    public record Place(String cfi, String href, Float percent) {
    }
}
