package org.booklore.service.progress;

import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.ApiError;
import org.booklore.mapper.BookFileProgressMapper;
import org.booklore.model.dto.*;
import org.booklore.model.dto.progress.AudiobookProgress;
import org.booklore.model.dto.progress.CbxProgress;
import org.booklore.model.dto.progress.EpubProgress;
import org.booklore.model.dto.progress.KoboProgress;
import org.booklore.model.dto.progress.KoProgress;
import org.booklore.model.dto.progress.PdfProgress;
import org.booklore.model.dto.request.BookFileProgress;
import org.booklore.model.dto.request.ReadProgressRequest;
import org.booklore.model.dto.response.BookStatusUpdateResponse;
import org.booklore.model.entity.*;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.ReadStatus;
import org.booklore.model.enums.ResetProgressType;
import org.booklore.model.enums.UserPermission;
import org.booklore.repository.*;
import org.booklore.service.event.BookReadEvent;
import org.booklore.service.hardcover.HardcoverSyncService;
import org.booklore.service.kobo.KoboReadingStateService;
import org.booklore.service.koreader.KoreaderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@RequiredArgsConstructor
@Service
@Transactional(readOnly = true)
public class ReadingProgressService {

    private static final float READING_THRESHOLD = 0.1f;
    private static final float COMPLETED_THRESHOLD = 99.5f;

    private final UserBookProgressRepository userBookProgressRepository;
    private final UserBookFileProgressRepository userBookFileProgressRepository;
    private final BookRepository bookRepository;
    private final BookFileRepository bookFileRepository;
    private final UserRepository userRepository;
    private final AuthenticationService authenticationService;
    private final KoboReadingStateService koboReadingStateService;
    private final KoreaderService koreaderService;
    private final HardcoverSyncService hardcoverSyncService;
    private final ApplicationEventPublisher eventPublisher;
    private final BookFileProgressMapper fileProgressMapper;

    // ==================== Methods from UserProgressService ====================

    public Map<Long, UserBookProgressEntity> fetchUserProgress(Long userId, Set<Long> bookIds) {
        return userBookProgressRepository.findByUserIdAndBookIdIn(userId, bookIds).stream()
                .collect(Collectors.toMap(p -> p.getBook().getId(), p -> p));
    }

    public Map<Long, UserBookFileProgressEntity> fetchUserFileProgress(Long userId, Set<Long> bookIds) {
        if (bookIds.isEmpty()) {
            return Collections.emptyMap();
        }

        List<UserBookFileProgressEntity> fileProgressList =
                userBookFileProgressRepository.findByUserIdAndBookFileBookIdIn(userId, bookIds);

        return fileProgressList.stream()
                .collect(Collectors.toMap(
                        p -> p.getBookFile().getBook().getId(),
                        p -> p,
                        (existing, replacement) -> {
                            if (existing.getLastReadTime() == null) return replacement;
                            if (replacement.getLastReadTime() == null) return existing;
                            return replacement.getLastReadTime().isAfter(existing.getLastReadTime())
                                    ? replacement : existing;
                        }
                ));
    }

    public Optional<UserBookFileProgressEntity> fetchUserFileProgressForFile(Long userId, Long bookFileId) {
        return userBookFileProgressRepository.findByUserIdAndBookFileId(userId, bookFileId);
    }

    /** Without a page, says how far the PDF was read, for the reader to open it there: see {@link PdfProgress#getPercentageInFile}. */
    public void addPercentageInPdf(Book book, Long userId) {
        PdfProgress progress = book.getPdfProgress();
        if (progress != null && progress.getPage() == null) {
            userBookFileProgressRepository.findByUserIdAndBookFileBookId(userId, book.getId()).stream()
                    .filter(file -> file.getBookFile().getBookType() == BookFileType.PDF && file.getPositionData() == null && file.getProgressPercent() != null)
                    .findFirst().ifPresent(file -> progress.setPercentageInFile(roundToOneDecimal(file.getProgressPercent())));
        }
    }

