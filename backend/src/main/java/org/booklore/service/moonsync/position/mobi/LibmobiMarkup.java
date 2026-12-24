package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.mobi.EditedBytes.Edit;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.NavigableSet;
import java.util.TreeSet;
import java.util.function.IntPredicate;
import java.util.function.LongFunction;

/**
 * How libmobi, the library Moon+ opens MOBI-family books with, rewrites the HTML in them: a port of the functions of its
 * {@code parse_rawml.c} (version 0.12, by Bartek Fabiszewski, LGPL 3 or later) that find and replace links. Moon+ splits
 * long chapters by the length of their HTML and finds a chapter's start by its anchor, so the result has to be the same to the
 * byte, with what libmobi leaves out by mistake.
 *
 * <p>All text is bytes, one character for each.
 */
final class LibmobiMarkup {

    /** {@code MOBI_ATTRVALUE_MAXSIZE}: no more than this is read of a value, or written of a link. */
    private static final int MAX_VALUE = 150;
    private static final long MAX_UINT32 = 0xFFFFFFFFL;

    private static final String FILEPOS = "filepos=";
    private static final String RECINDEX = "recindex=";
    private static final String KINDLE = "kindle:";
    private static final String KINDLE_POSITION = "kindle:pos:fid:";
    private static final String KINDLE_FLOW = "kindle:flow:";
    private static final String KINDLE_EMBED = "kindle:embed:";
    private static final String AID = "aid=";

    private LibmobiMarkup() {
    }

    /** What is found in a tag: {@code value} is that of the attribute, or the attribute as a whole. */
    record Found(int start, int end, String value) {
    }

    /** Where a link to a place in a KF8 book goes. */
    interface Kf8Targets {

        /** The name of a file with an {@code id} after it, if {@code offset} isn't 0. */
        String place(int fragment, int offset);

        /** The name of a flow, {@code null} for none. */
        @Nullable String flow(int number);

        /** The name of a picture or another resource, {@code null} for none. */
        @Nullable String resource(int number);
    }

    // ---- MOBI6 (mobi_reconstruct_links_kf7) ----

    /**
     * The text of a MOBI6 book with links as in HTML: an anchor at each place that one points to, and an address in the place
     * of each {@code filepos} and {@code recindex}. An anchor that would be inside one of those is left out.
     *
     * @param contents     the table of contents, whose links count too
     * @param resourceName the file name of a resource, by its number from 0; for one that the book doesn't have, any of the same length
     */
    static EditedBytes withMobi6Links(EditedBytes text, String contents, LongFunction<String> resourceName) {
        String html = text.bytes();
        List<Edit> links = mobi6Links(html, resourceName);
        List<Edit> edits = new ArrayList<>();
        int next = 0;
        for (long target : mobi6Targets(html, contents)) {
            while (next < links.size() && links.get(next).to() <= target) {
                edits.add(links.get(next++));
            }
            boolean inLink = next < links.size() && links.get(next).from() < target;
            if (!inLink && target <= html.length()) {
                edits.add(Edit.insert((int) target, "<a id=\"%010d\"></a>".formatted(target)));
            }
        }
        edits.addAll(links.subList(next, links.size()));
        return text.with(edits);
    }

    private static NavigableSet<Long> mobi6Targets(String html, String contents) {
        NavigableSet<Long> targets = new TreeSet<>();
        for (Found link = attribute(html, 0, "filepos", false); link != null; link = attribute(html, link.start(), "filepos", false)) {
            long target = number(link.value());
            if (target > 0 && target <= MAX_UINT32) {
                targets.add(target);
            }
        }
        for (Found link = attribute(contents, 0, "src", false); link != null; link = attribute(contents, link.start(), "src", false)) {
            targets.add(number(link.value().substring(link.value().indexOf('#') + 1))); // part00000.html#0000000000
        }
        return targets;
    }

    private static List<Edit> mobi6Links(String html, LongFunction<String> resourceName) {
        List<Edit> links = new ArrayList<>();
        for (Found link = mobi6Link(html, 0); link != null; link = mobi6Link(html, link.end())) {
            String attribute = link.value();
            int digit = 0;
            while (digit < attribute.length() && !isDigit(attribute.charAt(digit))) {
                digit++;
            }
            if (digit == attribute.length()) {
                continue;
            }
            long target = number(attribute.substring(digit));
            char kind = attribute.charAt(0);
            if (kind == 'f') {
                links.add(new Edit(link.start(), link.end(), "href=\"#%010d\"".formatted(target & MAX_UINT32)));
            } else if (kind == 'h' || kind == 'l' || kind == 'r') { // recindex, hirecindex, lorecindex
                int start = link.start() + (kind == 'r' ? 0 : 2);
                if (start > link.end() || !links.isEmpty() && start < links.getLast().to()) {
                    throw new MobiContentException("a link that overlaps the one before it");
                }
                links.add(new Edit(start, link.end(), "src=\"" + resourceName.apply(Math.max(0, target - 1)) + "\""));
            }
        }
        return links;
    }

