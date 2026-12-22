package org.booklore.service.moonsync.position.epub;

import org.ccil.cowan.tagsoup.Parser;
import org.jsoup.nodes.Element;
import org.jspecify.annotations.Nullable;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

import static org.jsoup.parser.Parser.unescapeEntities;

/**
 * Parses a chunk as Moon+ does: cleaned ({@link MoonSplit#keptByCleaning}), then read by TagSoup, whose elements and
 * text pieces are what {@code HtmlToSpannedConverter} sees. TagSoup and an HTML5 parser disagree often enough to move
 * offsets (self-closed tags, blocks inside headings, character references, whitespace in tables and lists), so the
 * rendered text has to come from TagSoup, while plain offsets ({@link ChapterText}) come from {@link MoonHtml}.
 *
 * <p>The two are tied together by source position. Before each piece of plain text, a processing instruction holding
 * the piece's number goes into TagSoup's input: it is reported in its place and changes nothing else, because TagSoup
 * ends its current text at every tag and every {@code &}, which is where pieces start. The characters that follow it
 * are then checked one by one against the piece. Where the parsers read different characters, the handler is told that
 * the text is no longer certain.
 */
final class MoonChunkParser {

    /** What a renderer receives, in Moon+'s order. */
    interface Handler {

        void startElement(String tag, Element element);

        void endElement(String tag, Element element);

        /**
         * One {@code characters()} call. {@code stamps[i]} is the plain offset just after character {@code i}, or
         * {@link #NO_PLAIN_TEXT} for a character that is in no plain text (a script's, the {@code [n/N]} marker's).
         */
        void characters(String text, int[] stamps);

        /** How many plain characters precede whatever comes next. */
        void plainOffset(int offset);

        /** What comes next may not be Moon+'s text. */
        void uncertain(String reason);
    }

    static final int NO_PLAIN_TEXT = 0;

    /** Put before a chunk's HTML for {@link MoonHtml}: a chunk is {@code <body>} content. */
    static final String BODY = "<body>";
    private static final String PIECE = "moon-piece";

    /** Plain text TagSoup reports without interruption: its characters after cleaning, and their stamps. */
    private record Piece(int at, String text, int[] stamps, int plainStart, int plainEnd, boolean uncertain) {
    }

    private final String source;
    private final boolean[] kept;
    private final List<Piece> pieces = new ArrayList<>();
    private boolean untracked;

    private MoonChunkParser(String source, int[] keptPositions) {
        this.source = source;
        this.kept = new boolean[source.length()];
        for (int position : keptPositions) {
            kept[position] = true;
        }
    }

    /**
     * @param html       the chunk's HTML before cleaning
     * @param markerHtml the markup Moon+ appends for the {@code [n/N]} label, or {@code null} without one
     * @return how many plain characters the chunk has
     */
    static int parse(String html, @Nullable String markerHtml, MoonRenderMode mode, Handler handler) {
        String source = MoonHtml.normalizeNewlines(html);
        int[] kept = keptInSource(html, mode);
        MoonChunkParser chunk = new MoonChunkParser(source, kept);
        int length = chunk.addPieces();
        if (chunk.untracked) {
            handler.uncertain("text the HTML parser moved");
        }
        Parser parser = new Parser();
        parser.setContentHandler(chunk.new Events(handler));
        try {
            parser.parse(new InputSource(new StringReader(chunk.withPieceMarkers(kept, markerHtml))));
        } catch (IOException | SAXException e) {
            throw new IllegalStateException("TagSoup failed on a chunk in memory", e);
        }
        return length;
    }

    /** Moon+ cleans the raw text (a lone carriage return is no newline to it); positions are the normalized text's. */
    private static int[] keptInSource(String html, MoonRenderMode mode) {
        int[] kept = MoonSplit.keptByCleaning(html, mode);
        int[] positions = new int[kept.length];
        int size = 0;
        int next = 0;
        int dropped = 0;
        for (int i = 0; i < html.length() && next < kept.length; i++) {
            boolean merged = html.startsWith("\r\n", i);
            if (kept[next] == i) {
                if (!merged) {
                    positions[size++] = i - dropped;
                }
                next++;
            }
            dropped += merged ? 1 : 0;
        }
        return Arrays.copyOf(positions, size);
    }

    private int addPieces() {
        int plain = 0;
        int previousEnd = 0;
        for (MoonHtml.TextRun run : MoonHtml.textRuns(BODY + source)) {
            if (run.start() < BODY.length()) {
                untracked = true;
            } else if (!run.insideScriptOrStyle()) {
                int start = run.start() - BODY.length();
                // An HTML parser drops the newline right after <pre>, so it belongs to no plain text; TagSoup keeps it.
                boolean newlineDropped = start - 2 >= previousEnd && source.startsWith(">\n", start - 2);
                previousEnd = run.end() - BODY.length();
                addPieces(start, previousEnd, run.text(), plain, newlineDropped ? 1 : 0);
            }
            plain += run.text().length();
        }
        pieces.sort(Comparator.comparingInt(Piece::at));
        return plain;
    }