    // ==================== Methods from BookProgressUtil ====================

    public void enrichBookWithProgress(Book book, UserBookProgressEntity progress) {
        enrichBookWithProgress(book, progress, null);
    }

    public void enrichBookWithProgress(Book book, UserBookProgressEntity progress,
                                        UserBookFileProgressEntity fileProgress) {
        if (progress != null) {
            book.setReadStatus(progress.getReadStatus() == null ?
                    String.valueOf(ReadStatus.UNSET) : String.valueOf(progress.getReadStatus()));
            book.setDateFinished(progress.getDateFinished());
            book.setPersonalRating(progress.getPersonalRating());

            setBookProgress(book, progress);
            book.setLastReadTime(progress.getLastReadTime());
        }

        if (fileProgress != null) {
            setBookProgressFromFileProgress(book, fileProgress);
            if (progress == null || fileProgress.getLastReadTime() != null &&
                    (progress.getLastReadTime() == null ||
                     fileProgress.getLastReadTime().isAfter(progress.getLastReadTime()))) {
                book.setLastReadTime(fileProgress.getLastReadTime());
            }
        }
    }

    private void setBookProgress(Book book, UserBookProgressEntity progress) {
        if (progress.getKoboProgressPercent() != null) {
            book.setKoboProgress(KoboProgress.builder()
                    .percentage(roundToOneDecimal(progress.getKoboProgressPercent()))
                    .build());
        }

        if (progress.getKoreaderProgressPercent() != null) {
            book.setKoreaderProgress(KoProgress.builder()
                    .percentage(roundToOneDecimal(progress.getKoreaderProgressPercent() * 100))
                    .build());
        }

        if (progress.getEpubProgress() != null || progress.getEpubProgressPercent() != null) {
            book.setEpubProgress(EpubProgress.builder()
                    .cfi(progress.getEpubProgress())
                    .href(progress.getEpubProgressHref())
                    .percentage(roundToOneDecimal(progress.getEpubProgressPercent()))
                    .build());
        }

        if (progress.getPdfProgress() != null || progress.getPdfProgressPercent() != null) {
            book.setPdfProgress(PdfProgress.builder()
                    .page(progress.getPdfProgress())
                    .percentage(roundToOneDecimal(progress.getPdfProgressPercent()))
                    .build());
        }

        if (progress.getCbxProgress() != null || progress.getCbxProgressPercent() != null) {
            book.setCbxProgress(CbxProgress.builder()
                    .page(progress.getCbxProgress())
                    .percentage(roundToOneDecimal(progress.getCbxProgressPercent()))
                    .build());
        }
    }

    private void setBookProgressFromFileProgress(Book book, UserBookFileProgressEntity fileProgress) {
        BookFileType type = fileProgress.getBookFile() != null ? fileProgress.getBookFile().getBookType() : null;
        if (type == null) return;

        switch (type) {
            case EPUB, FB2, MOBI, AZW3 -> book.setEpubProgress(EpubProgress.builder()
                    .cfi(fileProgress.getPositionData())
                    .href(fileProgress.getPositionHref())
                    .contentSourceProgressPercent(roundToOneDecimal(fileProgress.getContentSourceProgressPercent()))
                    .percentage(roundToOneDecimal(fileProgress.getProgressPercent()))
                    .ttsPositionCfi(fileProgress.getTtsPositionCfi())
                    .build());
            case PDF -> book.setPdfProgress(PdfProgress.builder()
                    .page(parseIntOrNull(fileProgress.getPositionData()))
                    .percentage(roundToOneDecimal(fileProgress.getProgressPercent()))
                    .build());
            case CBX -> book.setCbxProgress(CbxProgress.builder()
                    .page(parseIntOrNull(fileProgress.getPositionData()))
                    .percentage(roundToOneDecimal(fileProgress.getProgressPercent()))
                    .build());
            case AUDIOBOOK -> book.setAudiobookProgress(AudiobookProgress.builder()
                    .positionMs(parseLongOrNull(fileProgress.getPositionData()))
                    .trackIndex(parseIntOrNull(fileProgress.getPositionHref()))
                    .percentage(roundToOneDecimal(fileProgress.getProgressPercent()))
                    .build());
        }
    }

