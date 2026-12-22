package org.booklore.service.moonsync.position.epub;

import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.select.NodeTraversor;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The text Moon+ renders for one chunk of a chapter (its {@code Spanned} buffer), whose character positions are the
 * {@code .po}/{@code .an} offsets, mapped to the chunk's plain-text offsets ({@link MoonRendered}).
 *
 * <p>Moon+ cleans the chunk ({@code A.cleanHtml}: soft hyphens removed; with "trim blank space", newline runs after a
 * {@code >} and before a {@code <} removed), parses it with TagSoup and builds its text in
 * {@code HtmlToSpannedConverter}. This walks the jsoup tree ({@link MoonHtml}) in document order and replays those
 * SAX events, so every rendered character keeps the plain offset it came from. The cleaning is applied per text node
 * (equivalent where text sits between tags, which a chunk always starts and ends at).
 *
 * <p>Two rule sets:
 * <ul>
 *   <li>{@link Rules#MOON}: decompiled Moon+ 10.8 ({@code HtmlToSpannedConverter.handleStartTag},
 *       {@code handleEndTag}, {@code characters}, {@code convert}, {@code handleP}/{@code handleBr*},
 *       {@code appendHR}, {@code endHeader}, {@code startImg}, {@code endElement}/{@code dealTableContent}), checked
 *       against the device fixtures. Block elements ({@code div}, headings, lists, tables, {@code blockquote},
 *       {@code pre}, {@code dt}/{@code dd}, {@code figure}, {@code nav}, {@code hr}) add line breaks, a table cell
 *       ends with {@code "\u3000 "}, an image is one U+FFFC, a {@code style}/{@code rp} element or an
 *       {@code epub:type="footnote"} {@code aside} is dropped, blank text of fewer than five characters after a
 *       line break is dropped with trimming on, TagSoup drops whitespace inside elements that can't hold text
 *       ({@code ul}, {@code table}, …), and trailing blanks are trimmed.</li>
 *   <li>{@link Rules#READSYNC}: readsync's {@code cfi_bridge/lib/moon_render.js}, which only knew {@code <p>},
 *       {@code <br>} and {@code <pre>}; kept so the differential harness can check the shared core against
 *       readsync. Never used for real positions.</li>
 * </ul>
 *
 * <p>Not reproduced, so the text is reported exact only up to where they start ({@link MoonRendered#exactLength()}):
 * a table whose first-column cells Moon+ pads with no-break spaces to the widest one's measured width
 * ({@code dealTableContent}: depends on the screen's font metrics), print page numbers inserted for EPUB 3 page
 * breaks ({@code addEpub3PrintEditionNumbers}, a setting that is on by default), ruby annotations, an image that may
 * or may not get its own line (wider than a third of the page or not) where that changes the text, and floated images.
 * Stylesheets and images are the book's, looked up through {@link Resources}.
 */
public final class MoonRender {

    /** Which converter to reproduce. */
    public enum Rules {
        /** Moon+ 10.8, the rules real positions use. */
        MOON,
        /** readsync's {@code moon_render.js}, for the differential harness only. */
        READSYNC
    }

    /** Whether an image stands on a line of its own ({@code startImg}). */
    enum ImageLine {
        OWN,
        /** It stays in the line of text around it. */
        SHARED,
        /** It depends on the device's page width or fonts. */
        UNKNOWN
    }

    /** What the renderer needs from the book beyond the chunk's HTML. */
    interface Resources {

        /**
         * The style Moon+ resolves for an element ({@code getStyleFromAttr}).
         *
         * @param openTags    the elements Moon+ keeps on its stack, outermost first ({@code tags}, {@code classes})
         * @param openClasses their classes, null without a {@code class} attribute
         */
        MoonCssStyle style(String tag, Element element, List<String> openTags, List<@Nullable String> openClasses);

        /** Whether the image at {@code source}, in the book, stands on its own line. */
        ImageLine imageLine(String source, MoonCssStyle style);

        /** No stylesheets and no images: {@code style} attributes only. */
        Resources NONE = new Resources() {
            @Override
            public MoonCssStyle style(String tag, Element element, List<String> openTags,
                                      List<@Nullable String> openClasses) {
                return element.hasAttr("style") ? MoonCssStyle.EMPTY.with(element.attr("style")) : MoonCssStyle.EMPTY;
            }

            @Override
            public ImageLine imageLine(String source, MoonCssStyle style) {
                return ImageLine.UNKNOWN;
            }
        };
    }

    /** The markup {@code A.createSplitHtmls} appends to every chunk but the last, around its {@code [n/N]} label. */
    static String markerHtml(String label) {
        return "<br/><span align=\"right\"><font color=#6060EE>" + label + "</font></span>";
    }

    /** Put before a chunk's HTML when parsing it: a chunk is {@code <body>} content. */
    static final String BODY = "<body>";
    private static final char SOFT_HYPHEN = '\u00AD';
    private static final char IDEOGRAPHIC_SPACE = '\u3000';
    private static final char NO_BREAK_SPACE = '\u00A0';
    private static final char OBJECT_REPLACEMENT = '\uFFFC';
    /** {@code characters}: blank text shorter than this right after a line break is dropped (trimming on). */
    private static final int SHORT_BLANK_TEXT = 5;
    private static final String HR_TEXT = "\u2500\u2500\u2500\n";
    private static final String CELL_END = "\u3000 ";
    private static final String UNKNOWN_IMAGE = "an image that has its own line on a narrow enough page only";

    /** TagSoup content models without {@code M_PCDATA}: whitespace-only text inside these is ignorable. */
    private static final Set<String> NO_TEXT_CONTENT = Set.of("html", "head", "table", "tbody", "thead", "tfoot",
            "tr", "colgroup", "ul", "ol", "dl", "dir", "menu", "select", "optgroup", "frameset", "map");
    /** {@code cssUsedTag}: the elements {@code startCSS}/{@code endCSS} run for. */
    private static final Set<String> CSS_TAGS = Set.of("blockquote", "p", "div", "fieldset", "code", "span", "section",
            "h1", "h2", "h3", "h4", "h5", "h6");
    private static final Set<String> ALIGN_VALUES = Set.of("center", "right", "justify");

    private final MoonRenderMode mode;
    private final Rules rules;
    private final Resources resources;

    // The rendered text and, per character, the plain offset it was read at (stamp) and whether it is a plain one.
    private final StringBuilder out = new StringBuilder();
    private int[] stamps = new int[256];
    private boolean[] fromSource = new boolean[256];
    private int cursor;

    private int inexactAt = Integer.MAX_VALUE;
    private @Nullable String inexactReason;

    // HtmlToSpannedConverter's state.
    private boolean ignoreStart;
    private @Nullable String displayNoneTag;
    private @Nullable String mediaTag;
    private int mediaTagStart;
    private boolean preTagStart;
    private boolean liStatement;
    private int tdStart;
    private int tableStart = -1;
    private int tableLevel;
    private @Nullable TableShape tableShape;
    /** {@code tags}, {@code classes}, {@code cssStyles}: a stack Moon+ pops without looking, and never for {@code ol}. */
    private final List<String> openTags = new ArrayList<>();
    private final List<@Nullable String> openClasses = new ArrayList<>();
    private final List<@Nullable MoonCssStyle> openStyles = new ArrayList<>();
    /** {@code Hide}, {@code Alignment} and {@code FloatQuote} spans still open, and where they start. */
    private final List<OpenSpan> hides = new ArrayList<>();
    private final List<OpenSpan> alignments = new ArrayList<>();
    private final List<OpenSpan> floats = new ArrayList<>();
    /** {@code MarginQuote}, followed only with trimming off. */
    private final List<OpenSpan> boxes = new ArrayList<>();
    /** {@code floatSpanType}: after a drop cap, line breaks and blanks are dropped until the next text. */
    private boolean afterDropCap;
    /** The text ends in an image that may have a line of its own ({@link ImageLine#UNKNOWN}). */
    private boolean afterUnknownImage;
    /** {@code readsync}: inside a {@code <pre>}. */
    private int preDepth;

    private record OpenSpan(Element element, int start) {
    }

    private MoonRender(MoonRenderMode mode, Rules rules, Resources resources) {
        this.mode = mode;
        this.rules = rules;
        this.resources = resources;
    }

    /**
     * Renders a chunk.
     *
     * @param html      the chunk's HTML: the {@code <div …>} carried into it, then its slice of the chapter
     * @param partLabel the chunk's {@code [n/N]} label, or {@code null} for the last chunk (or an unsplit chapter);
     *                  its text is Moon+'s, never plain text
     */
    static MoonRendered render(String html, @Nullable String partLabel, MoonRenderMode mode, Rules rules,
                               Resources resources) {
        MoonRender render = new MoonRender(mode, rules, resources);
        return rules == Rules.MOON ? render.moon(html, partLabel) : render.readsync(html, partLabel);
    }

    public static MoonRendered render(String html, @Nullable String partLabel, MoonRenderMode mode, Rules rules) {
        return render(html, partLabel, mode, rules, Resources.NONE);
    }

    // --- Moon+ ---

    private MoonRendered moon(String html, @Nullable String partLabel) {
        // In a body, as Moon+'s chunk is: text before the first tag counts as plain text, as it does in its file.
        String source = BODY + withImpliedContainers(html);
        Document document = MoonHtml.parse(partLabel == null ? source : source + markerHtml(partLabel));
        @Nullable TextNode marker = partLabel == null ? null : markerNode(document, partLabel);
        if (partLabel != null && marker == null) {
            markInexact(0, "the [n/N] marker isn't where Moon+ puts it");
        }
        if (hasRuby(document)) {
            markInexact(0, "ruby annotations");
        }
        walkMoon(document.body(), marker);
        // convert(): trailing blanks are deleted.
        int end = out.length();
        while (end > 0 && isEmptyChar(out.charAt(end - 1))) {
            end--;
        }
        delete(end, out.length());
        return result();
    }

    /**
     * A chunk can start inside a table, list or definition list (Moon+ cuts wherever its rule says). TagSoup opens
     * the missing container for the first row, cell or item (its schema's parent chain); the HTML parser drops stray
     * table tags and keeps stray items as they are. The container's opening tag is put back where TagSoup implies
     * it, so cells, rows and items render as Moon+ renders them. It holds no text, so plain offsets don't move.
     */
    static String withImpliedContainers(String html) {
        record Insert(int at, String tag) {
        }
        List<Insert> inserts = new ArrayList<>();
        for (String[] rule : IMPLIED_CONTAINERS) {
            Matcher child = Pattern.compile("<(?:" + rule[1] + ")[\\s/>]", Pattern.CASE_INSENSITIVE).matcher(html);
            if (!child.find()) {
                continue;
            }
            Matcher container = Pattern.compile("<(?:" + rule[0] + ")[\\s/>]", Pattern.CASE_INSENSITIVE).matcher(html);
            if (!container.find() || container.start() > child.start()) {
                inserts.add(new Insert(child.start(), "<" + rule[2] + ">"));
            }
        }
        inserts.sort((a, b) -> Integer.compare(b.at(), a.at()));
        StringBuilder out = new StringBuilder(html);
        for (Insert insert : inserts) {
            out.insert(insert.at(), insert.tag());
        }
        return out.toString();
    }

    /** {container start tags, orphan child tags, container TagSoup implies}. */
    private static final String[][] IMPLIED_CONTAINERS = {
            {"table", "tr|td|th|tbody|thead|tfoot|caption|colgroup|col", "table"},
            {"ul|ol|menu|dir", "li", "ul"},
            {"dl", "dt|dd", "dl"},
    };

    /** The marker's text: the last text node, inside the marker's {@code <font>}. */
    private static @Nullable TextNode markerNode(Document document, String label) {
        TextNode[] last = {null};
        NodeTraversor.traverse((node, depth) -> {
            if (node instanceof TextNode text) {
                last[0] = text;
            }
        }, document.body());
        TextNode text = last[0];
        if (text != null && text.getWholeText().equals(label) && text.parent() instanceof Element font
                && font.normalName().equals("font")) {
            return text;
        }
        return null;
    }

    private static boolean hasRuby(Document document) {
        return !document.body().select("ruby, rb, rt").isEmpty();
    }

    private void walkMoon(Element parent, @Nullable TextNode marker) {
        for (Node child : parent.childNodes()) {
            if (child instanceof TextNode text) {
                moonText(text, ChapterText.counted(text) && text != marker);
            } else if (child instanceof DataNode data) {
                // A script's text reaches characters() too (TagSoup reads it as CDATA); a style's is ignored there.
                moonCharacters(data.getWholeData(), parentOf(data));
            } else if (child instanceof Element element) {
                String tag = tagName(element);
                startElement(tag, element);
                walkMoon(element, marker);
                endElement(tag, element);
            }
        }
    }

    /** TagSoup's element name: the local name, lower-cased. */
    private static String tagName(Element element) {
        String name = element.normalName();
        int colon = name.indexOf(':');
        return colon < 0 ? name : name.substring(colon + 1);
    }

    private void moonText(TextNode node, boolean source) {
        String data = node.getWholeText();
        if (data.isEmpty()) {
            return;
        }
        if (!source) {
            moonCharacters(data, parentOf(node));
            return;
        }
        // cleanHtml, per text node: soft hyphens go; with trimming, so do newline runs at either end.
        int n = data.length();
        int first = 0;
        int last = n;
        if (mode.trimBlankSpace()) {
            while (first < n && (data.charAt(first) == '\n' || data.charAt(first) == SOFT_HYPHEN)) {
                first++;
            }
            while (last > first && (data.charAt(last - 1) == '\n' || data.charAt(last - 1) == SOFT_HYPHEN)) {
                last--;
            }
        }
        StringBuilder kept = new StringBuilder(n);
        int[] keptStamp = new int[n];
        int base = cursor;
        for (int i = first; i < last; i++) {
            if (data.charAt(i) != SOFT_HYPHEN) {
                keptStamp[kept.length()] = base + i + 1;
                kept.append(data.charAt(i));
            }
        }
        cursor = base + n;
        characters(kept.toString(), keptStamp, parentOf(node));
    }

    private static @Nullable Element parentOf(Node node) {
        return node.parent() instanceof Element element ? element : null;
    }

    /** Text that is Moon+'s alone (a script's, the marker's): no plain offsets. */
    private void moonCharacters(String data, @Nullable Element parent) {
        int[] synthetic = new int[data.length()];
        Arrays.fill(synthetic, -1 - cursor);
        characters(data, synthetic, parent);
    }

    /**
     * {@code HtmlToSpannedConverter.characters}. {@code stamps[i] > 0} is the plain offset just after a plain
     * character; a negative one, {@code -1 - stamp}, marks Moon+'s own text.
     */
    private void characters(String data, int[] stamps, @Nullable Element parent) {
        if (data.isEmpty() || isIgnorableWhitespace(data, parent)) {
            return;
        }
        if (mediaTagStart != 0 || ignoreStart || displayNoneTag != null) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        List<Integer> sbStamps = new ArrayList<>();
        for (int i = 0; i < data.length(); i++) {
            char c = data.charAt(i);
            if (preTagStart && (c == '\n' || c == ' ')) {
                sb.append(c);
                sbStamps.add(stamps[i]);
            } else if (c == ' ' || c == '\n' || c == '\t') {
                char previous = !sb.isEmpty() ? sb.charAt(sb.length() - 1) : out.isEmpty() ? '\n' : lastChar();
                if (previous != ' ' && previous != '\n') {
                    sb.append(' ');
                    sbStamps.add(stamps[i]);
                }
            } else if (c != IDEOGRAPHIC_SPACE || !mode.indentParagraph() || !sb.isEmpty()) {
                sb.append(c);
                sbStamps.add(stamps[i]);
            }
        }
        if (sb.isEmpty()) {
            return;
        }
        boolean shortAfterBreak = mode.trimBlankSpace() && sb.length() < SHORT_BLANK_TEXT && !out.isEmpty()
                && lastChar() == '\n';
        if ((afterDropCap || shortAfterBreak) && isEmptyText(sb)) {
            return;
        }
        afterDropCap = false;
        for (int i = 0; i < sb.length(); i++) {
            int stamp = sbStamps.get(i);
            if (stamp >= 0) {
                appendSource(sb.charAt(i), stamp);
            } else {
                appendMoon(sb.charAt(i), -1 - stamp);
            }
        }
        if (tableStart != -1 && tableShape != null) {
            tableShape.text();
        }
    }

    /** TagSoup: whitespace-only text where the open element can't hold text never reaches the handler. */
    private static boolean isIgnorableWhitespace(String data, @Nullable Element parent) {
        if (parent == null || !Parser.NamespaceHtml.equals(parent.tag().namespace())
                || !NO_TEXT_CONTENT.contains(tagName(parent))) {
            return false;
        }
        for (int i = 0; i < data.length(); i++) {
            if (!Character.isWhitespace(data.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private void startElement(String tag, Element element) {
        handleStartTag(tag, element);
        if (tag.equals("table")) {
            if (tableLevel == 0) {
                tableStart = out.length();
                tableShape = new TableShape();
            }
            tableLevel++;
        }
        if (tableStart != -1 && tableShape != null) {
            tableShape.start(tag);
        }
    }

    private void endElement(String tag, Element element) {
        handleEndTag(tag, element);
        if (tableStart != -1 && tableShape != null) {
            tableShape.end(tag);
            if (tag.equals("table")) {
                if (tableLevel == 1) {
                    if (tableShape.padded()) {
                        markInexact(tableStart, "a table Moon+ pads to its font's text widths");
                    }
                    tableStart = -1;
                    tableShape = null;
                }
                tableLevel--;
            }
        }
    }

    private void handleStartTag(String tag, Element element) {
        if (ignoreStart || displayNoneTag != null) {
            return;
        }
        MoonCssStyle style = CSS_TAGS.contains(tag) ? startCss(tag, element) : null;
        if (mediaTagStart == -1 && tag.equals("source") && !element.attr("src").isEmpty() && mediaTag != null) {
            appendMoonText(String.valueOf(OBJECT_REPLACEMENT));
        }
        switch (tag) {
            case "p" -> {
                if (!(liStatement && !out.isEmpty() && lastChar() == '\n') && out.length() > tdStart) {
                    handleP(style, false);
                }
            }
            case "div" -> {
                if (!isDisplay(style, "inline")) {
                    handleP(style, true);
                }
            }
            case "span" -> {
                if (isDisplay(style, "block")) {
                    handleBrSingle();
                }
            }
            case "hr" -> appendHr();
            case "hr2" -> handleP(null, false);
            case "aside" -> {
                if ("footnote".equals(element.attr("epub:type"))) {
                    ignoreStart = true;
                } else {
                    startCss(tag, element);
                }
            }
            case "rp", "style" -> ignoreStart = true;
            case "pre" -> {
                preTagStart = true;
                handleP(null, false);
                pushOpen(tag, element, null);
            }
            case "center" -> alignments.add(new OpenSpan(element, out.length()));
            case "figure", "figcaption" -> {
                handleBrSingle();
                startCss(tag, element);
            }
            case "dl" -> {
                handleP(null, false);
                startCss(tag, element);
            }
            case "dt" -> {
                handleBrSingle();
                pushOpen(tag, element, null);
            }
            case "dd" -> handleBrSingle();
            case "table" -> handleP(null, false);
            case "td", "th" -> tdStart = out.length();
            case "ul", "ol" -> {
                if (displayNone(tag, element)) {
                    return;
                }
                handleBrSingle();
                pushOpen(tag, element, null);
            }
            case "li" -> {
                if (displayNone(tag, element)) {
                    return;
                }
                liStatement = true;
                handleBrSingle();
            }
            case "blockquote" -> handleBrSingle();
            case "img", "image" -> startImg(tag, element);
            case "audio", "video" -> {
                mediaTag = tag;
                if (!element.attr("src").isEmpty()) {
                    mediaTagStart = 1;
                    appendMoonText(String.valueOf(OBJECT_REPLACEMENT));
                } else {
                    mediaTagStart = -1;
                }
            }
            case "nav" -> {
                if (!displayNone(tag, element)) {
                    handleBr();
                    pushOpen(tag, element, null);
                }
            }
            default -> {
                if (isHeader(tag)) {
                    if (mode.trimBlankSpace() && out.length() > 1) {
                        handleBr2();
                    } else {
                        handleP(style, false);
                    }
                }
            }
        }
    }

    private void handleEndTag(String tag, Element element) {
        if (ignoreStart) {
            if (tag.equals("aside") || tag.equals("rp") || tag.equals("style")) {
                ignoreStart = false;
            }
            return;
        }
        if (displayNoneTag != null) {
            if (displayNoneTag.equals(tag)) {
                displayNoneTag = null;
            }
            return;
        }
        switch (tag) {
            case "p" -> {
                if (tdStart == 0) {
                    handleP(lastStyle(tag), false);
                }
            }
            case "div" -> {
                MoonCssStyle style = lastStyle(tag);
                if (!isDisplay(style, "inline")) {
                    handleP(style, true);
                }
            }
            case "span" -> {
                if (isDisplay(lastStyle(tag), "block")) {
                    handleBrSingle();
                }
            }
            case "br" -> handleBr();
            case "aside" -> endCss(tag, element);
            case "pre" -> {
                preTagStart = false;
                handleBrSingle();
                handleP(null, false);
                popOpen();
            }
            case "center" -> endAlignment(element);
            case "audio", "video" -> mediaTagStart = 0;
            case "figure", "figcaption", "dl" -> {
                endCss(tag, element);
                handleP(null, false);
            }
            case "dt" -> {
                handleBrSingle();
                popOpen();
            }
            case "dd", "table", "tr" -> handleBr();
            case "nav" -> {
                handleBr();
                popOpen();
            }
            case "td", "th" -> {
                tdStart = 0;
                if (!out.isEmpty() && lastChar() != '\n') {
                    appendText(CELL_END);
                }
            }
            case "ul" -> {
                handleBrSingle();
                popOpen();
            }
            case "ol" -> handleBrSingle(); // Moon+ forgets to pop it
            case "li" -> liStatement = false;
            case "a" -> endA(element);
            case "blockquote" -> handleBrSingle();
            default -> {
                if (isHeader(tag)) {
                    handleP(lastStyle(tag), false);
                    if (mode.trimBlankSpace()) {
                        handleBr2();
                    }
                }
            }
        }
        if (CSS_TAGS.contains(tag)) {
            endCss(tag, element);
            if (tag.equals("fieldset")) {
                handleBr();
            }
        }
    }

    private static boolean isHeader(String tag) {
        return tag.length() == 2 && tag.charAt(0) == 'h' && tag.charAt(1) >= '1' && tag.charAt(1) <= '6';
    }

    /** {@code startCSS}, as far as it changes the text. */
    private MoonCssStyle startCss(String tag, Element element) {
        if ((tag.equals("span") || tag.equals("div")) && element.id().startsWith("page")
                && element.attr("epub:type").toLowerCase(Locale.ROOT).contains("pagebreak")) {
            markInexact(out.length(), "an EPUB 3 page break (Moon+ inserts its print page number)");
        }
        openTags.add(tag);
        openClasses.add(attribute(element, "class"));
        MoonCssStyle style = resources.style(tag, element, openTags, openClasses);
        if (tag.equals("fieldset") && style.equals(MoonCssStyle.EMPTY)) {
            style = style.withBox();
        }
        if (ALIGN_VALUES.contains(element.attr("align"))) {
            style = style.withAlignment();
        }
        if ((mode.indentParagraph() && isHeader(tag))
                || (!tag.startsWith("h") && element.attr("epub:type").contains("title"))) {
            style = style.withBox();
            style = isHeader(tag) ? style : style.withAlignment();
        }
        openStyles.add(style);
        if (style.keepsWhiteSpace()) {
            preTagStart = true;
        }
        if (style.displays("none")) {
            hides.add(new OpenSpan(element, out.length()));
            return style;
        }
        if (!mode.trimBlankSpace() && hasParagraphProperty(style) && !tag.equals("code")
                && (!tag.equals("span") || style.displays("block"))) {
            boxes.add(new OpenSpan(element, out.length()));
        }
        if (style.aligned() && tableStart == -1 && (!tag.equals("span") || style.displays("block"))) {
            alignments.add(new OpenSpan(element, out.length()));
        }
        if (style.floated()) {
            floats.add(new OpenSpan(element, out.length()));
        }
        return style;
    }

    /** {@code endCSS}. */
    private void endCss(String tag, Element element) {
        MoonCssStyle style = lastStyle(tag);
        if (style != null && style.keepsWhiteSpace()) {
            preTagStart = false;
        }
        if (!hides.isEmpty() && hides.getLast().element() == element) {
            delete(hides.removeLast().start(), out.length());
        }
        if (!boxes.isEmpty() && boxes.getLast().element() == element
                && out.substring(Math.min(boxes.removeLast().start(), out.length())).isBlank()) {
            markInexact(out.length(), "an empty element that may have margins (Moon+ gives it a line without trimming)");
        }
        endAlignment(element);
        if (!floats.isEmpty() && floats.getLast().element() == element) {
            endFloat(floats.removeLast().start());
        }
        popOpen();
    }

    /** {@code setAlignment}: aligned text ends its line. */
    private void endAlignment(Element element) {
        if (alignments.isEmpty() || alignments.getLast().element() != element) {
            return;
        }
        int start = alignments.removeLast().start();
        int length = out.length();
        if (start >= length || (length - start == 1 && out.charAt(start) == OBJECT_REPLACEMENT)
                || isEmptyText(out.substring(start)) || lastChar() == '\n') {
            return;
        }
        handleBr2();
    }

    /**
     * {@code setFloatQuote}: one or two floated characters at a line's start become a drop cap, which loses the blanks
     * inside the floated element, and the line breaks and blank text after it. Longer text stays as it is. A floated image does the same when it
     * has a size and room beside it, so what follows it isn't certain.
     */
    private void endFloat(int start) {
        int first = start;
        int last = out.length() - 1;
        while (first <= last && isEmptyChar(out.charAt(first))) {
            first++;
        }
        while (last > first && isEmptyChar(out.charAt(last))) {
            last--;
        }
        if (first > last || out.indexOf(String.valueOf(OBJECT_REPLACEMENT), first + 1) != -1) {
            return;
        }
        if (out.charAt(first) == OBJECT_REPLACEMENT) {
            markInexact(first, "a floated image");
            return;
        }
        int second = first + 1;
        while (second < last && isEmptyChar(out.charAt(second))) {
            second++;
        }
        boolean dropCap = second >= last && (start == 0 || out.charAt(start - 1) == '\n');
        if (!dropCap) {
            return;
        }
        delete(last + 1, out.length());
        if (last > first) {
            delete(first + 1, last);
        }
        delete(start, first);
        afterDropCap = true;
    }

    private void pushOpen(String tag, Element element, @Nullable MoonCssStyle style) {
        openTags.add(tag);
        openClasses.add(attribute(element, "class"));
        openStyles.add(style);
    }

    /** {@code removeTagCache}: whatever is last, which after an {@code ol} isn't the element that ends. */
    private void popOpen() {
        if (!openTags.isEmpty()) {
            openTags.removeLast();
            openClasses.removeLast();
            openStyles.removeLast();
        }
    }

    /** {@code getLastCssStyle}: the style of the innermost open CSS element with this name. */
    private @Nullable MoonCssStyle lastStyle(String tag) {
        for (int i = openTags.size() - 1; i >= 0; i--) {
            if (openTags.get(i).equals(tag)) {
                return openStyles.get(i);
            }
        }
        return null;
    }

    private static boolean isDisplay(@Nullable MoonCssStyle style, String display) {
        return style != null && style.displays(display);
    }

    /** {@code displayNone(style, attributes, tag)}: a hidden list or nav is skipped up to its end tag. */
    private boolean displayNone(String tag, Element element) {
        if (resources.style(tag, element, openTags, openClasses).displays("none")
                || "hidden".equalsIgnoreCase(element.attr("hidden"))) {
            displayNoneTag = tag;
            return true;
        }
        return false;
    }

    /**
     * {@code startImg}: an image with a source ({@code src}; for an SVG {@code <image>}, {@code xlink:href},
     * {@code href} or {@code l:href}) is one U+FFFC, on a line of its own when it is wide enough.
     */
    private void startImg(String tag, Element element) {
        String source = imageSource(tag, element);
        if (source == null) {
            return;
        }
        MoonCssStyle style = resources.style(tag, element, openTags, openClasses);
        if (style.displays("none")) {
            return;
        }
        String align = element.attr("align");
        ImageLine line = element.attr("alt").equals("nobreak") ? ImageLine.SHARED : resources.imageLine(source, style);
        if (line == ImageLine.OWN) {
            handleBrSingle();
        } else if (line == ImageLine.UNKNOWN && (out.isEmpty() || lastChar() != '\n')) {
            markInexact(Math.max(0, out.length() - 1), UNKNOWN_IMAGE);
        }
        appendMoonText(String.valueOf(OBJECT_REPLACEMENT));
        if (style.floated() || align.equals("left") || align.equals("right")) {
            markInexact(out.length() - 1, "a floated image");
        }
        if (line == ImageLine.OWN) {
            handleBr2();
        }
        afterUnknownImage = line == ImageLine.UNKNOWN;
    }

    private static @Nullable String imageSource(String tag, Element element) {
        for (String name : tag.equals("img") ? List.of("src") : List.of("xlink:href", "href", "l:href")) {
            if (element.hasAttr(name)) {
                String source = element.attr(name);
                return name.equals("l:href") && source.startsWith("#") ? source.substring(1) : source;
            }
        }
        return null;
    }

    /** {@code endA}: an empty link without {@code href} whose id starts with "page" gets a print page number. */
    private void endA(Element element) {
        if (!element.hasAttr("href") && element.id().startsWith("page") && element.text().isEmpty()) {
            markInexact(out.length(), "an EPUB 3 page break (Moon+ inserts its print page number)");
        }
    }

    private void appendHr() {
        appendText(out.isEmpty() || lastChar() != '\n' ? "\n" + HR_TEXT : HR_TEXT);
    }

    /** {@code appendText}. */
    private void appendText(String text) {
        String value = text;
        if (value.startsWith("\n") && !out.isEmpty() && lastChar() == '\n') {
            value = value.substring(1);
            if (value.isEmpty()) {
                return;
            }
        }
        if (!out.isEmpty()) {
            if (value.equals("\n")) {
                handleBr();
            } else {
                appendMoonText(value);
            }
        } else if (value.length() > 1) {
            appendMoonText(value);
        }
    }

    // --- readsync ---

    private MoonRendered readsync(String html, @Nullable String partLabel) {
        walkReadsync(MoonHtml.parse(html).body());
        if (partLabel != null) {
            handleBr();
            appendMoonText(partLabel);
        }
        return result();
    }

    private void walkReadsync(Element parent) {
        for (Node child : parent.childNodes()) {
            if (child instanceof TextNode text) {
                readsyncText(text.getWholeText());
            } else if (child instanceof Element element) {
                if (ChapterText.isScriptOrStyle(element)) {
                    continue;
                }
                boolean html = Parser.NamespaceHtml.equals(element.tag().namespace());
                boolean pre = html && element.normalName().equals("pre");
                boolean paragraph = html && element.normalName().equals("p");
                boolean br = html && element.normalName().equals("br");
                if (paragraph) {
                    handleP(null, false);
                }
                if (pre) {
                    preDepth++;
                }
                walkReadsync(element);
                if (pre) {
                    preDepth--;
                }
                if (br) {
                    handleBr();
                }
                if (paragraph) {
                    handleP(null, false);
                }
            }
        }
    }

    /** {@code processTextNode}. */
    private void readsyncText(String data) {
        int n = data.length();
        boolean[] softHyphen = new boolean[n];
        int remaining = 0;
        for (int i = 0; i < n; i++) {
            softHyphen[i] = data.charAt(i) == SOFT_HYPHEN;
            if (!softHyphen[i]) {
                remaining++;
            }
        }
        int leading = 0;
        int trailing = 0;
        if (mode.trimBlankSpace() && preDepth == 0) {
            for (int i = 0; i < n && leading < remaining; i++) {
                if (softHyphen[i]) {
                    continue;
                }
                if (data.charAt(i) != '\n') {
                    break;
                }
                leading++;
            }
            for (int i = n - 1; i >= 0 && trailing < remaining - leading; i--) {
                if (softHyphen[i]) {
                    continue;
                }
                if (data.charAt(i) != '\n') {
                    break;
                }
                trailing++;
            }
        }
        int rank = -1;
        int appended = 0;
        for (int i = 0; i < n; i++) {
            cursor++;
            if (softHyphen[i]) {
                continue;
            }
            rank++;
            if (rank < leading || rank >= remaining - trailing) {
                continue;
            }
            char c = data.charAt(i);
            if (preDepth > 0 && (c == '\n' || c == ' ')) {
                appendSource(c, cursor);
                appended++;
            } else if (c == ' ' || c == '\n' || c == '\t') {
                char previous = out.isEmpty() ? '\n' : lastChar();
                if (previous != ' ' && previous != '\n') {
                    appendSource(' ', cursor);
                    appended++;
                }
            } else if (!(c == IDEOGRAPHIC_SPACE && mode.indentParagraph() && appended == 0)) {
                appendSource(c, cursor);
                appended++;
            }
        }
    }

    // --- shared: HtmlToSpannedConverter's line breaks ---

    private void handleP(@Nullable MoonCssStyle style, boolean block) {
        // An image with its own line has broken it already: a paragraph's breaks end up the same either way.
        afterUnknownImage = false;
        int length = out.length();
        if (length == 0 || (length >= 2 && lastChar() == '\n' && out.charAt(length - 2) == '\n')) {
            return;
        }
        if (lastChar() != '\n') {
            handleBr();
        }
        if (block) {
            return;
        }
        if (!mode.trimBlankSpace() && hasParagraphProperty(style)) {
            // 10.8 adds no blank line here; the Moon+ of the only highlights recorded without trimming (2016) did.
            markInexact(out.length(), "a paragraph with margins (without trimming, Moon+'s versions differ)");
        }
        handleBr();
    }

    /** {@code CSS.hasParagraphProperty}: an indent counts only when Moon+ doesn't indent paragraphs itself. */
    private boolean hasParagraphProperty(@Nullable MoonCssStyle style) {
        return style != null && (style.boxed() || (style.indented() && !mode.indentParagraph()));
    }

    private void handleBr() {
        if (mode.trimBlankSpace()) {
            handleBrSingle();
        } else {
            checkUnknownImage();
            handleBr2();
        }
    }

    private void handleBrSingle() {
        if (out.isEmpty() || lastChar() != '\n') {
            handleBr2();
        }
    }

    private void handleBr2() {
        if (!afterDropCap) {
            appendMoon('\n', cursor);
        }
    }

    /** What follows such an image in its line may be one character further on: only the image is exact. */
    private void checkUnknownImage() {
        if (afterUnknownImage) {
            markInexact(out.length() - 1, UNKNOWN_IMAGE);
        }
    }

    // --- the buffer ---

    private char lastChar() {
        return out.charAt(out.length() - 1);
    }

    private void appendMoonText(String text) {
        for (int i = 0; i < text.length(); i++) {
            appendMoon(text.charAt(i), cursor);
        }
    }

    private void appendSource(char c, int stamp) {
        append(c, stamp, true);
    }

    private void appendMoon(char c, int stamp) {
        append(c, stamp, false);
    }

    private void append(char c, int stamp, boolean source) {
        if (c != '\n') {
            checkUnknownImage();
        }
        afterUnknownImage = false;
        int at = out.length();
        if (at == stamps.length) {
            stamps = Arrays.copyOf(stamps, at * 2);
            fromSource = Arrays.copyOf(fromSource, at * 2);
        }
        stamps[at] = stamp;
        fromSource[at] = source;
        out.append(c);
    }

    private void delete(int from, int to) {
        if (from >= to) {
            return;
        }
        int length = out.length();
        System.arraycopy(stamps, to, stamps, from, length - to);
        System.arraycopy(fromSource, to, fromSource, from, length - to);
        out.delete(from, to);
    }

    private void markInexact(int at, String reason) {
        if (at < inexactAt) {
            inexactAt = at;
            inexactReason = reason;
        }
    }

    private MoonRendered result() {
        String text = out.toString();
        int exact = Math.min(inexactAt, text.length());
        Optional<String> reason = Optional.ofNullable(inexactReason);
        if (rules == Rules.MOON) {
            // A plain character read as the s-th has stamp s; one Moon+ inserted after c plain characters, stamp c.
            int[] keys = new int[text.length()];
            for (int i = 0; i < keys.length; i++) {
                keys[i] = fromSource[i] ? 2 * (stamps[i] - 1) : 2 * stamps[i] - 1;
            }
            return MoonRendered.withKeys(text, cursor, keys, exact, reason);
        }
        // table[s]: a plain character read as the s-th counts from s on; one Moon+ added after it, from s + 1 on.
        int[] table = new int[cursor + 2];
        for (int i = 0; i < out.length(); i++) {
            table[fromSource[i] ? stamps[i] : stamps[i] + 1]++;
        }
        for (int s = 1; s < table.length; s++) {
            table[s] += table[s - 1];
        }
        return MoonRendered.withTable(text, Arrays.copyOf(table, cursor + 1), exact, reason);
    }

    // --- helpers ---

    /** {@code A.isEmptyChar}: space, no-break space, ideographic space or newline. */
    static boolean isEmptyChar(char c) {
        return c == ' ' || c == NO_BREAK_SPACE || c == IDEOGRAPHIC_SPACE || c == '\n';
    }

    private static boolean isEmptyText(CharSequence text) {
        for (int i = 0; i < text.length(); i++) {
            if (!isEmptyChar(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /** {@code getValue}: an attribute in lower case and trimmed, null when it isn't there. */
    static @Nullable String attribute(Element element, String name) {
        return element.hasAttr(name) ? element.attr(name).toLowerCase(Locale.ROOT).trim() : null;
    }

    /**
     * {@code dealTableContent}'s test for padding: at least two rows with text in their first cell, and the last row
     * at least two cells wide. Moon+ then pads those first cells with no-break spaces to the widest one's measured
     * width (when more than one is wider than a quarter of it), which depends on the screen's font.
     */
    private static final class TableShape {

        private boolean inFirstCell;
        private boolean newEntry;
        private boolean rowStarted;
        private int entries;
        private int cellsInRow = 1;

        void start(String tag) {
            event(tag, true);
        }

        void end(String tag) {
            event(tag, false);
        }

        private void event(String tag, boolean start) {
            if (tag.equals("tr")) {
                if (start) {
                    cellsInRow = 0;
                }
                inFirstCell = false;
                rowStarted = true;
            } else if (tag.equals("td")) {
                if (start) {
                    cellsInRow++;
                }
                newEntry = rowStarted;
                inFirstCell = rowStarted;
                rowStarted = false;
            }
        }

        void text() {
            if (inFirstCell && newEntry) {
                entries++;
                newEntry = false;
            }
        }

        boolean padded() {
            return entries > 1 && cellsInRow > 1;
        }
    }
}
