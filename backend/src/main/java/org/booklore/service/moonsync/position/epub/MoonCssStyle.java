package org.booklore.service.moonsync.position.epub;

import org.jsoup.nodes.Element;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The CSS properties that change Moon+'s text, read and merged as Moon+ does ({@code CSS.Style}: its
 * {@code scanPropertyForStyle} and {@code combineStyle}).
 *
 * @param cssText    the declarations as Moon+ accumulates them, which it searches for {@code white-space}
 * @param aligned    has a {@code text-align} (or {@code align}) Moon+ knows
 * @param floated    {@code float: left|right}
 * @param boxed      may have a margin, padding, border or background ({@code CSS.hasParagraphProperty}, without the
 *                   indent): true for a border that lacks a width or a style, which another rule may add
 * @param indented   has a {@code text-indent}
 */
record MoonCssStyle(@Nullable String cssText, @Nullable String display, boolean aligned, boolean floated,
                    boolean boxed, boolean indented, @Nullable String width, @Nullable String height) {

    static final MoonCssStyle EMPTY = new MoonCssStyle(null, null, false, false, false, false, null, null);

    /** {@code combineStyle}: a long {@code css_text} takes only this much of the next one. */
    private static final int LONG_CSS_TEXT = 200;
    private static final int SHORTENED_CSS_TEXT = 100;
    private static final Set<String> ALIGNMENTS = Set.of("center", "right", "end", "left", "start", "justify");
    private static final Set<String> NO_BACKGROUND = Set.of("none", "0", "0px", "transparent", "inherit", "initial");
    private static final Set<String> NO_WIDTH = Set.of("0", "0px");
    /** What {@code T.string2Int} reads. */
    private static final Pattern WHOLE_NUMBER = Pattern.compile("[-0-9][0-9]*");
    /** The usual colours of a border; one that is missing here only makes the border count. */
    private static final Pattern COLOR = Pattern.compile("currentcolor|transparent"
            + "|(?i:#[0-9a-f]{3}|#[0-9a-f]{6}|rgb\\(\\d{1,3},\\d{1,3},\\d{1,3}\\)"
            + "|black|white|gr[ae]y|silver|red|green|blue|navy|maroon|brown)");
    private static final List<String> BOX = List.of("margin", "margin-top", "margin-bottom", "margin-left",
            "margin-right", "padding", "padding-top", "padding-bottom", "padding-left", "padding-right");
    private static final List<String> BORDER = List.of("border", "border-top", "border-bottom", "border-left",
            "border-right");

    /** {@code scanPropertyForStyle} on top of this style. Case-sensitive, as Moon+ is with a {@code style} attribute. */
    MoonCssStyle with(String declarations) {
        String css = withoutLineComments(declarations);
        String text = cssText == null ? css : cssText + "\n\n" + css;
        String newDisplay = value(css, "display");
        if ("hidden".equals(value(css, "visibility"))) {
            newDisplay = "none";
        }
        String align = value(css, "text-align");
        String floating = failsBeforeFloat(css) ? null : value(css, "float");
        return new MoonCssStyle(text, or(newDisplay, display),
                aligned || (align != null && ALIGNMENTS.contains(align)),
                floated || "left".equals(floating) || "right".equals(floating),
                boxed || hasBox(css), indented || value(css, "text-indent") != null,
                or(lastValue(css, "width"), width), or(lastValue(css, "height"), height));
    }

    /** {@code combineStyle}: {@code other}'s properties win. */
    MoonCssStyle and(@Nullable MoonCssStyle other) {
        if (other == null) {
            return this;
        }
        String text = cssText;
        if (text == null) {
            text = other.cssText;
        } else if (other.cssText != null) {
            boolean whole = text.length() < LONG_CSS_TEXT || other.cssText.length() < SHORTENED_CSS_TEXT;
            text += "\n\n" + (whole ? other.cssText : other.cssText.substring(0, SHORTENED_CSS_TEXT));
        }
        return new MoonCssStyle(text, or(other.display, display), aligned || other.aligned, floated || other.floated,
                boxed || other.boxed, indented || other.indented, or(other.width, width), or(other.height, height));
    }

    MoonCssStyle withAlignment() {
        return aligned ? this : new MoonCssStyle(cssText, display, true, floated, boxed, indented, width, height);
    }

    /**
     * {@code startImg}: the size attributes of an image that has a style. The style's own sizes win. The height attribute
     * counts only when there is no width at all; one that sets no size, such as {@code 600} or {@code 100%}, is one too.
     */
    MoonCssStyle withSizeAttributes(Element image) {
        if (width != null) {
            return this;
        }
        if (image.hasAttr("width")) {
            String attribute = image.attr("width");
            int percent = attribute.endsWith("%") ? wholeNumber(attribute) : 0;
            return isFontSized(attribute) || percent > 0 && percent < 100 ? withSize(attribute, height) : this;
        }
        return height == null && isFontSized(image.attr("height")) ? withSize(null, image.attr("height")) : this;
    }

    private MoonCssStyle withSize(@Nullable String newWidth, @Nullable String newHeight) {
        return new MoonCssStyle(cssText, display, aligned, floated, boxed, indented, newWidth, newHeight);
    }

    /** {@code T.string2Int}: the first number in a text, which a hyphen makes a negative one; 0 without one, or when it is too large. */
    static int wholeNumber(String text) {
        Matcher number = WHOLE_NUMBER.matcher(text);
        try {
            return number.find() ? Integer.parseInt(number.group()) : 0;
        } catch (NumberFormatException e) { // a lone minus sign, or too long
            return 0;
        }
    }

    private static boolean isFontSized(String size) {
        return size.endsWith("em") || size.endsWith("pt");
    }

    MoonCssStyle withBox() {
        return boxed ? this : new MoonCssStyle(cssText, display, aligned, floated, true, indented, width, height);
    }

    MoonCssStyle named(String selectors) {
        return new MoonCssStyle(selectors + "\n" + cssText, display, aligned, floated, boxed, indented, width, height);
    }

    boolean displays(String value) {
        return value.equals(display);
    }

    /** {@code hasWhiteSpaceWrap}: Moon+ searches the accumulated text, not the property's value. */
    boolean keepsWhiteSpace() {
        return cssText != null && cssText.contains("white-space")
                && (cssText.contains("pre-wrap") || cssText.contains("pre-line"));
    }

    private static @Nullable String or(@Nullable String first, @Nullable String second) {
        return first != null ? first : second;
    }

    /**
     * Moon+ fails on a {@code font-family} with nothing after it, and what it reads later is lost: of what counts here,
     * the {@code float}, margins and borders. The latter two count all the same, which only makes the text uncertain.
     */
    private static boolean failsBeforeFloat(String css) {
        return afterFirst(css, "font-family") >= css.length();
    }

    private static boolean hasBox(String css) {
        for (String property : BOX) {
            if (value(css, property) != null) {
                return true;
            }
        }
        for (String property : BORDER) {
            if (isBorder(words(css, property))
                    || !Set.of("none").containsAll(words(css, property + "-style")) // any other word is a style to Moon+
                    || !NO_WIDTH.containsAll(words(css, property + "-width"))) {
                return true;
            }
        }
        List<String> background = words(css, "background");
        return !background.contains("transparent") && !NO_BACKGROUND.containsAll(background)
                || !NO_BACKGROUND.containsAll(words(css, "background-color"))
                || value(css, "background-image") != null; // even "none" is an image to Moon+
    }

    /** {@code Style.Border}: which word is the width and which the style depends on the words before and after it. */
    private static boolean isBorder(List<String> words) {
        if (words.isEmpty()) {
            return false;
        }
        String first = words.getFirst();
        if (words.size() < 3) {
            String style = words.size() == 2 && isBorderWidth(first) ? words.get(1) : first;
            return !NO_WIDTH.contains(first) && !"none".equals(style);
        }
        String width;
        String style;
        if (isBorderWidth(first)) {
            width = first;
            style = COLOR.matcher(words.get(2)).matches() ? words.get(1) : words.get(2);
        } else if (isBorderWidth(words.get(1))) {
            width = words.get(1);
            style = COLOR.matcher(first).matches() ? words.get(2) : first;
        } else {
            width = words.get(2);
            style = COLOR.matcher(first).matches() ? words.get(1) : first;
        }
        return !NO_WIDTH.contains(width) && !"none".equals(style);
    }

    private static boolean isBorderWidth(String word) {
        return word.contains("thin") || word.contains("medium") || word.contains("thick")
                || !word.isEmpty() && ".0123456789".indexOf(word.charAt(0)) >= 0;
    }

    private static String withoutLineComments(String css) {
        String text = css;
        for (int at = text.indexOf("//"); at != -1; at = text.indexOf("//")) {
            int end = text.indexOf('\n', at);
            text = end == -1 ? text.substring(0, at) : text.substring(0, at) + text.substring(end);
        }
        return text.replace("\r", "");
    }

    /** {@code propertyTagIndex} + {@code propertyTagValue}: the first word after the property's first mention. */
    static @Nullable String value(String css, String property) {
        int after = afterFirst(css, property);
        return after == -1 ? null : firstWord(css, after);
    }

    /** All words of the value {@link #value} starts with; none without the property. */
    private static List<String> words(String css, String property) {
        int after = afterFirst(css, property);
        if (after == -1) {
            return List.of();
        }
        int start = nextNotSplit(css, after);
        int end = start;
        while (end < css.length() && (css.charAt(end) == ' ' || !isSplit(css.charAt(end)))) {
            end = nextSplit(css, end);
        }
        return List.of(css.substring(Math.min(start, css.length()), Math.min(end, css.length())).strip().split(" +"));
    }

    /** One past the property's first mention and the character after it; -1 without one. */
    private static int afterFirst(String css, String property) {
        for (int at = css.indexOf(property); at != -1; at = css.indexOf(property, at + property.length())) {
            if (isWhole(css, at, property)) {
                return at + property.length() + 1;
            }
        }
        return -1;
    }

    /** The first word after the property's last mention, which is what Moon+ takes for an image's size. */
    private static @Nullable String lastValue(String css, String property) {
        for (int at = css.lastIndexOf(property); at != -1; at = css.lastIndexOf(property, at - property.length())) {
            if (isWhole(css, at, property)) {
                return firstWord(css, at + property.length() + 1);
            }
        }
        return null;
    }

    private static boolean isWhole(String css, int at, String property) {
        int after = at + property.length();
        return (at == 0 || isSplit(css.charAt(at - 1))) && (after == css.length() || isSplit(css.charAt(after)));
    }

    private static String firstWord(String css, int from) {
        int start = nextNotSplit(css, from);
        int end = nextSplit(css, start);
        return end <= css.length() ? css.substring(start, end) : "";
    }

    /** {@code CSS.isSplitChar}, spaces included. */
    static boolean isSplit(char c) {
        return " ;:\n\r=\",\t{}".indexOf(c) >= 0;
    }

    static int nextNotSplit(String text, int from) {
        int at = from;
        while (at < text.length() - 1 && isSplit(text.charAt(at))) {
            at++;
        }
        return at;
    }

    /** At least one character on; a parenthesised part is skipped whole. */
    static int nextSplit(String text, int from) {
        int at = from + 1;
        while (at < text.length()) {
            if (text.charAt(at) == '(' && text.indexOf(')', at) != -1) {
                at = text.indexOf(')', at) + 1;
            } else if (isSplit(text.charAt(at))) {
                break;
            } else {
                at++;
            }
        }
        return at;
    }

    static int priorNotSplit(String text, int from) {
        int at = from - 1;
        while (at > 0 && isSplit(text.charAt(at))) {
            at--;
        }
        return at;
    }
}
