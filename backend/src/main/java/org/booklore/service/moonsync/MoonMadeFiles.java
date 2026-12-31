package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import org.booklore.model.entity.MoonMadeFileEntity;
import org.booklore.repository.MoonMadeFileRepository;
import org.booklore.service.moonsync.matching.MoonBookFile;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonFolderListing;
import org.booklore.service.moonsync.store.MoonStore;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.util.DigestUtils;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The position and highlight files that Grimmory made in Moon+'s folder, or gave the name of a download, whoever made them. As long as Moon+ has written neither for a book, the phone may have it under
 * another name, and never read them.
 */
@Service
@RequiredArgsConstructor
class MoonMadeFiles {

    private final MoonMadeFileRepository repository;
    private final MoonFolderListing folderListing;

    /**
     * The book file that one of Moon+'s files was made for, as long as it is still as Grimmory made it, or wrote it since, and Moon+ isn't known to have written
     * the book's other one; null for any other. {@link MoonBookFile} compares the two as well. One that Grimmory gave its name counts, too, whoever made it.
     */
    Function<MoonFile, @Nullable Long> madeFor(long userId) {
        Map<String, MoonMadeFileEntity> made = repository.findOfBooksThatAreThere(userId).stream()
                .collect(Collectors.toMap(MoonMadeFileEntity::getMoonFileName, Function.identity()));
        return file -> Optional.ofNullable(made.get(file.name())).filter(one -> !one.isKnownInMoon() && isUntouched(one, file.md5()))
                .map(MoonMadeFileEntity::getBookFileId).orElse(null);
    }

    /** Whether Moon+ hasn't written to a file since Grimmory made it, or gave it its name. */
    boolean isUntouched(long userId, MoonFile file) {
        return repository.findByUserIdAndMoonFileName(userId, file.name()).filter(made -> isUntouched(made, file.md5())).isPresent();
    }

    /** Whether one of a linked book's files in Moon+'s folder is as Grimmory made it, or wrote it since. Not one of Moon+'s that only got its name from Grimmory. */
    boolean isAsMade(MoonLinkedFile link, MoonFile file) {
        return isAsMade(link, file.name(), file.md5());
    }

    /** {@link #isAsMade} for the highlight file, by its checksum. */
    boolean areNotesAsMade(MoonLinkedFile link, String md5) {
        return isAsMade(link, MoonFile.notesName(link.moonFileName()), md5);
    }

    private boolean isAsMade(MoonLinkedFile link, String name, String md5) {
        return find(link, name, md5).isPresent();
    }

    private Optional<MoonMadeFileEntity> find(MoonLinkedFile link, String name, String md5) {
        return repository.findByUserIdAndMoonFileName(link.userId(), name).filter(made -> isAsMade(made, md5));
    }

    /** A book file is linked to the name: what was made under it is for that one now. It can have been for one that came back as another one. */
    void linked(long userId, String moonFileName, long bookFileId) {
        repository.setBookFile(userId, bothNames(moonFileName), bookFileId);
    }

    /** Whether everything in a highlight file that is as Grimmory made it was sent from the book that the linked file is in, or came there. */
    boolean areNotesOfBook(MoonLinkedFile link, MoonFile notes) {
        return find(link, notes.name(), notes.md5()).filter(made -> Objects.equals(made.getBookId(), link.bookId())).isPresent();
    }

    /** Whether a file is as Grimmory made or renamed it for another book file. Not one of a deleted book: that can be back as this one. */
    boolean isMadeForAnother(MoonLinkedFile link, MoonFile file) {
        return repository.findOfBooksThatAreThere(link.userId()).stream()
                .anyMatch(made -> made.getMoonFileName().equals(file.name()) && isUntouched(made, file.md5()) && made.getBookFileId() != link.bookFileId());
    }

    /** Everything in a highlight file that Grimmory made came to the book that the linked file is in, unless it was deleted there. */
    void cameToBook(MoonLinkedFile link, MoonFile notes) {
        repository.setBook(link.userId(), notes.name(), link.bookId());
    }

    private static boolean isAsMade(MoonMadeFileEntity made, String md5) {
        return !made.isFromMoon() && isUntouched(made, md5);
    }

    private static boolean isUntouched(MoonMadeFileEntity made, String md5) {
        return md5.equals(made.getMd5()) || md5.equals(made.getNextMd5());
    }

    /** Whether Grimmory made a file for a book of this name, or set out to, and no sync has seen since that Moon+ wrote one of the two. */
    boolean isUnread(long userId, String moonFileName) {
        return repository.existsByUserIdAndMoonFileNameInAndKnownInMoon(userId, bothNames(moonFileName), false);
    }

