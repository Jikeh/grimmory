package org.booklore.service.moonsync.position.epub;

import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntUnaryOperator;
import java.util.stream.IntStream;

/**
 * The text Moon+ renders for one chunk of a chapter (its {@code Spanned} buffer), whose character positions are the
 * {@code .po}/{@code .an} offsets, mapped to the chunk's plain-text offsets ({@link MoonRendered}).
 *
 * <p>Moon+ cleans the chunk ({@code A.cleanHtml}: soft hyphens removed; with "trim blank space", newline runs after a
 * {@code >} and before a {@code <} removed; {@code A.deleteEndBreak}: line breaks and blanks at its start and end removed),
 * parses it with TagSoup and builds its text in {@code HtmlToSpannedConverter}. This receives the same
 * events from the same parser ({@link MoonChunkParser}), with the plain offset of every character.
 *
 * <p>Two rule sets:
 * <ul>
 *   <li>{@link Rules#MOON}: decompiled Moon+ 10.8 and 11.0 ({@code HtmlToSpannedConverter.handleStartTag},
 *       {@code handleEndTag}, {@code characters}, {@code convert}, {@code handleP}/{@code handleBr*},
 *       {@code appendHR}, {@code endHeader}, {@code startImg}, {@code endElement}/{@code dealTableContent}), checked
 *       against the device fixtures. Block elements ({@code div}, headings, lists, tables, {@code blockquote},
 *       {@code pre}, {@code dt}/{@code dd}, {@code figure}, {@code nav}, {@code hr}) add line breaks, a table cell
 *       ends with {@code "\u3000 "}, an image is one U+FFFC, a {@code style}/{@code rp} element or an
 *       {@code epub:type="footnote"} {@code aside} is dropped, a piece of blank text shorter than five characters
 *       after a line break is dropped with trimming on, and trailing blanks are trimmed.</li>
 *   <li>{@link Rules#READSYNC}: readsync's {@code cfi_bridge/lib/moon_render.js}, which only knew {@code <p>},
 *       {@code <br>} and {@code <pre>}; kept so the differential harness can compare that much with
 *       readsync. Never used for real positions.</li>
 * </ul>
 *
 * <p>Not reproduced, so the text is reported exact only up to where they start ({@link MoonRendered#exactLength()}):
 * a table whose first-column cells Moon+ pads with no-break spaces to the widest one's measured width
 * ({@code dealTableContent}: depends on the screen's font metrics), ruby annotations (these make the
 * whole chunk uncertain), an image that may
 * or may not get its own line (wider than a third of the page or not) where that changes the text, floated images,
 * the label Moon+ puts after an image on the web, and, without trimming, paragraphs and empty elements with a margin,
 * padding, border, background or (with "indent paragraph" off) an indent.
 * The numbers of the printed book's pages are in the text ({@code addEpub3PrintEditionNumbers}), but not certain either: a
 * setting, on by default, can turn them off.
 * The same goes for markup that TagSoup and the HTML parser behind the plain offsets read differently, for text only
 * TagSoup reads (a CDATA section's), and for text in a table outside its cells: an HTML parser puts it in front of the
 * table, so nothing is certain from the table's first text on.
 * The one line break Moon+ may leave at the very end of a chunk (after a drop cap, a border or a background) is not
 * in the text either; nothing comes after it.
 * Stylesheets and images are the book's, looked up through {@link Resources}.
 */
public final class MoonRender {

    /** Which converter to reproduce. */
    enum Rules {
        /** Moon+'s own, the rules real positions use: 11.0's where it differs from 10.8. */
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
         * The style Moon+ resolves for an element ({@code getStyleFromAttr}): null when the chapter has no
         * stylesheet rules and the element no {@code style}.
         *
         * @param openTags    the elements Moon+ keeps on its stack, outermost first ({@code tags}, {@code classes})
         * @param openClasses their classes, null without a {@code class} attribute
         */
        @Nullable MoonCssStyle style(String tag, Element element, List<String> openTags,
                                     List<@Nullable String> openClasses);

        /** Whether an image in the book stands on its own line. */
        ImageLine imageLine(Image image);

        /** Whether the chapter is one image, with one character of text at most: nothing in it gets a line of its own. */
        default boolean imageOnlyChapter() {
            return false;
        }

        /** What Moon+ calls a page of the printed book ({@code Epub.getPageListTitle}). */
        default String printPageName(int number) {
            return "Page " + number;
        }

        /** No stylesheets and no images: {@code style} attributes only. */
        Resources NONE = new Resources() {
            @Override
            public @Nullable MoonCssStyle style(String tag, Element element, List<String> openTags,
                                                List<@Nullable String> openClasses) {
                return element.hasAttr("style") ? MoonCssStyle.EMPTY.with(element.attr("style")) : null;
            }

            @Override
            public ImageLine imageLine(Image image) {
                return image.style().displays("block") ? ImageLine.OWN : ImageLine.UNKNOWN;
            }
        };
    }

    /**
     * An image as {@code startImg} sees it.
     *
     * @param parent     the style of the innermost element on Moon+'s stack, empty when it has none
     * @param unbroken   {@code alt="nobreak"}: in its line whatever its width
     * @param lineHeight Moon+ may scale it to the height of the line: a footnote's image
     */
    record Image(String source, MoonCssStyle style, MoonCssStyle parent, boolean unbroken, boolean lineHeight) {

