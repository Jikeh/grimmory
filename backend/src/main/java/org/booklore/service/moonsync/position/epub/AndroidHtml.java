package org.booklore.service.moonsync.position.epub;

import org.ccil.cowan.tagsoup.HTMLSchema;
import org.ccil.cowan.tagsoup.Parser;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.IOException;
import java.io.StringReader;
import java.util.Locale;
import java.util.Set;

/**
 * The text of Android's own {@code android.text.Html.fromHtml(String)}, which Moon+ measures ({@code A.myFromHtml})
 * where it only wants to know whether some HTML has enough text. It isn't how Moon+ shows a book ({@link MoonRender}).
 */
final class AndroidHtml {

    /** With an empty line before and after them, except at the very start. */
    private static final Set<String> BLOCKS =
            Set.of("p", "ul", "li", "div", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6");
    private static final int BLOCK_LINE_BREAKS = 2;
    private static final char IMAGE = '\uFFFC';

    private AndroidHtml() {
    }

    static String text(String html) {
        Converter converter = new Converter();
        Parser parser = new Parser();
        parser.setContentHandler(converter);
        try {
            parser.setProperty(Parser.schemaProperty, new HTMLSchema());
            parser.parse(new InputSource(new StringReader(html)));
        } catch (IOException | SAXException e) {
            throw new IllegalStateException("TagSoup failed on HTML in memory", e);
        }
        return converter.text.toString();
    }

    private static final class Converter extends DefaultHandler {

        private final StringBuilder text = new StringBuilder();

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            String tag = localName.toLowerCase(Locale.ROOT);
            if (BLOCKS.contains(tag)) {
                separateBlock();
            } else if (tag.equals("img")) {
                text.append(IMAGE);
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            String tag = localName.toLowerCase(Locale.ROOT);
            if (BLOCKS.contains(tag)) {
                separateBlock();
            } else if (tag.equals("br")) {
                text.append('\n');
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            for (int i = start; i < start + length; i++) {
                if (ch[i] != ' ' && ch[i] != '\n') {
                    text.append(ch[i]);
                } else if (!text.isEmpty() && text.charAt(text.length() - 1) != ' ' && text.charAt(text.length() - 1) != '\n') {
                    text.append(' ');
                }
            }
        }

        private void separateBlock() {
            if (text.isEmpty()) {
                return;
            }
            int breaks = 0;
            while (breaks < text.length() && text.charAt(text.length() - 1 - breaks) == '\n') {
                breaks++;
            }
            text.append("\n".repeat(Math.max(0, BLOCK_LINE_BREAKS - breaks)));
        }
    }
}