    /** {@code mobi_search_links_kf7}: the next attribute with a link, with its name. */
    private static @Nullable Found mobi6Link(String html, int from) {
        int last = html.length() - 1;
        char border = '<';
        for (int at = from; at <= last; at++) {
            char c = html.charAt(at);
            border = c == '<' || c == '>' ? c : border;
            if (at + RECINDEX.length() <= last && (html.startsWith(FILEPOS, at) || html.startsWith(RECINDEX, at))) {
                if (border != '<') {
                    at += RECINDEX.length() - 1;
                    continue;
                }
                int start = at;
                while (start > from && !isSpace(html.charAt(start - 1)) && html.charAt(start - 1) != '<') {
                    start--;
                }
                return value(html, start, end -> isSpace(html.charAt(end)) || html.charAt(end) == '>');
            }
        }
        return null;
    }

    // ---- KF8 (mobi_reconstruct_links_kf8, mobi_strip_mobitags) ----

    /**
     * A file or flow of a KF8 book with addresses of files in the place of its links. Of several links in one tag, or in one
     * rule of a stylesheet, only the first is replaced.
     */
    static EditedBytes withKf8Links(EditedBytes text, boolean stylesheet, Kf8Targets targets) {
        String html = text.bytes();
        List<Edit> links = new ArrayList<>();
        for (Found link = kf8Link(html, 0, stylesheet, KINDLE); link != null; link = kf8Link(html, link.start(), stylesheet, KINDLE)) {
            String address = address(link.value(), targets);
            String quoted = address == null ? null : written("\"" + address + "\"");
            if (quoted == null) {
                continue;
            }
            if (!links.isEmpty() && link.start() < links.getLast().to()) {
                throw new MobiContentException("a link that overlaps the one before it");
            }
            boolean url = link.start() > 0 && html.charAt(link.start() - 1) == '(';
            links.add(new Edit(link.start(), link.end(), url ? quoted.substring(1, quoted.length() - 1) : quoted));
        }
        return text.with(links);
    }

    /** {@code null} to leave the link as it is. */
    private static @Nullable String address(String value, Kf8Targets targets) {
        String address = null;
        if (value.contains(KINDLE_POSITION)) {
            String link = value.substring(value.indexOf(KINDLE_POSITION));
            // kindle:pos:fid:0001:off:0000000000
            if (link.length() >= 34 && link.charAt(19) == ':') {
                Integer offset = base32(link.substring(24, 34));
                Integer fragment = base32(link.substring(15, 19));
                if (offset == null || fragment == null) {
                    throw new MobiContentException("a link to nowhere: " + link);
                }
                address = targets.place(fragment, offset);
            }
        } else if (value.contains(KINDLE_FLOW)) {
            String link = value.substring(value.indexOf(KINDLE_FLOW));
            // kindle:flow:0001?mime=
            if (link.length() >= 22 && link.charAt(16) == '?') {
                Integer flow = base32(link.substring(12, 16));
                address = flow == null ? null : targets.flow(flow);
            }
        } else if (value.contains(KINDLE_EMBED)) {
            String link = value.substring(value.indexOf(KINDLE_EMBED));
            // kindle:embed:0001
            if (link.length() >= 17) {
                Integer resource = base32(link.substring(13, 17));
                address = resource == null ? null : targets.resource(resource - 1);
            }
        }
        return address;
    }

    /**
     * What {@code snprintf} makes of an address: libmobi has room for {@value #MAX_VALUE} characters, but takes one more for all
     * of it, which is cut off.
     *
     * @return {@code null} for a longer one, which it doesn't write
     */
    static @Nullable String written(String address) {
        return address.length() > MAX_VALUE + 1 ? null : address.substring(0, Math.min(MAX_VALUE, address.length()));
    }

    /** {@code mobi_find_attrvalue}: the next value with {@code needle} in it, with its quotes. */
    static @Nullable Found kf8Link(String html, int from, boolean stylesheet, String needle) {
        char open = stylesheet ? '{' : '<';
        char close = stylesheet ? '}' : '>';
        int last = html.length() - 1;
        char border = close;
        for (int at = from; at <= last; at++) {
            char c = html.charAt(at);
            border = c == open || c == close ? c : border;
            if (at + needle.length() <= last && html.startsWith(needle, at)) {
                if (border != open) {
                    at += needle.length() - 1;
                    continue;
                }
                int start = at;
                while (start > from && !isSpace(html.charAt(start - 1)) && "=(".indexOf(html.charAt(start - 1)) < 0
                        && html.charAt(start - 1) != open) {
                    start--;
                }
                return value(html, start, end -> isSpace(html.charAt(end)) || html.charAt(end) == close || html.charAt(end) == ')');
            }
        }
        return null;
    }

