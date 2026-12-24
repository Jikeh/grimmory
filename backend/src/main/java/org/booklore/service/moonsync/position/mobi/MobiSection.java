package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.ChapterText;
import org.booklore.service.moonsync.position.epub.ReaderText;
import org.jsoup.nodes.Document;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * One of the parts Grimmory's reader shows a MOBI-family book in, which take the place of an EPUB's spine files: the
 * first step of a CFI in the book is its number.
 *
 * @param index    its number, from 0
 * @param html     its decoded text, as the reader gives it to the browser's parser
 * @param size     what it counts for in the reader's percentage: its bytes in the book's text
 * @param xml      whether the browser's XML parser reads it. A KF8 file that this can't read, and every MOBI6 section, is
 *                 HTML to the reader.
 * @param drawings the drawings (SVG) it refers to, by address
 * @param shown    false for a KF8 file without content, which the reader skips
 * @param copies   which bytes of {@code html}, if it is written in the book's encoding, are from which of the book: of its
 *                 text in MOBI6, of the file put together ({@link Kf8Text#assembled}) in KF8
 */
public record MobiSection(int index, String html, int size, boolean xml, Map<String, String> drawings, boolean shown,
                          List<EditedBytes.Copy> copies) {

    /** A tree takes a hundred times the bytes of a short tag. The largest section at hand has 17,000, all of Shakespeare 350,000. */
    private static final int MAX_TAGS = 500_000;

    /** {@code </body>} or {@code </html>}. A section is parsed again for each that isn't its end ({@code MoonHtml}). */
    private static final Pattern END = Pattern.compile("</(?:body|html)", Pattern.CASE_INSENSITIVE);
    private static final long MAX_PARSED_AGAIN = 200_000_000;

    public MobiSection {
        drawings = Map.copyOf(drawings);
        if (tags(html, drawings) > MAX_TAGS) {
            throw new MobiContentException("section " + index + " has too many tags");
        }
        if (END.matcher(html).results().skip(2).count() * html.length() > MAX_PARSED_AGAIN) {
            throw new MobiContentException("section " + index + " has too many ends");
        }
    }

    static MobiSection html(int index, String html, int size, List<EditedBytes.Copy> copies) {
        return new MobiSection(index, html, size, false, Map.of(), true, copies);
    }

    static MobiSection xhtml(int index, String html, int size, Map<String, String> drawings, List<EditedBytes.Copy> copies) {
        return new MobiSection(index, html, size, ReaderText.isXml(html), drawings, true, copies);
    }

    static MobiSection skipped(int index) {
        return new MobiSection(index, "", 0, true, Map.of(), false, List.of());
    }

    /** How many tags it has at most, those of its drawings included. */
    long tags() {
        return tags(html, drawings);
    }

    private static long tags(String html, Map<String, String> drawings) {
        return Stream.concat(Stream.of(html), drawings.values().stream()).flatMapToInt(String::chars).filter(c -> c == '<').count();
    }

    /** The start of every CFI in it, as the reader writes it: MOBI books have no package document with ids. */
    public String cfi() {
        return "/6/" + 2 * (index + 1);
    }

    /** The text of the reader's tree, which CFIs count in. {@link MobiBook#isExact} says whether it can be relied on. */
    public ChapterText text() {
        return ChapterText.of(tree(!xml));
    }

    /**
     * The tree the reader's browser has of it.
     *
     * @param asHtml whether the reader takes it as HTML, which can also happen to one that is {@link #xml}
     *               ({@link MobiBook#isExact})
     */
    public Document tree(boolean asHtml) {
        return ReaderTree.of(html, asHtml, drawings);
    }
}