    private Integer parseIntOrNull(String value) {
        if (value == null) return null;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Long parseLongOrNull(String value) {
        if (value == null) return null;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Float roundToOneDecimal(Float value) {
        return value != null ? Math.round(value * 10f) / 10f : null;
    }

    // ==================== Methods from BookUpdateService ====================

    @Transactional
    public void updateReadProgress(ReadProgressRequest request) {
        Long userId = authenticationService.getAuthenticatedUser().getId();
        Optional<Long> bookFileId = readFile(request);
        BookReadEvent.Place before = bookFileId.map(id -> placeIn(userId, id)).orElse(BookReadEvent.Place.NONE);
        BookReadEvent.Place sharedBefore = bookFileId.flatMap(bookFileRepository::findById)
                .flatMap(file -> userBookProgressRepository.findByUserIdAndBookId(userId, request.getBookId())
                        .map(progress -> BookReadEvent.Place.shared(progress, file.getBookType())))
                .orElse(BookReadEvent.Place.NONE);
        updateReadProgress(userId, request, Instant.now());
        bookFileId.ifPresent(id -> eventPublisher.publishEvent(
                new BookReadEvent(userId, request.getBookId(), id, before, sharedBefore, placeIn(userId, id))));
    }

    private BookReadEvent.Place placeIn(Long userId, Long bookFileId) {
        return userBookFileProgressRepository.findByUserIdAndBookFileId(userId, bookFileId).map(BookReadEvent.Place::of)
                .orElse(BookReadEvent.Place.NONE);
    }

    /** The file whose place a request sets; empty when it sets none. */
    private Optional<Long> readFile(ReadProgressRequest request) {
        if (request.getFileProgress() != null) {
            return Optional.ofNullable(request.getFileProgress().bookFileId());
        }
        return hasProgress(request) ? bookRepository.findByIdWithBookFiles(request.getBookId()).map(BookEntity::getPrimaryBookFile).map(BookFileEntity::getId)
                : Optional.empty();
    }

    private static boolean hasProgress(ReadProgressRequest request) {
        return request.getFileProgress() != null
                || request.getEpubProgress() != null
                || request.getPdfProgress() != null
                || request.getCbxProgress() != null
                || request.getAudiobookProgress() != null;
    }

    /**
     * Takes over progress that a given user made in another app, whoever is logged in, or nobody. The book's status and
     * the other services only follow when no other of its files was read since.
     */
    @Transactional
    public void updateFileProgress(Long userId, Long bookId, BookFileProgress fileProgress, Instant readAt) {
        List<UserBookFileProgressEntity> readSince = userBookFileProgressRepository.findByUserIdAndBookFileBookId(userId, bookId).stream()
                .filter(saved -> saved.getLastReadTime() != null && saved.getLastReadTime().isAfter(readAt))
                .toList();
        Instant lastReadTime = readSince.stream().filter(saved -> saved.getBookFile().getId().equals(fileProgress.bookFileId()))
                .map(UserBookFileProgressEntity::getLastReadTime).findFirst().orElse(readAt);
        List<BookFileType> othersReadSince = readSince.stream().filter(saved -> saved.getLastReadTime().isAfter(lastReadTime))
                .map(saved -> saved.getBookFile().getBookType()).toList();
        if (othersReadSince.isEmpty()) {
            ReadProgressRequest request = new ReadProgressRequest();
            request.setBookId(bookId);
            request.setFileProgress(fileProgress);
            updateReadProgress(userId, request, lastReadTime);
            return;
        }
        saveToUserBookFileProgress(findUserOrThrow(userId), fileProgress, lastReadTime);
        BookFileType type = bookFileRepository.findById(fileProgress.bookFileId())
                .orElseThrow(() -> ApiError.GENERIC_NOT_FOUND.createException("Book file not found")).getBookType();
        if (othersReadSince.stream().noneMatch(other -> sharesBookProgress(other, type))) {
            // The reader opens a file where the book says for its format.
            userBookProgressRepository.findByUserIdAndBookId(userId, bookId)
                    .ifPresent(progress -> updateProgressFromFileProgress(progress, type, fileProgress));
        }
    }

    /**
     * Goes back to before {@link #updateFileProgress} took progress over. If another of the book's files was the one read last
     * then, it is again, and the book is where that one is. The book's status and finish date go back, too, unless another of
     * its files was read since, or the status was set by hand.
     *
     * @param before the file's progress; null when it had none
     * @param taken  what is known of the progress that is undone
     */
    @Transactional
    public void restoreFileProgress(Long userId, Long bookId, Long bookFileId, @Nullable BookFileProgress before, TakenOver taken) {
        BookFileType type = bookFileRepository.findById(bookFileId)
                .orElseThrow(() -> ApiError.GENERIC_NOT_FOUND.createException("Book file not found")).getBookType();
        Optional<UserBookFileProgressEntity> current = userBookFileProgressRepository.findByUserIdAndBookFileId(userId, bookFileId);
        Instant lastReadTime = current.map(UserBookFileProgressEntity::getLastReadTime).orElseGet(Instant::now);
        boolean wasRead = userBookProgressRepository.findByUserIdAndBookId(userId, bookId)
                .filter(progress -> progress.getReadStatus() == ReadStatus.READ).isPresent();
        if (before == null) {
            current.ifPresent(userBookFileProgressRepository::delete);
        } else {
            saveToUserBookFileProgress(findUserOrThrow(userId), before, taken.readBefore() == null ? lastReadTime : taken.readBefore());
        }

        List<UserBookFileProgressEntity> newestFirst = userBookFileProgressRepository.findByUserIdAndBookFileBookId(userId, bookId).stream()
                .filter(file -> file.getProgressPercent() != null && file.getLastReadTime() != null)
                .sorted(Comparator.comparing(UserBookFileProgressEntity::getLastReadTime).reversed()).toList();
        BookFileProgress shared = newestFirst.stream().filter(file -> sharesBookProgress(file.getBookFile().getBookType(), type)).findFirst()
                .map(fileProgressMapper::toDto).orElseGet(() -> new BookFileProgress(bookFileId, null, null, null, null, null));
        userBookProgressRepository.findByUserIdAndBookId(userId, bookId)
                .ifPresent(progress -> updateProgressFromFileProgress(progress, type, shared));

        Optional<UserBookFileProgressEntity> last = newestFirst.stream().findFirst();
        if (last.filter(file -> file.getLastReadTime().isAfter(lastReadTime)).isPresent()) {
            return;
        }
        last.ifPresentOrElse(file -> {
            ReadProgressRequest request = new ReadProgressRequest();
            request.setBookId(bookId);
            request.setFileProgress(fileProgressMapper.toDto(file));
            updateReadProgress(userId, request, file.getLastReadTime());
        }, () -> forgetReading(userId, bookId));
        boolean otherReadSince = taken.readAt() == null
                || last.filter(file -> !file.getBookFile().getId().equals(bookFileId) && file.getLastReadTime().isAfter(taken.readAt())).isPresent();
        if (!otherReadSince) {
            userBookProgressRepository.findByUserIdAndBookId(userId, bookId)
                    .ifPresent(progress -> restoreStatus(progress, taken, wasRead, last.map(UserBookFileProgressEntity::getProgressPercent).orElse(0f)));
        }
    }

    /** None of the book's files is read any more. */
    private void forgetReading(Long userId, Long bookId) {
        userBookProgressRepository.findByUserIdAndBookId(userId, bookId).ifPresent(progress -> {
            progress.setLastReadTime(null);
            BookFileEntity primaryFile = progress.getBook().getPrimaryBookFile();
            if (primaryFile != null) {
                setProgressPercent(progress, primaryFile.getBookType(), null);
            }
        });
        koreaderService.syncProgressToKoreader(bookId, 0f, userId);
        hardcoverSyncService.syncProgressToHardcover(bookId, 0f, userId);
    }

    private static void restoreStatus(UserBookProgressEntity progress, TakenOver taken, boolean wasRead, float percent) {
        boolean setByHandSince = progress.getReadStatusModifiedTime() != null && progress.getReadStatusModifiedTime().isAfter(taken.at());
        // Finishing the book sets the day, if there is none, and makes it read; by hand it can be set alone. The database keeps seconds.
        Instant finished = progress.getDateFinished();
        boolean finishedByIt = finished != null && Duration.between(finished, taken.readAt()).abs().compareTo(Duration.ofSeconds(1)) <= 0;
        boolean finishedSince = finished != null && !setByHandSince && wasRead && !finished.isBefore(taken.at().minusSeconds(1));
        if (percent < COMPLETED_THRESHOLD && (finishedByIt || finishedSince)) {
            progress.setDateFinished(null);
        }
        if (!setByHandSince) {
            progress.setReadStatus(taken.statusBefore());
        }
    }

    /**
     * Progress that {@link #updateFileProgress} took over.
     *
     * @param at           when that was done
     * @param readAt       the time that was saved with it; null when that isn't known, nor what follows
     * @param readBefore   the time that was saved in the file before
     * @param statusBefore the book's; null when it had none
     */
    public record TakenOver(Instant at, @Nullable Instant readAt, @Nullable Instant readBefore, @Nullable ReadStatus statusBefore) {
    }

    /** Whether a book has one position for both formats. */
    private static boolean sharesBookProgress(BookFileType a, BookFileType b) {
        return a == b || BookFileType.WITH_SHARED_PLACE.contains(a) && BookFileType.WITH_SHARED_PLACE.contains(b);
    }

    /**
     * @param fileReadAt when the file was read: a status that was set by hand since stays. The book's own time is now, which
     *                   Kobo sync goes by.
     */
    private void updateReadProgress(Long userId, ReadProgressRequest request, Instant fileReadAt) {
        BookEntity book = bookRepository.findByIdWithBookFiles(request.getBookId())
                .orElseThrow(() -> ApiError.BOOK_NOT_FOUND.createException(request.getBookId()));
        BookLoreUserEntity userEntity = findUserOrThrow(userId);
        Instant now = Instant.now();

        UserBookProgressEntity progress = userBookProgressRepository
                .findByUserIdAndBookId(userId, book.getId())
                .orElseGet(UserBookProgressEntity::new);

        progress.setUser(userEntity);
        progress.setBook(book);
        progress.setLastReadTime(now);

        Float percentage = null;

        if (hasProgress(request)) {
            if (request.getFileProgress() != null) {
                BookFileProgress fileProgress = request.getFileProgress();
                percentage = fileProgress.progressPercent();

                saveToUserBookFileProgress(userEntity, fileProgress, fileReadAt);

                BookFileEntity bookFile = bookFileRepository.findById(fileProgress.bookFileId())
                        .orElseThrow(() -> ApiError.GENERIC_NOT_FOUND.createException("Book file not found"));
                updateProgressFromFileProgress(progress, bookFile.getBookType(), fileProgress);
            } else {
                BookFileEntity primaryFile = book.getPrimaryBookFile();
                if (primaryFile == null) {
                    throw ApiError.UNSUPPORTED_BOOK_TYPE.createException();
                }
                percentage = updateProgressByBookType(progress, primaryFile.getBookType(), request);

                if (percentage != null) {
                    saveToUserBookFileProgressFromLegacy(userEntity, primaryFile, progress, now);
                }
            }

            if (percentage != null) {
                BookFileEntity primaryFile = book.getPrimaryBookFile();
                if (primaryFile != null) {
                    setProgressPercent(progress, primaryFile.getBookType(), percentage);
                }
            }
        }

        if (percentage != null) {
            // Resetting the progress clears the status and sets its time.
            boolean statusSetSince = progress.getReadStatus() != null && progress.getReadStatusModifiedTime() != null
                    && progress.getReadStatusModifiedTime().isAfter(fileReadAt);
            ReadStatus newStatus = statusSetSince ? progress.getReadStatus() : calculateReadStatus(percentage, progress.getReadStatus());
            progress.setReadStatus(newStatus);
            BookFileEntity primaryFile = book.getPrimaryBookFile();
            if (primaryFile != null) {
                setProgressPercent(progress, primaryFile.getBookType(), percentage);
            }
            // Auto-set dateFinished when the book transitions to READ and no date is set yet
            if (!statusSetSince && newStatus == ReadStatus.READ && progress.getDateFinished() == null) {
                progress.setDateFinished(fileReadAt);
            }
        }
        if (request.getDateFinished() != null) {
            progress.setDateFinished(request.getDateFinished());
        }

        userBookProgressRepository.save(progress);

        if (percentage != null) {
            koreaderService.syncProgressToKoreader(book.getId(), percentage, userId);
            hardcoverSyncService.syncProgressToHardcover(book.getId(), percentage, userId);
        }
    }

    @Transactional
    public List<BookStatusUpdateResponse> resetProgress(List<Long> bookIds, ResetProgressType type) {
        BookLoreUser user = authenticationService.getAuthenticatedUser();
        validateResetPermission(bookIds, user, type);

        Set<Long> existingProgressBookIds = validateBooksAndGetExistingProgress(user.getId(), bookIds);
        Instant now = Instant.now();

        if (!existingProgressBookIds.isEmpty()) {
            performReset(user.getId(), existingProgressBookIds, type, now);
        }

        return buildResetResponses(bookIds, existingProgressBookIds, now);
    }

    private void saveToUserBookFileProgress(BookLoreUserEntity user, BookFileProgress fileProgress, Instant readAt) {
        UserBookFileProgressEntity entity = userBookFileProgressRepository
                .findByUserIdAndBookFileId(user.getId(), fileProgress.bookFileId())
                .orElseGet(UserBookFileProgressEntity::new);

        BookFileEntity bookFile = bookFileRepository.findById(fileProgress.bookFileId())
                .orElseThrow(() -> ApiError.GENERIC_NOT_FOUND.createException("Book file not found"));

        entity.setUser(user);
        entity.setBookFile(bookFile);
        entity.setPositionData(fileProgress.positionData());
        entity.setPositionHref(fileProgress.positionHref());
        entity.setProgressPercent(fileProgress.progressPercent());
        entity.setTtsPositionCfi(fileProgress.ttsPositionCfi());
        entity.setContentSourceProgressPercent(fileProgress.contentSourceProgressPercent());
        entity.setLastReadTime(readAt);

        userBookFileProgressRepository.save(entity);
    }

    private void saveToUserBookFileProgressFromLegacy(BookLoreUserEntity user, BookFileEntity bookFile,
                                                       UserBookProgressEntity progress, Instant now) {
        UserBookFileProgressEntity entity = userBookFileProgressRepository
                .findByUserIdAndBookFileId(user.getId(), bookFile.getId())
                .orElseGet(UserBookFileProgressEntity::new);

        entity.setUser(user);
        entity.setBookFile(bookFile);
        entity.setLastReadTime(now);
        entity.setContentSourceProgressPercent(null);

        switch (bookFile.getBookType()) {
            case PDF -> {
                entity.setPositionData(progress.getPdfProgress() != null ?
                        String.valueOf(progress.getPdfProgress()) : null);
                entity.setProgressPercent(progress.getPdfProgressPercent());
            }
            case EPUB, FB2, MOBI, AZW3 -> {
                entity.setPositionData(progress.getEpubProgress());
                entity.setPositionHref(progress.getEpubProgressHref());
                entity.setProgressPercent(progress.getEpubProgressPercent());
            }
            case CBX -> {
                entity.setPositionData(progress.getCbxProgress() != null ?
                        String.valueOf(progress.getCbxProgress()) : null);
                entity.setProgressPercent(progress.getCbxProgressPercent());
            }
            case AUDIOBOOK -> {
                // Audiobook progress is handled via new file-level progress system
                // No legacy book-level progress columns exist for audiobooks
            }
        }

        userBookFileProgressRepository.save(entity);
    }

    private void updateProgressFromFileProgress(UserBookProgressEntity progress, BookFileType bookType,
                                                 BookFileProgress fileProgress) {
        switch (bookType) {
            case PDF -> {
                progress.setPdfProgress(fileProgress.positionData() != null ?
                        Integer.parseInt(fileProgress.positionData()) : null);
                progress.setPdfProgressPercent(fileProgress.progressPercent());
            }
            case EPUB, FB2, MOBI, AZW3 -> {
                progress.setEpubProgress(fileProgress.positionData());
                progress.setEpubProgressHref(fileProgress.positionHref());
                progress.setEpubProgressPercent(fileProgress.progressPercent());
            }
            case CBX -> {
                progress.setCbxProgress(fileProgress.positionData() != null ?
                        Integer.parseInt(fileProgress.positionData()) : null);
                progress.setCbxProgressPercent(fileProgress.progressPercent());
            }
            case AUDIOBOOK -> {
                // Audiobook progress is stored only in UserBookFileProgressEntity
                // No legacy columns in UserBookProgressEntity for audiobooks
            }
        }
    }

    private Float updateProgressByBookType(UserBookProgressEntity progress, BookFileType bookType, ReadProgressRequest request) {
        return switch (bookType) {
            case EPUB, FB2, MOBI, AZW3 -> updateEbookProgress(progress, request.getEpubProgress());
            case PDF -> updatePdfProgress(progress, request.getPdfProgress());
            case CBX -> updateCbxProgress(progress, request.getCbxProgress());
            case AUDIOBOOK -> updateAudiobookProgress(request.getAudiobookProgress());
        };
    }

    private Float updateEbookProgress(UserBookProgressEntity progress, EpubProgress epubProgress) {
        if (epubProgress == null) return null;

        progress.setEpubProgress(epubProgress.getCfi());
        progress.setEpubProgressHref(epubProgress.getHref());

        float percentage = epubProgress.getPercentage();
        return Math.round(percentage * 10f) / 10f;
    }

    private Float updatePdfProgress(UserBookProgressEntity progress, PdfProgress pdfProgress) {
        if (pdfProgress == null) return null;

        progress.setPdfProgress(pdfProgress.getPage());
        float percentage = pdfProgress.getPercentage();
        return Math.round(percentage * 10f) / 10f;
    }

    private Float updateCbxProgress(UserBookProgressEntity progress, CbxProgress cbxProgress) {
        if (cbxProgress == null) return null;

        progress.setCbxProgress(cbxProgress.getPage());
        float percentage = cbxProgress.getPercentage();
        return Math.round(percentage * 10f) / 10f;
    }

    private Float updateAudiobookProgress(AudiobookProgress audiobookProgress) {
        if (audiobookProgress == null) return null;

        // Audiobook progress is stored in file-level progress (UserBookFileProgressEntity)
        // Legacy book-level progress entity doesn't have audiobook-specific columns
        float percentage = audiobookProgress.getPercentage();
        return Math.round(percentage * 10f) / 10f;
    }

    private void setProgressPercent(UserBookProgressEntity progress, BookFileType type, Float percentage) {
        switch (type) {
            case EPUB, FB2, MOBI, AZW3 -> progress.setEpubProgressPercent(percentage);
            case PDF -> progress.setPdfProgressPercent(percentage);
            case CBX -> progress.setCbxProgressPercent(percentage);
            case AUDIOBOOK -> {
                // Audiobook progress percentage is stored in UserBookFileProgressEntity
                // No legacy column exists in UserBookProgressEntity for audiobooks
            }
        }
    }

    private ReadStatus calculateReadStatus(Float percentage, ReadStatus currentStatus) {
        ReadStatus newStatus;
        if (percentage >= COMPLETED_THRESHOLD) {
            newStatus = ReadStatus.READ;
        } else if (percentage > READING_THRESHOLD) {
            newStatus = ReadStatus.READING;
        } else {
            newStatus = ReadStatus.UNREAD;
        }

        // Only allow automatic status changes that represent progress upgrades
        // Don't downgrade from manually set or higher progress statuses
        if (newStatus == ReadStatus.UNREAD) {
            // Preserve any status that indicates the user has engaged with the book
            if (currentStatus == ReadStatus.READING ||
                currentStatus == ReadStatus.RE_READING ||
                currentStatus == ReadStatus.READ ||
                currentStatus == ReadStatus.PARTIALLY_READ ||
                currentStatus == ReadStatus.PAUSED ||
                currentStatus == ReadStatus.ABANDONED ||
                currentStatus == ReadStatus.WONT_READ) {
                return currentStatus;
            }
        }

        return newStatus;
    }

    private void performReset(Long userId, Set<Long> bookIds, ResetProgressType type, Instant now) {
        List<Long> bookIdList = new ArrayList<>(bookIds);

        switch (type) {
            case BOOKLORE -> {
                userBookProgressRepository.bulkResetBookloreProgress(userId, bookIdList, now);
                userBookFileProgressRepository.deleteByUserIdAndBookIds(userId, bookIdList);
            }
            case KOREADER -> userBookProgressRepository.bulkResetKoreaderProgress(userId, bookIdList);
            case KOBO -> {
                userBookProgressRepository.bulkResetKoboProgress(userId, bookIdList);
                bookIds.forEach(koboReadingStateService::deleteReadingState);
            }
        }
    }

    private void validateResetPermission(List<Long> bookIds, BookLoreUser user, ResetProgressType type) {
        if (bookIds.size() <= 1) return;
        UserPermission permission = switch (type) {
            case BOOKLORE -> UserPermission.CAN_BULK_RESET_BOOKLORE_READ_PROGRESS;
            case KOREADER -> UserPermission.CAN_BULK_RESET_KOREADER_READ_PROGRESS;
            default -> null;
        };
        if (permission != null && !permission.isGranted(user.getPermissions())) {
            throw ApiError.PERMISSION_DENIED.createException(permission);
        }
    }

    private Set<Long> validateBooksAndGetExistingProgress(Long userId, List<Long> bookIds) {
        long existingBooksCount = bookRepository.countByIdIn(bookIds);
        if (existingBooksCount != bookIds.size()) {
            throw ApiError.BOOK_NOT_FOUND.createException("One or more books not found");
        }

        return userBookProgressRepository.findExistingProgressBookIds(userId, new HashSet<>(bookIds));
    }

    private List<BookStatusUpdateResponse> buildResetResponses(List<Long> bookIds, Set<Long> existingBookIds, Instant now) {
        return bookIds.stream()
                .map(bookId -> BookStatusUpdateResponse.builder()
                        .bookId(bookId)
                        .readStatus(null)
                        .readStatusModifiedTime(existingBookIds.contains(bookId) ? now : null)
                        .dateFinished(null)
                        .build())
                .toList();
    }

    private BookLoreUserEntity findUserOrThrow(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new UsernameNotFoundException("User not found with ID: " + userId));
    }
}
