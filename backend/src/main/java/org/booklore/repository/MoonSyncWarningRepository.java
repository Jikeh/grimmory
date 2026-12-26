package org.booklore.repository;

import org.booklore.model.entity.MoonSyncWarningEntity;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface MoonSyncWarningRepository extends JpaRepository<MoonSyncWarningEntity, Long> {

    /** Every open one, the newest first. */
    @EntityGraph(attributePaths = {"match", "match.bookFile", "match.bookFile.book", "match.bookFile.book.metadata"})
    List<MoonSyncWarningEntity> findByUserIdAndClearedAtIsNullOrderByCreatedAtDescIdDesc(Long userId);

    /** The open ones about every book, and those about one that is linked. */
    @Query("SELECT w FROM MoonSyncWarningEntity w WHERE w.userId = :userId AND w.clearedAt IS NULL AND (w.match IS NULL OR w.match.id = :matchId)")
    List<MoonSyncWarningEntity> findOpen(@Param("userId") Long userId, @Param("matchId") Long matchId);

    @Modifying
    @Query("DELETE FROM MoonSyncWarningEntity w WHERE w.match.id = :matchId")
    void deleteOfMatch(@Param("matchId") Long matchId);

    @Modifying
    @Query("DELETE FROM MoonSyncWarningEntity w WHERE w.clearedAt < :before")
    int deleteClearedBefore(@Param("before") Instant before);
}