        /** The parent's {@code width} in percent, which Moon+ takes for an image as wide as its parent. */
        @Nullable String parentWidth() {
            String width = parent.width();
            return "100%".equals(style.width()) && width != null && width.contains("%") && !width.contains("100")
                    ? width : null;
        }
    }

    /** The markup {@code A.createSplitHtmls} appends to every chunk but the last, around its {@code [n/N]} label. */
    static String markerHtml(String label) {
        return "<br/><span align=\"right\"><font color=#6060EE>" + label + "</font></span>";
    }

    private static final char SOFT_HYPHEN = '\u00AD';
    private static final char IDEOGRAPHIC_SPACE = '\u3000';
    private static final char NO_BREAK_SPACE = '\u00A0';
    static final char OBJECT_REPLACEMENT = '\uFFFC';
    /** The place of a picture that Moon+ hides. */
    private static final int GONE = -1;
    /** {@code characters}: blank text shorter than this right after a line break is dropped (trimming on). */
    private static final int SHORT_BLANK_TEXT = 5;
    /** Moon+ draws an {@code <hr>} with it. */
    static final char HR_CHARACTER = '\u2500';
    private static final String HR_TEXT = String.valueOf(HR_CHARACTER).repeat(3) + "\n";
    private static final String CELL_END = "\u3000 ";
    private static final String PAGE_BREAK = "a print page number (Moon+ shows them unless that is turned off)";
    private static final String UNKNOWN_IMAGE = "an image that has its own line on a narrow enough page only";
    private static final String FLOATED_IMAGE = "a floated image";

    /** {@code cssUsedTag}: {@code startCSS}/{@code endCSS} run for these, and for a few that have a case of their own. */
    private static final Set<String> CSS_TAGS = Set.of("blockquote", "p", "div", "fieldset", "code", "span", "section",
            "h1", "h2", "h3", "h4", "h5", "h6");
    private static final Set<String> RUBY_TAGS = Set.of("ruby", "rb", "rt");
    private static final Set<String> ALIGN_VALUES = Set.of("center", "right", "justify");
    private static final Set<String> FLOAT_VALUES = Set.of("left", "right");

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
    /** Where the character of each {@code <img>} and {@code <image>} is, in their order, or {@link #GONE}. */
    private final List<Integer> pictures = new ArrayList<>();
    /** Where those of players are, which are the same character. */
    private final List<Integer> players = new ArrayList<>();
    /** From where on the plain offsets aren't certain either: the two parsers read different text. */
    private int misreadAt = Integer.MAX_VALUE;
    /** The first plain offset whose character isn't where the plain text has it. */
    private int misplacedFrom = Integer.MAX_VALUE;

    // HtmlToSpannedConverter's state.
    private boolean ignoreStart;
    private @Nullable String displayNoneTag;
    /** 0 outside an audio or video, 1 in one with a {@code src}, -1 in one without: each {@code <source>} in it is drawn. */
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
    private final List<OpenStyle> openStyles = new ArrayList<>();
    /** The marks in the buffer, oldest first. */
    private final List<Mark> marks = new ArrayList<>();
    /** {@code hideTag}, {@code marginTag}, {@code alignTag}, {@code floatTag}: the styles that still have to end theirs. */
    private final Map<MarkKind, List<OpenStyle>> markingStyles = new EnumMap<>(MarkKind.class);
    private final List<DropCap> dropCaps = new ArrayList<>();
    /** {@code deletedFloatContent}: what the last drop cap was made of. */
    private Characters dropCapContent = Characters.NONE;
    /** {@code floatSpanType}: after a drop cap, line breaks and blanks are dropped until the next text. */
    private boolean afterDropCap;
    /** The text ends in an image that may have a line of its own ({@link ImageLine#UNKNOWN}). */
    private boolean afterUnknownImage;
    /** Where such images are in the text. */
    private final Set<Integer> unknownImages = new HashSet<>();
    /**
     * {@code savedImgStartPos}: where such an image is (or the one of an image-only chapter), as long as no line break
     * followed. Moon+ may delete everything from there and draw the image again when text comes, even when the image was
     * in a hidden element. -1 for none.
     */
    private int redrawnFrom = -1;
    /** {@code readsync}: inside a {@code <pre>}. */
    private int preDepth;

    /**
     * An element on Moon+'s stack. Moon+ looks an ending element up by its name and compares style objects, so after
     * an {@code ol} it may end another element's spans, or none: what counts is which object it is, not its value.
     */
    private static final class OpenStyle {

        private final @Nullable MoonCssStyle style;

        OpenStyle(@Nullable MoonCssStyle style) {
            this.style = style;
        }
    }

    private enum MarkKind {
        /** {@code Hide}. */
        HIDDEN,
        /** {@code MarginQuote}, followed only with trimming off. */
        BOX,
        /** {@code Alignment}. */
        ALIGNMENT,
        /** {@code FloatQuote}. */
        FLOAT,
        /** {@code MyBullet}. */
        BULLET,
        /** {@code Href}. */
        LINK,
        /** {@code Header}. */
        HEADING
    }

    /**
     * Where an element started ({@code start}: an empty span in the buffer). Moon+ ends the last one of a kind, whichever
     * element it is from, so what counts is which object it is.
     */
    private static final class Mark {

