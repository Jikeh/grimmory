package org.booklore.service.moonsync;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.MoonSyncHistoryEntity;
import org.booklore.model.enums.MoonNameMatch;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.service.moonsync.MoonBookLinkService.Linking;
import org.booklore.service.moonsync.MoonBookLinkService.OtherName;
import org.booklore.service.moonsync.MoonBookLinkService.RenamedNotes;
import org.booklore.service.moonsync.MoonBookLinkService.RenamedPosition;
import org.booklore.service.moonsync.matching.MoonDownload;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonFolderListing;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Brings the link of a book, and its files in Moon+'s folder, to the name that the phone has it by: Moon+ only looks for files of that name. When Moon+ downloads a
 * book from Grimmory's catalog, that is another one than an older copy on the phone has, or than Grimmory started the book under. The files are renamed then, whoever
 * wrote them, as it is the same book: so it takes no second spare file, and no place is left behind under a name that nobody reads any more.
 */
@Slf4j
@Service
@RequiredArgsConstructor
class MoonRenaming {

    private final MoonStoreFactory storeFactory;
    private final MoonDownloads downloads;
    private final MoonNews news;
    private final MoonBookLinkService linkService;
    private final MoonProgressService progressService;
    private final MoonHighlightService highlightService;
    private final MoonMadeFiles madeFiles;
    private final MoonFolderListing folderListing;
    private final MoonSyncHistory history;
    private final MoonWarningService warnings;

    /** Names that came to nothing, as when another book has the better claim to one. Not to be tried with every sync, but again after a while. */
    private final Cache<WantedName, Boolean> inVain = Caffeine.newBuilder().maximumSize(1000).expireAfterWrite(Duration.ofMinutes(10)).build();

    private record WantedName(long userId, long bookFileId, String moonFileName) {
    }

    private enum End {
        /** The files that were there have the name now, and the link, too. */
        RENAMED,
        /** Only the link has it: there was nothing of the book to rename, or Moon+ has files of that name. */
        LINKED_ANEW,
        /** It can't be done for now, and trying again soon won't help. */
        IN_VAIN,
        /** The next sync is to try again. */
        LATER
    }

    /**
     * @param linkedAnew the book files that only the link has another name of: they are still to be synced. Those whose files were renamed were synced right before that
     * @param entries    what the syncs before did, and what went wrong
     */
    record Renamed(Set<Long> linkedAnew, List<MoonSyncHistoryEntry> entries) {
    }

    /** Moon+ has downloaded a file, so what came to nothing before is to be tried again at once. */
    void forgetFailures(long bookFileId) {
        inVain.asMap().keySet().removeIf(wanted -> wanted.bookFileId() == bookFileId);
    }

    /**
     * Does nothing in a dry run, nor where nothing is sent. What fails is tried again by the next sync, or by the first one after
     * ten minutes when that wouldn't help sooner.
     *
     * @param which  given each linked file
     * @param before syncs one under its old name, so that what was read there since isn't lost. Null when nothing may be synced yet: then no file is
     *               renamed, but a link can still go to what Moon+ has of the download, or get its name if Moon+'s folder has nothing for it
     */
    Renamed toNamesOnPhone(long bookId, Predicate<BookFileEntity> which, MoonSyncSettings settings,
                           @Nullable Function<MoonLinkedFile, List<MoonSyncHistoryEntry>> before) {
        Renamed done = new Renamed(new HashSet<>(), new ArrayList<>());
        for (OtherName other : linkService.otherNames(bookId, which, settings)) {
            MoonLinkedFile link = other.link();
            WantedName wanted = new WantedName(link.userId(), link.bookFileId(), other.name());
            if (inVain.getIfPresent(wanted) != null) {
                continue;
            }
            switch (rename(other, settings, before, done.entries())) {
                case RENAMED -> log.debug("Moon+ sync: the files of '{}' have the name '{}'", link.moonFileName(), other.name());
                case LINKED_ANEW -> done.linkedAnew().add(link.bookFileId());
                case IN_VAIN -> inVain.put(wanted, true);
                case LATER -> log.debug("Moon+ sync: '{}' is still to get the name '{}'", link.moonFileName(), other.name());
            }
        }
        return done;
    }

