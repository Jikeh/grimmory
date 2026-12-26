package org.booklore.service.moonsync.position.epub;

import org.booklore.model.enums.BookFileType;
import org.booklore.service.moonsync.position.mobi.SyncedMobi;

import java.nio.file.Path;

/** Opens test books by what their names say they are. */
public final class SyncedBooks {

    private SyncedBooks() {
    }

    public static SyncedBook read(Path book) {
        return typeOf(book) == BookFileType.EPUB ? new SyncedEpub(EpubPackage.read(book)) : SyncedMobi.read(book);
    }

    public static BookFileType typeOf(Path book) {
        String name = book.getFileName().toString();
        return BookFileType.fromExtension(name.substring(name.lastIndexOf('.') + 1)).orElseThrow();
    }
}
