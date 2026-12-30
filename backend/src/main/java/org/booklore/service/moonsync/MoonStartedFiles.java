package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import org.booklore.model.entity.MoonStartedFileEntity;
import org.booklore.repository.MoonStartedFileRepository;
import org.booklore.service.moonsync.matching.MoonBookFile;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.util.DigestUtils;

import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The position and highlight files that Grimmory made in Moon+'s folder. As long as Moon+ has written neither for a book, the phone may have it under
 * another name, and never read them.
 */
@Service
@RequiredArgsConstructor
class MoonStartedFiles {

    private final MoonStartedFileRepository repository;

    /**
     * The book file that one of Moon+'s files was made for, as long as it is still as Grimmory made it, or wrote it since, and Moon+ has written no position
     * under the name; null for any other. Says it of each file by itself: {@link MoonBookFile} compares a book's two.
     */
    Function<MoonFile, @Nullable Long> madeFor(long userId) {
        Map<String, MoonStartedFileEntity> started = repository.findOfBooksThatAreThere(userId).stream()
                .collect(Collectors.toMap(MoonStartedFileEntity::getMoonFileName, Function.identity()));
        return file -> MoonFile.bookFileName(file.name()).map(started::get).filter(made -> !made.isKnownInMoon() && isAsMade(made, file))
                .map(MoonStartedFileEntity::getBookFileId).orElse(null);
    }

    /** Whether one of a linked book's files in Moon+'s folder is as Grimmory made it, or wrote it since. */
    boolean isAsMade(MoonLinkedFile link, MoonFile file) {
        return repository.findByUserIdAndMoonFileName(link.userId(), link.moonFileName()).filter(made -> isAsMade(made, file)).isPresent();
    }

    /** {@link #isAsMade} for the highlight file, by its checksum. */
    boolean areNotesAsMade(MoonLinkedFile link, String md5) {
        return repository.findByUserIdAndMoonFileName(link.userId(), link.moonFileName()).filter(made -> areNotesAsMade(made, md5)).isPresent();
    }

    private static boolean isAsMade(MoonStartedFileEntity made, MoonFile file) {
        return MoonFile.isPosition(file.name()) ? file.md5().equals(made.getMd5()) : areNotesAsMade(made, file.md5());
    }

    private static boolean areNotesAsMade(MoonStartedFileEntity made, String md5) {
        return md5.equals(made.getNotesMd5()) || md5.equals(made.getNextNotesMd5());
    }

    /**
     * Whether Grimmory made a file for a book of this name, or set out to, and no sync has seen since that Moon+ wrote its position. When Grimmory only made
     * the highlight file, it is enough that Moon+ wrote to that.
     */
    boolean isUnread(long userId, String moonFileName) {
        return repository.existsByUserIdAndMoonFileNameAndKnownInMoonFalse(userId, moonFileName);
    }

    /**
     * Makes the position file of a book. That is remembered before it is done: Google's answer can get lost, and the highlights, which are synced at the same
     * time, mustn't take the file for Moon+'s.
     *
     * @return empty when Moon+ was faster
     */
    Optional<MoonFile> makePosition(MoonLinkedFile link, MoonStore store, byte[] content) {
        repository.savePosition(link.userId(), link.bookFileId(), link.moonFileName(), DigestUtils.md5DigestAsHex(content));
        return store.writeIfUnchanged(MoonFile.positionName(link.moonFileName()), content, Optional.empty());
    }

    /** {@link #makePosition} for the highlight file. Moon+ can have the book already, and only no highlights in it. */
    Optional<MoonFile> makeNotes(MoonLinkedFile link, MoonStore store, byte[] content) {
        boolean isKnown = store.find(MoonFile.positionName(link.moonFileName())).filter(position -> !isAsMade(link, position)).isPresent();
        repository.saveNotes(link.userId(), link.bookFileId(), link.moonFileName(), DigestUtils.md5DigestAsHex(content), isKnown);
        return store.writeIfUnchanged(MoonFile.notesName(link.moonFileName()), content, Optional.empty());
    }

    /**
     * Writes to a highlight file that is there. When it is Grimmory's own, it is to stay that, also when Google's answer gets lost.
     *
     * @return empty when Moon+ has changed it
     */
    Optional<MoonFile> replaceNotes(MoonLinkedFile link, MoonStore store, MoonFile before, byte[] content) {
        repository.setNextNotes(link.userId(), link.moonFileName(), DigestUtils.md5DigestAsHex(content));
        return store.writeIfUnchanged(before.name(), content, Optional.of(before));
    }

    /** Grimmory wrote a position to a file that was there. Nothing changes when that was Moon+'s own. */
    void positionWritten(MoonLinkedFile link, MoonFile before, MoonFile now) {
        repository.replacePosition(link.userId(), link.moonFileName(), before.md5(), now.md5());
    }

    /** Grimmory wrote the highlight file as it is now. Nothing changes when Moon+ had written to it before, once {@link #forgetNotesIfMoonWrote} saw that. */
    void notesWritten(MoonLinkedFile link, MoonFile now) {
        repository.replaceNotes(link.userId(), link.moonFileName(), now.md5());
    }

    /**
     * When someone else wrote to the highlight file since, it is Moon+'s. Of the position, {@link #forgetIfMoonWrote} has to find that out.
     *
     * @param notes as they are now
     */
    void forgetNotesIfMoonWrote(MoonLinkedFile link, MoonFile notes) {
        if (repository.forgetOtherNotes(link.userId(), link.moonFileName(), notes.md5()) > 0) {
            repository.deleteWithoutFiles(link.userId(), link.moonFileName());
        }
    }

    /**
     * When someone else wrote to the position file since, Moon+ knows the book by this name.
     *
     * @return whether that is so, and is news
     */
    boolean forgetIfMoonWrote(MoonLinkedFile link, MoonFile file) {
        if (repository.forgetOtherPosition(link.userId(), link.moonFileName(), file.md5()) == 0) {
            return false;
        }
        repository.deleteWithoutFiles(link.userId(), link.moonFileName());
        return true;
    }
}