    private End rename(OtherName other, MoonSyncSettings settings, @Nullable Function<MoonLinkedFile, List<MoonSyncHistoryEntry>> before,
                       List<MoonSyncHistoryEntry> entries) {
        MoonLinkedFile link = other.link();
        try {
            // No sync of the book may look for the old name meanwhile.
            return progressService.withoutSync(link, () -> highlightService.withoutSync(link, () -> linkService.isLinkedTo(link, link.moonFileName())
                    ? new Attempt(other, settings, entries).run(before) : End.LATER));
        } catch (MoonStoreException e) {
            log.warn("Moon+ sync: can't rename the files of '{}' to '{}' ({}): {}", link.moonFileName(), other.name(), e.getProblem(), e.getMessage());
            fail(other, settings, e.getProblem(), entries);
            return e.getProblem().affectsEveryBook() ? End.LATER : End.IN_VAIN;
        } catch (RuntimeException e) {
            log.error("Moon+ sync: renaming the files of '{}' to '{}' failed", link.moonFileName(), other.name(), e);
            fail(other, settings, null, entries);
            return End.IN_VAIN;
        }
    }

    /** What matters is what isn't there under the new name: the position, or only highlights if that isn't sent. */
    private void fail(OtherName other, MoonSyncSettings settings, @Nullable Problem problem, List<MoonSyncHistoryEntry> entries) {
        if (problem != null && problem.affectsEveryBook()) {
            warnings.folderFailed(other.link().userId(), problem);
        }
        MoonSyncKind kind = MoonProgressService.isSent(other.link().type(), settings) ? MoonSyncKind.PROGRESS : MoonSyncKind.HIGHLIGHTS;
        history.add(other.link().bookFileId(), entry(other, kind, MoonSyncResult.FAILED).problem(problem).build()).ifPresent(entries::add);
    }

    private static MoonSyncHistoryEntity.MoonSyncHistoryEntityBuilder entry(OtherName other, MoonSyncKind kind, MoonSyncResult result) {
        return MoonSyncHistoryEntity.builder().userId(other.link().userId()).direction(MoonSyncDirection.TO_MOON).kind(kind).result(result).moonFileName(other.name());
    }

    /** One book file, while nothing else syncs it. Can go on where one ended whose last answer from Google got lost. */
    private final class Attempt {

        private final OtherName other;
        private final MoonLinkedFile link;
        private final MoonLinkedFile named;
        private final MoonSyncSettings settings;
        private final List<MoonSyncHistoryEntry> entries;
        private final MoonStore store;

        Attempt(OtherName other, MoonSyncSettings settings, List<MoonSyncHistoryEntry> entries) {
            this.other = other;
            this.link = other.link();
            this.named = link.named(other.name());
            this.settings = settings;
            this.entries = entries;
            this.store = storeFactory.open(MoonBookLinkService.connection(settings.getConnection()));
        }

        End run(@Nullable Function<MoonLinkedFile, List<MoonSyncHistoryEntry>> before) {
            boolean isTaken = isMoons(MoonFile.positionName(other.name())) || isMoons(MoonFile.notesName(other.name()));
            boolean hasFiles = hasFiles(link);
            if (isTaken || !hasFiles && !hasFiles(named)) {
                return isTaken || other.mayBeWithoutFile() ? linkAnew(before) : End.IN_VAIN;
            }
            if (!other.isDownload() || isOldCopyInUse()) {
                return End.IN_VAIN;
            }
            if (before == null || !hasAnythingToRename()) {
                return End.LATER;
            }
            MoonNameMatch by = linkService.claimName(link, other.name(), settings).orElse(null);
            if (by == null) {
                return End.IN_VAIN;
            }
            if (hasFiles) {
                if (!sync(before) || !progressService.isSettled(link, store, settings)) {
                    return End.LATER;
                }
            }
            downloads.rememberOlderCopy(link.userId(), link.bookFileId(), link.moonFileName(), !madeFiles.isUnread(link.userId(), link.moonFileName()));
            RenamedPosition position = progressService.rename(link, other.name(), store, settings).orElse(null);
            RenamedNotes notes = highlightService.rename(link, other.name(), store, settings).orElse(null);
            folderListing.forget();
            if (position == null && notes == null && hasFiles || isLeftBehind(position, notes)) {
                return End.LATER;
            }
            if (!linkService.rename(link, other.name(), by, position, notes)) {
                return End.LATER;
            }
            if (position != null || notes != null) {
                history.add(link.bookFileId(), entry(other, MoonSyncKind.LINK, MoonSyncResult.APPLIED).build()).ifPresent(entries::add);
                log.info("Moon+ sync: renamed the files of '{}' to '{}', as Moon+ has downloaded the book", link.moonFileName(), other.name());
            }
            // Without files of its own it can have got another book's, and what they say is still to be written over.
            return hasFiles ? End.RENAMED : End.LINKED_ANEW;
        }

