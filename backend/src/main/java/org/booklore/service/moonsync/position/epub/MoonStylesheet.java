package org.booklore.service.moonsync.position.epub;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Moon+'s stylesheet engine (decompiled {@code CSS.scanTextForStyles}, {@code MyHtml.getClassStyle}), quirks included,
 * because they decide which elements become lines or disappear.
 *
 * <p>A selector is kept as text and looked up by it: {@code p}, {@code .a}, {@code p.a}, {@code #id}, or, with
 * ancestors, any selector ending in the element's tag, class or whole class list. For those Moon+ tests only two
 * neighbouring parts against the open elements ({@code secFitPriorTags}, {@code step2Fit}): the part before the
 * element and the one before that. So {@code section.copyright blockquote p span} matches every
 * {@code blockquote p span}; Ulysses XII shows it on the device. {@code :} selectors are dropped, {@code @media} and
 * {@code @supports} conditions are ignored, and the first rule inside such a block is lost with its {@code @}.
 *
 * <p>Left out: Moon+ caches an element's style under a sum of hash codes (tag, class, id, parent, depth and outermost
 * element, {@code MyHtml.getSecCacheName}), so two elements, even a parent and its child, may share the
 * first one's. In 160 real books that never changed a line.
 *
 * <p>Not thread-safe.
 */
final class MoonStylesheet {

    private static final Pattern SPACES = Pattern.compile(" +");

    /** By selector. A {@link HashMap} because Moon+ breaks ties in its iteration order. */
    private final Map<String, MoonCssStyle> styles = new HashMap<>();
    private final Map<Lookup, MoonCssStyle> resolved = new HashMap<>();
    private final @Nullable String bodyClass;

    private record Lookup(String tag, @Nullable String id, @Nullable String classes, List<String> openTags,
                          List<String> openClasses) {
    }

    /** @param bodyClass the chapter's {@code <body class>}, as written in the file (lower case) */
    MoonStylesheet(@Nullable String bodyClass) {
        this.bodyClass = bodyClass;
    }

    boolean isEmpty() {
        return styles.isEmpty();
    }

    // --- scanTextForStyles ---

    void add(String css) {
        resolved.clear();
        String text = withoutComments(css).replace(" !important", "").replace("!important", "");
        int from = 0;
        while (true) {
            int open = text.indexOf('{', from);
            int close = open == -1 ? -1 : text.indexOf('}', open);
            if (close == -1) {
                return;
            }
            for (int inner = text.indexOf('{', open + 1); inner != -1 && inner <= close; inner = text.indexOf('{', open + 1)) {
                open = inner;
            }
            List<String> selectors;
            try {
                selectors = selectors(text, open);
            } catch (StringIndexOutOfBoundsException e) {
                return; // Moon+ catches it too, and drops the rest of the stylesheet
            }
            if (!selectors.isEmpty()) {
                MoonCssStyle style = MoonCssStyle.EMPTY.with(text.substring(open, close + 1)).named(selectors.toString());
                for (String selector : selectors) {
                    // Not merge(): it puts a new key first in its bucket, put() last, and ties go by that order.
                    MoonCssStyle earlier = styles.get(selector);
                    styles.put(selector, earlier == null ? style : earlier.and(style));
                }
            }
            from = close;
        }
    }

    private static String withoutComments(String css) {
        String text = css.replace("\r", "").toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder();
        int from = 0;
        while (from < text.length()) {
            int start = text.indexOf("/*", from);
            if (start == -1) {
                return out.append(text, from, text.length()).toString();
            }
            out.append(text, from, start);
            int end = text.indexOf("*/", start);
            if (end == -1) {
                break;
            }
            from = end + 2;
        }
        return out.toString();
    }