        private final MarkKind kind;
        private final @Nullable Element element;
        private final boolean aligned;
        private int start;

        /**
         * @param element a link's
         * @param aligned whether a list item is
         */
        Mark(MarkKind kind, int start, @Nullable Element element, boolean aligned) {
            this.kind = kind;
            this.start = start;
            this.element = element;
            this.aligned = aligned;
        }
    }

    /** {@code MyFloatSpan}: one or two characters set beside the lines that follow. */
    private record DropCap(int start, int end) {
    }

    /** A copy of a part of the buffer, with the marks in it and where they are from its start. */
    private record Characters(String text, int[] stamps, boolean[] fromSource, Map<Mark, Integer> marks,
                              List<DropCap> dropCaps) {

        static final Characters NONE = new Characters("", new int[0], new boolean[0], Map.of(), List.of());
    }

    private MoonRender(MoonRenderMode mode, Rules rules, Resources resources) {
        this.mode = mode;
        this.rules = rules;
        this.resources = resources;
    }

    /**
     * Renders HTML that has no {@code <div …>} carried into it.
     *
     * @param html      the chunk's HTML
     * @param partLabel the chunk's {@code [n/N]} label, or {@code null} when it has none ({@link MoonSplit.Chunk});
     *                  its text is Moon+'s, never plain text
     */
    static MoonRendered render(String html, @Nullable String partLabel, MoonRenderMode mode, Rules rules,
                               Resources resources) {
        return rules == Rules.MOON
                ? render(new MoonSplit.Chunk(0, html.length(), "", partLabel, html), mode, resources)
                : new MoonRender(mode, rules, resources).readsync(html, partLabel);
    }

    /** Renders one of Moon+'s chunks by its rules. */
    static MoonRendered render(MoonSplit.Chunk chunk, MoonRenderMode mode, Resources resources) {
        return new MoonRender(mode, Rules.MOON, resources).moon(chunk);
    }

    /** The text by readsync's rules, for the differential harness. */
    public static MoonRendered renderAsReadsync(String html, @Nullable String partLabel, MoonRenderMode mode) {
        return render(html, partLabel, mode, Rules.READSYNC, Resources.NONE);
    }

    // --- Moon+ ---

    private MoonRendered moon(MoonSplit.Chunk chunk) {
        int plainLength = MoonChunkParser.parse(chunk, mode,
                new MoonChunkParser.Handler() {
                    @Override
                    public void startElement(String tag, Element element) {
                        MoonRender.this.startElement(tag, element);
                    }

                    @Override
                    public void endElement(String tag) {
                        MoonRender.this.endElement(tag);
                    }

                    @Override
                    public void characters(String text, int[] stamps) {
                        MoonRender.this.characters(text, stamps);
                    }

                    @Override
                    public void plainOffset(int offset) {
                        cursor = offset;
                    }

                    @Override
                    public void uncertain(String reason) {
                        markMisread(out.length(), reason);
                    }

                    @Override
                    public void unknown(String reason) {
                        markMisread(endWithoutBlanks(), reason);
                    }

                    @Override
                    public void misplaced(int offset) {
                        misplacedFrom = Math.min(misplacedFrom, offset);
                    }
                });
        delete(endWithoutBlanks(), out.length()); // convert()
        cursor = plainLength;
        return result();
    }

