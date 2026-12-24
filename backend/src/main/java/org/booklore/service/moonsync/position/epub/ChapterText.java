package org.booklore.service.moonsync.position.epub;

import org.jsoup.nodes.Document;
import org.jspecify.annotations.Nullable;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.parser.Tag;
import org.jsoup.select.NodeTraversor;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The "plain" text of a spine file: every text node under {@code <body>} in document order, except text directly
 * inside {@code <script>} or {@code <style>}, concatenated. Offsets in this space are what Grimmory's CFIs address
 * and what readsync's NCX anchors are measured in; Moon+'s own (rendered) offsets are converted to and from it.
 * A port of readsync's {@code cfi_bridge/lib/walk.js}.
 */
public final class ChapterText {

    /** One non-empty text node and where its text starts in the concatenation. Lengths are UTF-16 units. */
    public record Segment(TextNode node, int start, int length) {

        public int end() {
            return start + length;
        }
    }

    private final Document document;
    private final List<Segment> segments;
    /** Every node's position in document order, built when first asked for. */
    private @Nullable Map<Node, Integer> order;

    private ChapterText(Document document, List<Segment> segments) {
        this.document = document;
        this.segments = segments;
    }

    public static ChapterText of(String html) {
        return of(MoonHtml.parse(html));
    }

    public static ChapterText of(Document document) {
        List<Segment> segments = new ArrayList<>();
        Element body = document.body();
        int[] cursor = {0};
        NodeTraversor.traverse((node, depth) -> {
            if (node instanceof TextNode text && counted(text)) {
                int length = text.getWholeText().length();
                if (length > 0) {
                    segments.add(new Segment(text, cursor[0], length));
                    cursor[0] += length;
                }
            }
        }, body);
        return new ChapterText(document, List.copyOf(segments));
    }

    /** jsdom's walk rejects text whose parent element is an HTML {@code <script>} or {@code <style>}. */
    static boolean counted(TextNode text) {
        return !(text.parentNode() instanceof Element element && isScriptOrStyle(element));
    }

    /** An HTML-namespace {@code <script>} or {@code <style>} (an SVG {@code <script>}'s text counts, as in jsdom). */
    static boolean isScriptOrStyle(Element element) {
        return (element.normalName().equals("script") || element.normalName().equals("style"))
                && Parser.NamespaceHtml.equals(element.tag().namespace());
    }

    public Document document() {
        return document;
    }

    public List<Segment> segments() {
        return segments;
    }

    public int length() {
        return segments.isEmpty() ? 0 : segments.getLast().end();
    }

    /** How many characters before {@code offset} aren't blank. */
    long visibleBefore(int offset) {
        return segments.stream().filter(segment -> segment.start() < offset)
                .flatMapToInt(segment -> segment.node().getWholeText().chars().limit(offset - segment.start()))
                .filter(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c)).count();
    }

    /**
     * Where the element with {@code id} starts in the text: the start of the first text segment at or after it
     * (inside it or later in the document), the end of the text when none follows, 0 when there is no text at all.
     * Empty when no element has that id. This is an NCX navPoint's anchor for its {@code #fragment}.
     */
    public Optional<Integer> anchorOffset(String id) {
        return Optional.ofNullable(document.getElementById(id)).map(this::offsetFrom);
    }

    /** Where the paragraph (or other block) with the character at {@code offset} starts. */
    int paragraphStart(int offset) {
        Node node = segments.stream().filter(segment -> offset < segment.end()).findFirst().<Node>map(Segment::node).orElse(document.body());
        while (!(node instanceof Element element && (isBlock(element) || element == document.body()))) {
            node = node.parentNode();
        }
        return offsetFrom(node);
    }

    /** By its name: in a file that was read as XML, no element says so itself. */
    private static boolean isBlock(Element element) {
        return Tag.valueOf(element.normalName()).isBlock();
    }

    /** Where the first text in {@code node} or after it starts; the end of the text when none follows. */
    int offsetFrom(Node node) {
        return offsetFrom(order(node));
    }

    /** Where the first text after {@code element}, and not in it, starts; the end of the text when none follows. */
    int offsetAfter(Element element) {
        Node last = element;
        while (last.childNodeSize() > 0) {
            last = last.childNode(last.childNodeSize() - 1);
        }
        return offsetFrom(order(last) + 1);
    }

    private int offsetFrom(int place) {
        return segments.stream().filter(segment -> order(segment.node()) >= place).findFirst()
                .map(Segment::start).orElse(length());
    }

    private int order(Node node) {
        if (order == null) {
            Map<Node, Integer> positions = new IdentityHashMap<>();
            NodeTraversor.traverse((each, depth) -> positions.put(each, positions.size()), document);
            order = positions;
        }
        return order.get(node);
    }
}
