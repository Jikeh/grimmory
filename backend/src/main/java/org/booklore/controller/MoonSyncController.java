package org.booklore.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.booklore.config.security.annotation.CheckBookAccess;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonConnectionTestResult;
import org.booklore.model.dto.moonsync.MoonDeletedHighlights;
import org.booklore.model.dto.moonsync.MoonInspection;
import org.booklore.model.dto.moonsync.MoonLinkOverview;
import org.booklore.model.dto.moonsync.MoonReaderOpening;
import org.booklore.model.dto.moonsync.MoonReaderPlace;
import org.booklore.model.dto.moonsync.MoonReaderSync;
import org.booklore.model.dto.moonsync.MoonSyncAllRun;
import org.booklore.model.dto.moonsync.MoonSyncChoices;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncHistoryPage;
import org.booklore.model.dto.moonsync.MoonSyncSettingsResponse;
import org.booklore.model.dto.moonsync.MoonSyncWarnings;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.service.moonsync.MoonSyncService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;

@Tag(name = "Moon+ Sync", description = "Endpoints for syncing with Moon+ Reader through its Google Drive folder")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/moon-sync")
public class MoonSyncController {

    private final MoonSyncService moonSyncService;

    @Operation(summary = "Get the Moon+ sync settings")
    @PreAuthorize("@securityUtil.isAdmin()")
    @GetMapping("/settings")
    public MoonSyncSettingsResponse getSettings() {
        return moonSyncService.settings();
    }

    @Operation(summary = "Save the Moon+ sync settings",
            description = "Turning sync on, or changing the connection, also links Moon+'s books and syncs each once. So does turning on a switch for something that is to be synced.")
    @PreAuthorize("@securityUtil.isAdmin()")
    @PutMapping("/settings")
    public MoonSyncSettingsResponse saveSettings(
            @RequestBody @Valid MoonSyncSettings settings,
            @Parameter(description = "Whether to save nothing when that would sync every linked book, turn the background sync on, or have either send another format, "
                    + "with something sent to Moon+ and not in a dry run. "
                    + "'booksToConfirm' then says how many books that is about, and saving them without this goes on.")
            @RequestParam(defaultValue = "false") boolean askBeforeSending) {
        return moonSyncService.saveSettings(settings, askBeforeSending);
    }

    @Operation(summary = "Test a connection to Moon+'s Drive folder", description = "The connection needn't be saved. Nothing is written.")
    @PreAuthorize("@securityUtil.isAdmin()")
    @PostMapping("/connection-test")
    public MoonConnectionTestResult testConnection(@RequestBody MoonSyncSettings.Connection connection) {
        return moonSyncService.testConnection(connection);
    }

    @Operation(summary = "List the books linked to Moon+, and Moon+'s books that aren't")
    @PreAuthorize("@securityUtil.isAdmin()")
    @GetMapping("/links")
    public MoonLinkOverview getLinks() {
        return moonSyncService.links();
    }

    @Operation(summary = "Get a book's links to Moon+", description = "One entry per file Moon+ can sync; none while sync is off, or for users it isn't linked to.")
    @CheckBookAccess(bookIdParam = "bookId")
    @GetMapping("/books/{bookId}/links")
    public List<MoonBookLink> getBookLinks(@Parameter(description = "ID of the book") @PathVariable long bookId) {
        return moonSyncService.linksOf(bookId);
    }

    @Operation(summary = "Take over what is new in Moon+ for a book",
            description = "And send Grimmory's new and changed highlights, if that is on, but not its position. Links files that Moon+ has by now first, "
                    + "and gives the files in Moon+'s folder of a book that Moon+ has downloaded since the name of the download. "
                    + "Returns what was done or decided: nothing when there is nothing new, while sync is off, or for users it isn't linked to.")
    @CheckBookAccess(bookIdParam = "bookId")
    @PostMapping("/books/{bookId}/pull")
    public List<MoonSyncHistoryEntry> pullBook(@Parameter(description = "ID of the book") @PathVariable long bookId) {
        return moonSyncService.pull(bookId);
    }

    @Operation(summary = "Sync a book with Moon+ both ways",
            description = "Takes over what is new in Moon+, or else sends Grimmory's position there if that is new and the switch for its format is on. "
                    + "Highlights go both ways, each if its switch is on. "
                    + "Returns what was done or decided: nothing when neither side has anything new, while sync is off, or for users it isn't linked to.")
    @CheckBookAccess(bookIdParam = "bookId")
    @PostMapping("/books/{bookId}/sync")
    public List<MoonSyncHistoryEntry> syncBook(@Parameter(description = "ID of the book") @PathVariable long bookId) {
        return moonSyncService.sync(bookId);
    }