    /** {@code getClassName}: the selectors before the {@code \{} at {@code open}, last first. */
    private static List<String> selectors(String text, int open) {
        List<String> out = new ArrayList<>();
        int from = MoonCssStyle.priorNotSplit(text, open);
        int last = from;
        while (from > 0) {
            char previous = text.charAt(from - 1);
            if (previous == ',') {
                out.add(selector(text.substring(from, last + 1)));
                last = from - 2;
            }
            from--;
            if (previous == '}' || previous == ';' || previous == '/') {
                break;
            }
        }
        if (from == 0 && text.charAt(0) == '\uFEFF') {
            from++;
        }
        out.add(selector(text.substring(from, last + 1)));
        out.removeIf(s -> s.isEmpty() || s.startsWith("@") || (s.contains(":") && !s.startsWith("a:")));
        return out;
    }

    /** {@code trimClassName}. */
    private static String selector(String text) {
        String out = text.substring(MoonCssStyle.nextNotSplit(text, 0), MoonCssStyle.priorNotSplit(text, text.length()) + 1);
        int bracket = out.indexOf('[');
        int close = bracket == -1 ? -1 : out.indexOf(']', bracket);
        if (close != -1) {
            if (out.substring(bracket, close).contains("rtl")) {
                return "";
            }
            if (out.startsWith("html") || out.startsWith("body")) {
                out = out.substring(0, bracket) + out.substring(close + 1);
            }
        }
        int child = out.indexOf('>');
        if (child > 0) {
            if (child < out.length() - 1 && out.charAt(child + 1) != ' ') {
                out = out.substring(0, child + 1) + " " + out.substring(child + 1);
            }
            if (out.charAt(child - 1) != ' ') {
                out = out.substring(0, child) + " " + out.substring(child);
            }
        }
        return out.replace('\n', ' ').trim();
    }

    // --- getClassStyle ---

    private record Match(int value, boolean basic, String selector) {
    }

    /**
     * @param openTags    the open elements Moon+ keeps track of, outermost first; the element itself is last when
     *                    Moon+ has already pushed it
     * @param openClasses their {@code class} attributes (null without one)
     */
    MoonCssStyle resolve(String tag, @Nullable String id, @Nullable String classes, List<String> openTags,
                         List<@Nullable String> openClasses) {
        if (styles.isEmpty()) {
            return MoonCssStyle.EMPTY;
        }
        Lookup lookup = new Lookup(tag, id, classes, List.copyOf(openTags),
                openClasses.stream().map(c -> c == null ? "\0" : c).toList());
        MoonCssStyle known = resolved.get(lookup);
        if (known == null) {
            known = compute(tag, id, classes, openTags, openClasses);
            resolved.put(lookup, known);
        }
        return known;
    }

    private MoonCssStyle compute(String tag, @Nullable String id, @Nullable String classes, List<String> openTags,
                                 List<@Nullable String> openClasses) {
        Collection<String> selectors = styles.keySet();
        boolean nested = openTags.size() > 1 || (openTags.size() == 1 && !openTags.getFirst().equals(tag));
        List<Match> matches = new ArrayList<>();
        if (nested) {
            for (String selector : selectors) {
                if (selector.endsWith(" " + tag) && fits(selector, tag, null, openTags, openClasses)) {
                    matches.add(new Match(0, false, selector));
                }
            }
        } else if (styles.containsKey("body " + tag)) {
            matches.add(new Match(0, false, "body " + tag));
        }
        MoonCssStyle style = null;
        if (classes != null) {
            String[] names = SPACES.split(classes);
            for (String name : names) {
                if (name.isEmpty()) {
                    continue;
                }
                style = and(style, styles.get("." + name));
                if (styles.containsKey(tag + "." + name)) {
                    matches.add(new Match(10, true, tag + "." + name));
                }
                if (nested) {
                    addNested(matches, selectors, tag, "." + name, name, 1, openTags, openClasses);
                }
            }
            if (names.length > 1) {
                String whole = wholeClass(names);
                if (styles.containsKey(whole)) {
                    matches.add(new Match(20, true, whole));
                }
                if (styles.containsKey(tag + whole)) {
                    matches.add(new Match(30, true, tag + whole));
                }
                if (nested) {
                    addNested(matches, selectors, tag, whole, whole, 21, openTags, openClasses);
                }
            }
        }
        if (matches.size() > 1) {
            matches.replaceAll(m -> m.basic() ? m
                    : new Match(m.value() + weight(m.selector(), openTags, openClasses), false, m.selector()));
            matches.sort(Comparator.comparingInt(Match::value)); // stable, as Moon+'s comparator behaves for ties
        }
        for (Match match : matches) {
            style = and(style, styles.get(match.selector()));
        }
        style = and(styles.get(tag), style);
        if (style != null && styles.containsKey("*")) {
            style = and(styles.get("*"), style);
        }
        style = and(style, id == null ? null : styles.get("#" + id));
        return style == null ? MoonCssStyle.EMPTY : style;
    }

