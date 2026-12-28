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
 * The position files that Grimmory made to start books in Moon+. As long as Moon+ hasn't written to one, the phone may have the book under
 * another name, and never read it.
 */
@Service
@RequiredArgsConstructor
class MoonStartedFiles {

    private final MoonStartedFileRepository repository;

    /** The book file that a position file was made for, as long as it is still as Grimmory made it, or wrote it since; null for any other. */
    Function<MoonFile, @Nullable Long> madeFor(long userId) {
        Map<String, MoonStartedFileEntity> started = repository.findOfBooksThatAreThere(userId).stream()
                .collect(Collectors.toMap(file -> MoonFile.positionName(file.getMoonFileName()), Function.identity()));
        return file -> Optional.ofNullable(started.get(file.name())).filter(made -> made.getMd5().equals(file.md5()))
                .map(MoonStartedFileEntity::getBookFileId).orElse(null);
    }

    /** Whether Grimmory made the file of this name, and no sync has seen since that Moon+ wrote to it. */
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
        if (started == null) {
            started = new MoonStartedFileEntity();
        }
        started.setUserId(link.userId());
        started.setBookFileId(link.bookFileId());
        started.setMoonFileName(link.moonFileName());
        started.setMd5(now.md5());
        repository.save(started);
    }

    /** When someone else wrote to the file since, Moon+ knows the book by this name. */
    void forgetIfMoonWrote(MoonLinkedFile link, MoonFile file) {
        repository.deleteOfOtherContent(link.userId(), link.moonFileName(), file.md5());
    }

    /** Whether Grimmory had started the book under another name, so that Moon+ opened it without knowing Grimmory's place. */
    boolean hasLeftOver(MoonLinkedFile link) {
        return repository.existsByUserIdAndBookFileIdAndMoonFileNameNot(link.userId(), link.bookFileId(), link.moonFileName());
    }
}
