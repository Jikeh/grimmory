package org.booklore.model.dto.moonsync;

import org.booklore.model.enums.BookFileType;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonPlaceTrace;
import org.booklore.service.moonsync.position.epub.MoonPlaceTrace.Excerpt;
import org.booklore.service.moonsync.store.MoonStoreException;

import java.time.Instant;

/**
 * Both sides of a linked book file as they are, and each step from Moon+'s position to the place in Grimmory.
 *
 * @param fileName     the book file's name in Grimmory
 * @param moonFileName the name of the book's file on the phone
 * @param problem      why Moon+'s folder can't be read, or null; there is nothing of Moon+'s then but what is in {@code state}
 * @param positionFile null when Moon+ has none, as {@code notesFile}
 * @param position     what the position file says; null when it can't be understood
 * @param renderMode   how Moon+ is taken to show the book, which its positions depend on; null for a PDF, and with {@code bookError}
 * @param bookError    why the book's file can't be read or converted in, or null
 * @param conversion   null without a position in the book's format
 * @param synced       whether progress is synced for the format, with the switches as they are
 * @param dryRun       whether a sync only writes down what it would do
 * @param exact        whether exact positions are to be taken over into this format; otherwise a sync only takes the percentage
 * @param state        what both sides were at the last sync; null when there was none
 * @param opened       Grimmory's place when the file was last opened there without anyone reading on; null when it wasn't, or was read since
 */
public record MoonInspection(
        long bookFileId,
        String fileName,
        BookFileType type,
        String moonFileName,
        MoonStoreException.Problem problem,
        MoonFileContent positionFile,
        MoonFileContent notesFile,
        Position position,
        RenderMode renderMode,
        String bookError,
        Conversion conversion,
        boolean synced,
        boolean dryRun,
        boolean exact,
        SyncState state,
        OpenedPlace opened,
        GrimmoryProgress grimmory
) {

    /**
     * @param text  as Moon+ wrote it, unpacked; null when that can't be done
     * @param error why it can't be understood, or null
     */
    public record MoonFileContent(String name, Instant modifiedAt, String md5, String text, String error) {
    }

    /**
     * Moon+'s position: {@code chapter}, {@code split} and {@code offset}, or in a PDF {@code page}. The others are null.
     *
     * @param page    counted from 0
     * @param percent as it is written, without the sign
     * @param sentByGrimmory whether it carries Grimmory's own device ID, so the phone can be elsewhere; one sent with a borrowed ID doesn't
     */
    public record Position(String deviceId, Integer chapter, Integer split, Long offset, Integer page, String percent, String webViewScrollOffset,
                           boolean sentByGrimmory) {
    }

    /** @param calibrated whether one of the book's highlights confirmed it; otherwise it is what current versions of Moon+ do */
    public record RenderMode(boolean trimBlankSpace, boolean indentParagraph, boolean calibrated) {
    }

    /**
     * @param steps   null for a PDF, and without the book
     * @param page    of a PDF, counted from 1; null for others, and when the PDF has no such page or can't be read
     * @param percent what a sync takes for the place: Grimmory's own percentage, or else Moon+'s
     */
    public record Conversion(MoonPlaceTrace steps, Integer page, double percent) {
    }

    /**
     * @param moonModifiedAt       of the file that was looked at last, as {@code moonMd5}
     * @param moonPosition         the last one that was taken for Moon+'s position, as in its file. Not always what that file had: an old
     *                             one that was uploaded again isn't taken for it
     * @param positionUnresolvable whether that leads to no exact place
     * @param inStep               whether Grimmory was there then, or was brought there
     * @param overwriteMoon        whether Grimmory's position is still to be sent, also without anyone reading on
     * @param skippedPlace         Moon+'s place that was left alone and is still to be decided on, or null
     */
    public record SyncState(Instant moonModifiedAt, String moonMd5, String moonPosition, boolean positionUnresolvable, String grimmoryPosition,
                            Float grimmoryPercent, boolean inStep, boolean overwriteMoon, String skippedPlace) {
    }

    /** @param unsent whether someone had read on to it before, and it is still to be sent */
    public record OpenedPlace(String position, Float percent, boolean unsent) {
    }

    /**
     * @param file   the place in this file; null when it wasn't read
     * @param book   the place that the book's e-book files share, where the reader opens any of them; null when none was read, and for a PDF
     * @param text   at the place in this file; null when it leads to no certain place
     * @param inMoon where that is in Moon+; null when that isn't known, and in a PDF
     * @param pageInMoon the same in a PDF, counted from 0
     */
    public record GrimmoryProgress(StoredPlace file, StoredPlace book, Excerpt text, MoonPoint inMoon, Integer pageInMoon) {
    }

    /** @param position a CFI, a PDF's page, or null when only the percentage is known */
    public record StoredPlace(String position, String href, Float percent, Instant readAt) {
    }
}
