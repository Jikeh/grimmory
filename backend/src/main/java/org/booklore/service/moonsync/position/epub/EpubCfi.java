package org.booklore.service.moonsync.position.epub;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * An EPUB CFI taken apart: the steps to the spine's {@code itemref} in the package document, and the steps in the
 * file it names, to one place (then {@code start} and {@code end} are the same) or to both ends of a range.
 * It says nothing about whether those places exist ({@link ChapterCfi} finds them).
 *
 * <p>Temporal and spatial offsets, text assertions and side bias are read over: they don't say where in a text
 * something is.
 */
public record EpubCfi(List<Step> spine, List<Step> start, List<Step> end, boolean range) {

    /**
     * One step: {@code /4[body]} or {@code /3:128}.
     *
     * @param index  even for an element, odd for the text between two
     * @param offset the characters into that text, {@code null} when the step has none
     */
    public record Step(int index, @Nullable String id, @Nullable Integer offset) {

        boolean element() {
            return index % 2 == 0;
        }
    }

    /** Before the first element: there is one whether or not the file has a head. */
    private static final Step FILE_START = new Step(0, null, null);
    private static final Pattern WHOLE = Pattern.compile("epubcfi\\((.*)\\)", Pattern.DOTALL);
    /** An assertion's content: any character but {@code ]}, or an escaped one. Possessive, or a long one overflows the stack. */
    private static final String ASSERTION = "\\[((?:\\^.|[^]^])*+)]";
    /** A step: its number and id, and the offsets that can follow them (in text, time or a picture) with an assertion. */
    private static final Pattern STEP = Pattern.compile(
            "/(\\d{1,9})(?:" + ASSERTION + ")?(?::(\\d{1,9}))?(?:~[\\d.]+)?(?:@[\\d.]+:[\\d.]+)?(?:" + ASSERTION + ")?",
            Pattern.DOTALL);
    /** The id at the start of an id assertion, before a parameter such as {@code ;s=b}. */
    private static final Pattern ID = Pattern.compile("(?:\\^.|[^^;])*+", Pattern.DOTALL);

    /**
     * Empty for anything that isn't a CFI into one spine file. One that only names the file, as Grimmory's reader has it for
     * the pages of a book with a fixed layout, leads to its start.
     */
    public static Optional<EpubCfi> parse(@Nullable String cfi) {
        Matcher whole = WHOLE.matcher(cfi == null ? "" : cfi.strip());
        if (!whole.matches()) {
            return Optional.empty();
        }
        // The path, then a range's start and end; each split where the CFI enters the spine file.
        List<List<List<Step>>> parts = new ArrayList<>(List.of(newPart()));
        String text = whole.group(1);
        Matcher step = STEP.matcher(text);
        int at = 0;
        while (at < text.length()) {
            char c = text.charAt(at);
            if (c == ',') {
                parts.add(newPart());
                at++;
            } else if (c == '!') {
                parts.getLast().add(new ArrayList<>());
                at++;
            } else if (step.region(at, text.length()).lookingAt()) {
                parts.getLast().getLast().add(step(step));
                at = step.end();
            } else {
                return Optional.empty();
            }
        }
        boolean range = parts.size() == 3;
        if (parts.size() == 1 && parts.getFirst().size() == 1 && !parts.getFirst().getFirst().isEmpty()) {
            parts.getFirst().add(List.of(FILE_START));
        }
        if (parts.size() != 1 && !range || parts.getFirst().size() != 2 || parts.stream().skip(1).anyMatch(p -> p.size() != 1)) {
            return Optional.empty();
        }
        List<Step> spine = parts.getFirst().get(0);
        List<Step> path = parts.getFirst().get(1);
        List<Step> start = range ? join(path, parts.get(1).getFirst()) : List.copyOf(path);
        List<Step> end = range ? join(path, parts.get(2).getFirst()) : start;
        return start.isEmpty() || end.isEmpty() ? Optional.empty()
                : Optional.of(new EpubCfi(List.copyOf(spine), start, end, range));
    }

    /**
     * Whether a CFI is surely one that Grimmory's KOReader sync made: it has an offset into an element ({@code /4/20:35}), which
     * Grimmory's reader never writes. Such a CFI is no place to go by. The element is often another than KOReader was at,
     * thousands of characters off, and Grimmory's reader can't open most of them. KOReader sync makes some without an offset,
     * too, that only name a paragraph: see {@link MoonCfiConverter#leadsToAPlace}.
     */
    public static boolean isFromKoreader(@Nullable String cfi) {
        return parse(cfi).filter(place -> !place.range()).map(place -> place.start().getLast())
                .filter(step -> step.element() && step.offset() != null).isPresent();
    }

    /** Whether it names one element of the file: a picture that is alone on a page, or what KOReader sync found. */
    boolean isElement() {
        return !range && start.getLast().element() && !isWholeFile();
    }

    /** Whether it starts at an element, not at a character of a text. */
    boolean startsAtElement() {
        return !start.isEmpty() && start.getLast().element();
    }

    /** Whether it only names the file, and nothing in it. */
    boolean isWholeFile() {
        return !range && start.equals(List.of(FILE_START));
    }

    private static List<List<Step>> newPart() {
        return new ArrayList<>(List.of(new ArrayList<>()));
    }

    private static List<Step> join(List<Step> path, List<Step> rest) {
        return Stream.concat(path.stream(), rest.stream()).toList();
    }

    private static Step step(Matcher step) {
        Matcher id = ID.matcher(step.group(2) == null ? "" : step.group(2));
        return new Step(Integer.parseInt(step.group(1)), id.lookingAt() && id.end() > 0 ? unescape(id.group()) : null,
                step.group(3) == null ? null : Integer.valueOf(step.group(3)));
    }

    private static String unescape(String text) {
        return text.replaceAll("(?s)\\^(.)", "$1");
    }

    /**
     * The CFI of a place in a spine file.
     *
     * @param spineSteps {@link EpubPackage#spineCfi}
     * @param steps      {@link ChapterCfi#point} or {@link ChapterCfi#range}
     */
    public static String write(String spineSteps, String steps) {
        return "epubcfi(" + spineSteps + "!" + steps + ")";
    }

    /** An id as an assertion writes it. */
    public static String escape(String id) {
        return id.replaceAll("[\\[\\]^,();=]", "^$0");
    }
}
