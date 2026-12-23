package org.booklore.repository;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.booklore.model.entity.BookFileEntity;
import org.hibernate.jpa.AvailableHints;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
public interface BookFileRepository extends JpaRepository<BookFileEntity, Long> {

    @Query("""
            SELECT bf FROM BookFileEntity bf
            WHERE bf.book.libraryPath.id = :libraryPathId
            AND bf.fileSubPath = :fileSubPath
            AND bf.fileName = :fileName
            """)
    Optional<BookFileEntity> findByLibraryPathIdAndFileSubPathAndFileName(
            @Param("libraryPathId") Long libraryPathId,
            @Param("fileSubPath") String fileSubPath,
            @Param("fileName") String fileName);

    /** Locks the file, or fails at once when another transaction is changing it. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = AvailableHints.HINT_SPEC_LOCK_TIMEOUT, value = "0"))
    @Query("SELECT bf FROM BookFileEntity bf WHERE bf.id = :id")
    Optional<BookFileEntity> findAndLockWithoutWaiting(@Param("id") Long id);

    /** Of the books whose files are gone from the disk, and that aren't cleaned up yet. */
    @Query("SELECT bf FROM BookFileEntity bf WHERE bf.isBookFormat = true AND bf.book.deleted = true")
    List<BookFileEntity> findAllOfDeletedBooks();

    @Modifying
    @Transactional
    @Query("UPDATE BookFileEntity bf SET bf.currentHash = :hash WHERE bf.id = :id")
    void updateCurrentHash(@Param("id") Long id, @Param("hash") String hash);

    /** Fails at once when another transaction is changing the file. */
    @Transactional
    default void updateCurrentHashWithoutWaiting(Long id, String hash) {
        if (findAndLockWithoutWaiting(id).isPresent()) {
            updateCurrentHash(id, hash);
        }
    }

    @Query("SELECT COUNT(bf) FROM BookFileEntity bf WHERE bf.book.id = :bookId")
    long countByBookId(@Param("bookId") Long bookId);

    @Modifying
    @Transactional
    @Query("UPDATE BookFileEntity bf SET bf.book.id = :targetBookId WHERE bf.id IN :fileIds")
    void reassignFilesToBook(@Param("targetBookId") Long targetBookId, @Param("fileIds") List<Long> fileIds);

    @Query("""
            SELECT bf FROM BookFileEntity bf
            LEFT JOIN FETCH bf.book b
            LEFT JOIN FETCH b.libraryPath
            LEFT JOIN FETCH b.library
            WHERE bf.id = :id
            """)
    Optional<BookFileEntity> findByIdWithBookAndLibraryPath(@Param("id") Long id);
}