    /** Without the {@code aid} attributes, by which a KF8 book finds its elements. Of two in one tag, the second stays. */
    static EditedBytes withoutAids(EditedBytes text) {
        String html = text.bytes();
        List<Edit> aids = new ArrayList<>();
        int last = html.length() - 1;
        char border = '>';
        int at = 0;
        while (at <= last) {
            char c = html.charAt(at);
            border = c == '<' || c == '>' ? c : border;
            if (at + AID.length() + 2 > last || !html.startsWith(AID, at)) {
                at++;
                continue;
            }
            if (border != '<') {
                at += AID.length();
                continue;
            }
            if (at > 0 && !isSpace(html.charAt(at - 1)) && html.charAt(at - 1) != '<') {
                at += AID.length() - 1;
                continue;
            }
            int quote = at + AID.length();
            if (html.charAt(quote) != '"') {
                at = quote + 1;
                continue;
            }
            int end = html.indexOf('"', quote + 1);
            if (end < 0) {
                break;
            }
            aids.add(Edit.remove(at, end + 1));
            at = end + 1;
            border = '>';
        }
        return text.with(aids);
    }

    // ---- Attributes (mobi_get_attribute_value) ----

    /**
     * The next attribute with this name from a place on, which may be inside a tag. Its value has neither quotes nor more than
     * the first {@value #MAX_VALUE} characters.
     *
     * @return where the value starts, {@code null} when there is none
     */
    static @Nullable Found attribute(String html, int from, String name, boolean onlyQuoted) {
        String needle = name + "=";
        int size = html.length() - from;
        if (size < needle.length()) {
            return null;
        }
        int at = from;
        int left = size;
        char border = 0;
        do {
            char c = html.charAt(at);
            border = c == '<' || c == '>' ? c : border;
            if (left > needle.length() + 1 && html.startsWith(needle, at)) {
                char before = left < size ? html.charAt(at - 1) : '<';
                at += needle.length();
                if (border == '>' || before != '<' && !isSpace(before)) {
                    left -= needle.length() - 1;
                    continue;
                }
                left -= needle.length();
                char quote = html.charAt(at);
                if (quote != '"' && quote != '\'') {
                    if (onlyQuoted) {
                        continue; // one less is left than there is, so the last character is never looked at
                    }
                    quote = ' ';
                } else {
                    at++;
                    left--;
                }
                int start = at;
                while (at - start < MAX_VALUE && left > 0 && html.charAt(at) != quote && html.charAt(at) != '>') {
                    at++;
                    left--;
                }
                boolean closesItself = left > 0 && html.charAt(at) == '>' && html.charAt(at - 1) == '/' && at > start;
                return new Found(start, at, html.substring(start, closesItself ? at - 1 : at));
            }
            at++;
        } while (--left > 0);
        return null;
    }

    // ---- Shared ----

    /** The text from a place up to where {@code ends} says, without the slash of a tag that closes itself. */
    private static Found value(String html, int start, IntPredicate ends) {
        int end = start;
        while (end < html.length() && end - start < MAX_VALUE && !ends.test(end)) {
            end++;
        }
        if (end < html.length() && end > start && html.charAt(end) == '>' && html.charAt(end - 1) == '/') {
            end--;
        }
        return new Found(start, end, html.substring(start, end));
    }

    /** C's {@code strtoul}: blanks, then digits as far as they go; a number with all bits set when it is too large. */
    private static long number(String text) {
        int at = 0;
        while (at < text.length() && isSpace(text.charAt(at))) {
            at++;
        }
        long value = 0;
        for (; at < text.length() && isDigit(text.charAt(at)); at++) {
            if (value > (Long.MAX_VALUE - 9) / 10) {
                return Long.MAX_VALUE;
            }
            value = value * 10 + text.charAt(at) - '0';
        }
        return value;
    }

    /** {@code mobi_base32_decode}: {@code null} for other characters than its capital letters and digits, or more than six. */
    static @Nullable Integer base32(String text) {
        int start = 0;
        while (start < text.length() && text.charAt(start) == '0') {
            start++;
        }
        if (text.length() - start > 6) {
            return null;
        }
        int value = 0;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!isDigit(c) && (c < 'A' || c > 'V')) {
                return null;
            }
            value = value * 32 + (isDigit(c) ? c - '0' : c - 'A' + 10);
        }
        return value;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** C's {@code isspace}. */
    private static boolean isSpace(char c) {
        return c == ' ' || c >= '\t' && c <= '\r';
    }
}
