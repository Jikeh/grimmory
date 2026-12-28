package org.booklore.repository;

import org.booklore.model.entity.MoonStartedFileEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
public interface MoonStartedFileRepository extends JpaRepository<MoonStartedFileEntity, Long> {

    /** Without those of deleted books: such a book can be back as a new one, with a file of the same name. */
    @Query("""
            SELECT f FROM MoonStartedFileEntity f JOIN BookFileEntity b ON b.id = f.bookFileId
            WHERE f.userId = :userId AND (b.book.deleted IS NULL OR b.book.deleted = false)
            """)
    List<MoonStartedFileEntity> findOfBooksThatAreThere(@Param("userId") Long userId);

    Optional<MoonStartedFileEntity> findByUserIdAndMoonFileName(Long userId, String moonFileName);

    boolean existsByUserIdAndBookFileIdAndMoonFileNameNot(Long userId, Long bookFileId, String moonFileName);

    @Transactional
    @Modifying
    @Query("DELETE FROM MoonStartedFileEntity f WHERE f.userId = :userId AND f.moonFileName = :moonFileName AND f.md5 <> :md5")
    void deleteOfOtherContent(@Param("userId") Long userId, @Param("moonFileName") String moonFileName, @Param("md5") String md5);
}
