package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.repository.MoonHighlightRepository;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** The notes in Moon+'s file that show how the phone counts characters. */
@Component
@RequiredArgsConstructor
class PhoneHighlights {

    private final MoonHighlightRepository highlightRepository;

    /**
     * Without the highlights that Grimmory added: they fit the way that Grimmory took for the phone's then, and would confirm it for good.
     *
     * @param records of Moon+'s file
     */
    List<MoonAnnotationRecord> among(List<MoonAnnotationRecord> records, MoonLinkedFile link) {
        Set<MoonHighlightKey> madeHere = highlightRepository.findByMatchId(link.matchId()).stream().filter(MoonHighlightEntity::isMadeHere).map(MoonHighlightKey::of).collect(Collectors.toSet());
        return records.stream().filter(record -> !record.isHighlight() || !madeHere.contains(MoonHighlightKey.of(record))).toList();
    }
}
