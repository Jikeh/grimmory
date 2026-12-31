package org.booklore.repository;

import org.booklore.model.entity.MoonBookMatchEntity;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface MoonBookMatchRepository extends JpaRepository<MoonBookMatchEntity, Long> {

    @EntityGraph(attributePaths = {"bookFile", "bookFile.book", "bookFile.book.metadata"})
    List<MoonBookMatchEntity> findByUserIdOrderByMoonFileName(Long userId);

    @EntityGraph(attributePaths = {"bookFile"})
    List<MoonBookMatchEntity> findByUserIdAndBookFileBookId(Long userId, Long bookId);

    Optional<MoonBookMatchEntity> findByUserIdAndBookFileId(Long userId, Long bookFileId);

    /** Only that, and not if another of Moon+'s files was linked meanwhile: linking changes the same row. */
    @Modifying
    @Query("""
            UPDATE MoonBookMatchEntity m SET m.openedPosition = :position, m.openedPercent = :percent, m.openedUnsent = :unsent
            WHERE m.id = :id AND m.moonFileName = :moonFileName
            """)
    void setOpened(@Param("id") Long id, @Param("moonFileName") String moonFileName, @Param("position") String position,
                   @Param("percent") Float percent, @Param("unsent") boolean unsent);

    /** Only that, and not if another of Moon+'s files was linked meanwhile, as {@link #setOpened}. */
    @Transactional
    @Modifying
    @Query("UPDATE MoonBookMatchEntity m SET m.placeUnknown = :unknown WHERE m.id = :id AND m.moonFileName = :moonFileName AND m.placeUnknown <> :unknown")
    void setPlaceUnknown(@Param("id") Long id, @Param("moonFileName") String moonFileName, @Param("unknown") boolean unknown);

    /** Only that, and not if another of Moon+'s files was linked meanwhile, as {@link #setOpened}. */
    @Modifying
    @Query("""
            UPDATE MoonBookMatchEntity m
            SET m.highlightsMd5 = :md5, m.highlightsBookId = :bookId, m.highlightsDeletionsSeen = :deletionsSeen
            WHERE m.id = :id AND m.moonFileName = :moonFileName
            """)
    void setHighlightsSeen(@Param("id") Long id, @Param("moonFileName") String moonFileName, @Param("md5") String md5, @Param("bookId") Long bookId,
                           @Param("deletionsSeen") boolean deletionsSeen);

    /** As {@link #setHighlightsSeen}. */
    @Modifying
    @Query("UPDATE MoonBookMatchEntity m SET m.highlightsPlaces = :places WHERE m.id = :id AND m.moonFileName = :moonFileName")
    void setHighlightsPlaces(@Param("id") Long id, @Param("moonFileName") String moonFileName, @Param("places") String places);

    /** As {@link #setHighlightsSeen}. */
    @Modifying
    @Query("""
            UPDATE MoonBookMatchEntity m SET m.highlightsSentHash = :sentHash, m.highlightsWrittenMd5 = :writtenMd5
            WHERE m.id = :id AND m.moonFileName = :moonFileName
            """)
    void setHighlightsSent(@Param("id") Long id, @Param("moonFileName") String moonFileName, @Param("sentHash") String sentHash,
                           @Param("writtenMd5") String writtenMd5);

    /**
     * As {@link #setHighlightsSeen}. When the file that is there is the last one that Grimmory set out to write, it did write it: that has to
     * stay known when this write comes to nothing.
     *
     * @param there the MD5 of the file that is to be replaced; empty when there is none
     */
    @Transactional
    @Modifying
    @Query("""
            UPDATE MoonBookMatchEntity m
            SET m.highlightsWrittenMd5 = CASE WHEN m.highlightsWritingMd5 = :there THEN :there ELSE m.highlightsWrittenMd5 END, m.highlightsWritingMd5 = :md5
            WHERE m.id = :id AND m.moonFileName = :moonFileName
            """)
    void setHighlightsWriting(@Param("id") Long id, @Param("moonFileName") String moonFileName, @Param("there") String there, @Param("md5") String md5);

    /** What Grimmory last set out to write as the highlight file of each linked book, for whatever name. */
    @Query("""
            SELECT m.bookFile.id AS bookFileId, m.moonFileName AS moonFileName, m.highlightsWritingMd5 AS md5 FROM MoonBookMatchEntity m
            WHERE m.userId = :userId AND m.highlightsWritingMd5 IS NOT NULL
            """)
    List<HighlightsBeingWritten> findHighlightsBeingWritten(@Param("userId") Long userId);

    interface HighlightsBeingWritten {

        Long getBookFileId();

        /** That the book is linked to. */
        String getMoonFileName();

        String getMd5();
    }

    /** As {@link #setHighlightsSeen}. */
    @Transactional
    @Modifying
    @Query("UPDATE MoonBookMatchEntity m SET m.phoneSize = :size, m.phoneSizeAt = :at WHERE m.id = :id AND m.moonFileName = :moonFileName")
    void setPhoneSize(@Param("id") Long id, @Param("moonFileName") String moonFileName, @Param("size") long size, @Param("at") Instant at);

    /** @return how many were made for something else than this content */
    @Modifying
    @Query("DELETE FROM MoonBookMatchEntity m WHERE m.bookFile.id = :bookFileId AND (m.contentHash IS NULL OR m.contentHash <> :contentHash)")
    int deleteForOtherContent(@Param("bookFileId") Long bookFileId, @Param("contentHash") String contentHash);
}
