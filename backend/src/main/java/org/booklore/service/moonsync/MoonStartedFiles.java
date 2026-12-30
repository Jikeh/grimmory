package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import org.booklore.model.entity.MoonStartedFileEntity;
import org.booklore.repository.MoonStartedFileRepository;
import org.booklore.service.moonsync.store.MoonFile;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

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
        return file.md5().equals(MoonFile.isPosition(file.name()) ? made.getMd5() : made.getNotesMd5());
    }

    /** Whether Grimmory made a file for a book of this name, and no sync has seen since that Moon+ wrote to it. */
    boolean isUnread(long userId, String moonFileName) {
        return repository.findByUserIdAndMoonFileName(userId, moonFileName).isPresent();
    }

    /**
     * Grimmory wrote a position. Within a transaction.
     *
     * @param before the file as it was, or null when there was none
     */
    void written(MoonLinkedFile link, @Nullable MoonFile before, MoonFile now) {
        MoonStartedFileEntity started = repository.findByUserIdAndMoonFileName(link.userId(), link.moonFileName()).orElse(null);
        if (before != null && (started == null || !before.md5().equals(started.getMd5()))) {
            return;
        }
        started = of(link, started);
        started.setMd5(now.md5());
        repository.save(started);
    }

    /**
     * Grimmory is about to make the highlight file of a book that Moon+ has nothing of its own of. Before it does, as it may not hear that it did.
     *
     * @param md5 of what it writes
     */
    void makingNotes(MoonLinkedFile link, String md5) {
        MoonStartedFileEntity started = of(link, repository.findByUserIdAndMoonFileName(link.userId(), link.moonFileName()).orElse(null));
        started.setNotesMd5(md5);
        repository.save(started);
    }

    /** Grimmory wrote highlights to a file that was there. Nothing changes when that was Moon+'s own. */
    void notesWritten(MoonLinkedFile link, MoonFile before, MoonFile now) {
        repository.replaceNotes(link.userId(), link.moonFileName(), before.md5(), now.md5());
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

    private static MoonStartedFileEntity of(MoonLinkedFile link, @Nullable MoonStartedFileEntity before) {
        MoonStartedFileEntity started = before == null ? new MoonStartedFileEntity() : before;
        started.setUserId(link.userId());
        started.setBookFileId(link.bookFileId());
        started.setMoonFileName(link.moonFileName());
        return started;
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
