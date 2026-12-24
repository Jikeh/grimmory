package org.booklore.service.moonsync.position.epub;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Range;
import org.jsoup.parser.Parser;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A spine file as Grimmory's reader (foliate) has it: the tree that the CFIs it reads and writes count in.
 *
 * <p>The reader gives a file whose media type is {@code application/xhtml+xml} to the browser's XML parser, and only
 * one that this can't read ({@link WellFormedXhtml}) to its HTML parser ({@code epub.js}, {@code loadReplaced}). The two
 * parsers build different trees of the same file where it writes {@code <a id="x"/>}, leaves out a {@code <tbody>} or
 * puts a {@code <div>} in a {@code <p>}: in 26 of 160 real books, a CFI counted in one tree leads to another paragraph
 * in the other, or nowhere. readsync counts in the HTML parser's tree whatever the file is.
 *
 * <p>{@link #written} says where in the file each stretch of the text is, which is how {@link MoonChapterText} finds the
 * text of a Moon+ chapter in it: text that only one of the trees has, or that comes in another order there, doesn't
 * shift the rest.
 *
 * @param text    that tree and its text
 * @param written the same text and where it is written in the file
 * @param xml     whether that is the XML parser's tree
 * @param exact   false when the reader has other text somewhere in the file ({@link WellFormedXhtml}), so that a place
 *                can be some characters off
 */
public record ReaderText(ChapterText text, WrittenText written, boolean xml, boolean exact) {

    private static final String XHTML = "application/xhtml+xml";
    private static final String BYTE_ORDER_MARK = "\uFEFF";

    /**
     * @throws EpubContentException when the file can't be read
     */
    static ReaderText of(EpubPackage epub, int spineIndex) {
        return of(epub.spineContent(spineIndex), epub.spineMediaType(spineIndex).orElse(null));
    }

    /** Whether the reader's browser reads {@code content}, of the media type XHTML, as XML. */
    public static boolean isXml(String content) {
        return WellFormedXhtml.read(content) != WellFormedXhtml.Reading.HTML;
    }

    /**
     * @param mediaType the manifest's
     */
    public static ReaderText of(String content, @Nullable String mediaType) {
        // The browser drops a byte-order mark before it parses. Kept, it would open the body before the head.
        int dropped = content.startsWith(BYTE_ORDER_MARK) ? 1 : 0;
        String html = content.substring(dropped);
        ChapterText text;
        List<MoonHtml.TextRun> runs;
        WellFormedXhtml.Reading reading = XHTML.equals(mediaType) ? WellFormedXhtml.read(html) : WellFormedXhtml.Reading.HTML;
        boolean xml = reading != WellFormedXhtml.Reading.HTML;
        if (xml) {
            Document document = Parser.xmlParser().setTrackPosition(true).setMaxDepth(Integer.MAX_VALUE)
                    .parseInput(MoonHtml.normalizeNewlines(html), "");
            MoonHtml.emptyTemplates(document);
            text = ChapterText.of(document);
            runs = text.segments().stream().map(ReaderText::run).toList();
        } else {
            text = ChapterText.of(html);
            runs = MoonHtml.textRuns(html);
        }
        return new ReaderText(text, new WrittenText(content, runs.stream()
                .map(run -> run.start() < 0 ? run : new MoonHtml.TextRun(run.start() + dropped, run.end() + dropped, run.text())).toList()),
                xml, reading != WellFormedXhtml.Reading.XML_WITH_OTHER_TEXT);
    }

    private static MoonHtml.TextRun run(ChapterText.Segment segment) {
        Range written = segment.node().sourceRange();
        return new MoonHtml.TextRun(written.startPos(), written.endPos(), segment.node().getWholeText());
    }
}
