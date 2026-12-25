package org.booklore.repository;

import org.booklore.model.entity.MoonSyncHistoryEntity;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Entries are never changed, so a later one has a higher id. */
@Repository
public interface MoonSyncHistoryRepository extends JpaRepository<MoonSyncHistoryEntity, Long> {

    @EntityGraph(attributePaths = {"bookFile", "bookFile.book", "bookFile.book.metadata"})
    List<MoonSyncHistoryEntity> findByUserIdAndIdLessThanOrderByIdDesc(Long userId, Long before, Limit limit);

    @EntityGraph(attributePaths = {"bookFile", "bookFile.book", "bookFile.book.metadata"})
    List<MoonSyncHistoryEntity> findByUserIdAndBookFileBookIdAndIdLessThanOrderByIdDesc(Long userId, Long bookId, Long before, Limit limit);

    Optional<MoonSyncHistoryEntity> findFirstByUserIdAndBookFileIdAndKindAndDirectionOrderByIdDesc(
            Long userId, Long bookFileId, MoonSyncKind kind, MoonSyncDirection direction);

    /** In either direction, the last one first. */
    @Query("""
            SELECT h FROM MoonSyncHistoryEntity h
            WHERE h.userId = :userId AND h.bookFile.id = :bookFileId AND h.createdAt >= :since AND h.dryRun = false
              AND h.kind = org.booklore.model.enums.MoonSyncKind.PROGRESS
              AND h.result = org.booklore.model.enums.MoonSyncResult.APPLIED
            ORDER BY h.id DESC
            """)
    List<MoonSyncHistoryEntity> findAppliedProgress(@Param("userId") Long userId, @Param("bookFileId") Long bookFileId,
                                                    @Param("since") Instant since);

    /** What came of Moon+'s positions, the last one first. */
    @EntityGraph(attributePaths = {"bookFile", "bookFile.book", "bookFile.book.metadata"})
    @Query("""
            SELECT h FROM MoonSyncHistoryEntity h
            WHERE h.userId = :userId AND h.bookFile.id = :bookFileId AND h.createdAt >= :since AND h.dryRun = false
              AND h.kind = org.booklore.model.enums.MoonSyncKind.PROGRESS
              AND h.direction = org.booklore.model.enums.MoonSyncDirection.TO_GRIMMORY
              AND h.result IN :results
            ORDER BY h.id DESC
            """)
    List<MoonSyncHistoryEntity> findProgressFromMoon(@Param("userId") Long userId, @Param("bookFileId") Long bookFileId,
                                                     @Param("since") Instant since, @Param("results") Collection<MoonSyncResult> results);

    @Query("""
            SELECT DISTINCT h.moonPlace FROM MoonSyncHistoryEntity h
            WHERE h.userId = :userId AND h.bookFile.id = :bookFileId AND h.createdAt >= :since AND h.dryRun = false
              AND h.kind = org.booklore.model.enums.MoonSyncKind.PROGRESS
              AND h.direction = org.booklore.model.enums.MoonSyncDirection.TO_MOON
              AND h.result = org.booklore.model.enums.MoonSyncResult.APPLIED
            """)
    List<String> findPlacesSentToMoon(@Param("userId") Long userId, @Param("bookFileId") Long bookFileId, @Param("since") Instant since);

    boolean existsByUserIdAndBookFileIdAndKindAndMoonFileName(Long userId, Long bookFileId, MoonSyncKind kind, String moonFileName);

    boolean existsByUserIdAndBookFileIdAndMoonPlaceAndDryRunFalseAndCreatedAtGreaterThanEqual(
            Long userId, Long bookFileId, String moonPlace, Instant since);

    @Modifying
    @Query("DELETE FROM MoonSyncHistoryEntity h WHERE h.createdAt < :before")
    int deleteCreatedBefore(@Param("before") Instant before);
}