    @Operation(summary = "Sync every linked book with Moon+ both ways",
            description = "Links Moon+'s new books first. Goes on in the background, and isn't started twice. Does nothing while sync is off.")
    @PreAuthorize("@securityUtil.isAdmin()")
    @PostMapping("/sync-all")
    public MoonSyncAllRun syncAll() {
        return moonSyncService.syncAll();
    }

    @Operation(summary = "Get how far syncing every linked book is", description = "Or how it ended the last time, also when it was the background sync.")
    @PreAuthorize("@securityUtil.isAdmin()")
    @GetMapping("/sync-all")
    public MoonSyncAllRun getSyncAll() {
        return moonSyncService.syncAllRun();
    }

    @Operation(summary = "List what is wrong with Moon+ sync right now",
            description = "About every book, and about single ones. Nothing while sync is off, or for users it isn't linked to.")
    @GetMapping("/warnings")
    public MoonSyncWarnings getWarnings() {
        return moonSyncService.warnings();
    }

    @Operation(summary = "Get what can be decided about a book's sync",
            description = "Positions of Moon+ that were left alone, and those taken over that can be undone; none for users sync isn't linked to.")
    @CheckBookAccess(bookIdParam = "bookId")
    @GetMapping("/books/{bookId}/choices")
    public MoonSyncChoices getBookChoices(@Parameter(description = "ID of the book") @PathVariable long bookId) {
        return moonSyncService.choices(bookId);
    }

    @Operation(summary = "Take over a position of Moon+ that was left alone",
            description = "Returns what was done or decided: nothing when that isn't up for decision any more.")
    @CheckBookAccess(bookIdParam = "bookId")
    @PostMapping("/books/{bookId}/history/{entryId}/use-moon")
    public List<MoonSyncHistoryEntry> useMoon(
            @Parameter(description = "ID of the book") @PathVariable long bookId,
            @Parameter(description = "ID of the entry in the book's sync history") @PathVariable long entryId) {
        return moonSyncService.useMoon(bookId, entryId);
    }

    @Operation(summary = "Keep Grimmory's position instead of one of Moon+ that was left alone",
            description = "Also sends it to Moon+ if the switch for its format is on. Returns what was done or decided: nothing when that isn't up for decision any more.")
    @CheckBookAccess(bookIdParam = "bookId")
    @PostMapping("/books/{bookId}/history/{entryId}/keep-grimmory")
    public List<MoonSyncHistoryEntry> keepGrimmory(
            @Parameter(description = "ID of the book") @PathVariable long bookId,
            @Parameter(description = "ID of the entry in the book's sync history") @PathVariable long entryId) {
        return moonSyncService.keepGrimmory(bookId, entryId);
    }

    @Operation(summary = "Undo the last position taken over from Moon+",
            description = "Grimmory goes back to where it was before, and Moon+ gets that if the switch for its format is on. "
                    + "Returns what was done: nothing when the entry isn't the last one, or was undone.")
    @CheckBookAccess(bookIdParam = "bookId")
    @PostMapping("/books/{bookId}/history/{entryId}/undo")
    public List<MoonSyncHistoryEntry> undo(
            @Parameter(description = "ID of the book") @PathVariable long bookId,
            @Parameter(description = "ID of the entry in the book's sync history") @PathVariable long entryId) {
        return moonSyncService.undo(bookId, entryId);
    }

    @Operation(summary = "List a book's highlights that sync deleted in the last 30 days",
            description = "Here, because they were deleted in Moon+, or there, because they were deleted here. None for users sync isn't linked to.")
    @CheckBookAccess(bookIdParam = "bookId")
    @GetMapping("/books/{bookId}/deleted-highlights")
    public MoonDeletedHighlights getDeletedHighlights(@Parameter(description = "ID of the book") @PathVariable long bookId) {
        return moonSyncService.deletedHighlights(bookId);
    }

    @Operation(summary = "Bring back a highlight that sync deleted",
            description = "Makes it anew in Grimmory, and sends it to Moon+ as a new one if highlights are sent. Returns what that sync did or decided. "
                    + "Not in a dry run, and only for 30 days.")
    @CheckBookAccess(bookIdParam = "bookId")
    @PostMapping("/books/{bookId}/deleted-highlights/{deletedId}/restore")
    public List<MoonSyncHistoryEntry> restoreHighlight(
            @Parameter(description = "ID of the book") @PathVariable long bookId,
            @Parameter(description = "ID of the deleted highlight in the list") @PathVariable long deletedId) {
        return moonSyncService.restoreHighlight(bookId, deletedId);
    }

    @Operation(summary = "Get whether Grimmory's reader is to ask Moon+ for its position in a file",
            description = "And for its highlights. Doesn't look at Moon+'s folder: for a file that isn't linked it is to ask, too, but not to wait. Only for the user sync is linked to.")
    @CheckBookAccess(bookIdParam = "bookId")
    @GetMapping("/books/{bookId}/files/{bookFileId}/reader")
    public MoonReaderSync getReaderSync(
            @Parameter(description = "ID of the book") @PathVariable long bookId,
            @Parameter(description = "ID of the book file") @PathVariable long bookFileId) {
        return moonSyncService.readerSync(bookId, bookFileId);
    }

