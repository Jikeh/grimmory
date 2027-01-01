package org.booklore.repository;

import org.booklore.model.entity.MoonPdfHighlightEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface MoonPdfHighlightRepository extends JpaRepository<MoonPdfHighlightEntity, Long> {

    List<MoonPdfHighlightEntity> findByMatchId(long matchId);

    /** The phone has another copy of the PDF, which hasn't shown any of them yet. */
    @Modifying
    @Transactional
    @Query("UPDATE MoonPdfHighlightEntity h SET h.unconfirmed = true WHERE h.matchId = :matchId AND h.firstChar >= 0")
    void setAllUnconfirmed(long matchId);

    @Modifying
    @Transactional
    @Query("DELETE FROM MoonPdfHighlightEntity h WHERE h.matchId = :matchId")
    void deleteOfMatch(long matchId);
}
