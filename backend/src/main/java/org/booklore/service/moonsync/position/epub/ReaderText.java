package org.booklore.service.moonsync.position.epub;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.Range;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A spine file as Grimmory's reader (foliate) has it: the tree that the CFIs it reads and writes count in. The sections
 * and drawings of MOBI books are read with it as well.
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
 * @param exact   false when the reader has other text somewhere in the file, so that a place can be some characters off:
 *                because of a character reference ({@link WellFormedXhtml}), or because the file says that it is in another
 *                encoding than UTF-8. The reader gives it to the browser in UTF-8, still saying so, and the browser
 *                believes it: the XML declaration of a file it reads as XML, any {@code <meta>} of one it reads as HTML.
 *                Or because of a {@code <noscript>} in a file it reads as HTML, whose content is text to a browser that
 *                lets scripts run, as the reader has it.
 */
public record ReaderText(ChapterText text, WrittenText written, boolean xml, boolean exact) {

    public static final String XHTML = "application/xhtml+xml";
    private static final String BYTE_ORDER_MARK = "\uFEFF";
    private static final Pattern DECLARED = Pattern.compile("^<\\?xml\\s[^>]*?encoding\\s*=\\s*[\"']([^\"']*)");
    private static final Pattern CHARSET = Pattern.compile("charset\\s*=\\s*[\"']?([^\\s;\"']+)", Pattern.CASE_INSENSITIVE);
    /** A browser takes a file that it reads as ASCII so far, but that says it is in UTF-16, for UTF-8. */
    private static final Pattern TAKEN_FOR_UTF_8 = Pattern.compile("utf-?8|utf-16(?:le|be)?", Pattern.CASE_INSENSITIVE);
    /** Of these, a browser reads one in its own way, and shows nothing of a file in the others. */
    private static final Pattern WITHOUT_ASCII = Pattern.compile("(?:cs)?iso-?2022-?.*|hz-gb-2312|replacement", Pattern.CASE_INSENSITIVE);

    /**
     * @throws EpubContentException when the file can't be read
     */
    static ReaderText of(EpubPackage epub, int spineIndex) {
        return of(epub.spineContent(spineIndex), epub.spineMediaType(spineIndex).orElse(null));
    }

    /** Whether the reader's browser reads {@code content}, of the media type XHTML, as XML. */
    public static boolean isXml(String content) {
        return WellFormedXhtml.read(withoutByteOrderMark(content)) != WellFormedXhtml.Reading.HTML;
    }

    /**
     * @param mediaType the manifest's
     */
    public static ReaderText of(String content, @Nullable String mediaType) {
        String html = withoutByteOrderMark(content);
        int dropped = content.length() - html.length();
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
                xml, reading != WellFormedXhtml.Reading.XML_WITH_OTHER_TEXT && !isGarbled(text.document(), xml, html)
                && (xml || text.document().getElementsByTag("noscript").isEmpty()));
    }

    /** The browser drops a byte-order mark before it parses. Kept, it would open the body before the head. */
    private static String withoutByteOrderMark(String content) {
        return content.startsWith(BYTE_ORDER_MARK) ? content.substring(1) : content;
    }

    /** Whether the browser takes the file for one in another encoding, and that makes a difference to it. */
    private static boolean isGarbled(Document document, boolean xml, String content) {
        List<String> others = otherEncodings(document, xml, content);
        return others.stream().anyMatch(encoding -> WITHOUT_ASCII.matcher(encoding).matches())
                || !others.isEmpty() && !document.nodeStream().allMatch(ReaderText::isAscii);
    }

    /** The encodings a file says it is in that a browser doesn't take for UTF-8. */
    private static List<String> otherEncodings(Document document, boolean xml, String content) {
        Stream<String> encodings = xml ? encodings(DECLARED, content)
                : document.getElementsByTag("meta").stream().flatMap(meta -> meta.hasAttr("charset")
                        ? Stream.of(meta.attr("charset").strip()) : encodings(CHARSET, meta.attr("content")));
        return encodings.filter(encoding -> !TAKEN_FOR_UTF_8.matcher(encoding).matches()).toList();
    }

    /** Whether {@code content}, which this was read from, says that it is in another encoding, if it matters now or not. */
    public boolean saysOtherEncoding(String content) {
        return !otherEncodings(text.document(), xml, withoutByteOrderMark(content)).isEmpty();
    }

    private static Stream<String> encodings(Pattern pattern, String text) {
        return pattern.matcher(text).results().limit(1).map(encoding -> encoding.group(1));
    }

    /** ASCII is the same in all encodings a browser knows but {@link #WITHOUT_ASCII}. */
    private static boolean isAscii(Node node) {
        return switch (node) {
            case TextNode text -> isAscii(text.getWholeText());
            case Element element -> element.attributes().asList().stream().allMatch(attribute -> isAscii(attribute.getValue()));
            default -> true;
        };
    }

    private static boolean isAscii(String text) {
        return text.chars().allMatch(c -> c < 0x80);
    }

    private static MoonHtml.TextRun run(ChapterText.Segment segment) {
        Range written = segment.node().sourceRange();
        return new MoonHtml.TextRun(written.startPos(), written.endPos(), segment.node().getWholeText());
    }
}