    @Operation(summary = "Look for Moon+'s position before Grimmory's reader opens a file, or when someone is back at one that stayed open",
            description = "Takes it over if it is close to the place of the reader. If it isn't, or it would be left alone, nothing is changed, "
                    + "and it is returned to ask which side to follow. Returns nothing when the reader can go on at its own place, and Grimmory's place "
                    + "when the reader is still at one that was undone.")
    @CheckBookAccess(bookIdParam = "bookId")
    @PostMapping("/books/{bookId}/files/{bookFileId}/reader/open")
    public Optional<MoonReaderPlace> openReader(
            @Parameter(description = "ID of the book") @PathVariable long bookId,
            @Parameter(description = "ID of the book file") @PathVariable long bookFileId,
            @RequestBody MoonReaderOpening opening) {
        return moonSyncService.openReader(bookId, bookFileId, opening);
    }

    @Operation(summary = "Sync the highlights of a file that Grimmory's reader opens",
            description = "Each way only if its switch is on. Returns what was done or decided; nothing when neither side has anything new, or for users sync isn't linked to.")
    @CheckBookAccess(bookIdParam = "bookId")
    @PostMapping("/books/{bookId}/files/{bookFileId}/reader/highlights")
    public List<MoonSyncHistoryEntry> syncHighlights(
            @Parameter(description = "ID of the book") @PathVariable long bookId,
            @Parameter(description = "ID of the book file") @PathVariable long bookFileId) {
        return moonSyncService.syncHighlights(bookId, bookFileId);
    }

    @Operation(summary = "Jump to the position of Moon+ that the reader asked about",
            description = "If Moon+ has moved on meanwhile, that is left to the next sync. Returns what was done or decided; nothing when the question was settled meanwhile.")
    @CheckBookAccess(bookIdParam = "bookId")
    @PostMapping("/books/{bookId}/files/{bookFileId}/reader/jump")
    public List<MoonSyncHistoryEntry> jumpToMoon(
            @Parameter(description = "ID of the book") @PathVariable long bookId,
            @Parameter(description = "ID of the book file") @PathVariable long bookFileId,
            @Parameter(description = "'moonPlace' of the position asked about") @RequestParam String moonPlace) {
        return moonSyncService.jump(bookId, bookFileId, moonPlace);
    }

    @Operation(summary = "Stay at Grimmory's position instead of the one of Moon+ that the reader asked about",
            description = "Also sends it to Moon+ if the switch for its format is on, unless Moon+ has moved on meanwhile. Returns what was done or decided.")
    @CheckBookAccess(bookIdParam = "bookId")
    @PostMapping("/books/{bookId}/files/{bookFileId}/reader/stay")
    public List<MoonSyncHistoryEntry> stayInGrimmory(
            @Parameter(description = "ID of the book") @PathVariable long bookId,
            @Parameter(description = "ID of the book file") @PathVariable long bookFileId,
            @Parameter(description = "'moonPlace' of the position asked about") @RequestParam String moonPlace) {
        return moonSyncService.stay(bookId, bookFileId, moonPlace);
    }

    @Operation(summary = "Look at both sides of a book's sync, to find out why a place is wrong",
            description = "Moon+'s files as they are, each step from its position to the place in Grimmory, what was stored at the last sync, and Grimmory's "
                    + "progress. One entry per linked file; none while sync is off. Changes nothing.")
    @PreAuthorize("@securityUtil.isAdmin()")
    @CheckBookAccess(bookIdParam = "bookId")
    @GetMapping("/books/{bookId}/inspection")
    public List<MoonInspection> inspectBook(@Parameter(description = "ID of the book") @PathVariable long bookId) {
        return moonSyncService.inspect(bookId);
    }

    @Operation(summary = "Get a page of a book's sync history", description = "Newest first; none for users sync isn't linked to.")
    @CheckBookAccess(bookIdParam = "bookId")
    @GetMapping("/books/{bookId}/history")
    public MoonSyncHistoryPage getBookHistory(
            @Parameter(description = "ID of the book") @PathVariable long bookId,
            @Parameter(description = "'next' of the page before; none for the first") @RequestParam(required = false) Long before) {
        return moonSyncService.historyOf(bookId, before);
    }

    @Operation(summary = "Get a page of the sync history of all books", description = "Newest first.")
    @PreAuthorize("@securityUtil.isAdmin()")
    @GetMapping("/history")
    public MoonSyncHistoryPage getHistory(
            @Parameter(description = "'next' of the page before; none for the first") @RequestParam(required = false) Long before) {
        return moonSyncService.history(before);
    }
}
