package org.booklore.service.moonsync;

import org.booklore.model.entity.MoonDeletedHighlightEntity;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.service.moonsync.position.epub.HighlightText;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * What tells a highlight of Moon+'s from the book's others: where it starts, as for Moon+ itself ({@code
 * BookDb.importNotesFromText}), and its text. Not Moon+'s number for it, which is another one in every upload.
 */
record MoonHighlightKey(int chapter, int split, long position, String textHash) {

    static MoonHighlightKey of(MoonAnnotationRecord highlight) {
        return new MoonHighlightKey(highlight.chapter(), highlight.split(), highlight.offset(), hash(HighlightText.keyInMoon(highlight.text())));
    }

    static MoonHighlightKey of(MoonHighlightEntity known) {
        return new MoonHighlightKey(known.getChapter(), known.getSplit(), known.getPosition(), known.getTextHash());
    }

    static MoonHighlightKey of(MoonDeletedHighlightEntity deleted) {
        return new MoonHighlightKey(deleted.getChapter(), deleted.getSplit(), deleted.getPosition(), deleted.getTextHash());
    }

    void putInto(MoonHighlightEntity known) {
        known.setChapter(chapter);
        known.setSplit(split);
        known.setPosition(position);
        known.setTextHash(textHash);
    }

    static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
