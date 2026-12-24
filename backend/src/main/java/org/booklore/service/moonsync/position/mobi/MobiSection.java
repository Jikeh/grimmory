package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.ChapterText;
import org.booklore.service.moonsync.position.epub.ReaderText;
import org.jsoup.nodes.Document;

import java.util.Map;

/**
 * One of the parts Grimmory's reader shows a MOBI-family book in, which take the place of an EPUB's spine files: the
 * first step of a CFI in the book is its number.
 *
 * @param index    its number, from 0
 * @param html     its decoded text, as the reader gives it to the browser's parser
 * @param size     what it counts for in the reader's percentage: its bytes in the book's text
 * @param xhtml    whether the reader takes it for XHTML, if it is well-formed. A MOBI6 section is always HTML.
 * @param drawings the drawings (SVG) it refers to, by address
 * @param shown    false for a KF8 file without content, which the reader skips
 */
public record MobiSection(int index, String html, int size, boolean xhtml, Map<String, String> drawings, boolean shown) {

    static MobiSection html(int index, String html, int size) {
        return new MobiSection(index, html, size, false, Map.of(), true);
    }

    static MobiSection xhtml(int index, String html, int size, Map<String, String> drawings) {
        return new MobiSection(index, html, size, true, Map.copyOf(drawings), true);
    }

    static MobiSection skipped(int index) {
        return new MobiSection(index, "", 0, true, Map.of(), false);
    }

    /** The start of every CFI in it, as the reader writes it: MOBI books have no package document with ids. */
    public String cfi() {
        return "/6/" + 2 * (index + 1);
    }

    /** The tree the reader's browser has of it, if it is the first section of the book to be opened. */
    public ChapterText text() {
        return ChapterText.of(tree(!isXml()));
    }

    /** Whether the browser's XML parser reads it. If not, the reader takes it as HTML. */
    public boolean isXml() {
        return xhtml && ReaderText.isXml(html);
    }

    /**
     * The tree the reader's browser has of it.
     *
     * @param asHtml whether the reader takes it as HTML ({@link MobiBook#certain})
     */
    public Document tree(boolean asHtml) {
        return ReaderTree.of(html, asHtml, drawings);
    }
}
