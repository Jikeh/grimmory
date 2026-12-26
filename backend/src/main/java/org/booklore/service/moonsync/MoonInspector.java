package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.mapper.MoonInspectionMapper;
import org.booklore.model.dto.moonsync.MoonInspection;
import org.booklore.model.dto.moonsync.MoonInspection.Conversion;
import org.booklore.model.dto.moonsync.MoonInspection.GrimmoryProgress;
import org.booklore.model.dto.moonsync.MoonInspection.MoonFileContent;
import org.booklore.model.dto.moonsync.MoonInspection.OpenedPlace;
import org.booklore.model.dto.moonsync.MoonInspection.Position;
import org.booklore.model.dto.moonsync.MoonInspection.RenderMode;
import org.booklore.model.dto.moonsync.MoonInspection.StoredPlace;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.MoonSyncStateEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonSyncStateRepository;
import org.booklore.repository.UserBookFileProgressRepository;
import org.booklore.repository.UserBookProgressRepository;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonPlaceTrace;
import org.booklore.service.moonsync.position.epub.MoonRenderModeInference;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.position.format.MoonFormatException;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Looks at both sides of a linked book file, for an admin who wants to know why a place is wrong. Only reads: nothing is
 * decided, remembered or sent, and a failure raises no warning. What can't be read or worked out is said in its place, and
 * the rest is there all the same.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class MoonInspector {

    private final MoonStoreFactory storeFactory;
    private final MoonBookMatchRepository matchRepository;
    private final MoonSyncStateRepository stateRepository;
    private final UserBookFileProgressRepository progressRepository;
    private final UserBookProgressRepository bookProgressRepository;
    private final GrimmoryPlaces grimmoryPlaces;
    private final MoonInspectionMapper mapper;

    MoonInspection inspect(MoonLinkedFile link, MoonSyncSettings settings) {
        return new Inspection(link).run(settings);
    }

    /** One look at one book file. */
    private final class Inspection {

        private final MoonLinkedFile link;
        private final boolean isPdf;
        private MoonStoreException.@Nullable Problem problem;
        private @Nullable MoonFileContent positionFile;
        private @Nullable MoonFileContent notesFile;
        private @Nullable MoonPosition position;
        private List<MoonAnnotationRecord> notes = List.of();
        /** Null for a PDF, and when the book can't be read. */
        private @Nullable MoonCfiConverter converter;
        private @Nullable String bookError;

        Inspection(MoonLinkedFile link) {
            this.link = link;
            this.isPdf = link.type() == BookFileType.PDF;
        }

        MoonInspection run(MoonSyncSettings settings) {
            readMoon(settings);
            if (!isPdf) {
                readBook();
            }
            MoonSyncStateEntity state = stateRepository.findById(link.matchId()).orElse(null);
            Conversion conversion = convert();
            GrimmoryProgress grimmory = grimmory(state);
            return new MoonInspection(link.bookFileId(), link.path().getFileName().toString(), link.type(), link.moonFileName(), problem,
                    positionFile, notesFile, toDto(position), renderMode(), bookError, conversion,
                    MoonProgressService.isSynced(link.type(), settings), isTakenOverExactly(settings.getProgress().getExactToGrimmory()), mapper.toDto(state), opened(), grimmory);
        }

        private boolean isTakenOverExactly(MoonSyncSettings.Formats exact) {
            return switch (link.type()) {
                case EPUB -> exact.isEpub();
                case MOBI, AZW3 -> exact.isMobi();
                case PDF -> exact.isPdf();
                default -> false;
            };
        }

        private void readMoon(MoonSyncSettings settings) {
            try {
                MoonStore store = storeFactory.open(MoonBookLinkService.connection(settings.getConnection()));
                positionFile = read(store, MoonFile.positionName(link.moonFileName()), this::readPosition);
                notesFile = read(store, MoonFile.notesName(link.moonFileName()), this::readNotes);
            } catch (MoonStoreException e) {
                log.debug("Moon+ sync: can't read the files of '{}' to show them", link.moonFileName(), e);
                problem = e.getProblem();
            }
        }

        private static @Nullable MoonFileContent read(MoonStore store, String name, BiFunction<MoonFile, byte[], MoonFileContent> reading) {
            return store.find(name).flatMap(file -> store.read(name).map(content -> reading.apply(file, content))).orElse(null);
        }

        private MoonFileContent readPosition(MoonFile file, byte[] content) {
            String text = new String(content, StandardCharsets.UTF_8);
            String error = null;
            try {
                position = MoonPosition.parse(text);
                if (isPdf != position instanceof MoonPosition.Pdf) {
                    error = isPdf ? "It isn't a position in a PDF" : "It is a position in a PDF";
                }
            } catch (MoonFormatException e) {
                error = e.getMessage();
            }
            return new MoonFileContent(file.name(), file.modifiedAt(), file.md5(), text, error);
        }

        private MoonFileContent readNotes(MoonFile file, byte[] content) {
            String text = null;
            String error = null;
            try {
                text = MoonAnnotationFile.unpack(content);
                if (!isPdf) {
                    notes = MoonAnnotationFile.parseText(text).records();
                }
            } catch (MoonFormatException e) {
                error = e.getMessage();
            }
            return new MoonFileContent(file.name(), file.modifiedAt(), file.md5(), text, error);
        }

        private void readBook() {
            try {
                converter = link.readBook(notes);
            } catch (RuntimeException e) {
                failed(e);
            }
        }

        /** @return null without the book, or when that fails */
        private <T> @Nullable T inBook(Function<MoonCfiConverter, @Nullable T> look) {
            try {
                return converter == null ? null : look.apply(converter);
            } catch (RuntimeException e) {
                failed(e);
                return null;
            }
        }

        private void failed(RuntimeException e) {
            log.debug("Moon+ sync: can't look up places in book file {}", link.bookFileId(), e);
            bookError = e.getMessage() == null ? e.toString() : e.getMessage();
        }

        private @Nullable Conversion convert() {
            if (isPdf) {
                return position instanceof MoonPosition.Pdf pdf ? new Conversion(null, pdf.page() + 1, pdf.percent()) : null;
            }
            return position instanceof MoonPosition.Epub epub ? convert(epub) : null;
        }

        /** Without the book, a sync goes by Moon+'s own percentage. */
        private Conversion convert(MoonPosition.Epub epub) {
            Conversion inBook = inBook(book -> {
                MoonPlaceTrace steps = book.trace(epub.chapter(), epub.split(), Math.toIntExact(epub.offset()));
                return new Conversion(steps, null, MoonPlace.of(epub, steps.place(), book).percent());
            });
            return inBook != null ? inBook : new Conversion(null, null, MoonPlace.of(epub, null, null).percent());
        }

        private static @Nullable Position toDto(@Nullable MoonPosition position) {
            if (position instanceof MoonPosition.Epub epub) {
                return new Position(epub.deviceId(), epub.chapter(), epub.split(), epub.offset(), null, epub.percentText(), epub.webViewScrollOffset());
            }
            return position instanceof MoonPosition.Pdf pdf
                    ? new Position(pdf.deviceId(), null, null, null, pdf.page(), pdf.percentText(), pdf.webViewScrollOffset()) : null;
        }

        private @Nullable RenderMode renderMode() {
            if (converter == null) {
                return null;
            }
            MoonRenderModeInference.Result found = converter.renderMode();
            return new RenderMode(found.mode().trimBlankSpace(), found.mode().indentParagraph(), found.calibrated());
        }

        private @Nullable OpenedPlace opened() {
            return matchRepository.findById(link.matchId()).filter(match -> match.getOpenedPercent() != null).map(mapper::toOpenedPlace).orElse(null);
        }

        private GrimmoryProgress grimmory(@Nullable MoonSyncStateEntity state) {
            StoredPlace inFile = progressRepository.findByUserIdAndBookFileId(link.userId(), link.bookFileId()).map(mapper::toPlace)
                    .or(() -> grimmoryPlaces.fromBeforeFiles(link).map(isPdf ? mapper::toPdfPlace : mapper::toSharedPlace))
                    .filter(place -> place.percent() != null).orElse(null);
            StoredPlace shared = isPdf ? null : bookProgressRepository.findByUserIdAndBookId(link.userId(), link.bookId())
                    .filter(progress -> progress.getEpubProgressPercent() != null).map(mapper::toSharedPlace).orElse(null);
            // As a sync takes it: not a place from KOReader, which can be far off.
            String cfi = grimmoryPlaces.in(link).cfi();
            return new GrimmoryProgress(inFile, shared,
                    cfi == null ? null : inBook(book -> book.textAt(cfi).orElse(null)),
                    cfi == null ? null : inBook(book -> book.startInMoon(cfi, lastChapter(state)).orElse(null)));
        }

        /** As in a sync: some text is in two of Moon+'s chapters. */
        private static int lastChapter(@Nullable MoonSyncStateEntity state) {
            return state != null && MoonPosition.parse(state.getMoonPosition()) instanceof MoonPosition.Epub last ? last.chapter() : MoonCfiConverter.NO_CHAPTER;
        }
    }
}