    /** Where the text ends when Moon+ has deleted its trailing blanks. */
    private int endWithoutBlanks() {
        int end = out.length();
        while (end > 0 && isEmptyChar(out.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    /** {@code HtmlToSpannedConverter.characters}; {@code stamps} as {@link MoonChunkParser.Handler#characters}. */
    private void characters(String data, int[] stamps) {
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
        if (redrawnFrom != -1) {
            if (!isEmptyText(sb) || !redrawingChangesNothing()) {
                markInexact(Math.min(redrawnFrom, out.length()), UNKNOWN_IMAGE);
            }
            redrawnFrom = -1;
        }
        checkUnknownImage(); // a line break that is text comes on top of the image's own
        for (int i = 0; i < sb.length(); i++) {
            int stamp = sbStamps.get(i);
            if (stamp == MoonChunkParser.NO_PLAIN_TEXT) {
                appendMoon(sb.charAt(i), cursor);
            } else {
                appendSource(sb.charAt(i), stamp);
            }
        }
        if (tableStart != -1 && tableShape != null) {
            tableShape.text();
        }
    }

    private void startElement(String tag, Element element) {
        if (RUBY_TAGS.contains(tag)) {
            markInexact(0, "ruby annotations");
        }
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

    private void endElement(String tag) {
        handleEndTag(tag);
        if (tableStart != -1 && tableShape != null) {
            tableShape.end(tag);
            if (tag.equals("table")) {
                if (tableLevel == 1) {
                    if (tableShape.padded()) {
                        markInexact(tableStart, "a table Moon+ pads to its font's text widths");
                        markUncertainDropCap();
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
            if (ChapterCfi.PICTURES.contains(tag)) {
                pictures.add(GONE);
            }
            return;
        }
        MoonCssStyle style = CSS_TAGS.contains(tag) ? startCss(tag, element) : null;
        if (mediaTagStart == -1 && tag.equals("source") && !element.attr("src").isEmpty()) {
            appendMedia(element);
        }
        switch (tag) {
            case "a" -> marks.add(new Mark(MarkKind.LINK, out.length(), element, false));
            case "p" -> {
                if (liStatement && !mode.trimBlankSpace()) {
                    checkUnknownImage(); // in a list, a paragraph right after the image's own line adds no break
                }
                if (!mode.trimBlankSpace() && startsAfterUnknownImage(tdStart)) {
                    // When the breaks since the cell's start are the image's own, this is the cell's first paragraph.
                    markInexact(out.length(), UNKNOWN_IMAGE);
                }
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
                pushOpen(tag, element);
            }
            case "center" -> mark(MarkKind.ALIGNMENT);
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
                pushOpen(tag, element);
            }
            case "dd" -> handleBrSingle();
            case "table" -> handleP(null, false);
            case "td", "th" -> tdStart = out.length();
            case "ul", "ol" -> {
                if (displayNone(tag, element)) {
                    return;
                }
                handleBrSingle();
                pushOpen(tag, element);
            }
            case "li" -> {
                if (displayNone(tag, element)) {
                    return;
                }
                liStatement = true;
                handleBrSingle();
                marks.add(new Mark(MarkKind.BULLET, out.length(), null,
                        isAligned(resources.style(tag, element, openTags, openClasses))));
            }
            case "blockquote" -> handleBrSingle();
            case "img", "image" -> startImg(tag, element);
            case "audio", "video" -> {
                if (!element.attr("src").isEmpty()) {
                    mediaTagStart = 1;
                    appendMedia(element);
                } else {
                    mediaTagStart = -1;
                }
            }
            case "nav" -> {
                if (!displayNone(tag, element)) {
                    handleBr();
                    pushOpen(tag, element);
                }
            }
            default -> {
                if (isHeader(tag)) {
                    if (mode.trimBlankSpace() && out.length() > 1) {
                        checkUnknownImage();
                        handleBr2();
                    } else {
                        handleP(style, false);
                    }
                    mark(MarkKind.HEADING);
                }
            }
        }
    }

    private void handleEndTag(String tag) {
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
            case "aside" -> endCss(tag);
            case "pre" -> {
                preTagStart = false;
                handleBrSingle();
                handleP(null, false);
                popOpen();
            }
            case "center" -> endAlignment();
            case "audio", "video" -> mediaTagStart = 0;
            case "figure", "figcaption", "dl" -> {
                endCss(tag);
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
                    appendMoonText(CELL_END);
                }
            }
            case "ul" -> {
                handleBrSingle();
                popOpen();
            }
            case "ol" -> handleBrSingle(); // Moon+ forgets to pop it
            case "li" -> {
                liStatement = false;
                endBullet();
            }
            case "a" -> endA();
            case "blockquote" -> handleBrSingle();
            default -> {
                if (isHeader(tag)) {
                    handleP(lastStyle(tag), false);
                    if (removeLastMark(MarkKind.HEADING) != null && mode.trimBlankSpace()) {
                        handleBr2();
                    }
                }
            }
        }
        if (CSS_TAGS.contains(tag)) {
            endCss(tag);
            if (tag.equals("fieldset")) {
                handleBr();
            }
        }
    }

    private static boolean isHeader(String tag) {
        return tag.length() == 2 && tag.charAt(0) == 'h' && tag.charAt(1) >= '1' && tag.charAt(1) <= '6';
    }

    /** {@code startCSS}, as far as it changes the text. */
    private @Nullable MoonCssStyle startCss(String tag, Element element) {
        if ((tag.equals("span") || tag.equals("div")) && element.id().startsWith("page")
                && element.attr("epub:type").toLowerCase(Locale.ROOT).contains("pagebreak")) {
            appendPrintPageNumber(element.id());
        }
        openTags.add(tag);
        openClasses.add(attribute(element, "class"));
        MoonCssStyle style = resources.style(tag, element, openTags, openClasses);
        if (style == null && tag.equals("fieldset")) {
            style = MoonCssStyle.EMPTY.withBox();
        }
        if (ALIGN_VALUES.contains(element.attr("align"))) {
            style = orEmpty(style).withAlignment();
        }
        if (mode.indentParagraph() && isHeader(tag)) {
            style = orEmpty(style).withBox();
        }
        String type = element.attr("epub:type");
        boolean title = !tag.startsWith("h") && type.contains("title") && !type.contains("titlepage");
        boolean unstyledTitle = title && style == null;
        if (title) {
            style = orEmpty(style).withBox().withAlignment();
        }
        OpenStyle open = new OpenStyle(style);
        // The style Moon+ makes for a title that has none isn't on its stack, so nothing ever closes its spans.
        openStyles.add(unstyledTitle ? new OpenStyle(null) : open);
        if (style == null) {
            return null;
        }
        if (style.keepsWhiteSpace()) {
            preTagStart = true;
        }
        if (style.displays("none")) {
            mark(MarkKind.HIDDEN, open);
            return style;
        }
        if (!mode.trimBlankSpace() && hasParagraphProperty(style) && !tag.equals("code")
                && (!tag.equals("span") || style.displays("block"))) {
            mark(MarkKind.BOX, open);
        }
        if (style.aligned() && tableStart == -1 && (!tag.equals("span") || style.displays("block"))) {
            mark(MarkKind.ALIGNMENT, open);
        }
        if (style.floated()) {
            mark(MarkKind.FLOAT, open);
        }
        return style;
    }

    /** {@code endCSS}. */
    private void endCss(String tag) {
        OpenStyle open = lastOpen(tag);
        if (open != null && open.style != null && open.style.keepsWhiteSpace()) {
            preTagStart = false;
        }
        Mark hidden = endsLast(MarkKind.HIDDEN, open) ? removeLastMark(MarkKind.HIDDEN) : null;
        if (hidden != null) {
            delete(hidden.start, out.length());
        }
        Mark box = endsLast(MarkKind.BOX, open) ? removeLastMark(MarkKind.BOX) : null;
        if (box != null && out.substring(box.start).isBlank()) {
            markInexact(out.length(), "an empty element that may have margins (Moon+ gives it a line without trimming)");
        }
        if (endsLast(MarkKind.ALIGNMENT, open)) {
            endAlignment();
        }
        Mark floated = endsLast(MarkKind.FLOAT, open) ? removeLastMark(MarkKind.FLOAT) : null;
        if (floated != null) {
            endFloat(floated.start);
        }
        popOpen();
    }

    private void mark(MarkKind kind) {
        marks.add(new Mark(kind, out.length(), null, false));
    }

    private void mark(MarkKind kind, OpenStyle style) {
        mark(kind);
        markingStyles.computeIfAbsent(kind, k -> new ArrayList<>()).add(style);
    }

    /** Whether the style is the last that made such a mark: it then ends one, not necessarily its own. */
    private boolean endsLast(MarkKind kind, @Nullable OpenStyle style) {
        List<OpenStyle> styles = markingStyles.getOrDefault(kind, List.of());
        if (style == null || styles.isEmpty() || styles.getLast() != style) {
            return false;
        }
        styles.removeLast();
        return true;
    }

    /** {@code getLast}. */
    private @Nullable Mark lastMark(MarkKind kind) {
        for (Mark mark : marks.reversed()) {
            if (mark.kind == kind) {
                return mark;
            }
        }
        return null;
    }

    private @Nullable Mark removeLastMark(MarkKind kind) {
        Mark last = lastMark(kind);
        marks.remove(last);
        return last;
    }

    private void endAlignment() {
        Mark alignment = removeLastMark(MarkKind.ALIGNMENT);
        if (alignment != null && alignment.start < out.length()) {
            align(alignment.start);
        }
    }

    /** An aligned {@code li} is an aligned text too, in a table as well. */
    private void endBullet() {
        Mark bullet = removeLastMark(MarkKind.BULLET);
        if (bullet != null && bullet.aligned) {
            align(afterBreaks(bullet.start));
        }
    }

    /** {@code setAlignment}: aligned text ends its line, with an image that opens the line counted as text. */
    private void align(int start) {
        if (out.length() - start == 1 && out.charAt(start) == OBJECT_REPLACEMENT) {
            return;
        }
        int from = afterBreaks(start);
        boolean afterImage = from > 1 && out.charAt(from - 1) == OBJECT_REPLACEMENT && out.charAt(from - 2) == '\n';
        if ((afterImage || !isEmptyText(out.substring(from))) && lastChar() != '\n') {
            if (unknownImages.contains(start - 1) && from == out.length() - 1 && out.charAt(from) == OBJECT_REPLACEMENT) {
                // When the image before has its own line, the breaks here are that line's: only an image is aligned.
                markInexact(out.length(), UNKNOWN_IMAGE);
            }
            handleBr2();
        }
    }

    private int afterBreaks(int start) {
        int from = start;
        while (from < out.length() && out.charAt(from) == '\n') {
            from++;
        }
        return from;
    }

    /**
     * {@code setFloatQuote}: one or two floated characters at a line's start become a drop cap, which loses the blanks
     * inside the floated element, and the line breaks and blank text after it. Longer text stays as it is. A floated
     * image does the same when it has a size and room beside it, so what follows it isn't certain.
     */
    private void endFloat(int start) {
        if (inexactAt <= out.length()) {
            markInexact(start, "a float around something uncertain");
        }
        if (unknownImages.contains(start - 1)) {
            markInexact(start - 1, UNKNOWN_IMAGE); // only a float at a line's start can be a drop cap
        }
        if (undoDropCapInSameLine()) {
            return;
        }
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
            markInexact(start, FLOATED_IMAGE);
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
        dropCapContent = copy(start, out.length());
        Characters letters = last > first ? copy(first, last + 1) : copy(first, first + 1);
        delete(start, out.length());
        append(letters, 0);
        if (last > first) {
            append(letters, last - first);
        }
        dropCaps.add(new DropCap(start, out.length()));
        afterDropCap = true;
    }

    /**
     * {@code removeFloatInSameLine}: a line has one float. When another comes in the line of a drop cap (or right
     * after it), the drop cap ends, and Moon+ puts what it was made of back in front of its characters, so they are
     * there twice. The second float isn't one. The copy brings back the marks that were in it, also of elements that have
     * ended since: another element's end may then end one of those.
     */
    private boolean undoDropCapInSameLine() {
        if (dropCaps.isEmpty()) {
            return false;
        }
        markUncertainDropCap();
        DropCap dropCap = dropCaps.getLast();
        int last = out.length() - 1;
        while (last > 0 && out.charAt(last) == '\n') {
            last--;
        }
        for (int i = dropCap.start() + 1; i < last; i++) {
            if (out.charAt(i) == '\n') {
                return false;
            }
        }
        dropCaps.removeLast();
        // What Moon+ puts back is the plain text; the drop cap's own characters stay as a copy of it.
        for (int i = dropCap.start(); i < dropCap.end(); i++) {
            fromSource[i] = false;
        }
        insert(dropCap.start(), dropCapContent);
        return true;
    }

    /**
     * When the certain text ends in the line of a drop cap, or in the line breaks right after it, so may the second
     * float that undoes it.
     */
    private void markUncertainDropCap() {
        for (DropCap dropCap : dropCaps.reversed()) {
            if (dropCap.start() < inexactAt) {
                if (inexactAt <= out.length()
                        && out.substring(dropCap.start(), inexactAt).stripTrailing().indexOf('\n') == -1) {
                    markInexact(dropCap.start(), "a second float near a drop cap");
                }
                return;
            }
        }
    }

    private void pushOpen(String tag, Element element) {
        openTags.add(tag);
        openClasses.add(attribute(element, "class"));
        openStyles.add(new OpenStyle(null));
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
        OpenStyle open = lastOpen(tag);
        return open == null ? null : open.style;
    }

    private @Nullable OpenStyle lastOpen(String tag) {
        for (int i = openTags.size() - 1; i >= 0; i--) {
            if (openTags.get(i).equals(tag)) {
                return openStyles.get(i);
            }
        }
        return null;
    }

    private static MoonCssStyle orEmpty(@Nullable MoonCssStyle style) {
        return style == null ? MoonCssStyle.EMPTY : style;
    }

    private static boolean isAligned(@Nullable MoonCssStyle style) {
        return style != null && style.aligned();
    }

    private static boolean isDisplay(@Nullable MoonCssStyle style, String display) {
        return style != null && style.displays(display);
    }

    /** {@code displayNone(style, attributes, tag)}: a hidden list or nav is skipped up to its end tag. */
    private boolean displayNone(String tag, Element element) {
        if (isDisplay(resources.style(tag, element, openTags, openClasses), "none")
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
        pictures.add(GONE);
        String source = imageSource(tag, element);
        if (source == null) {
            return;
        }
        MoonCssStyle resolved = resources.style(tag, element, openTags, openClasses);
        boolean styled = resolved != null || FLOAT_VALUES.contains(element.attr("align")); // "align" makes a style too
        MoonCssStyle style = styled ? orEmpty(resolved).withSizeAttributes(element) : MoonCssStyle.EMPTY;
        if (style.displays("none")) {
            return;
        }
        boolean floated = hasFloat(element, style) && !undoDropCapInSameLine(); // the second float in a line isn't one
        ImageLine line = resources.imageLine(new Image(source, style,
                openStyles.isEmpty() ? MoonCssStyle.EMPTY : orEmpty(openStyles.getLast().style),
                element.attr("alt").equals("nobreak"), mayTakeLineHeight(element)));
        if (floated) {
            markInexact(out.length(), FLOATED_IMAGE);
        }
        if (isOnTheWeb(source)) {
            markInexact(out.length(), "an image on the web (Moon+ puts a label after it until it is loaded)");
        }
        if (line == ImageLine.OWN) {
            handleBrSingle();
        } else if (line == ImageLine.UNKNOWN && (out.isEmpty() || lastChar() != '\n')) {
            markInexact(Math.max(0, out.length() - 1), UNKNOWN_IMAGE);
        }
        appendMoonText(String.valueOf(OBJECT_REPLACEMENT));
        pictures.set(pictures.size() - 1, out.length() - 1);
        if (line == ImageLine.OWN) {
            handleBr2();
        }
        afterUnknownImage = line == ImageLine.UNKNOWN;
        if (afterUnknownImage) {
            unknownImages.add(out.length() - 1);
        }
        // Moon+ only remembers the last image, a hidden one too.
        redrawnFrom = afterUnknownImage || resources.imageOnlyChapter() ? out.length() - 1 : -1;
    }

    /**
     * Whether an image drawn again ends up where it was: it never gets a line of its own, and nothing came after it, nor
     * an element that would then start before it.
     */
    private boolean redrawingChangesNothing() {
        int end = out.length();
        return resources.imageOnlyChapter() && redrawnFrom == end - 1
                && marks.stream().noneMatch(m -> m.start == end
                && (m.kind == MarkKind.HIDDEN || m.kind == MarkKind.FLOAT || m.kind == MarkKind.ALIGNMENT));
    }

    private boolean mayTakeLineHeight(Element image) {
        String own = attribute(image, "class");
        if (own != null && own.contains("duokan") && image.hasAttr("alt")) {
            return true;
        }
        Mark link = lastMark(MarkKind.LINK);
        return link != null && link.element != null
                && (namesAFootnote(own) || namesAFootnote(attribute(link.element, "class")));
    }

    private static boolean namesAFootnote(@Nullable String cssClass) {
        return cssClass != null && (cssClass.contains("duokan") || cssClass.contains("foot"));
    }

    private static boolean isOnTheWeb(String source) {
        String lower = source.toLowerCase(Locale.ROOT);
        return lower.startsWith("http:") || lower.startsWith("https:");
    }

    private static boolean hasFloat(Element image, MoonCssStyle style) {
        return style.floated() || FLOAT_VALUES.contains(image.attr("align"));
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

    /**
     * {@code startImg} for {@code <audio>} and {@code <video>}: on a line of its own, except in a chapter that is one
     * image, or with {@code alt="nobreak"} and no {@code display: block}. Of its styles only the {@code style} attribute of
     * the element with the {@code src} counts.
     */
    private void appendMedia(Element element) {
        redrawnFrom = -1; // Moon+ forgets the image before it
        MoonCssStyle style = MoonCssStyle.EMPTY.with(element.attr("style"));
        if (style.displays("none")) {
            return;
        }
        if (hasFloat(element, style) && !undoDropCapInSameLine()) {
            markInexact(out.length(), FLOATED_IMAGE);
        }
        boolean ownLine = !resources.imageOnlyChapter()
                && (style.displays("block") || !element.attr("alt").equals("nobreak"));
        if (ownLine) {
            handleBrSingle();
        }
        appendMoonText(String.valueOf(OBJECT_REPLACEMENT));
        players.add(out.length() - 1);
        if (ownLine) {
            handleBr2();
        }
    }

    /**
     * {@code endA}: an empty link without {@code href} whose id starts with "page" gets a print page number. The link is
     * the last one Moon+ opened, whichever ends.
     */
    private void endA() {
        Mark link = removeLastMark(MarkKind.LINK);
        if (link == null || link.element == null || link.element.hasAttr("href") || !link.element.id().startsWith("page")) {
            return;
        }
        if (link.start == out.length()) {
            appendPrintPageNumber(link.element.id());
        } else if (startsAfterUnknownImage(link.start)) {
            markInexact(out.length(), PAGE_BREAK);
        }
    }

    /**
     * {@code addEpub3PrintEditionNumbers}. Uncertain from here on, as the setting "EPUB page numbers" may be off: it is on by
     * default, and nothing in Moon+'s files tells.
     */
    private void appendPrintPageNumber(String id) {
        markInexact(out.length(), PAGE_BREAK);
        if (!out.isEmpty()) {
            handleBrDouble();
            handleBrDouble();
        }
        int number = MoonCssStyle.wholeNumber(id);
        appendMoonText((number > 0 ? resources.printPageName(number) : id) + " ");
        handleBrSingle();
    }

    /**
     * Whether only line breaks follow {@code start}, which is right after an image that may have its own line: they may be
     * that line's, and come before what starts there.
     */
    private boolean startsAfterUnknownImage(int start) {
        return unknownImages.contains(start - 1) && afterBreaks(start) == out.length();
    }

    private void appendHr() {
        appendMoonText(out.isEmpty() || lastChar() != '\n' ? "\n" + HR_TEXT : HR_TEXT);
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
        if (afterDropCap) {
            checkUnknownImage(); // no break is added here, but the image may have its own
        }
        // An image with its own line has broken it already: outside a list, a paragraph's breaks end up the same.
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
            // 10.8 and 11.0 add no blank line here; the Moon+ of the only highlights recorded without trimming (2016) did.
            markInexact(redrawnFrom != -1 ? redrawnFrom : out.length(),
                    "a paragraph with margins, a border, a background or an indent (without trimming, Moon+'s versions differ)");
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

    private void handleBrDouble() {
        if (out.length() < 2 || lastChar() != '\n' || out.charAt(out.length() - 2) != '\n') {
            handleBr2();
        }
    }

    private void handleBr2() {
        if (!afterDropCap) {
            redrawnFrom = -1;
            appendMoon('\n', cursor);
        } else {
            checkUnknownImage();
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
        moveImages(at -> at < from ? at : at < to ? GONE : at - (to - from));
        // An image that may have a line of its own ends the text again when what came after it goes.
        afterUnknownImage = unknownImages.contains(out.length() - 1);
        dropCaps.removeIf(d -> d.start() >= from && d.end() <= to);
        IntUnaryOperator moved = at -> at <= from ? at : Math.max(from, at - (to - from));
        dropCaps.replaceAll(d -> new DropCap(moved.applyAsInt(d.start()), moved.applyAsInt(d.end())));
        marks.forEach(m -> m.start = moved.applyAsInt(m.start));
        if (misreadAt > from && misreadAt != Integer.MAX_VALUE) {
            misreadAt = Math.max(from, misreadAt - (to - from));
        }
        if (inexactAt > from && inexactAt != Integer.MAX_VALUE) {
            inexactAt = Math.max(from, inexactAt - (to - from));
        }
    }

    private void append(Characters characters, int index) {
        append(characters.text().charAt(index), characters.stamps()[index], characters.fromSource()[index]);
    }

    private Characters copy(int from, int to) {
        Map<Mark, Integer> copiedMarks = new LinkedHashMap<>();
        for (Mark mark : marks) {
            if (mark.start >= from && mark.start <= to) {
                copiedMarks.put(mark, mark.start - from);
            }
        }
        List<DropCap> copiedDropCaps = dropCaps.stream().filter(d -> d.start() >= from && d.end() <= to)
                .map(d -> new DropCap(d.start() - from, d.end() - from)).toList();
        return new Characters(out.substring(from, to), Arrays.copyOfRange(stamps, from, to),
                Arrays.copyOfRange(fromSource, from, to), copiedMarks, copiedDropCaps);
    }

    /**
     * Marks at {@code at} stay there, as Android's do; later ones move. Marks in the copy that aren't in the buffer any
     * more are added, as the last ones.
     */
    private void insert(int at, Characters characters) {
        int count = characters.text().length();
        int length = out.length();
        if (length + count > stamps.length) {
            stamps = Arrays.copyOf(stamps, (length + count) * 2);
            fromSource = Arrays.copyOf(fromSource, (length + count) * 2);
        }
        System.arraycopy(stamps, at, stamps, at + count, length - at);
        System.arraycopy(fromSource, at, fromSource, at + count, length - at);
        System.arraycopy(characters.stamps(), 0, stamps, at, count);
        System.arraycopy(characters.fromSource(), 0, fromSource, at, count);
        out.insert(at, characters.text());
        moveImages(image -> image < at ? image : image + count);
        marks.forEach(m -> m.start = m.start > at ? m.start + count : m.start);
        characters.marks().forEach((mark, offset) -> {
            if (!marks.contains(mark)) {
                if (inexactAt <= out.length()) {
                    markUncertainReturn(mark.kind);
                }
                mark.start = at + offset;
                marks.add(mark);
            }
        });
        characters.dropCaps().forEach(d -> dropCaps.add(new DropCap(at + d.start(), at + d.end())));
    }

    /**
     * After something uncertain, a mark may not be back in Moon+'s text. An element that ends a float or hidden text
     * then ends an earlier one, which changes the text from there.
     */
    private void markUncertainReturn(MarkKind kind) {
        if (kind == MarkKind.FLOAT || kind == MarkKind.HIDDEN) {
            marks.stream().filter(m -> m.kind == kind).mapToInt(m -> m.start).min()
                    .ifPresent(start -> markInexact(start, "a drop cap undone after something uncertain"));
        }
    }

    /** @param moved an image's new position, {@link #GONE} when it isn't there any more */
    private void moveImages(IntUnaryOperator moved) {
        pictures.replaceAll(moved::applyAsInt);
        players.replaceAll(moved::applyAsInt);
        List<Integer> positions = unknownImages.stream().map(moved::applyAsInt).filter(at -> at >= 0).toList();
        unknownImages.clear();
        unknownImages.addAll(positions);
    }

    /** Empty when that can't be told: Moon+ has moved one, together with the text around it. */
    private Optional<int[]> placesOfPictures(String text) {
        boolean known = IntStream.range(0, text.length()).filter(i -> text.charAt(i) == OBJECT_REPLACEMENT).allMatch(i -> pictures.contains(i) || players.contains(i));
        return known ? Optional.of(pictures.stream().mapToInt(Integer::intValue).toArray()) : Optional.empty();
    }

    private void markInexact(int at, String reason) {
        if (at < inexactAt) {
            inexactAt = at;
            inexactReason = reason;
        }
    }

    private void markMisread(int at, String reason) {
        markInexact(at, reason);
        misreadAt = Math.min(misreadAt, at);
    }

    private MoonRendered result() {
        String text = out.toString();
        if (rules == Rules.MOON) {
            int[] keys = ascendingKeys();
            markMisplacedText(keys);
            int exact = Math.min(inexactAt, text.length());
            return MoonRendered.withKeys(text, cursor, keys, exact, misreadAt, Optional.ofNullable(inexactReason), placesOfPictures(text));
        }
        // table[s]: a plain character read as the s-th counts from s on; one Moon+ added after it, from s + 1 on.
        int[] table = new int[cursor + 2];
        for (int i = 0; i < out.length(); i++) {
            table[fromSource[i] ? stamps[i] : stamps[i] + 1]++;
        }
        for (int s = 1; s < table.length; s++) {
            table[s] += table[s - 1];
        }
        return MoonRendered.withTable(text, Arrays.copyOf(table, cursor + 1));
    }

    /** {@link MoonRendered}'s key of each character. Where they would go back, the furthest one so far stands. */
    private int[] ascendingKeys() {
        int[] keys = new int[out.length()];
        int furthest = -1;
        for (int i = 0; i < keys.length; i++) {
            furthest = Math.max(furthest, key(i));
            keys[i] = furthest;
        }
        return keys;
    }

    /** A plain character read as the s-th has stamp s; one Moon+ inserted after c plain characters, stamp c. */
    private int key(int index) {
        return fromSource[index] ? 2 * (stamps[index] - 1) : 2 * stamps[index] - 1;
    }

    /**
     * An HTML parser moves the text in a table outside its cells in front of the table; Moon+ shows it where it is
     * written. Nothing is certain then from the first character that comes after that text for the parser. The same goes
     * for text that Moon+ reads differently, wherever it shows it.
     */
    private void markMisplacedText(int[] keys) {
        long misplaced = 2L * misplacedFrom;
        for (int i = 0; i < keys.length; i++) {
            if (fromSource[i] && key(i) < keys[i]) {
                misplaced = Math.min(misplaced, key(i));
            }
        }
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] > misplaced) {
                markMisread(i, "text Moon+ has in another place");
                return;
            }
        }
    }

    // --- helpers ---

    /** {@code A.isEmptyChar}: space, no-break space, ideographic space or newline. */
    static boolean isEmptyChar(char c) {
        return c == ' ' || c == NO_BREAK_SPACE || c == IDEOGRAPHIC_SPACE || c == '\n';
    }

    static boolean isEmptyText(CharSequence text) {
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
