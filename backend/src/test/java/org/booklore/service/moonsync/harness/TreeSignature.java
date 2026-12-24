package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.position.epub.ChapterText;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * A tree reduced to what the reference side computes the same way: {@code reference/harness/tree_signature.js}, which
 * defines it.
 */
final class TreeSignature {

    private static final Map<String, String> NAMESPACES = Map.of(
            Parser.NamespaceHtml, "",
            Parser.NamespaceSvg, "svg:",
            Parser.NamespaceMathml, "math:");

    private TreeSignature() {
    }

    static ObjectNode of(Document document) {
        MessageDigest digest = sha256();
        int elements = 0;
        int texts = 0;
        for (String event : events(document)) {
            update(digest, event);
            if (event.startsWith("<")) {
                elements++;
            } else if (event.startsWith("\"")) {
                texts++;
            }
        }
        ChapterText chapterText = ChapterText.of(document);
        MessageDigest text = sha256();
        for (ChapterText.Segment segment : chapterText.segments()) {
            utf16le(text, segment.node().getWholeText());
        }
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        out.put("digest", HexFormat.of().formatHex(digest.digest()));
        out.put("elements", elements);
        out.put("texts", texts);
        out.put("textLength", chapterText.length());
        out.put("textDigest", HexFormat.of().formatHex(text.digest()));
        return out;
    }

    /** The signature's events, in order: {@code <name[#id]}, {@code >} closing it, {@code "text}. */
    static List<String> events(Document document) {
        boolean html = document.outputSettings().syntax() == Document.OutputSettings.Syntax.html;
        List<String> events = new ArrayList<>();
        Deque<Object> stack = new ArrayDeque<>();
        stack.push(document.firstElementChild());
        while (!stack.isEmpty()) {
            Object next = stack.pop();
            if (next instanceof Closing) {
                events.add(">");
                continue;
            }
            Node node = (Node) next;
            if (node instanceof Element element) {
                String namespace = element.tag().namespace();
                String prefix = NAMESPACES.getOrDefault(namespace, "{" + namespace + "}");
                // To an HTML parser, "mbp:nu" is a name like any other.
                String name = html ? element.tagName() : element.tag().localName();
                events.add("<" + prefix + name + (element.hasAttr("id") ? "#" + element.attr("id") : ""));
                stack.push(Closing.INSTANCE);
                for (int c = element.childNodeSize() - 1; c >= 0; c--) {
                    stack.push(element.childNode(c));
                }
            } else if (node instanceof TextNode text) {
                events.add("\"" + text.getWholeText());
            } else if (node instanceof DataNode data) {
                events.add("\"" + data.getWholeData());
            }
        }
        return events;
    }

    private enum Closing { INSTANCE }

    /** The digest of one string, as Node's {@code createHash('sha256').update(value, 'utf16le')}. */
    static String digest(String value) {
        MessageDigest digest = sha256();
        utf16le(digest, value);
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void update(MessageDigest digest, String event) {
        digest.update((event.length() + ":").getBytes(StandardCharsets.ISO_8859_1));
        utf16le(digest, event);
    }

    /** UTF-16LE code units as they are (a lone surrogate included), like Node's {@code 'utf16le'} encoding. */
    private static void utf16le(MessageDigest digest, String value) {
        byte[] bytes = new byte[value.length() * 2];
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            bytes[2 * i] = (byte) c;
            bytes[2 * i + 1] = (byte) (c >> 8);
        }
        digest.update(bytes);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