    /**
     * One text node, cut where TagSoup cuts it: before every {@code &}.
     *
     * @param dropped how many characters right before it are in TagSoup's text but not in {@code text}
     */
    private void addPieces(int start, int end, String text, int plainStart, int dropped) {
        List<Piece> found = new ArrayList<>();
        StringBuilder decoded = new StringBuilder();
        int at = start - dropped;
        while (at < end) {
            int next = source.indexOf('&', at + 1);
            int stop = next < 0 || next > end ? end : next;
            String raw = source.substring(at, stop);
            String piece = raw.startsWith("&") ? unescapeEntities(raw, false) : raw;
            found.add(piece(at, raw, piece, plainStart - dropped + decoded.length(), plainStart));
            decoded.append(piece);
            at = stop;
        }
        if (decoded.substring(dropped).equals(text)) {
            pieces.addAll(found);
        } else {
            // Text the HTML parser doesn't decode (<xmp>) or changed: known as a whole only.
            pieces.add(new Piece(start, "", new int[0], plainStart, plainStart + text.length(), true));
        }
    }

    private Piece piece(int at, String raw, String decoded, int plain, int runStart) {
        int referenced = referencedCharacters(raw, decoded);
        int literalFrom = raw.length() - (decoded.length() - referenced);
        StringBuilder text = new StringBuilder(decoded.length());
        int[] stamps = new int[decoded.length()];
        for (int i = 0; i < decoded.length(); i++) {
            char c = decoded.charAt(i);
            // TagSoup drops a referenced control character; cleaning only sees literal ones.
            if (i < referenced ? c >= ' ' : kept[at + literalFrom + i - referenced]) {
                int stamp = plain + i + 1;
                stamps[text.length()] = stamp > runStart ? stamp : NO_PLAIN_TEXT;
                text.append(c);
            }
        }
        return new Piece(at, text.toString(), stamps, Math.max(plain, runStart), plain + decoded.length(), false);
    }

    /** How many characters the reference {@code raw} starts with stands for: 0 when it has none. */
    private static int referencedCharacters(String raw, String decoded) {
        if (raw.equals(decoded)) {
            return 0;
        }
        for (int count = 1; count < decoded.length(); count++) {
            if (raw.endsWith(decoded.substring(count))) {
                return count;
            }
        }
        return decoded.length();
    }

    private String withPieceMarkers(int[] keptPositions, @Nullable String markerHtml) {
        StringBuilder out = new StringBuilder(source.length() + pieces.size() * 20);
        int next = 0;
        for (int piece = 0; piece < pieces.size(); piece++) {
            while (next < keptPositions.length && keptPositions[next] < pieces.get(piece).at()) {
                out.append(source.charAt(keptPositions[next++]));
            }
            appendPieceMarker(out, piece);
        }
        while (next < keptPositions.length) {
            out.append(source.charAt(keptPositions[next++]));
        }
        if (markerHtml != null) {
            appendPieceMarker(out, pieces.size()); // no such piece: the label is no plain text
            out.append(markerHtml);
        }
        return out.toString();
    }

    private static void appendPieceMarker(StringBuilder out, int piece) {
        out.append("<?").append(PIECE).append(' ').append(piece).append('>');
    }

    /** TagSoup's events, with plain offsets. */
    private final class Events extends DefaultHandler {

        private final Handler handler;
        private final Deque<Element> open = new ArrayDeque<>();
        private @Nullable Piece piece;
        /** How many of the piece's characters have come. */
        private int read;

        Events(Handler handler) {
            this.handler = handler;
        }

        @Override
        public void processingInstruction(String target, String data) {
            if (!target.equals(PIECE)) {
                return;
            }
            int number = Integer.parseInt(data.strip());
            piece = number < pieces.size() ? pieces.get(number) : null;
            read = 0;
            if (piece == null) {
                return;
            }
            handler.plainOffset(piece.text().isEmpty() ? piece.plainEnd() : piece.plainStart());
            if (piece.uncertain()) {
                handler.uncertain("text the HTML parser reads differently");
            }
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            String tag = localName.toLowerCase(Locale.ROOT);
            if (tag.equals("script") || tag.equals("style")) {
                piece = null; // its text is in no piece
            }
            Element element = new Element(tag);
            for (int i = 0; i < attributes.getLength(); i++) {
                element.attr(attributes.getQName(i), attributes.getValue(i));
            }
            open.push(element);
            handler.startElement(tag, element);
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            handler.endElement(localName.toLowerCase(Locale.ROOT), open.pop());
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            String text = new String(ch, start, length);
            handler.characters(text, stamps(text));
            passRead();
        }

        /** TagSoup's name for whitespace where the open element can't hold text: Moon+ ignores it. */
        @Override
        public void ignorableWhitespace(char[] ch, int start, int length) {
            stamps(new String(ch, start, length));
            passRead();
        }

        private int[] stamps(String text) {
            int[] stamps = new int[text.length()];
            for (int i = 0; piece != null && i < stamps.length && read < piece.text().length(); i++) {
                if (piece.text().charAt(read) != text.charAt(i)) {
                    handler.uncertain("a character reference Moon+ reads differently");
                    read = piece.text().length();
                    break;
                }
                stamps[i] = piece.stamps()[read++];
            }
            return stamps;
        }

        private void passRead() {
            if (piece != null) {
                handler.plainOffset(read == piece.text().length() ? piece.plainEnd()
                        : Math.max(piece.plainStart(), read == 0 ? 0 : piece.stamps()[read - 1]));
            }
        }
    }
}
