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

/**
 * Both files of a book are in one row, as whether Moon+ knows the name goes for both. Each has statements of its own, though they are alike: the two are synced at
 * the same time, so one mustn't write what the other has, and only the position file tells whether Moon+ knows the name.
 */
@Repository
public interface MoonStartedFileRepository extends JpaRepository<MoonStartedFileEntity, Long> {

    /** Without those of deleted books: such a book can be back as a new one, with a file of the same name. */
    @Query("""
            SELECT f FROM MoonStartedFileEntity f JOIN BookFileEntity b ON b.id = f.bookFileId
            WHERE f.userId = :userId AND (b.book.deleted IS NULL OR b.book.deleted = false)
            """)
    List<MoonStartedFileEntity> findOfBooksThatAreThere(@Param("userId") Long userId);

    Optional<MoonStartedFileEntity> findByUserIdAndMoonFileName(Long userId, String moonFileName);

    boolean existsByUserIdAndMoonFileNameAndKnownInMoonFalse(Long userId, String moonFileName);

    /**
     * Grimmory is about to make the position file. Whether Moon+ knows the name stays as it is. In one statement, as each of these: the position and the highlights
     * are synced at the same time.
     *
     * @param md5 of what it writes
     */
    @Transactional
    @Modifying
    @Query("""
            INSERT INTO MoonStartedFileEntity (userId, bookFileId, moonFileName, md5, knownInMoon) VALUES (:userId, :bookFileId, :moonFileName, :md5, FALSE)
            ON CONFLICT (userId, moonFileName) DO UPDATE SET bookFileId = :bookFileId, md5 = :md5, nextMd5 = NULL
            """)
    void savePosition(@Param("userId") Long userId, @Param("bookFileId") Long bookFileId, @Param("moonFileName") String moonFileName, @Param("md5") String md5);

    /**
     * {@link #savePosition} for the highlight file.
     *
     * @param isKnown whether Moon+ knows the book by this name. What is known of that already stays: the sync of the position is to find it out
     */
    @Transactional
    @Modifying
    @Query("""
            INSERT INTO MoonStartedFileEntity (userId, bookFileId, moonFileName, notesMd5, knownInMoon) VALUES (:userId, :bookFileId, :moonFileName, :md5, :isKnown)
            ON CONFLICT (userId, moonFileName) DO UPDATE SET bookFileId = :bookFileId, notesMd5 = :md5, nextNotesMd5 = NULL
            """)
    void saveNotes(@Param("userId") Long userId, @Param("bookFileId") Long bookFileId, @Param("moonFileName") String moonFileName, @Param("md5") String md5,
                   @Param("isKnown") boolean isKnown);

    /**
     * Grimmory is about to write over the position file. Nothing changes when that isn't its own.
     *
     * @param before of the file as it is
     * @param md5    of what it writes
     */
    @Transactional
    @Modifying
    @Query("""
            UPDATE MoonStartedFileEntity f SET f.md5 = :before, f.nextMd5 = :md5
            WHERE f.userId = :userId AND f.moonFileName = :moonFileName AND (f.md5 = :before OR f.nextMd5 = :before)
            """)
    void setNextPosition(@Param("userId") Long userId, @Param("moonFileName") String moonFileName, @Param("before") String before, @Param("md5") String md5);

    /** {@link #setNextPosition} for the highlight file. */
    @Transactional
    @Modifying
    @Query("""
            UPDATE MoonStartedFileEntity f SET f.notesMd5 = :before, f.nextNotesMd5 = :md5
            WHERE f.userId = :userId AND f.moonFileName = :moonFileName AND (f.notesMd5 = :before OR f.nextNotesMd5 = :before)
            """)
    void setNextNotes(@Param("userId") Long userId, @Param("moonFileName") String moonFileName, @Param("before") String before, @Param("md5") String md5);

    /**
     * Moon+ has written a position when the file isn't one of Grimmory's.
     *
     * @param md5 of the position file as it is now
     * @return for how many that is so, and wasn't noted yet: one or none
     */
    @Transactional
    @Modifying
    @Query("""
            UPDATE MoonStartedFileEntity f SET f.md5 = NULL, f.nextMd5 = NULL, f.knownInMoon = TRUE
            WHERE f.userId = :userId AND f.moonFileName = :moonFileName AND (f.knownInMoon = FALSE OR f.md5 IS NOT NULL)
              AND (f.md5 IS NULL OR f.md5 <> :md5) AND (f.nextMd5 IS NULL OR f.nextMd5 <> :md5)
            """)
    int forgetOtherPosition(@Param("userId") Long userId, @Param("moonFileName") String moonFileName, @Param("md5") String md5);

    /**
     * Moon+ has written notes when the file isn't one of Grimmory's.
     *
     * @param md5 of the highlight file as it is now
     * @return for how many that is so: one or none
     */
    @Transactional
    @Modifying
    @Query("""
            UPDATE MoonStartedFileEntity f SET f.notesMd5 = NULL, f.nextNotesMd5 = NULL
            WHERE f.userId = :userId AND f.moonFileName = :moonFileName AND f.notesMd5 <> :md5 AND (f.nextNotesMd5 IS NULL OR f.nextNotesMd5 <> :md5)
            """)
    int forgetOtherNotes(@Param("userId") Long userId, @Param("moonFileName") String moonFileName, @Param("md5") String md5);

    /** Only when nothing there is Grimmory's any more. */
    @Transactional
    @Modifying
    @Query("DELETE FROM MoonStartedFileEntity f WHERE f.userId = :userId AND f.moonFileName = :moonFileName AND f.md5 IS NULL AND f.notesMd5 IS NULL")
    void deleteWithoutFiles(@Param("userId") Long userId, @Param("moonFileName") String moonFileName);
}