    private void addNested(List<Match> matches, Collection<String> selectors, String tag, String classSelector,
                           String className, int value, List<String> openTags, List<@Nullable String> openClasses) {
        for (String selector : selectors) {
            boolean withTag = selector.endsWith(" " + tag + classSelector);
            if ((withTag || selector.endsWith(" " + classSelector))
                    && fits(selector, tag, className, openTags, openClasses)) {
                matches.add(new Match(withTag ? value + 10 : value, false, selector));
            }
        }
    }

    private static @Nullable MoonCssStyle and(@Nullable MoonCssStyle first, @Nullable MoonCssStyle second) {
        return first == null ? second : first.and(second);
    }

    private static String wholeClass(String[] names) {
        StringBuilder out = new StringBuilder();
        for (String name : names) {
            if (!name.isEmpty()) {
                out.append('.').append(name);
            }
        }
        return out.toString();
    }

    /** {@code secFitPriorTags}: whether a selector with ancestors fits the open elements. */
    private boolean fits(String selector, String tag, @Nullable String className, List<String> openTags,
                         List<@Nullable String> openClasses) {
        String text = selector;
        if (text.startsWith("html") || text.startsWith("body")
                || (bodyClass != null && text.startsWith("." + bodyClass))) {
            text = text.substring(text.indexOf(' ') + 1);
            if (text.indexOf(' ') == -1) {
                return isElement(text, tag, className);
            }
        }
        int last = openTags.size() - (openTags.getLast().equals(tag) ? 2 : 1);
        for (int i = 0; i <= last; i++) {
            String open = openTags.get(i);
            String classes = openClasses.get(i);
            if (classes != null) {
                String[] names = SPACES.split(classes);
                if (names.length > 1) {
                    String whole = wholeClass(names);
                    if (parentFits(text.indexOf(open + whole + " "), text, tag, className, i, last, openTags, openClasses)
                            || parentFits(wordStart(text, whole + " "), text, tag, className, i, last, openTags, openClasses)) {
                        return true;
                    }
                }
                for (String name : names) {
                    if (!name.isEmpty() && (parentFits(text.indexOf(open + "." + name + " "), text, tag, className, i, last,
                            openTags, openClasses)
                            || parentFits(wordStart(text, "." + name + " "), text, tag, className, i, last, openTags, openClasses))) {
                        return true;
                    }
                }
            }
            if (parentFits(wordStart(text, open + " "), text, tag, className, i, last, openTags, openClasses)) {
                return true;
            }
        }
        return false;
    }

    /** The first occurrence, when it starts a selector part; else -1 (a later one isn't looked for). */
    private static int wordStart(String text, String part) {
        int at = text.indexOf(part);
        return at > 0 && text.charAt(at - 1) != ' ' ? -1 : at;
    }

