package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.entity.AuthorEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.MoonDownloadEntity;
import org.booklore.repository.BookFileRepository;
import org.booklore.repository.MoonDownloadRepository;
import org.booklore.service.event.OpdsDownloadEvent;
import org.booklore.service.moonsync.matching.MoonDownloadName;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What Moon+ calls the files it downloads from Grimmory's OPDS catalog, which ones it did, and how large they were. Remembered also while sync is off, or for
 * another user: a book can be downloaded long before that changes.
 */
@Slf4j
@Service
@RequiredArgsConstructor
class MoonDownloads {

    /** 10.8 and 11.0 call themselves {@code OPDS/Stanza iPhone/Aldiko/Moon+ Reader(Android)} ({@code N.USER_AGENT}). */
    private static final String USER_AGENT = "Moon+ Reader";

    private final MoonDownloadRepository repository;
    private final BookFileRepository bookFileRepository;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;

    /** Moon+ has downloaded a file from the catalog, and Grimmory remembers under which name. */
    record MoonDownloadedEvent(long userId, long bookId, long bookFileId) {
    }

    /** Whatever goes wrong here mustn't cost the download. */
    @EventListener
    void onDownload(OpdsDownloadEvent event) {
        if (event.userAgent() == null || !event.userAgent().contains(USER_AGENT)) {
            return;
        }
        try {
            Optional<MoonDownloadedEvent> downloaded = transactionTemplate.execute(_ -> bookFileRepository.findById(event.bookFileId())
                    .flatMap(file -> nameNow(file).map(name -> {
                        remember(event, name, sizeOf(file));
                        return new MoonDownloadedEvent(event.userId(), file.getBook().getId(), event.bookFileId());
                    })));
            downloaded.ifPresent(eventPublisher::publishEvent);
        } catch (RuntimeException e) {
            log.warn("Moon+ sync: can't remember that Moon+ downloaded book file {}: {}", event.bookFileId(), e.toString());
        }
    }

    private void remember(OpdsDownloadEvent event, String moonFileName, @Nullable Long size) {
        if (MoonDownloadName.isWhole(moonFileName)) {
            // Moon+ writes over a file of the same name, so the phone has only this one. Long names differ by their random numbers.
            repository.deleteOthers(event.userId(), moonFileName, event.bookFileId());
        }
        MoonDownloadEntity download = repository.findByUserIdAndBookFileId(event.userId(), event.bookFileId()).orElseGet(MoonDownloadEntity::new);
        download.setUserId(event.userId());
        download.setBookFileId(event.bookFileId());
        download.setMoonFileName(moonFileName);
        download.setFileSize(size);
        download.setDownloadedAt(Instant.now());
        repository.save(download);
    }

    private static @Nullable Long sizeOf(BookFileEntity file) {
        try {
            return Files.size(file.getFullFilePath());
        } catch (IOException e) {
            log.warn("Moon+ sync: can't tell how large book file {} was when Moon+ downloaded it: {}", file.getId(), e.toString());
            return null;
        }
    }

    /**
     * How large the phone's copy of a linked file is, in bytes. That needn't be the size that it has here: Grimmory can have written another cover into it since.
     *
     * @return empty when it isn't known: Moon+ didn't download it under the name that it is linked to, or before Grimmory wrote that down, the file couldn't be
     * read then, or Moon+ has said the size itself since
     */
    Optional<Long> sizeOnPhone(MoonLinkedFile link) {
        return repository.findByUserIdAndBookFileId(link.userId(), link.bookFileId())
                .filter(download -> download.getMoonFileName().equals(MoonDownloadName.withoutRandomNumber(link.moonFileName())))
                .map(MoonDownloadEntity::getFileSize);
    }

    /** Moon+ uploaded a highlight file of its own, which says how large its copy of the book is. That counts, unless it downloaded the book after that. */
    void forgetSize(MoonLinkedFile link, Instant uploadedAt) {
        repository.forgetSize(link.userId(), link.bookFileId(), uploadedAt);
    }

    /** The names, {@link MoonDownloadName#withoutRandomNumber}, of what a user's Moon+ has downloaded, by book file. */
    Map<Long, String> ofUser(long userId) {
        return repository.findByUserId(userId).stream().collect(Collectors.toMap(MoonDownloadEntity::getBookFileId, MoonDownloadEntity::getMoonFileName));
    }

    /** {@link #ofUser} for one file; empty when it wasn't downloaded. */
    Optional<String> of(long userId, long bookFileId) {
        return repository.findByUserIdAndBookFileId(userId, bookFileId).map(MoonDownloadEntity::getMoonFileName);
    }

    /** The names that a file can have on the phone as a download: by its title and authors now, and when it was downloaded. */
    static Set<String> names(BookFileEntity file, Optional<String> downloadedAs) {
        return Stream.concat(nameNow(file).stream(), downloadedAs.stream()).collect(Collectors.toUnmodifiableSet());
    }

    /** What Moon+ would call a file if it downloaded it now, by {@link MoonDownloadName#of}. */
    static Optional<String> nameNow(BookFileEntity file) {
        BookMetadataEntity metadata = file.getBook().getMetadata();
        if (metadata == null) {
            return Optional.empty();
        }
        List<String> authors = metadata.getAuthors() == null ? List.of() : metadata.getAuthors().stream().map(AuthorEntity::getName).filter(Objects::nonNull).toList();
        return MoonDownloadName.of(metadata.getTitle(), authors, file.getBookType());
    }
}
