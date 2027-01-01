package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.AuthorEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.MoonDownloadEntity;
import org.booklore.repository.BookFileRepository;
import org.booklore.repository.MoonDownloadRepository;
import org.booklore.service.event.OpdsDownloadEvent;
import org.booklore.service.moonsync.matching.MoonDownload;
import org.booklore.service.moonsync.matching.MoonDownloadName;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.UncheckedIOException;
import java.time.Duration;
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
    /** Long enough for a sync that couldn't be done right after the download. */
    private static final Duration RECENT = Duration.ofDays(1);

    private final MoonDownloadRepository repository;
    private final BookFileRepository bookFileRepository;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;

    /** Moon+ has downloaded a file from the catalog, and Grimmory remembers under which name. */
    record MoonDownloadedEvent(long userId, long bookId, long bookFileId) {
    }

    static boolean isMoon(@Nullable String userAgent) {
        return userAgent != null && userAgent.contains(USER_AGENT);
    }

    /** Whatever goes wrong here mustn't cost the download. */
    @EventListener
    void onDownload(OpdsDownloadEvent event) {
        if (!isMoon(event.userAgent())) {
            return;
        }
        try {
            Optional<MoonDownloadedEvent> downloaded = transactionTemplate.execute(_ -> bookFileRepository.findById(event.bookFileId())
                    .flatMap(file -> nameNow(file).map(name -> {
                        remember(event, name, sizeNow(file));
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

    private static @Nullable Long sizeNow(BookFileEntity file) {
        try {
            return MoonLinkedFile.size(file.getFullFilePath());
        } catch (UncheckedIOException e) {
            log.warn("Moon+ sync: can't tell how large book file {} was when Moon+ downloaded it: {}", file.getId(), e.toString());
            return null;
        }
    }

    /**
     * The size that a linked file had when Moon+ downloaded it.
     *
     * @return empty when it isn't known: Moon+ didn't download it under the name that it is linked to, or before Grimmory wrote that down, or the file couldn't
     * be read then
     */
    Optional<SizeOnPhone> sizeOf(MoonLinkedFile link) {
        return repository.findByUserIdAndBookFileId(link.userId(), link.bookFileId())
                .filter(download -> download.getMoonFileName().equals(MoonDownloadName.withoutRandomNumber(link.moonFileName())))
                .filter(download -> download.getFileSize() != null).map(download -> new SizeOnPhone(download.getFileSize(), download.getDownloadedAt()));
    }

    /** The highlights that a PDF had when Moon+ downloaded it, for {@link #takePdfHighlights}; null for none that are to be remembered. */
    void rememberPdfHighlights(long userId, long bookFileId, @Nullable String highlights) {
        transactionTemplate.executeWithoutResult(_ -> repository.findByUserIdAndBookFileId(userId, bookFileId).ifPresent(download -> download.setPdfHighlights(highlights)));
    }

    /** Once the book is linked to that download. Only the first time. */
    Optional<String> takePdfHighlights(MoonLinkedFile link) {
        if (!isLast(link.userId(), link.bookFileId(), link.moonFileName())) {
            return Optional.empty();
        }
        return transactionTemplate.execute(_ -> repository.findByUserIdAndBookFileId(link.userId(), link.bookFileId()).flatMap(download -> {
            Optional<String> highlights = Optional.ofNullable(download.getPdfHighlights());
            download.setPdfHighlights(null);
            return highlights;
        }));
    }

    /** What a user's Moon+ has downloaded, by book file. */
    Map<Long, MoonDownload> ofUser(long userId) {
        return repository.findByUserId(userId).stream().collect(Collectors.toMap(MoonDownloadEntity::getBookFileId, MoonDownloads::toDownload));
    }

    /** {@link #ofUser} for one file; empty when it wasn't downloaded. */
    Optional<MoonDownload> of(long userId, long bookFileId) {
        return repository.findByUserIdAndBookFileId(userId, bookFileId).map(MoonDownloads::toDownload);
    }

    private static MoonDownload toDownload(MoonDownloadEntity download) {
        // Older versions of Grimmory didn't write down when that was.
        Instant at = Optional.ofNullable(download.getDownloadedAt()).orElse(Instant.EPOCH);
        return new MoonDownload(download.getMoonFileName(), at, at.isAfter(Instant.now().minus(RECENT)), download.getOlderCopy());
    }

    /** Whether a name on the phone is that of the last download of a file. */
    boolean isLast(long userId, long bookFileId, String moonFileName) {
        return of(userId, bookFileId).filter(download -> download.moonFileName().equals(MoonDownloadName.withoutRandomNumber(moonFileName))).isPresent();
    }

    /** Whether nothing may be made for a link in Moon+'s folder yet, as books are only started once they are downloaded, and this one wasn't, or under another name. */
    boolean isAwaited(long userId, long bookFileId, String moonFileName, MoonSyncSettings settings) {
        return startsOnDownloadOnly(settings) && !isLast(userId, bookFileId, moonFileName);
    }

    static boolean startsOnDownloadOnly(MoonSyncSettings settings) {
        return settings.getProgress().isStartInMoon() && settings.getProgress().isStartOnDownloadOnly();
    }

    /**
     * A linked file is about to be linked to its last download instead.
     *
     * @param moonFileName of the copy that it is linked to until then
     * @param isRead       whether that is known to be on the phone, and not only a name that Grimmory made files for
     */
    void rememberOlderCopy(long userId, long bookFileId, String moonFileName, boolean isRead) {
        repository.setOlderCopy(userId, bookFileId, MoonDownloadName.withoutRandomNumber(moonFileName), isRead);
    }

    /** The names that a file can have on the phone apart from its own: as a download, by its title and authors now, and when it was downloaded, and that of the copy before. */
    static Set<String> names(BookFileEntity file, Optional<MoonDownload> download) {
        Stream<String> known = download.stream().flatMap(last -> Stream.of(last.moonFileName(), last.olderCopy())).filter(Objects::nonNull);
        return Stream.concat(nameNow(file).stream(), known).collect(Collectors.toUnmodifiableSet());
    }

    /** What Moon+ would call a file if it downloaded it now, by {@link MoonDownloadName#of}. */
    private static Optional<String> nameNow(BookFileEntity file) {
        BookMetadataEntity metadata = file.getBook().getMetadata();
        if (metadata == null) {
            return Optional.empty();
        }
        List<String> authors = metadata.getAuthors() == null ? List.of() : metadata.getAuthors().stream().map(AuthorEntity::getName).filter(Objects::nonNull).toList();
        return MoonDownloadName.of(metadata.getTitle(), authors, file.getBookType());
    }
}
