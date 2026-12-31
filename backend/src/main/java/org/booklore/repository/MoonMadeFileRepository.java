package org.booklore.repository;

import org.booklore.model.entity.MoonMadeFileEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface MoonMadeFileRepository extends JpaRepository<MoonMadeFileEntity, Long> {

    /** Without those of deleted books: such a book can be back as a new one, with a file of the same name. */
    @Query("""
            SELECT f FROM MoonMadeFileEntity f JOIN BookFileEntity b ON b.id = f.bookFileId
            WHERE f.userId = :userId AND (b.book.deleted IS NULL OR b.book.deleted = false)
            """)
    List<MoonMadeFileEntity> findOfBooksThatAreThere(@Param("userId") Long userId);

    Optional<MoonMadeFileEntity> findByUserIdAndMoonFileName(Long userId, String moonFileName);

    boolean existsByUserIdAndMoonFileNameInAndKnownInMoon(Long userId, Collection<String> moonFileNames, boolean knownInMoon);

    /**
     * Grimmory is about to make a file that it had made, or set out to make, before. What it wrote the last time can still turn up, if only Google's answer to that
     * was lost. What was known of whether Moon+ knows the book stays.
     *
     * @param md5      of what it writes
     * @param fromMoon whether that has highlights of Moon+'s own file, which only gets another name
     * @return how many there were: one or none
     */
    @Transactional
    @Modifying
    @Query("""
            UPDATE MoonMadeFileEntity f SET f.bookFileId = :bookFileId, f.bookId = :bookId, f.md5 = COALESCE(f.nextMd5, f.md5), f.nextMd5 = :md5,
                f.fromMoon = :fromMoon
            WHERE f.userId = :userId AND f.moonFileName = :moonFileName
            """)
    int setMade(@Param("userId") Long userId, @Param("bookFileId") Long bookFileId, @Param("bookId") Long bookId, @Param("moonFileName") String moonFileName,
                @Param("md5") String md5, @Param("fromMoon") boolean fromMoon);

    /**
     * Grimmory is about to write over a file. Nothing changes when that isn't its own.
     *
     * @param bookId of the book file, whose highlights it writes
     * @param before of the file as it is
     * @param md5    of what it writes
     */
    @Transactional
    @Modifying
    @Query("""
            UPDATE MoonMadeFileEntity f SET f.md5 = :before, f.nextMd5 = :md5, f.bookId = CASE WHEN f.bookId = :bookId THEN f.bookId ELSE NULL END
            WHERE f.userId = :userId AND f.moonFileName = :moonFileName AND (f.md5 = :before OR f.nextMd5 = :before)
            """)
    void setNext(@Param("userId") Long userId, @Param("bookId") Long bookId, @Param("moonFileName") String moonFileName, @Param("before") String before,
                 @Param("md5") String md5);

    /** All highlights in the file are in that book now, or were deleted there. */
    @Transactional
    @Modifying
    @Query("UPDATE MoonMadeFileEntity f SET f.bookId = :bookId WHERE f.userId = :userId AND f.moonFileName = :moonFileName")
    void setBook(@Param("userId") Long userId, @Param("moonFileName") String moonFileName, @Param("bookId") Long bookId);

    @Transactional
    @Modifying
    @Query("UPDATE MoonMadeFileEntity f SET f.bookFileId = :bookFileId WHERE f.userId = :userId AND f.moonFileName IN :moonFileNames")
    void setBookFile(@Param("userId") Long userId, @Param("moonFileNames") Collection<String> moonFileNames, @Param("bookFileId") Long bookFileId);

    /** @return how many there were: one or none */
    @Transactional
    @Modifying
    @Query("DELETE FROM MoonMadeFileEntity f WHERE f.userId = :userId AND f.moonFileName = :moonFileName")
    int deleteByName(@Param("userId") Long userId, @Param("moonFileName") String moonFileName);

    /** @return for how many that is news: one or none */
    @Transactional
    @Modifying
    @Query("UPDATE MoonMadeFileEntity f SET f.knownInMoon = TRUE WHERE f.userId = :userId AND f.moonFileName = :moonFileName AND f.knownInMoon = FALSE")
    int setKnownInMoon(@Param("userId") Long userId, @Param("moonFileName") String moonFileName);
}
