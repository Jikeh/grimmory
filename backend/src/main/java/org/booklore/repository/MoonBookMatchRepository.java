package org.booklore.repository;

import org.booklore.model.entity.MoonBookMatchEntity;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface MoonBookMatchRepository extends JpaRepository<MoonBookMatchEntity, Long> {

    @EntityGraph(attributePaths = {"bookFile", "bookFile.book", "bookFile.book.metadata"})
    List<MoonBookMatchEntity> findByUserIdOrderByMoonFileName(Long userId);

    @EntityGraph(attributePaths = {"bookFile"})
    List<MoonBookMatchEntity> findByUserIdAndBookFileBookId(Long userId, Long bookId);

    Optional<MoonBookMatchEntity> findByUserIdAndBookFileId(Long userId, Long bookFileId);

    /** @return how many were made for something else than this content */
    @Modifying
    @Query("DELETE FROM MoonBookMatchEntity m WHERE m.bookFile.id = :bookFileId AND (m.contentHash IS NULL OR m.contentHash <> :contentHash)")
    int deleteForOtherContent(@Param("bookFileId") Long bookFileId, @Param("contentHash") String contentHash);
}
