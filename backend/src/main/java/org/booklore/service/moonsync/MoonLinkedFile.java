package org.booklore.service.moonsync;

import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.position.format.MoonFormatException;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.position.mobi.SyncedMobi;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/**
 * A book file that is linked, or one that is about to be ({@link #notLinkedYet}), and may be synced now: Moon+ sync is on, and the
 * linked user can open the book.
 *
 * @param userId          the linked user
 * @param moonFileName    the name of the book's file on the phone
 * @param holdsHighlights whether it is the one file of the book whose highlights are synced: Grimmory has them by book
 */
record MoonLinkedFile(long matchId, long userId, long bookId, long bookFileId, BookFileType type, Path path, String moonFileName,
                      Instant matchedAt, boolean holdsHighlights) {

    /** No match has this ID. */
    private static final long NO_MATCH = 0;

    /** One that isn't linked yet, by the name that Moon+ has to know it by. */
    static MoonLinkedFile notLinkedYet(long userId, BookFileEntity file, String moonFileName, boolean holdsHighlights) {
        return new MoonLinkedFile(NO_MATCH, userId, file.getBook().getId(), file.getId(), file.getBookType(), file.getFullFilePath(), moonFileName,
                Instant.now(), holdsHighlights);
    }

    /** The same file, by the name that Moon+ has to know it by from now on. */
    MoonLinkedFile named(String newName) {
        return new MoonLinkedFile(matchId, userId, bookId, bookFileId, type, path, newName, matchedAt, holdsHighlights);
    }

    /**
     * Reads the book, to find places in it.
     *
     * @param notes Moon+'s highlights in it, which show how it counts characters
     * @throws RuntimeException when it can't be read, or is a PDF, which only has pages: see {@link #places}
     */
    MoonCfiConverter readBook(List<MoonAnnotationRecord> notes) {
        return switch (type) {
            case EPUB -> MoonCfiConverter.calibrated(EpubPackage.read(path), notes, Instant.now());
            case MOBI, AZW3 -> MoonCfiConverter.calibrated(SyncedMobi.read(path), notes, Instant.now());
            default -> throw new IllegalArgumentException("There are no places to look up in a " + type);
        };
    }

    /** As {@link #readBook}, for any format that can be linked. */
    BookPlaces places(List<MoonAnnotationRecord> notes) {
        return isPdf() ? PdfPlaces.read(path) : new EbookPlaces(readBook(notes));
    }

    /** In bytes. */
    long size() {
        return size(path);
    }

    static long size(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    boolean isPdf() {
        return type == BookFileType.PDF;
    }

    /** What is wrong with a position of Moon+'s that isn't one in this format; null when it is. */
    @Nullable String whyForeign(MoonPosition position) {
        if (isPdf() == position instanceof MoonPosition.Pdf) {
            return null;
        }
        return isPdf() ? "It isn't a position in a PDF" : "It is a position in a PDF";
    }

    /** @throws MoonFormatException when a position file has no position, or none for a file of this format */
    MoonPosition positionIn(byte[] content) {
        MoonPosition position = MoonPosition.parse(new String(content, StandardCharsets.UTF_8));
        String problem = whyForeign(position);
        if (problem != null) {
            throw new MoonFormatException(problem);
        }
        return position;
    }
}
