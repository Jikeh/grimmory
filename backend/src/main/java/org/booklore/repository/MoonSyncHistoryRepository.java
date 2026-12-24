package org.booklore.repository;

import org.booklore.model.entity.MoonSyncHistoryEntity;
import org.booklore.model.enums.MoonSyncKind;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Entries are never changed, so a later one has a higher id. */
@Repository
public interface MoonSyncHistoryRepository extends JpaRepository<MoonSyncHistoryEntity, Long> {

    @EntityGraph(attributePaths = {"bookFile", "bookFile.book", "bookFile.book.metadata"})
    List<MoonSyncHistoryEntity> findByUserIdAndIdLessThanOrderByIdDesc(Long userId, Long before, Limit limit);

    @EntityGraph(attributePaths = {"bookFile", "bookFile.book", "bookFile.book.metadata"})
    List<MoonSyncHistoryEntity> findByUserIdAndBookFileBookIdAndIdLessThanOrderByIdDesc(Long userId, Long bookId, Long before, Limit limit);

    Optional<MoonSyncHistoryEntity> findFirstByUserIdAndBookFileIdAndKindOrderByIdDesc(Long userId, Long bookFileId, MoonSyncKind kind);

    boolean existsByUserIdAndBookFileIdAndKindAndMoonFileName(Long userId, Long bookFileId, MoonSyncKind kind, String moonFileName);

    boolean existsByUserIdAndBookFileIdAndMoonPlaceAndDryRunFalseAndCreatedAtGreaterThanEqual(
            Long userId, Long bookFileId, String moonPlace, Instant since);

    @Modifying
    @Query("DELETE FROM MoonSyncHistoryEntity h WHERE h.createdAt < :before")
    int deleteCreatedBefore(@Param("before") Instant before);
}
