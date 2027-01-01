package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonSyncStateRepository;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonFormatException;
import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.springframework.stereotype.Service;

import java.util.function.Consumer;

/**
 * What Moon+ has written for a linked file that no sync has settled yet. It would be lost if the book were linked to another copy on the phone before that. Not what
 * can't be understood: no sync ever will.
 */
@Service
@RequiredArgsConstructor
class MoonNews {

    private final MoonStoreFactory storeFactory;
    private final MoonBookMatchRepository matchRepository;
    private final MoonSyncStateRepository stateRepository;
    private final MoonMadeFiles madeFiles;

    /** Of anything that is synced. */
    boolean isThere(MoonLinkedFile link, MoonSyncSettings settings) {
        MoonStore store = storeFactory.open(MoonBookLinkService.connection(settings.getConnection()));
        return isPlaceUndecided(link, store, settings) || areNotesNew(link, store, settings);
    }

    /** Whether Moon+ wrote a place that nothing was decided about, as when the book was only opened in Grimmory since. */
    boolean isPlaceUndecided(MoonLinkedFile link, MoonStore store, MoonSyncSettings settings) {
        return MoonProgressService.isSynced(link.type(), settings) && store.find(MoonFile.positionName(link.moonFileName()))
                .filter(file -> !madeFiles.isAsMade(link, file) && !isSettled(link, file)).filter(file -> isReadable(store, file, link::positionIn)).isPresent();
    }

    /** Whether the position file is as it was when it was last decided about. */
    boolean isSettled(MoonLinkedFile link, MoonFile position) {
        return stateRepository.findById(link.matchId()).filter(state -> state.getMoonMd5().equals(position.md5())).isPresent();
    }

    private boolean areNotesNew(MoonLinkedFile link, MoonStore store, MoonSyncSettings settings) {
        MoonBookMatchEntity match = matchRepository.findById(link.matchId()).orElse(null);
        return match != null && link.holdsHighlights() && settings.getHighlights().isToGrimmory() && store.find(MoonFile.notesName(link.moonFileName()))
                .filter(file -> !madeFiles.isAsMade(link, file) && !file.md5().equals(match.getHighlightsMd5()) && !match.isHighlightsWrittenAs(file.md5()))
                .filter(file -> isReadable(store, file, content -> parse(link, content))).isPresent();
    }

    private static void parse(MoonLinkedFile link, byte[] notes) {
        if (link.isPdf()) {
            MoonPdfAnnotationFile.parseText(MoonAnnotationFile.unpack(notes));
        } else {
            MoonAnnotationFile.parse(notes);
        }
    }

    /** @param parse throws when it can't */
    private static boolean isReadable(MoonStore store, MoonFile file, Consumer<byte[]> parse) {
        return store.read(file.name()).filter(content -> {
            try {
                parse.accept(content);
                return true;
            } catch (MoonFormatException _) {
                return false;
            }
        }).isPresent();
    }
}
