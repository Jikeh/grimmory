package org.booklore.service.moonsync.position.epub;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.DocumentType;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.Range;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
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
 *                Or because of a reference to a carriage return ({@code &#13;}) in a text. The reader writes the parsed file
 *                out again with the character itself, and the browser that reads the result makes one line break of it
 *                and the one after it. In the head of a file it reads as HTML, or between a table's columns, one can also
 *                move elements.
 *                Or because of what the browser's HTML parser and jsoup's are known to do in different ways: very deep
 *                nesting, many formatting elements in each other, and a table after an old document type.
 * @param saysOtherEncoding whether it says that it is in another encoding than UTF-8, even if all it has is ASCII, which is
 *                          then still exact
 */
public record ReaderText(ChapterText text, WrittenText written, boolean xml, boolean exact, boolean saysOtherEncoding) {

    public static final String XHTML = "application/xhtml+xml";
    /** A browser and jsoup both put an end to deeper nesting in HTML, at about 512, but not at the same element. */
    private static final int MAX_SAME_DEPTH = 500;
    /** An element of these that isn't closed goes on in the next paragraph. jsoup only does that for the last 12. */
    private static final Set<String> FORMATTING = Set.of("a", "b", "big", "code", "em", "font", "i", "nobr", "s", "small", "strike",
            "strong", "tt", "u");
    private static final int MAX_FORMATTING = 12;
    private static final Pattern NEW_TYPE = Pattern.compile("-//W3C//DTD (?:XHTML |HTML 4\\.01//|HTML 4\\.0//)|\\+//ISBN 0-9673008-1-9//DTD OEB ", Pattern.CASE_INSENSITIVE);
    /** Old only without the address of the definition. */
    private static final Pattern TYPE_WITH_ADDRESS = Pattern.compile("-//W3C//DTD HTML 4\\.01 (?:Transitional|Frameset)//", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG_OR_CARRIAGE_RETURN = Pattern.compile("<(/?\\w*)|&#(?:0*13|[xX]0*[dD]);");
    /** The tags after which the head can go on, and the empty name of a comment or document type. */
    private static final Set<String> IN_HEAD = Set.of("", "html", "head", "title", "/title", "meta", "/meta", "link", "/link", "base",
            "/base", "style", "/style", "script", "/script");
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
    public static ReaderText of(EpubPackage epub, int spineIndex) {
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
        List<String> otherEncodings = otherEncodings(text.document(), xml, html);
        return new ReaderText(text, new WrittenText(content, runs.stream()
                .map(run -> run.start() < 0 ? run : new MoonHtml.TextRun(run.start() + dropped, run.end() + dropped, run.text())).toList()),
                xml, reading != WellFormedXhtml.Reading.XML_WITH_OTHER_TEXT && !isGarbled(text.document(), otherEncodings)
                && !hasCarriageReturn(text.document())
                && (xml || isSameInBrowser(text.document()) && !hasMovingCarriageReturn(html)),
                !otherEncodings.isEmpty());
    }

    /** The browser drops a byte-order mark before it parses. Kept, it would open the body before the head. */
    private static String withoutByteOrderMark(String content) {
        return content.startsWith(BYTE_ORDER_MARK) ? content.substring(1) : content;
    }

    /** Whether the browser takes the file for one in another encoding, and that makes a difference to it. */
    private static boolean isGarbled(Document document, List<String> others) {
        return others.stream().anyMatch(encoding -> WITHOUT_ASCII.matcher(encoding).matches())
                || !others.isEmpty() && !document.nodeStream().allMatch(ReaderText::isAscii);
    }

    /**
     * Whether one is in a text with anything to see in it. A text goes from one element to the next: CFIs count on across a
     * comment.
     */
    private static boolean hasCarriageReturn(Document document) {
        TextNode last = null;
        boolean carriageReturn = false;
        boolean shown = false;
        for (TextNode node : (Iterable<TextNode>) document.nodeStream(TextNode.class)::iterator) {
            if (last == null || !goesOn(last, node)) {
                carriageReturn = false;
                shown = false;
            }
            carriageReturn |= node.getWholeText().indexOf('\r') >= 0;
            shown |= !node.isBlank();
            if (carriageReturn && shown) {
                return true;
            }
            last = node;
        }
        return false;
    }

    /**
     * Whether HTML has a reference to a carriage return in its head, or between the columns of a table. {@link MoonHtml}
     * takes it for a text, as parse5 does, which opens the body there or closes the columns. To a browser it is a blank.
     */
    private static boolean hasMovingCarriageReturn(String html) {
        boolean inHead = true;
        String tag = "";
        Matcher matcher = TAG_OR_CARRIAGE_RETURN.matcher(html);
        while (matcher.find()) {
            if (matcher.group(1) != null) {
                tag = matcher.group(1).toLowerCase(Locale.ROOT);
                inHead &= IN_HEAD.contains(tag);
            } else if (inHead || tag.equals("col") || tag.equals("colgroup")) {
                return true;
            }
        }
        return false;
    }

    /** Whether there is no element between a text and the next one. */
    private static boolean goesOn(TextNode text, TextNode next) {
        Node before = next.previousSibling();
        while (before != null && before != text && !(before instanceof Element)) {
            before = before.previousSibling();
        }
        return before == text;
    }

    /**
     * Whether the document has none of a few things that jsoup's HTML parser reads in another way than a browser does. That
     * the reader writes the file out and has it parsed again is another matter, which can change badly nested tags and the
     * line breaks at the start of a {@code <pre>}: it isn't looked for here.
     */
    private static boolean isSameInBrowser(Document document) {
        return document.getElementsByTag("noscript").isEmpty() && !isNestedTooDeep(document)
                && (document.getElementsByTag("table").isEmpty() || !hasOldType(document));
    }

    private static boolean isNestedTooDeep(Document document) {
        boolean[] deep = {false};
        int[] formatting = {0};
        NodeTraversor.traverse(new NodeVisitor() {
            @Override
            public void head(Node node, int depth) {
                formatting[0] += isFormatting(node) ? 1 : 0;
                deep[0] |= depth > MAX_SAME_DEPTH || formatting[0] >= MAX_FORMATTING;
            }

            @Override
            public void tail(Node node, int depth) {
                formatting[0] -= isFormatting(node) ? 1 : 0;
            }
        }, document);
        return deep[0];
    }

    private static boolean isFormatting(Node node) {
        return node instanceof Element element && FORMATTING.contains(element.normalName());
    }

    /**
     * Whether the document type is one for which a browser goes back to the rules of old, by which a table can be in a
     * paragraph. jsoup does so as well without a document type, but not for these.
     */
    private static boolean hasOldType(Document document) {
        DocumentType type = document.documentType();
        return type != null && !type.publicId().isEmpty() && !NEW_TYPE.matcher(type.publicId()).lookingAt()
                && (type.systemId().isEmpty() || !TYPE_WITH_ADDRESS.matcher(type.publicId()).lookingAt());
    }

    /** The encodings a file says it is in that a browser doesn't take for UTF-8. */
    private static List<String> otherEncodings(Document document, boolean xml, String content) {
        Stream<String> encodings = xml ? encodings(DECLARED, content)
                : document.getElementsByTag("meta").stream().flatMap(meta -> meta.hasAttr("charset")
                        ? Stream.of(meta.attr("charset").strip()) : encodings(CHARSET, meta.attr("content")));
        return encodings.filter(encoding -> !TAKEN_FOR_UTF_8.matcher(encoding).matches()).toList();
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

    /** Where the XML parser found a text. */
    private static MoonHtml.TextRun run(ChapterText.Segment segment) {
        Range written = segment.node().sourceRange();
        return new MoonHtml.TextRun(written.startPos(), written.endPos(), segment.node().getWholeText());
    }
}