    /**
     * Makes a file that isn't there.
     *
     * @param name of the {@code .po} or {@code .an}
     * @return empty when Moon+ was faster
     */
    Optional<MoonFile> make(MoonLinkedFile link, MoonStore store, String name, byte[] content) {
        String other = MoonFile.isPosition(name) ? MoonFile.notesName(link.moonFileName()) : MoonFile.positionName(link.moonFileName());
        boolean isKnown = repository.existsByUserIdAndMoonFileNameInAndKnownInMoon(link.userId(), bothNames(link.moonFileName()), true)
                || store.find(other).filter(file -> !isUntouched(link.userId(), file)).isPresent();
        Optional<MoonFile> made = make(link, store, name, Optional.empty(), content, isKnown);
        // Or the book's page would go on saying for a while that Moon+ has no file of the book.
        folderListing.forget();
        return made;
    }

    /**
     * Makes a highlight file of Moon+'s that only has deleted notes one of Grimmory's: every highlight in it is then.
     *
     * @return empty when Moon+ has changed it
     */
    Optional<MoonFile> takeOver(MoonLinkedFile link, MoonStore store, MoonFile before, byte[] content) {
        return make(link, store, before.name(), Optional.of(before), content, true);
    }

    /**
     * That is remembered before it is done: Google's answer can get lost, and the book's other file, which is synced at the same time, mustn't take this one for
     * Moon+'s.
     */
    private Optional<MoonFile> make(MoonLinkedFile link, MoonStore store, String name, Optional<MoonFile> before, byte[] content, boolean isKnown) {
        remember(link, name, DigestUtils.md5DigestAsHex(content), isKnown, false);
        return store.writeIfUnchanged(name, content, before);
    }

    private void remember(MoonLinkedFile link, String name, String md5, boolean isKnown, boolean isFromMoon) {
        // Google's answer can have got lost the last time.
        if (repository.setMade(link.userId(), link.bookFileId(), link.bookId(), name, md5, isFromMoon) == 0) {
            MoonMadeFileEntity made = new MoonMadeFileEntity();
            made.setUserId(link.userId());
            made.setBookFileId(link.bookFileId());
            made.setBookId(link.bookId());
            made.setMoonFileName(name);
            made.setMd5(md5);
            made.setKnownInMoon(isKnown);
            made.setFromMoon(isFromMoon);
            repository.save(made);
        }
    }

    /**
     * Writes to a file that is there. When it is Grimmory's own, it is to stay that, also when Google's answer gets lost.
     *
     * @return empty when Moon+ has changed it
     */
    Optional<MoonFile> replace(MoonLinkedFile link, MoonStore store, MoonFile before, byte[] content) {
        repository.setNext(link.userId(), link.bookId(), before.name(), before.md5(), DigestUtils.md5DigestAsHex(content));
        return store.writeIfUnchanged(before.name(), content, Optional.of(before));
    }

    /**
     * Gives a file the name that the phone has the book by now. The copy of that name hasn't read it yet, whoever wrote to it before. A position is Grimmory's own then.
     * Remembered before it is done, as in {@link #make}.
     *
     * @param link    under its old name
     * @param there   a file that has the new name already, and that nobody needs: it gets the content then, and the other one stays. Null for none
     * @param newName of the book's file on the phone
     * @param content for that copy
     * @return empty when Moon+ has changed the file, or made one of that name
     */
    Optional<MoonFile> rename(MoonLinkedFile link, MoonStore store, MoonFile before, String newName, @Nullable MoonFile there, byte[] content) {
        String name = MoonFile.isPosition(before.name()) ? MoonFile.positionName(newName) : MoonFile.notesName(newName);
        boolean isOfBook = MoonFile.isPosition(name) || areNotesOfBook(link, before);
        remember(link, name, DigestUtils.md5DigestAsHex(content), false, MoonFile.isNotes(name) && !isAsMade(link, before));
        if (!isOfBook) {
            repository.setBook(link.userId(), name, null);
        }
        if (there != null) {
            return store.writeIfUnchanged(name, content, Optional.of(there));
        }
        Optional<MoonFile> renamed = store.renameIfUnchanged(before, name, content);
        renamed.ifPresent(_ -> repository.deleteByName(link.userId(), before.name()));
        return renamed;
    }

    /**
     * When someone else wrote to a file since, or made it, that was Moon+, which knows the book by this name then.
     *
     * @return whether that is so, and is news about a book that Grimmory made a file for
     */
    boolean forgetIfMoonWrote(MoonLinkedFile link, MoonFile file) {
        if (isUntouched(link.userId(), file)) {
            return false;
        }
        boolean wasMade = repository.deleteByName(link.userId(), file.name()) > 0;
        boolean wasUnknown = bothNames(link.moonFileName()).stream().mapToInt(name -> repository.setKnownInMoon(link.userId(), name)).sum() > 0;
        return wasMade || wasUnknown;
    }

    private static List<String> bothNames(String moonFileName) {
        return List.of(MoonFile.positionName(moonFileName), MoonFile.notesName(moonFileName));
    }
}
