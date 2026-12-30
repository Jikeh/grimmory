package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import org.booklore.model.entity.MoonStartedFileEntity;
import org.booklore.repository.MoonStartedFileRepository;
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
 * The position and highlight files that Grimmory made to start books in Moon+. As long as Moon+ hasn't written to one, the phone may have the book
 * under another name, and never read it.
 */
@Service
@RequiredArgsConstructor
class MoonStartedFiles {

    private final MoonStartedFileRepository repository;

    /** The book file that one of Moon+'s files was made for, as long as it is still as Grimmory made it, or wrote it since; null for any other. */
    Function<MoonFile, @Nullable Long> madeFor(long userId) {
        Map<String, MoonStartedFileEntity> started = repository.findOfBooksThatAreThere(userId).stream()
                .collect(Collectors.toMap(MoonStartedFileEntity::getMoonFileName, Function.identity()));
        return file -> MoonFile.bookFileName(file.name()).map(started::get).filter(made -> isAsMade(made, file))
                .map(MoonStartedFileEntity::getBookFileId).orElse(null);
    }

    /** Whether one of a linked book's files in Moon+'s folder is as Grimmory made it, or wrote it since. */
    boolean isAsMade(MoonLinkedFile link, MoonFile file) {
        return repository.findByUserIdAndMoonFileName(link.userId(), link.moonFileName()).filter(made -> isAsMade(made, file)).isPresent();
    }

    private static boolean isAsMade(MoonStartedFileEntity made, MoonFile file) {
        if (MoonFile.isPosition(file.name())) {
            return file.md5().equals(made.getMd5());
        }
        return file.md5().equals(made.getNotesMd5()) || file.md5().equals(made.getNextNotesMd5());
    }

    /**
     * Whether Grimmory made a file for a book of this name, or set out to, and no sync has seen since that Moon+ wrote its position. When Grimmory only made
     * the highlight file, it is enough that Moon+ wrote to that.
     */
    boolean isUnread(long userId, String moonFileName) {
        return repository.findByUserIdAndMoonFileName(userId, moonFileName).isPresent();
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

    /** {@link #makePosition} for the highlight file. Only remembered when Moon+ has written no position: that says already that the phone has the book. */
    Optional<MoonFile> makeNotes(MoonLinkedFile link, MoonStore store, byte[] content) {
        if (store.find(MoonFile.positionName(link.moonFileName())).filter(position -> !isAsMade(link, position)).isEmpty()) {
            repository.saveNotes(link.userId(), link.bookFileId(), link.moonFileName(), DigestUtils.md5DigestAsHex(content));
        }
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
        return repository.deleteOfOtherContent(link.userId(), link.moonFileName(), file.md5()) > 0;
    }
}
