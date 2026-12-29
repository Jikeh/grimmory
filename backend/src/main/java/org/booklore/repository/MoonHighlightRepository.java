package org.booklore.repository;

import org.booklore.model.entity.MoonHighlightEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface MoonHighlightRepository extends JpaRepository<MoonHighlightEntity, Long> {

    List<MoonHighlightEntity> findByMatchId(Long matchId);

    List<MoonHighlightEntity> findByAnnotationId(Long annotationId);

    @Modifying
    @Query("DELETE FROM MoonHighlightEntity h WHERE h.matchId = :matchId")
    void deleteOfMatch(@Param("matchId") Long matchId);
}
