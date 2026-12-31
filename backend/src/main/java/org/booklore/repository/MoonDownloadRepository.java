package org.booklore.repository;

import org.booklore.model.entity.MoonDownloadEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
public interface MoonDownloadRepository extends JpaRepository<MoonDownloadEntity, Long> {

    List<MoonDownloadEntity> findByUserId(Long userId);

    @Modifying
    @Query("DELETE FROM MoonDownloadEntity d WHERE d.userId = :userId AND d.moonFileName = :moonFileName AND d.bookFileId <> :bookFileId")
    void deleteOthers(@Param("userId") Long userId, @Param("moonFileName") String moonFileName, @Param("bookFileId") Long bookFileId);

    Optional<MoonDownloadEntity> findByUserIdAndBookFileId(Long userId, Long bookFileId);

    /** @param isRead whether Moon+ is known to have the older copy; otherwise one that is known already stays */
    @Transactional
    @Modifying
    @Query("""
            UPDATE MoonDownloadEntity d SET d.olderCopy = :olderCopy
            WHERE d.userId = :userId AND d.bookFileId = :bookFileId AND (:isRead = TRUE OR d.olderCopy IS NULL)
            """)
    void setOlderCopy(@Param("userId") Long userId, @Param("bookFileId") Long bookFileId, @Param("olderCopy") String olderCopy, @Param("isRead") boolean isRead);
}
