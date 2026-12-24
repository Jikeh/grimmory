package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.ChapterCfi;
import org.booklore.service.moonsync.position.epub.ChapterText;
import org.booklore.service.moonsync.position.epub.MoonHtml;
import org.booklore.service.moonsync.position.epub.ReaderText;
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

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    static Document of(String html, boolean asHtml, Map<String, String> drawings) {
        Document document = asHtml ? MoonHtml.parse(html) : ReaderText.of(html, ReaderText.XHTML).text().document();
        insert(document, drawings);
        if (asHtml) {
            return MoonHtml.parse(written(document));
        }
        // XML comes out as it was, except where a moved drawing leaves two pieces of text side by side, and for a carriage
        // return, with which the text isn't exact (ReaderText).
        return drawings.isEmpty() ? document : ReaderText.of(written(document), ReaderText.XHTML).text().document();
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
    private static String written(Document document) {
        StringBuilder out = new StringBuilder();
        NodeTraversor.traverse(new NodeVisitor() {
            @Override
            public void head(Node node, int depth) {
                switch (node) {
                    case Document _ -> { }
                    case DocumentType type -> out.append(type.outerHtml());
                    case Element element -> start(element);
                    case TextNode text -> out.append(escaped(text.getWholeText()));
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
        return out.toString();
    }

    private static boolean isEmpty(Element element) {
        return element.childNodeSize() == 0
                && (VOID.contains(element.normalName()) || !Parser.NamespaceHtml.equals(element.tag().namespace()));
    }

    private static String escaped(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
