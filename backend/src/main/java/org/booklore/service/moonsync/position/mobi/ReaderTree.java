package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.ChapterCfi;
import org.booklore.service.moonsync.position.epub.ChapterText;
import org.booklore.service.moonsync.position.epub.MoonHtml;
import org.booklore.service.moonsync.position.epub.ReaderText;
import org.booklore.service.moonsync.position.epub.WrittenText;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Comment;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.DocumentType;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * The tree a section of a MOBI book has in Grimmory's reader. The reader parses the section, writes the result out again as
 * XML, and lets the browser parse that. HTML that is written out and parsed again can become another tree: a line break at
 * the start of a {@code <pre>} is dropped each time.
 */
final class ReaderTree {

    /** Elements without content, which have no end tag. */
    private static final Set<String> VOID = Set.of("area", "base", "basefont", "bgsound", "br", "col", "embed", "frame", "hr",
            "img", "input", "keygen", "link", "meta", "param", "source", "track", "wbr");

    /** In characters: a CFI has the ids of all elements around its place, which can be of any length and depth. */
    private static final long MAX_COMPARED = 100_000_000;

    private ReaderTree() {
    }

    /** A text of the first tree in what the reader writes out: it is written there in {@code [start, end)}. */
    private record WrittenOut(int start, int end, int plainStart) {
    }

    static Document of(String html, boolean asHtml, Map<String, String> drawings) {
        Document document = asHtml ? MoonHtml.parse(html) : ReaderText.of(html, ReaderText.XHTML).text().document();
        insert(document, drawings);
        if (isKept(asHtml, drawings)) {
            return document;
        }
        String written = written(document, _ -> { });
        return asHtml ? MoonHtml.parse(written) : ReaderText.of(written, ReaderText.XHTML).text().document();
    }

    /**
     * XML comes out as it was, except where a moved drawing leaves two pieces of text side by side, and for a carriage return,
     * with which the text isn't exact ({@link ReaderText}).
     */
    private static boolean isKept(boolean asHtml, Map<String, String> drawings) {
        return !asHtml && drawings.isEmpty();
    }

    /**
     * @param text of the tree
     * @param runs the same in pieces, each with the place in the section's HTML where it is written, or {@code -1} for that of
     *             a drawing, and where it can't be told. Places are those of HTML with a line feed for each line end.
     */
    record Traced(ChapterText text, List<MoonHtml.TextRun> runs) {
    }

    /** The text of the tree that {@link #of} gives. */
    static Traced traced(String html, boolean asHtml, Map<String, String> drawings) {
        ReaderText first = ReaderText.of(html, asHtml ? null : ReaderText.XHTML);
        if (isKept(asHtml, drawings)) {
            return new Traced(first.text(), first.written().runs(0, first.text().length()));
        }
        Map<Node, Integer> plainStarts = new IdentityHashMap<>();
        first.text().segments().forEach(segment -> plainStarts.put(segment.node(), segment.start()));
        insert(first.text().document(), drawings);
        List<WrittenOut> texts = new ArrayList<>();
        StringBuilder out = new StringBuilder();
        write(first.text().document(), out, text -> {
            Integer plainStart = plainStarts.get(text);
            if (plainStart != null) {
                texts.add(new WrittenOut(out.length(), out.length() + escaped(text.getWholeText()).length(), plainStart));
            }
        });
        String written = out.toString();
        ReaderText last = ReaderText.of(written, asHtml ? null : ReaderText.XHTML);
        return new Traced(last.text(), last.written().runs(0, last.text().length()).stream()
                .flatMap(run -> inFirst(run, written, texts, first.written()).stream()).toList());
    }

    /** A piece of the last tree's text, as pieces of the first one's. */
    private static List<MoonHtml.TextRun> inFirst(MoonHtml.TextRun run, String written, List<WrittenOut> texts, WrittenText first) {
        List<MoonHtml.TextRun> runs = new ArrayList<>();
        int found = Collections.binarySearch(texts, new WrittenOut(run.start(), 0, 0), Comparator.comparingInt(WrittenOut::start));
        for (int i = Math.max(0, found < 0 ? -found - 2 : found); i < texts.size() && texts.get(i).start() < run.end(); i++) {
            WrittenOut text = texts.get(i);
            int from = Math.max(run.start(), text.start());
            int to = Math.min(run.end(), text.end());
            if (from < to) {
                int start = text.plainStart() + unescaped(written.substring(text.start(), from)).length();
                runs.addAll(first.runs(start, start + unescaped(written.substring(from, to)).length()));
            }
        }
        boolean same = runs.stream().map(MoonHtml.TextRun::text).collect(Collectors.joining()).equals(run.text());
        return same ? runs : List.of(new MoonHtml.TextRun(-1, -1, run.text()));
    }

