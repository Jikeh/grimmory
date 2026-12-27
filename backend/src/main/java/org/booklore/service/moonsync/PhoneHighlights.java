package org.booklore.service.moonsync;

import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** The notes in Moon+'s file that show how the phone counts characters. */
final class PhoneHighlights {

    private PhoneHighlights() {
    }

    /**
     * Without the highlights that Grimmory added: they fit the way that Grimmory took for the phone's then, and would confirm it for good.
     *
     * @param known of the highlights that both sides have
     */
    static List<MoonAnnotationRecord> of(List<MoonAnnotationRecord> records, List<MoonHighlightEntity> known) {
        Set<MoonHighlightKey> madeHere = known.stream().filter(MoonHighlightEntity::isMadeHere).map(MoonHighlightKey::of).collect(Collectors.toSet());
        return records.stream().filter(record -> !record.isHighlight() || !madeHere.contains(MoonHighlightKey.of(record))).toList();
    }
}
