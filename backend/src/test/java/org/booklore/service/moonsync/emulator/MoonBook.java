package org.booklore.service.moonsync.emulator;

import java.util.Locale;

/**
 * A book file on the phone.
 *
 * @param path      its path on the phone; Moon+ keys the local position and notes on it, in lower case
 * @param title     the title in the book's metadata, which Moon+ writes on highlights
 * @param sizeBytes the file's size, which Moon+ compares on notes import
 */
public record MoonBook(String path, String title, long sizeBytes) {

    public String fileName() {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    String key() {
        return path.toLowerCase(Locale.ROOT);
    }

    boolean isPdf() {
        return key().endsWith(".pdf");
    }
}
