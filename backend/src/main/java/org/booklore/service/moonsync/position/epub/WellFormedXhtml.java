package org.booklore.service.moonsync.position.epub;

import org.jsoup.nodes.Entities;
import org.jspecify.annotations.Nullable;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.ext.DefaultHandler2;

import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import java.io.IOException;
import java.io.StringReader;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whether a browser's XML parser reads a file as XHTML, or gives up on it. It gives up on anything that isn't well-formed
 * XML with declared namespaces; and Grimmory's reader does on a root element without a namespace.
 *
 * <p>A named character reference ({@code &nbsp;}) is a case of its own. The browser knows the names if the document type
 * is one of XHTML's ({@link #WITH_NAMES}) or declares them itself. With another document type that points to a file, it
 * leaves the reference out, as it doesn't fetch that file; without one, it gives up. (Seen in Chromium, with
 * {@code tools/reader-cfi}.)
 *
 * <p>The JDK's parser and the browser's still disagree on oddities no book has been seen with: an XML version or
 * encoding name that doesn't exist, two byte-order marks, an attribute name of more than 1,000 characters.
 */
final class WellFormedXhtml {

    enum Reading {
        /** The browser gives up on it, and the reader takes it as HTML. */
        HTML,
        XML,
        /** XML with a reference to an entity that has other text in the browser than its name has in HTML, or none. */
        XML_WITH_OTHER_TEXT
    }

    private static final Set<String> WITH_NAMES = Set.of(
            "-//W3C//DTD XHTML 1.0 Transitional//EN", "-//W3C//DTD XHTML 1.1//EN", "-//W3C//DTD XHTML 1.0 Strict//EN",
            "-//W3C//DTD XHTML 1.0 Frameset//EN", "-//W3C//DTD XHTML Basic 1.0//EN",
            "-//W3C//DTD XHTML 1.1 plus MathML 2.0//EN", "-//W3C//DTD XHTML 1.1 plus MathML 2.0 plus SVG 1.1//EN",
            "-//W3C//DTD MathML 2.0//EN", "-//WAPFORUM//DTD XHTML Mobile 1.0//EN",
            "-//WAPFORUM//DTD XHTML Mobile 1.1//EN", "-//WAPFORUM//DTD XHTML Mobile 1.2//EN");

    private static final Pattern STANDALONE = Pattern.compile("^(<\\?xml[^>]*\\bstandalone\\s*=\\s*[\"'])yes");

    /**
     * The JDK's parser fails on more than 100 nested elements, 200 attributes, 2,500 references to declared entities or
     * 100,000 to {@code &amp;} and the like, which a browser doesn't mind. What entities can expand to stays
     * limited: a few lines of them can stand for gigabytes.
     */
    private static final Map<String, String> LIMITS = Map.of(
            "jdk.xml.maxElementDepth", "0",
            "jdk.xml.elementAttributeLimit", "0",
            "jdk.xml.entityExpansionLimit", "1000000",
            "jdk.xml.maxGeneralEntitySizeLimit", "10000000",
            "jdk.xml.totalEntitySizeLimit", "10000000");

    private static final SAXParserFactory PARSERS = parsers();

    private WellFormedXhtml() {
    }

    static Reading read(String xhtml) {
        // Of a file that says it stands alone, the parser wouldn't tell which names it doesn't know.
        Matcher standalone = STANDALONE.matcher(xhtml);
        boolean alone = standalone.find();
        Handler handler = new Handler(alone);
        try {
            SAXParser parser = PARSERS.newSAXParser();
            for (Map.Entry<String, String> limit : LIMITS.entrySet()) {
                parser.setProperty(limit.getKey(), limit.getValue());
            }
            parser.setProperty("http://xml.org/sax/properties/lexical-handler", handler);
            parser.setProperty("http://xml.org/sax/properties/declaration-handler", handler);
            parser.parse(new InputSource(new StringReader(alone ? standalone.replaceFirst("$1no") : xhtml)), handler);
        } catch (SAXException | IOException e) {
            return Reading.HTML;
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException(e);
        }
        if (!handler.rootHasNamespace) {
            return Reading.HTML;
        }
        return handler.otherText ? Reading.XML_WITH_OTHER_TEXT : Reading.XML;
    }

    private static final class Handler extends DefaultHandler2 {

        private final boolean standalone;
        private final Map<String, String> declared = new HashMap<>();
        private boolean knowsNames;
        private boolean rootSeen;
        private boolean rootHasNamespace;
        private boolean otherText;

        private Handler(boolean standalone) {
            this.standalone = standalone;
        }

        @Override
        public void startDTD(String name, @Nullable String publicId, @Nullable String systemId) {
            knowsNames = publicId != null && WITH_NAMES.contains(publicId);
        }

        @Override
        public void internalEntityDecl(String name, String value) {
            declared.put(name, value);
        }

        /** An entity the document type declares in the file. */
        @Override
        public void startEntity(String name) {
            String value = declared.get(name);
            otherText |= value != null && !value.equals(Entities.getByName(name));
        }

        /** An entity that isn't declared in the file. */
        @Override
        public void skippedEntity(String name) throws SAXException {
            boolean known = knowsNames && Entities.isNamedEntity(name);
            if (standalone && !known) {
                throw new SAXException("undeclared entity " + name);
            }
            otherText |= !known;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            if (!rootSeen) {
                rootSeen = true;
                rootHasNamespace = !uri.isEmpty();
            }
        }

        @Override
        public InputSource resolveEntity(String name, String publicId, String baseURI, String systemId) {
            return new InputSource(new StringReader(""));
        }

        @Override
        public void fatalError(SAXParseException e) throws SAXException {
            throw e;
        }
    }

    private static SAXParserFactory parsers() {
        SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        try {
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        } catch (ParserConfigurationException | SAXException e) {
            throw new IllegalStateException("XML parser lacks a required security feature", e);
        }
        return factory;
    }
}