    /**
     * {@code step2Fit}: the open element {@code i} matches the selector part at {@code at}; the part before it must
     * match some outer element, and the part after it the element itself, or the next open element.
     */
    private static boolean parentFits(int at, String selector, String tag, @Nullable String className, int i, int last,
                                      List<String> openTags, List<@Nullable String> openClasses) {
        if (at == -1) {
            return false;
        }
        if (at > 0) {
            String before = i == 0 ? null : partBefore(selector, at);
            if (before == null || !anyOpen(before, i, openTags, openClasses)) {
                return false;
            }
        }
        int child = selector.indexOf('>');
        if (i == last && child != -1) {
            return selector.substring(child + 1).trim().equals(tag);
        }
        String rest = withoutLeadingSpaces(selector.substring(selector.indexOf(' ', at) + 1));
        if (rest.startsWith(">")) {
            rest = withoutLeadingSpaces(selector.substring(1)); // Moon+ cuts the whole selector here, not the rest
        }
        if (isElement(rest, tag, className)) {
            return true;
        }
        if (i == last) {
            return false;
        }
        String next = rest.substring(0, Math.min(MoonCssStyle.nextSplit(rest, 0), rest.length()));
        String open = openTags.get(i + 1);
        String classes = openClasses.get(i + 1);
        if (classes == null) {
            return next.equals(open);
        }
        String whole = wholeClass(SPACES.split(classes));
        return next.equals(whole) || next.equals(open + whole);
    }

    /** Spaces only: a part indented with a tab keeps it, and matches nothing. */
    private static String withoutLeadingSpaces(String text) {
        int at = 0;
        while (at < text.length() && text.charAt(at) == ' ') {
            at++;
        }
        return text.substring(at);
    }

    private static boolean anyOpen(String part, int before, List<String> openTags, List<@Nullable String> openClasses) {
        for (int i = 0; i < before; i++) {
            String open = openTags.get(i);
            if (part.equals(open)) {
                return true;
            }
            String classes = openClasses.get(i);
            if (classes == null) {
                continue;
            }
            String[] names = SPACES.split(classes);
            String whole = wholeClass(names);
            if (names.length > 1 && (part.equals(whole) || part.equals(open + whole))) {
                return true;
            }
            for (String name : names) {
                if (part.equals("." + name) || part.equals(open + "." + name)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** {@code nextEqualsTagClass}. */
    private static boolean isElement(String part, String tag, @Nullable String className) {
        if (part.equals(tag)) {
            return true;
        }
        if (className == null) {
            return false;
        }
        String selector = className.startsWith(".") ? className : "." + className;
        return part.equals(selector) || part.equals(tag + selector);
    }

    /** {@code getPreTagName}: the selector part before the one at {@code at}, skipping a {@code >}. */
    private static @Nullable String partBefore(String selector, int at) {
        int space = selector.lastIndexOf(' ', at);
        if (space <= 0) {
            return null;
        }
        int start = selector.lastIndexOf(' ', space - 1) + 1;
        if (space <= start) {
            return null;
        }
        String part = selector.substring(start, space);
        return part.equals(">") ? partBefore(selector, start)
                : part.substring(0, Math.min(MoonCssStyle.nextSplit(part, 0), part.length()));
    }

    /** {@code getTagClassValue}: how many open elements the selector names, inner ones counting more. */
    private static int weight(String selector, List<String> openTags, List<@Nullable String> openClasses) {
        int weight = 0;
        for (int i = 0; i < openTags.size() - 1; i++) {
            String open = openTags.get(i);
            String classes = openClasses.get(i);
            if (classes == null) {
                weight += selector.contains(open + " ") ? i : 0;
                continue;
            }
            String[] names = SPACES.split(classes);
            int whole = 0;
            if (names.length > 1) {
                String wholeClass = wholeClass(names);
                whole = selector.contains(open + wholeClass + " ") ? i + 3
                        : selector.contains(wholeClass + " ") ? i + 2 : 0;
            }
            if (whole == 0) {
                for (String name : names) {
                    if (!name.isEmpty()) {
                        whole += selector.contains(open + "." + name + " ") ? i + 1
                                : selector.contains("." + name + " ") ? i : 0;
                    }
                }
            }
            weight += whole;
        }
        return weight;
    }
}
