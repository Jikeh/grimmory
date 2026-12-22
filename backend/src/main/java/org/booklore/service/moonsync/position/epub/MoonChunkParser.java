package org.booklore.service.moonsync.position.epub;

import org.ccil.cowan.tagsoup.HTMLSchema;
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
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
 * are then checked one by one against the piece. The handler is told where the text is no longer certain:
 * where the parsers read different characters, where TagSoup reads text that is in no piece, and where it reads a number
 * as part of something else, which it may have ended early. It is also told where in the plain text a piece belongs that
 * didn't come as expected.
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

        /** What comes next may not be the plain text. */
        void uncertain(String reason);

        /** What comes next may not be Moon+'s text either, which may have ended already. */
        void unknown(String reason);

        /** The plain text at this offset came as something else, or didn't come. */
        void misplaced(int offset);
    }

    static final int NO_PLAIN_TEXT = 0;

    /** The entities and the one element that Moon+'s copy of TagSoup reads differently from the public one. */
    private static final class MoonSchema extends HTMLSchema {

        private static final int RACE = 0x29DA;
        private static final Set<String> UNKNOWN_ENTITIES = Set.of("AMP", "Because", "Breve", "COPY", "CenterDot",
                "Diamond", "DownArrow", "ExponentialE", "ForAll", "GT", "LT", "LeftArrow", "LeftRightArrow",
                "LongLeftArrow", "LongLeftRightArrow", "LongRightArrow", "Lsh", "QUOT", "REG", "RightArrow", "Rsh",
                "Square", "Sum", "TRADE", "Therefore", "UnderBar", "UpArrow", "UpDownArrow", "bsolhsub", "suphsol");

        MoonSchema() {
            elementType("noscript", M_PCDATA | M_INLINE | M_BLOCK, M_BLOCK, 0);
            parent("noscript", "body");
        }

        /**
         * Only Moon+ knows {@code &race;}. Some others give it another character ({@code &phi;}), but one all the same:
         * offsets don't change.
         */
        @Override
        public int getEntity(String name) {
            if (name.equals("race")) {
                return RACE;
            }
            return UNKNOWN_ENTITIES.contains(name) ? 0 : super.getEntity(name);
        }
    }

    /** Reports a piece's number that is read as part of something else. */
    private static final class MarkedParser extends Parser {

        private final Runnable misread;

        MarkedParser(Runnable misread) {
            this.misread = misread;
        }

        private void check(char[] buffer, int offset, int length) {
            if (new String(buffer, offset, length).contains(PIECE)) {
                misread.run();
            }
        }

        @Override
        public void gi(char[] buffer, int offset, int length) throws SAXException {
            check(buffer, offset, length);
            super.gi(buffer, offset, length);
        }

        @Override
        public void aname(char[] buffer, int offset, int length) throws SAXException {
            check(buffer, offset, length);
            super.aname(buffer, offset, length);
        }

        @Override
        public void aval(char[] buffer, int offset, int length) throws SAXException {
            check(buffer, offset, length);
            super.aval(buffer, offset, length);
        }

        @Override
        public void etag(char[] buffer, int offset, int length) throws SAXException {
            check(buffer, offset, length);
            super.etag(buffer, offset, length);
        }

        @Override
        public void decl(char[] buffer, int offset, int length) throws SAXException {
            check(buffer, offset, length);
            super.decl(buffer, offset, length);
        }

        @Override
        public void cmnt(char[] buffer, int offset, int length) throws SAXException {
            check(buffer, offset, length);
            super.cmnt(buffer, offset, length);
        }
    }

    /** Put before a chunk's HTML for {@link MoonHtml}: a chunk is {@code <body>} content. */
    static final String BODY = "<body>";
    private static final char BYTE_ORDER_MARK = '\uFEFF';
    private static final Pattern SCRIPT_OR_STYLE = Pattern.compile("<(script|style)\\b", Pattern.CASE_INSENSITIVE);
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

    /** @return how many plain characters the chunk has */
    static int parse(MoonSplit.Chunk chunk, MoonRenderMode mode, Handler handler) {
        String source = MoonHtml.normalizeNewlines(chunk.html());
        int[] kept = withoutByteOrderMark(source, keptInSource(chunk, mode));
        MoonChunkParser parsed = new MoonChunkParser(source, kept);
        int length = parsed.addPieces();
        if (parsed.untracked) {
            handler.uncertain("text the HTML parser moved");
        }
        Parser parser = new MarkedParser(() -> handler.unknown("markup that ends elsewhere for Moon+"));
        parser.setContentHandler(parsed.new Events(handler, chunk.partLabel()));
        try {
            parser.setProperty(Parser.schemaProperty, new MoonSchema());
            parser.parse(new InputSource(new StringReader(parsed.withPieceMarkers(kept, chunk.partLabel()))));
        } catch (IOException | SAXException e) {
            throw new IllegalStateException("TagSoup failed on a chunk in memory", e);
        }
        return length;
    }

    /** Moon+ cleans the raw text (a lone carriage return is no newline to it); positions are the normalized text's. */
    private static int[] keptInSource(MoonSplit.Chunk chunk, MoonRenderMode mode) {
        String html = chunk.html();
        int[] kept = MoonSplit.keptByCleaning(chunk, mode);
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

    /** TagSoup skips one at the very start, where a piece's number would hide it. */
    private static int[] withoutByteOrderMark(String source, int[] kept) {
        return kept.length > 0 && source.charAt(kept[0]) == BYTE_ORDER_MARK ? Arrays.copyOfRange(kept, 1, kept.length) : kept;
    }

    private int addPieces() {
        int plain = 0;
        int previousEnd = 0;
        boolean insideScript = false;
        for (MoonHtml.TextRun run : MoonHtml.textRuns(BODY + source)) {
            int start = run.start() - BODY.length();
            int script = insideScript || start < 0 ? -1
                    : scriptAround(Math.min(previousEnd, start), start, run.end() - BODY.length());
            if (start < 0) {
                untracked = true;
            } else if (script >= 0) {
                pieces.add(new Piece(script, "", new int[0], plain, plain + run.text().length(), true));
                insideScript = true;
            } else if (!insideScript) {
                // An HTML parser drops the newline right after <pre>, so it belongs to no plain text; TagSoup keeps it.
                boolean newlineDropped = start - 2 >= previousEnd && source.startsWith(">\n", start - 2);
                if (start > previousEnd && source.charAt(start - 1) != '>' && !newlineDropped) {
                    // It dropped more of this text (a blank between two </html>), which TagSoup reads as one.
                    int at = Math.max(previousEnd, source.lastIndexOf('>', start - 1) + 1);
                    pieces.add(new Piece(at, "", new int[0], plain, plain + run.text().length(), true));
                } else {
                    addPieces(start, run.end() - BODY.length(), run.text(), plain, newlineDropped ? 1 : 0);
                }
                previousEnd = run.end() - BODY.length();
            }
            plain += run.text().length();
        }
        pieces.sort(Comparator.comparingInt(Piece::at));
        return plain;
    }

    /**
     * Where nothing is certain any more because TagSoup takes the plain text {@code [start, end)} to be in a
     * {@code <script>} or {@code <style>}, or to have one in it; {@code -1} when it doesn't. An HTML parser sees no
     * tag in the text of a {@code <title>}, and ends a {@code <script/>} at once in SVG; to TagSoup everything up to an
     * end tag is the script's text (and a piece marker would be text too).
     *
     * @param from where the plain text before it ends
     */
    private int scriptAround(int from, int start, int end) {
        Matcher tag = SCRIPT_OR_STYLE.matcher(source).region(from, end);
        while (tag.find()) {
            int endTag = tag.start() < start ? endTag(tag.group(1), tag.end(), start) : -1;
            if (endTag < 0) {
                return tag.start() < start ? from : start; // not at the tag: that may be inside another one (<p<script>)
            }
            tag.region(endTag, end);
        }
        return -1;
    }

    private int endTag(String name, int from, int to) {
        String endTag = "</" + name;
        for (int at = source.indexOf("</", from); at >= 0 && at < to; at = source.indexOf("</", at + 2)) {
            if (source.regionMatches(true, at, endTag, 0, endTag.length())) {
                return at;
            }
        }
        return -1;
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
        boolean markup = false;
        while (at < end) {
            int next = source.indexOf('&', at + 1);
            int stop = next < 0 || next > end ? end : next;
            String raw = source.substring(at, stop);
            if (mayOpenTag(at, stop)) {
                markup = true;
                break;
            }
            String piece = raw.startsWith("&") ? unescapeEntities(raw, false) : raw;
            found.add(piece(at, raw, piece, plainStart - dropped + decoded.length(), plainStart));
            decoded.append(piece);
            at = stop;
        }
        String known = decoded.substring(Math.min(dropped, decoded.length()));
        if (markup && text.startsWith(known)) {
            pieces.addAll(found);
            pieces.add(new Piece(at, "", new int[0], plainStart + known.length(), plainStart + text.length(), true));
        } else if (known.equals(text)) {
            pieces.addAll(found);
        } else {
            // Text the HTML parser doesn't decode (<xmp>) or changed: known as a whole only.
            pieces.add(new Piece(start, "", new int[0], plainStart, plainStart + text.length(), true));
        }
    }

    /** A {@code <} that is text to an HTML parser ({@code <3}); to TagSoup only one before a space surely is. */
    private boolean mayOpenTag(int from, int to) {
        for (int at = source.indexOf('<', from); at >= 0 && at < to; at = source.indexOf('<', at + 1)) {
            if (!source.startsWith(" ", at + 1)) {
                return true;
            }
        }
        return false;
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

    private String withPieceMarkers(int[] keptPositions, @Nullable String partLabel) {
        StringBuilder out = new StringBuilder(source.length() + pieces.size() * 20);
        int next = 0;
        for (int piece = 0; piece < pieces.size(); piece++) {
            while (next < keptPositions.length && keptPositions[next] < pieces.get(piece).at()) {
                out.append(source.charAt(keptPositions[next++]));
            }
            out.append("<?").append(PIECE).append(' ').append(piece).append('>');
        }
        while (next < keptPositions.length) {
            out.append(source.charAt(keptPositions[next++]));
        }
        if (partLabel != null) {
            out.append(MoonRender.markerHtml(partLabel)); // the last piece has all its characters by now: the label is no plain text
        }
        return out.toString();
    }

    /** TagSoup's events, with plain offsets. */
    private final class Events extends DefaultHandler {

        private final Handler handler;
        private final @Nullable String partLabel;
        private final Deque<Element> open = new ArrayDeque<>();
        private @Nullable Piece piece;
        /** How many of the piece's characters have come. */
        private int read;
        /** The piece to come next. */
        private int next;
        /** Whether text that is in no piece would be unexpected: not after an uncertain start. */
        private boolean tracked = true;
        private boolean insideScript;
        /** A script's text, held back until all of it is there: TagSoup may cut it anywhere. */
        private final List<String> scriptText = new ArrayList<>();

        Events(Handler handler, @Nullable String partLabel) {
            this.handler = handler;
            this.partLabel = partLabel;
        }

        @Override
        public void processingInstruction(String target, String data) {
            passScript();
            if (!target.equals(PIECE)) {
                return;
            }
            leavePiece();
            int number = Integer.parseInt(data.strip());
            skipTo(number);
            next = number + 1;
            piece = pieces.get(number);
            tracked = !piece.uncertain();
            handler.plainOffset(piece.text().isEmpty() ? piece.plainEnd() : piece.plainStart());
            if (piece.uncertain()) {
                handler.uncertain("text the HTML parser reads differently");
                handler.misplaced(piece.plainStart());
            }
        }

        @Override
        public void endDocument() {
            passScript();
            leavePiece();
            skipTo(pieces.size());
        }

        private void leavePiece() {
            if (piece != null && !piece.text().substring(read).isBlank()) {
                handler.uncertain("text that is markup to Moon+");
                handler.misplaced(reached());
            }
            piece = null;
            read = 0;
        }

        /** The numbers before this one were read as part of something else. */
        private void skipTo(int number) {
            for (Piece skipped : pieces.subList(next, number)) {
                if (skipped.uncertain() || !skipped.text().isBlank()) {
                    handler.misplaced(skipped.plainStart());
                }
            }
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            passScript();
            String tag = localName.toLowerCase(Locale.ROOT);
            if (isScript(tag)) {
                leavePiece();
                insideScript = true;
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
            passScript();
            String tag = localName.toLowerCase(Locale.ROOT);
            if (isScript(tag)) {
                insideScript = false;
            }
            handler.endElement(tag, open.pop());
        }

        private static boolean isScript(String tag) {
            return tag.equals("script") || tag.equals("style");
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            String text = new String(ch, start, length);
            if (insideScript) {
                scriptText.add(text);
                return;
            }
            handler.characters(text, stamps(text));
            passRead();
        }

        /**
         * TagSoup misses the end of a script after a {@code <} or an unfinished end tag, and then reads everything
         * that follows as its text, the numbers of the pieces included.
         */
        private void passScript() {
            if (String.join("", scriptText).contains(PIECE)) {
                handler.unknown("a script that doesn't end for Moon+");
            }
            scriptText.forEach(text -> handler.characters(text, new int[text.length()]));
            scriptText.clear();
        }

        /** TagSoup's name for whitespace where the open element can't hold text: Moon+ ignores it. */
        @Override
        public void ignorableWhitespace(char[] ch, int start, int length) {
            passScript();
            stamps(new String(ch, start, length));
            passRead();
        }

        private int[] stamps(String text) {
            int[] stamps = new int[text.length()];
            int i = 0;
            for (; piece != null && i < stamps.length && read < piece.text().length(); i++) {
                if (piece.text().charAt(read) != text.charAt(i)) {
                    handler.uncertain("a character reference Moon+ reads differently");
                    handler.misplaced(reached());
                    read = piece.text().length();
                    tracked = false;
                    break;
                }
                stamps[i] = piece.stamps()[read++];
            }
            if (tracked && !text.substring(i).isBlank() && !text.equals(partLabel)) {
                handler.unknown("text only Moon+'s parser reads");
            }
            return stamps;
        }

        private void passRead() {
            if (piece != null) {
                handler.plainOffset(reached());
            }
        }

        private int reached() {
            return read == piece.text().length() ? piece.plainEnd()
                    : Math.max(piece.plainStart(), read == 0 ? 0 : piece.stamps()[read - 1]);
        }
    }
}
