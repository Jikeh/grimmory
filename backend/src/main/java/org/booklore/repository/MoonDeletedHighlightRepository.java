package org.booklore.repository;

import org.booklore.model.entity.MoonDeletedHighlightEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface MoonDeletedHighlightRepository extends JpaRepository<MoonDeletedHighlightEntity, Long> {

    List<MoonDeletedHighlightEntity> findByMatchIdAndAwaitsPhoneTrue(Long matchId);

    List<MoonDeletedHighlightEntity> findByMatchIdAndBookIdAndAwaitsPhoneTrue(Long matchId, Long bookId);

    List<MoonDeletedHighlightEntity> findByMatchIdAndChapterAndSplitAndPositionAndTextHash(Long matchId, int chapter, int split, long position, String textHash);

    List<MoonDeletedHighlightEntity> findByUserIdAndBookIdAndSyncedAtAfterOrderBySyncedAtDescIdDesc(Long userId, Long bookId, Instant after);

    Optional<MoonDeletedHighlightEntity> findByIdAndUserIdAndBookIdAndSyncedAtAfter(Long id, Long userId, Long bookId, Instant after);

    /** Keeps the time of the first one: the phone can upload an old copy again. Nothing when someone brought it back meanwhile. */
    @Modifying
    @Query("UPDATE MoonDeletedHighlightEntity h SET h.syncedAt = :at WHERE h.id = :id AND h.syncedAt IS NULL")
    void setSynced(@Param("id") Long id, @Param("at") Instant at);

    @Modifying
    @Query("UPDATE MoonDeletedHighlightEntity h SET h.matchId = NULL, h.awaitsPhone = false WHERE h.matchId = :matchId")
    void detachFromMatch(@Param("matchId") Long matchId);

    /** Not those that the phone may still have: they would come back. */
    @Modifying
    @Query("""
            DELETE FROM MoonDeletedHighlightEntity h
            WHERE COALESCE(h.syncedAt, h.deletedAt) < :before AND (h.awaitsPhone = false OR h.matchId IS NULL)
            """)
    int deleteOlderThan(@Param("before") Instant before);
}
