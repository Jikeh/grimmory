package org.booklore.service.moonsync.position.epub;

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

/**
 * Whether a browser's XML parser reads a file as XHTML, or gives up on it. It gives up on anything that isn't well-formed
 * XML with declared namespaces, among it a named character reference ({@code &nbsp;}) in a file whose document type
 * doesn't bring them; and Grimmory's reader does on a root element without a namespace.
 */
final class WellFormedXhtml {

    private static final SAXParserFactory PARSERS = parsers();

    private WellFormedXhtml() {
    }

    static boolean isWellFormed(String xhtml) {
        RootNamespace root = new RootNamespace();
        try {
            SAXParser parser = PARSERS.newSAXParser();
            parser.parse(new InputSource(new StringReader(xhtml)), root);
            return root.present;
        } catch (SAXException | IOException e) {
            return false;
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class RootNamespace extends DefaultHandler2 {

        private boolean seen;
        private boolean present;

        @Override
        public void startElement(String uri, String localName, String qName, org.xml.sax.Attributes attributes) {
            if (!seen) {
                seen = true;
                present = !uri.isEmpty();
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
