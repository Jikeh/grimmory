package org.booklore.service.moonsync.position.epub;

import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.Range;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.select.NodeTraversor;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one place spine (X)HTML is parsed for Moon+ position math. readsync parses with jsdom (parse5, the WHATWG
 * HTML algorithm, scripting off); this uses jsoup's HTML tree builder, and the differential harness
 * ({@code epub-parser-parity}) checks that both build the same element and text-node sequence for every spine file
 * of the corpus (including the synthetic {@code edge-cases.epub}) before any offset computed on top of it is
 * trusted.
 *
 * <p>Where jsoup departs from the WHATWG algorithm, the input or the tree is normalized here:
 * <ul>
 *   <li>Newlines: the input stream turns {@code \r\n} and a lone {@code \r} into {@code \n} before tokenizing; jsoup
 *       keeps them, which made every text node of a CRLF file longer.</li>
 *   <li>Whitespace between {@code <html>} and {@code <head>}: ignored in the "before head" insertion mode; jsoup
 *       keeps it as a text node of {@code <html>}.</li>
 *   <li>Text after {@code </body>} and {@code </html>}: the "after body" modes insert it "in body" (the body is still
 *       open), at the current node and after reconstructing the active formatting elements (so an unclosed
 *       {@code <a/>}, which HTML doesn't self-close, gets a copy around it); jsoup puts text after {@code </body>}
 *       into {@code <html>} and drops whitespace after {@code </html>}. See {@link #withTextAfterBody}. With elements
 *       after them (two documents joined), the end tags mean nothing: see {@link #withoutEndTags}.</li>
 *   <li>Adjacent text: inserting a character appends to an adjacent text node, so parse5 never leaves two text
 *       nodes side by side; jsoup does (after misnested formatting tags, around text foster-parented out of a table,
 *       and for {@code <![CDATA[…]]>} in SVG/MathML, which jsoup keeps as a CDATA node and parse5 reads as text).
 *       Adjacent text nodes are merged into one plain text node.</li>
 *   <li>{@code <template>}: its children belong to the template's content fragment, outside the document tree;
 *       jsoup makes them ordinary children. They are removed.</li>
 *   <li>Raw text: jsoup keeps the content of {@code <xmp>}, {@code <iframe>}, {@code <noscript>} and the like as
 *       data nodes, parse5 as text; only an HTML {@code <script>} or {@code <style>} keeps a data node here.</li>
 *   <li>Whitespace from character references in a table outside its cells is foster-parented before the table by
 *       parse5 (it comes as ordinary character tokens); jsoup keeps it in the table.</li>
 *   <li>A carriage return can only come from a character reference ({@code &#13;}) and is no whitespace to parse5's
 *       tree builder: before the body it opens it. jsoup drops it there.</li>
 *   <li>Character references to a surrogate ({@code &#xD800;}): U+FFFD; jsoup inserts the lone surrogate.</li>
 * </ul>
 */
public final class MoonHtml {

    /** Stands in for the text after {@code </body>} while jsoup parses; private-use characters, never in a book. */
    private static final String SENTINEL = "\uE000moon-after-body\uE000";

    private static final Pattern CARRIAGE_RETURN_REFERENCE = Pattern.compile("&#(?:0*13|[xX]0*[dD]);");
    /** Where the private-use characters start of which one stands in for a referenced carriage return. */
    private static final char PRIVATE_USE = '\uE001';

    private static final Pattern END_TAGS = Pattern.compile("</(?:body|html)[\\t\\n\\f ]*>", Pattern.CASE_INSENSITIVE);
    /** The end of a document that isn't the end of the file: its end tags, with text and comments between and after them. */
    private static final Pattern INNER_END = Pattern.compile(
            "(?:</(?:body|html)\\b[^>]*>|<!--.*?-->|[^<]++)*+", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern END_TAG_NAME = Pattern.compile("(?<=</)(?:body|html)\\b", Pattern.CASE_INSENSITIVE);
    /** The name of no element, as long as the two it replaces. */
    private static final String NO_ELEMENT = "xxxx";

    private static final Set<String> TABLE_CONTEXT = Set.of("table", "tbody", "thead", "tfoot", "tr");

    private MoonHtml() {
    }

    /** A carriage-return reference: where its stand-in is in the parsed text, and how it was written. */
    private record CarriageReturn(int at, String written) {
    }

    /**
     * jsoup's tree of {@code source}. When there is text after {@code </body>}, that is the node {@code moved} in the
     * body, and {@code source} has the sentinel at {@code sentinelAt}, right before the end tag.
     */
    private record WithMovedText(Document document, String source, @Nullable TextNode moved, int sentinelAt) {

        static WithMovedText nothingMoved(Document document, String source) {
            return new WithMovedText(document, source, null, source.length());
        }
    }

    /**
     * jsoup's tree, normalized except that a run of text may still be several nodes, which know their source (all but
     * the moved text).
     */
    private record Unmerged(WithMovedText parsed, List<CarriageReturn> carriageReturns) {

        Document document() {
            return parsed.document();
        }

        /** A position of the parsed text in the caller's (newline-normalized) HTML. */
        int inSource(int position) {
            int at = position <= parsed.sentinelAt() ? position
                    : Math.max(parsed.sentinelAt(), position - SENTINEL.length());
            for (CarriageReturn reference : carriageReturns) {
                if (reference.at() >= position) {
                    break;
                }
                at += reference.written().length() - 1;
            }
            return at;
        }
    }

    /**
     * A stretch of the plain text ({@link ChapterText}) and where it is written: {@code [start, end)} of the
     * newline-normalized HTML, {@code -1} when jsoup doesn't say. Text after {@code </body>} is an empty stretch where
     * that tag starts, since other markup can be in between.
     */
    public record TextRun(int start, int end, String text) {
    }

    public static Document parse(String html) {
        Document document = parseUnmerged(html).document();
        for (Element element : document.getAllElements()) {
            if (!ChapterText.isScriptOrStyle(element)) {
                for (Node child : new ArrayList<>(element.childNodes())) {
                    if (child instanceof DataNode data) {
                        data.replaceWith(new TextNode(data.getWholeData()));
                    }
                }
            }
            mergeAdjacentText(element);
        }
        return document;
    }

    /** The plain text of {@link #parse}'s tree, in order, piece by piece. */
    public static List<TextRun> textRuns(String html) {
        Unmerged parsed = parseUnmerged(html);
        List<TextRun> runs = new ArrayList<>();
        NodeTraversor.traverse((node, depth) -> {
            String text;
            if (node instanceof TextNode textNode && ChapterText.counted(textNode)) {
                text = textNode.getWholeText();
            } else if (node instanceof DataNode data && !(data.parent() instanceof Element parent
                    && ChapterText.isScriptOrStyle(parent))) {
                text = data.getWholeData();
            } else {
                return;
            }
            if (!text.isEmpty() && node == parsed.parsed().moved()) {
                int at = parsed.inSource(parsed.parsed().sentinelAt());
                runs.add(new TextRun(at, at, text));
            } else if (!text.isEmpty()) {
                Range range = node.sourceRange();
                boolean tracked = range.isTracked();
                runs.add(new TextRun(tracked ? parsed.inSource(range.startPos()) : -1,
                        tracked ? parsed.inSource(range.endPos()) : -1, text));
            }
        }, parsed.document().body());
        return runs;
    }

    private static Unmerged parseUnmerged(String html) {
        List<CarriageReturn> carriageReturns = new ArrayList<>();
        StringBuilder replaced = new StringBuilder();
        String withNewlines = normalizeNewlines(html);
        // While jsoup parses: no whitespace to it, and not in the text itself.
        char carriageReturn = PRIVATE_USE;
        while (withNewlines.indexOf(carriageReturn) >= 0) {
            carriageReturn++;
        }
        Matcher reference = CARRIAGE_RETURN_REFERENCE.matcher(withNewlines);
        while (reference.find()) {
            reference.appendReplacement(replaced, String.valueOf(carriageReturn));
            carriageReturns.add(new CarriageReturn(replaced.length() - 1, reference.group()));
        }
        String normalized = reference.appendTail(replaced).toString();
        WithMovedText parsed = withTextAfterBody(parseRaw(normalized), normalized);
        Document document = parsed.document();
        Element root = document.firstElementChild();
        if (root != null && document.head() != null) {
            dropWhitespaceBeforeHead(root, document.head());
        }
        fosterParentCharacterReferencesInTables(document, parsed.source());
        if (parsed.moved() != null) {
            carriageReturns.replaceAll(r -> r.at() < parsed.sentinelAt() ? r
                    : new CarriageReturn(r.at() + SENTINEL.length(), r.written()));
        }
        if (!carriageReturns.isEmpty()) {
            restoreCarriageReturns(document, carriageReturn, carriageReturns);
        }
        emptyTemplates(document);
        return new Unmerged(parsed, carriageReturns);
    }

    static void emptyTemplates(Document document) {
        for (Element element : document.getAllElements()) {
            if (element.normalName().equals("template") && Parser.NamespaceHtml.equals(element.tag().namespace())) {
                element.empty();
            }
        }
    }

    private static Document parseRaw(String html) {
        return Parser.htmlParser().setTrackPosition(true).parseInput(html, "");
    }

    private static void restoreCarriageReturns(Document document, char standIn, List<CarriageReturn> references) {
        NodeTraversor.traverse((node, depth) -> {
            if (node instanceof TextNode text && text.getWholeText().indexOf(standIn) >= 0) {
                text.text(text.getWholeText().replace(standIn, '\r'));
            } else if (node instanceof DataNode data && data.getWholeData().indexOf(standIn) >= 0) {
                data.setWholeData(asWritten(data, standIn, references));
            } else if (node instanceof Element element) {
                for (Attribute attribute : element.attributes()) {
                    if (attribute.getValue().indexOf(standIn) >= 0) {
                        attribute.setValue(attribute.getValue().replace(standIn, '\r'));
                    }
                }
            }
        }, document);
    }

    /** Raw text isn't decoded: its references read as they were written. */
    private static String asWritten(DataNode data, char standIn, List<CarriageReturn> references) {
        Iterator<CarriageReturn> inside = references.stream()
                .filter(r -> data.sourceRange().isTracked() && r.at() >= data.sourceRange().startPos()).iterator();
        StringBuilder text = new StringBuilder();
        for (char c : data.getWholeData().toCharArray()) {
            if (c == standIn) {
                text.append(inside.hasNext() ? inside.next().written() : "&#13;");
            } else {
                text.append(c);
            }
        }
        return text.toString();
    }

    /** The WHATWG input stream's newline normalization. */
    public static String normalizeNewlines(String html) {
        if (html.indexOf('\r') < 0) {
            return html;
        }
        return html.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static void dropWhitespaceBeforeHead(Element root, Element head) {
        List<Node> blank = new ArrayList<>();
        for (Node child : root.childNodes()) {
            if (child == head) {
                break;
            }
            if (child instanceof TextNode text && text.isBlank()) {
                blank.add(child);
            }
        }
        blank.forEach(Node::remove);
    }

    /**
     * Text after {@code </body>} (and whitespace after {@code </html>}), where the "after body" modes put it: inserted
     * "in body" at the current node, after reconstructing the active formatting elements. jsoup puts the whitespace
     * elsewhere, so the source is parsed again with a sentinel right before the end tag: jsoup inserts the sentinel by
     * the in-body rules, reconstruction included, and the sentinel then gives way to that text.
     */
    private static WithMovedText withTextAfterBody(Document document, String source) {
        Element body = document.body();
        int end = body != null && closedInSource(body) ? body.endSourceRange().startPos()
                : source.toLowerCase(Locale.ROOT).lastIndexOf("</html");
        if (end < 0 || insideText(document, end)) {
            // No end tag, or one inside raw text (a <title/> runs to the end of the file).
            return WithMovedText.nothingMoved(document, source);
        }
        String after = textAfter(source, end);
        if (after == null) {
            String joined = withoutEndTags(source, end);
            return joined.equals(source) ? WithMovedText.nothingMoved(document, source)
                    : withTextAfterBody(parseRaw(joined), joined);
        }
        if (after.isEmpty()) {
            return WithMovedText.nothingMoved(document, source);
        }
        TextNode moved = new TextNode(after);
        String withSentinel = source.substring(0, end) + SENTINEL + source.substring(end);
        Document again = parseRaw(withSentinel);
        textFrom(again, end + SENTINEL.length()).forEach(Node::remove);
        for (TextNode text : textFrom(again, 0)) {
            int at = text.getWholeText().indexOf(SENTINEL);
            if (at >= 0) {
                text.after(moved);
                String before = text.getWholeText().substring(0, at);
                if (before.isEmpty()) {
                    text.remove();
                } else {
                    text.text(before);
                }
                break;
            }
        }
        return new WithMovedText(again, withSentinel, moved, end);
    }

    /**
     * {@code source} without the end tags of the document that ends at {@code end}: when an element follows them, both
     * only take the parser back "in body". An end tag of no element is ignored there, and one as long as they are keeps
     * every position.
     */
    private static String withoutEndTags(String source, int end) {
        Matcher innerEnd = INNER_END.matcher(source).region(end, source.length());
        int markup = innerEnd.lookingAt() ? innerEnd.end() : end;
        return source.substring(0, end) + END_TAG_NAME.matcher(source.substring(end, markup)).replaceAll(NO_ELEMENT)
                + source.substring(markup);
    }

    /**
     * The text after the end tag at {@code end} when nothing but text, comments and {@code </body>}/{@code </html>} end
     * tags follow it (character references decoded), or {@code null} when other markup does.
     */
    private static @Nullable String textAfter(String source, int end) {
        int gt = source.indexOf('>', end);
        if (gt < 0) {
            return "";
        }
        String rest = END_TAGS.matcher(withoutComments(source.substring(gt + 1))).replaceAll("");
        return rest.indexOf('<') >= 0 ? null : Parser.unescapeEntities(rest, false);
    }

    /** A pattern would look through the whole rest of the text for the end of each comment that has none. */
    private static String withoutComments(String text) {
        StringBuilder kept = new StringBuilder(text.length());
        int at = 0;
        for (int start = text.indexOf("<!--"); start >= 0; start = text.indexOf("<!--", at)) {
            int end = text.indexOf("-->", start + 4);
            if (end < 0) {
                break;
            }
            kept.append(text, at, start);
            at = end + 3;
        }
        return kept.append(text, at, text.length()).toString();
    }

    private static boolean insideText(Document document, int position) {
        boolean[] inside = {false};
        NodeTraversor.traverse((node, depth) -> {
            if ((node instanceof TextNode || node instanceof DataNode) && node.sourceRange().isTracked()
                    && node.sourceRange().startPos() <= position && position < node.sourceRange().endPos()) {
                inside[0] = true;
            }
        }, document);
        return inside[0];
    }

    /** Text nodes starting at or after {@code position} in the source, in source order. */
    private static List<TextNode> textFrom(Document document, int position) {
        List<TextNode> found = new ArrayList<>();
        NodeTraversor.traverse((node, depth) -> {
            if (node instanceof TextNode text && text.sourceRange().isTracked() && text.sourceRange().startPos() >= position) {
                found.add(text);
            }
        }, document);
        found.sort(Comparator.comparingInt(t -> t.sourceRange().startPos()));
        return found;
    }

    /**
     * Text in a table outside its cells: parse5 keeps a run of literal whitespace in place but foster-parents a run
     * holding a character reference ({@code &#13;} decodes to whitespace, yet comes as an ordinary character token)
     * to just before the table, as it does with any non-whitespace text. jsoup keeps such whitespace in the table.
     */
    // Known, not handled (in no corpus book): for a table directly in <body>, jsdom leaves such a run after the table,
    // split into separate text nodes, rather than before it.
    private static void fosterParentCharacterReferencesInTables(Document document, String source) {
        for (Element element : document.getAllElements()) {
            if (!TABLE_CONTEXT.contains(element.normalName()) || !Parser.NamespaceHtml.equals(element.tag().namespace())) {
                continue;
            }
            Element table = element.normalName().equals("table") ? element : element.closest("table");
            if (table == null || table.parent() == null) {
                continue;
            }
            for (Node child : new ArrayList<>(element.childNodes())) {
                if (child instanceof TextNode text && text.sourceRange().isTracked()
                        && source.substring(text.sourceRange().startPos(), text.sourceRange().endPos()).contains("&")) {
                    text.remove();
                    table.before(text);
                }
            }
        }
    }

    private static boolean closedInSource(Element element) {
        Range end = element.endSourceRange();
        return end.isTracked() && !end.isImplicit();
    }

    private static void mergeAdjacentText(Element element) {
        List<Node> children = new ArrayList<>(element.childNodes());
        int i = 0;
        while (i < children.size()) {
            if (!(children.get(i) instanceof TextNode)) {
                i++;
                continue;
            }
            int end = i;
            StringBuilder text = new StringBuilder();
            while (end < children.size() && children.get(end) instanceof TextNode run) {
                text.append(run.getWholeText());
                end++;
            }
            TextNode first = (TextNode) children.get(i);
            String merged = surrogatesReplaced(text.toString());
            if (end - i > 1 || first.getClass() != TextNode.class || !merged.equals(first.getWholeText())) {
                TextNode replacement = new TextNode(merged);
                first.replaceWith(replacement);
                for (int k = i + 1; k < end; k++) {
                    children.get(k).remove();
                }
            }
            i = end;
        }
    }

    private static String surrogatesReplaced(String text) {
        StringBuilder out = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean paired = Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1));
            if (paired) {
                if (out != null) {
                    out.append(c).append(text.charAt(i + 1));
                }
                i++;
            } else if (Character.isSurrogate(c)) {
                if (out == null) {
                    out = new StringBuilder(text.substring(0, i));
                }
                out.append('\uFFFD');
            } else if (out != null) {
                out.append(c);
            }
        }
        return out == null ? text : out.toString();
    }
}
