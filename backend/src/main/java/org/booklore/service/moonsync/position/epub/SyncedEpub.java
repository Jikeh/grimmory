package org.booklore.service.moonsync.position.epub;

import java.util.List;
import java.util.Optional;

/** An EPUB, of which both Moon+ and Grimmory's reader have the spine files. */
record SyncedEpub(EpubPackage moonFiles) implements SyncedBook {

    private static final String SVG = "image/svg+xml";

    @Override
    public List<Part> partsOf(int file) {
        return List.of(Part.whole(file));
    }

    @Override
    public int sectionCount() {
        return moonFiles.spineLength();
    }

    @Override
    public String cfi(int section) {
        return moonFiles.spineCfi(section);
    }

    @Override
    public String href(int section) {
        return moonFiles.spinePath(section);
    }

    @Override
    public long size(int section) {
        return moonFiles.spineSize(section);
    }

    @Override
    public Optional<Section> section(int section) {
        try {
            ReaderText file = ReaderText.of(moonFiles, section);
            return Optional.of(new Section(file.text(), file.written(), file.exact()));
        } catch (EpubContentException e) {
            return Optional.empty();
        }
    }

    /** Not in an SVG file: the reader's tree of it has no body, so its CFIs are counted in another way. */
    @Override
    public boolean hasPlaces(int section) {
        return moonFiles.spineMediaType(section).filter(SVG::equals).isEmpty();
    }
}
