package org.booklore.service.moonsync.position.epub;

import org.jsoup.nodes.Range;
import org.jsoup.parser.Parser;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A spine file as Grimmory's reader (foliate) has it: the tree that the CFIs it reads and writes count in.
 *
 * @param text    that tree and its text
 * @param written the same text and where it is written in the file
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
 */
record ReaderText(ChapterText text, WrittenText written) {

    private static final String XHTML = "application/xhtml+xml";
    private static final String BYTE_ORDER_MARK = "\uFEFF";

    /**
     * @param mediaType the manifest's
     */
    static ReaderText of(String content, @Nullable String mediaType) {
        // The browser drops a byte-order mark before it parses. Kept, it would open the body before the head.
        int dropped = content.startsWith(BYTE_ORDER_MARK) ? 1 : 0;
        String html = content.substring(dropped);
        ChapterText text;
        List<MoonHtml.TextRun> runs;
        if (XHTML.equals(mediaType) && WellFormedXhtml.isWellFormed(html)) {
            text = ChapterText.of(Parser.xmlParser().setTrackPosition(true).parseInput(MoonHtml.normalizeNewlines(html), ""));
            runs = text.segments().stream().map(ReaderText::run).toList();
        } else {
            text = ChapterText.of(html);
            runs = MoonHtml.textRuns(html);
        }
        return new ReaderText(text, new WrittenText(content, runs.stream()
                .map(run -> run.start() < 0 ? run : new MoonHtml.TextRun(run.start() + dropped, run.end() + dropped, run.text())).toList()));
    }

    private static MoonHtml.TextRun run(ChapterText.Segment segment) {
        Range written = segment.node().sourceRange();
        return new MoonHtml.TextRun(written.startPos(), written.endPos(), segment.node().getWholeText());
    }
}