        /** @return whether Moon+'s folder could be used */
        private boolean sync(Function<MoonLinkedFile, List<MoonSyncHistoryEntry>> before) {
            List<MoonSyncHistoryEntry> synced = before.apply(link);
            entries.addAll(synced);
            return MoonWarningService.folderProblem(synced).isEmpty();
        }

        /**
         * Whether there is a file that may get the name, or was about to, or will be there once the book is synced. Without any the link stays where Moon+'s files are, as
         * in a folder that may only be read.
         */
        private boolean hasAnythingToRename() {
            return MoonProgressService.isSent(link.type(), settings) && hasFile(MoonFile::positionName)
                    || MoonHighlightService.isSent(link.holdsHighlights(), settings) && hasFile(MoonFile::notesName)
                    || linkService.hasHighlightsToStartWith(link, settings);
        }

        private boolean hasFile(UnaryOperator<String> fileName) {
            return Stream.of(link, named).anyMatch(file -> store.find(fileName.apply(file.moonFileName())).isPresent());
        }

        /** Whether a file kept its old name that could have got the other one: Moon+ has just written to it. One that may not be written stays there for good. */
        private boolean isLeftBehind(@Nullable RenamedPosition position, @Nullable RenamedNotes notes) {
            return position == null && MoonProgressService.isSent(link.type(), settings) && store.find(MoonFile.positionName(link.moonFileName())).isPresent()
                    || notes == null && MoonHighlightService.isSent(link.holdsHighlights(), settings) && store.find(MoonFile.notesName(link.moonFileName())).isPresent();
        }

        private boolean hasFiles(MoonLinkedFile file) {
            return store.find(MoonFile.positionName(file.moonFileName())).isPresent() || store.find(MoonFile.notesName(file.moonFileName())).isPresent();
        }

        /** Whether the phone has the book under its old name, too, and may no longer have the download, or never had. The link goes there once Moon+ uploads something for it. */
        private boolean isOldCopyInUse() {
            return downloads.of(link.userId(), link.bookFileId()).filter(MoonDownload::isRecent).isEmpty() && !isHalfRenamed()
                    && (isMoons(MoonFile.positionName(link.moonFileName())) || isMoons(MoonFile.notesName(link.moonFileName())));
        }

        /**
         * Whether one of the two files has the new name already, and no longer the old one, so that the other one is to follow. One that was made for the download is there
         * next to the older copy's.
         */
        private boolean isHalfRenamed() {
            return isRenamed(MoonFile::positionName) || isRenamed(MoonFile::notesName)
                    && store.find(MoonFile.notesName(named.moonFileName())).filter(notes -> highlightService.isLastWritten(link, notes)).isPresent();
        }

        private boolean isRenamed(UnaryOperator<String> fileName) {
            return store.find(fileName.apply(named.moonFileName())).isPresent() && store.find(fileName.apply(link.moonFileName())).isEmpty();
        }

        /** Whether there is a file that Moon+ wrote to last. */
        private boolean isMoons(String name) {
            return store.find(name).filter(file -> !madeFiles.isUntouched(link.userId(), file) && !highlightService.isLastWritten(link, file)).isPresent();
        }

        /** What Moon+ wrote for the older copy is synced first, if nobody has looked at it yet. */
        private End linkAnew(@Nullable Function<MoonLinkedFile, List<MoonSyncHistoryEntry>> before) {
            Linking linking = linkService.link(named, settings, false);
            if (linking == Linking.TO_SYNC_FIRST && before != null && sync(before) && !news.isPlaceUndecided(link, store, settings)) {
                linking = linkService.link(named, settings, true);
            }
            return switch (linking) {
                case LINKED -> End.LINKED_ANEW;
                case TO_SYNC_FIRST, BUSY -> End.LATER;
                case REFUSED -> End.IN_VAIN;
            };
        }
    }
}