    /**
     * Whether two trees have the same text to see in the same places. {@code false} as well when that takes too long to
     * find out.
     */
    static boolean haveSamePlaces(Document one, Document other) {
        Iterator<String> places = places(one);
        Iterator<String> others = places(other);
        long compared = 0;
        while (places.hasNext() && others.hasNext()) {
            String place = places.next();
            compared += place.length();
            if (compared > MAX_COMPARED || !place.equals(others.next())) {
                return false;
            }
        }
        return !places.hasNext() && !others.hasNext();
    }

    /** All text there is to see, each with the CFI of its start. */
    private static Iterator<String> places(Document document) {
        ChapterText text = ChapterText.of(document);
        ChapterCfi cfi = new ChapterCfi(text);
        return text.segments().stream().filter(segment -> !segment.node().isBlank())
                .map(segment -> cfi.point(segment.start()).orElseThrow() + " " + segment.node().getWholeText()).iterator();
    }

    /**
     * A drawing with a picture in it takes the place of the {@code <img>} that shows it, since a browser loads no picture
     * into an image. It is one element, so with two such {@code <img>} only the last one's place has it.
     */
    private static void insert(Document document, Map<String, String> drawings) {
        Map<String, Element> withPicture = new HashMap<>();
        drawings.forEach((address, drawing) -> {
            Element svg = ReaderText.isXml(drawing) ? ReaderText.of(drawing, ReaderText.XHTML).text().document().firstElementChild() : null;
            if (svg != null && svg.stream().anyMatch(element -> element.tag().localName().equals("image")
                    && Parser.NamespaceSvg.equals(element.tag().namespace()))) {
                withPicture.put(address, svg);
            }
        });
        for (Element img : withPicture.isEmpty() ? List.<Element>of() : List.copyOf(document.getElementsByTag("img"))) {
            Element svg = withPicture.get(img.attr("src"));
            if (svg != null) {
                img.replaceWith(svg);
            }
        }
    }

    /** The document as a browser's {@code XMLSerializer} writes it, without the namespaces, which HTML has no use for. */
    private static String written(Document document, Consumer<TextNode> beforeText) {
        StringBuilder out = new StringBuilder();
        write(document, out, beforeText);
        return out.toString();
    }

    private static void write(Document document, StringBuilder out, Consumer<TextNode> beforeText) {
        NodeTraversor.traverse(new NodeVisitor() {
            @Override
            public void head(Node node, int depth) {
                switch (node) {
                    case Document _ -> { }
                    case DocumentType type -> out.append(type.outerHtml());
                    case Element element -> start(element);
                    case TextNode text -> {
                        beforeText.accept(text);
                        out.append(escaped(text.getWholeText()));
                    }
                    case DataNode data -> out.append(escaped(data.getWholeData()));
                    case Comment comment -> out.append("<!--").append(comment.getData()).append("-->");
                    default -> { }
                }
            }

            private void start(Element element) {
                out.append('<').append(element.tagName());
                for (Attribute attribute : element.attributes()) {
                    out.append(' ').append(attribute.getKey()).append("=\"")
                            .append(escaped(attribute.getValue()).replace("\"", "&quot;")).append('"');
                }
                out.append(isEmpty(element) ? " />" : ">");
            }

            @Override
            public void tail(Node node, int depth) {
                if (node instanceof Element element && !(node instanceof Document) && !isEmpty(element)) {
                    out.append("</").append(element.tagName()).append('>');
                }
            }
        }, document);
    }

    private static boolean isEmpty(Element element) {
        return element.childNodeSize() == 0
                && (VOID.contains(element.normalName()) || !Parser.NamespaceHtml.equals(element.tag().namespace()));
    }

    private static String escaped(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** A part of what {@link #escaped} gives. */
    private static String unescaped(String text) {
        return text.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }
}
