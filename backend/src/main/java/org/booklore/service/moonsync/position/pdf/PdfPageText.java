package org.booklore.service.moonsync.position.pdf;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The text of a PDF page, and how Moon+ counts it. Moon+ gives a highlight's place as the numbers of its first and last character on the page. Its PDF library
 * has the same text in the same order as PDFium, but not the same number of characters. What makes the difference was worked out from a phone's highlights
 * (moon-format-reference.md, "Moon+'s count of characters and PDFium's"):
 *
 * <ul>
 * <li>a hyphen at the end of a line is the hyphen, the blanks after it and {@code \r\n}, where PDFium has one character;
 * <li>every blank of the content counts, where PDFium leaves out repeated ones;
 * <li>a gap after a blank counts as one more if it is wider than {@link #GAP} of the font's size;
 * <li>a ligature is as many characters as the font says, where PDFium always spells it out;
 * <li>no line ends after a drop cap.
 * </ul>
 */
public final class PdfPageText {

    /** Of the font's size. The widest gap that didn't count had 0.168 of it, and the narrowest that did 0.172. */
    private static final double GAP = 0.17;
    private static final double GAP_UNCERTAINTY = 0.003;
    /** What PDFium has for a hyphen that a word was divided with. */
    private static final int LINE_END_HYPHEN = 2;
    private static final int DROP_CAP = 2;

    private final List<PdfCharacter> characters;
    /** Moon+'s number of each character. */
    private final int[] numbers;
    /** From this character on, the numbers can be wrong. */
    private final int certainUpTo;
    /** The characters that aren't blank, for finding a text, and where each is in {@link #characters}. */
    private final String letters;
    private final int[] places;

    /** The first and the last character of a passage, which belongs to it, as PDFium or as Moon+ counts them. */
    public record Range(int first, int last) {
    }

    public static PdfPageText of(List<PdfCharacter> characters, List<PdfLetter> content) {
        return new PdfPageText(characters, content);
    }

    private PdfPageText(List<PdfCharacter> characters, List<PdfLetter> content) {
        this.characters = List.copyOf(characters);
        StringBuilder found = new StringBuilder();
        List<Integer> at = new ArrayList<>();
        for (int i = 0; i < characters.size(); i++) {
            String key = key(characters.get(i).code());
            found.append(key);
            for (int n = 0; n < key.length(); n++) {
                at.add(i);
            }
        }
        this.letters = found.toString();
        this.places = at.stream().mapToInt(Integer::intValue).toArray();
        this.numbers = new int[characters.size()];
        this.certainUpTo = count(Content.of(content));
    }

    /**
     * What stands before each letter of the content.
     *
     * @param letters  as {@link PdfPageText#letters}
     * @param before   blanks before each
     * @param gaps     what is left between the last of these and the letter, in parts of its size; NaN if that isn't on the same line
     * @param begins   whether it is the first of its glyph
     * @param dropCaps whether the glyph before is a drop cap that this one stands next to
     */
    private record Content(String letters, List<Integer> before, List<Double> gaps, List<Boolean> begins, List<Boolean> dropCaps, int blanksAtEnd) {

        static Content of(List<PdfLetter> content) {
            StringBuilder letters = new StringBuilder();
            List<Integer> before = new ArrayList<>();
            List<Double> gaps = new ArrayList<>();
            List<Boolean> begins = new ArrayList<>();
            List<Boolean> dropCaps = new ArrayList<>();
            int blanks = 0;
            PdfLetter last = null;
            for (PdfLetter glyph : content) {
                if (glyph.isBlank()) {
                    blanks += glyph.text().length();
                    last = glyph;
                    continue;
                }
                boolean isSameLine = last != null && Math.abs(glyph.baseline() - last.baseline()) < 1;
                double gap = isSameLine ? (glyph.x() - last.x() - last.width()) / glyph.size() : Double.NaN;
                boolean isAfterDropCap = last != null && isDropCap(last, glyph);
                boolean isFirst = true;
                for (int i = 0; i < glyph.text().length(); i++) {
                    String key = key(glyph.text().charAt(i));
                    for (int n = 0; n < key.length(); n++) {
                        letters.append(key.charAt(n));
                        before.add(isFirst ? blanks : 0);
                        gaps.add(isFirst ? gap : Double.NaN);
                        // A character that stands for several letters is one for Moon+, but each character of a glyph counts.
                        begins.add(n == 0);
                        dropCaps.add(isFirst && isAfterDropCap);
                        isFirst = false;
                    }
                }
                blanks = 0;
                last = glyph;
            }
            return new Content(letters.toString(), before, gaps, begins, dropCaps, blanks);
        }

        private static boolean isDropCap(PdfLetter cap, PdfLetter next) {
            return cap.size() > DROP_CAP * next.size() && next.x() > cap.x() && next.baseline() <= cap.baseline() + 1 && next.baseline() > cap.baseline() - cap.size();
        }
    }

    /** @return the first character whose number isn't certain */
    private int count(Content content) {
        if (!content.letters().equals(letters)) {
            // PDFium left something out, or has it in another order. Its own numbers are still good enough to tell which of several places is the nearest.
            Arrays.setAll(numbers, i -> i);
            return 0;
        }
        int certain = characters.size();
        int number = 0;
        int letter = 0;
        int i = 0;
        while (i < characters.size()) {
            int code = characters.get(i).code();
            String key = key(code);
            if (!key.isEmpty()) {
                numbers[i++] = content.begins().get(letter) ? number++ : number - 1;
                letter += key.length();
                if (code == LINE_END_HYPHEN) {
                    number += 2 + (letter < content.before().size() ? content.before().get(letter) : content.blanksAtEnd());
                }
                continue;
            }
            int blanks = 0;
            int lineEnds = 0;
            int next = i;
            while (next < characters.size() && key(characters.get(next).code()).isEmpty()) {
                if (characters.get(next).code() == '\r' || characters.get(next).code() == '\n') {
                    lineEnds++;
                } else {
                    blanks++;
                }
                numbers[next] = number + next - i;
                next++;
            }
            boolean isInside = letter < content.before().size();
            int inContent = isInside ? content.before().get(letter) : content.blanksAtEnd();
            if (inContent > 0 && blanks > inContent && lineEnds == 0 && isInside) {
                double gap = content.gaps().get(letter);
                if (Double.isNaN(gap) || Math.abs(gap - GAP) < GAP_UNCERTAINTY) {
                    certain = Math.min(certain, next);
                }
                number += gap > GAP ? inContent + 1 : inContent;
            } else if (inContent == 0 && lineEnds > 0 && isInside && content.dropCaps().get(letter)) {
                blanks = 0;
                lineEnds = 0;
            } else {
                number += inContent > 0 ? inContent : blanks;
            }
            number += lineEnds;
            i = next;
        }
        return certain;
    }

    public List<PdfCharacter> characters() {
        return characters;
    }

    /**
     * Where a highlight of Moon+'s is. Its text decides; where the page has that more than once, the one nearest to Moon+'s start is meant.
     *
     * @param text  as Moon+ gives it
     * @param start Moon+'s number of its first character
     * @return the characters of it that aren't blank, and all between them; empty when the page doesn't have the text
     */
    public Optional<Range> find(String text, int start) {
        // A hyphen that a word was divided with is followed by a line's end, but is the same letter.
        String wanted = lettersOf(text);
        if (wanted.isEmpty()) {
            return Optional.empty();
        }
        int leadingBlanks = (int) text.codePoints().takeWhile(code -> key(code).isEmpty()).count();
        Range best = null;
        for (int at = letters.indexOf(wanted); at >= 0; at = letters.indexOf(wanted, at + 1)) {
            Range range = new Range(places[at], places[at + wanted.length() - 1]);
            if (best == null || distance(range, start + leadingBlanks) < distance(best, start + leadingBlanks)) {
                best = range;
            }
        }
        return Optional.ofNullable(best);
    }

    private int distance(Range range, int start) {
        return Math.abs(numbers[range.first()] - start);
    }

    /**
     * Moon+'s numbers of a passage.
     *
     * @return empty when they aren't certain: Moon+ highlights by these numbers alone, so it would mark other letters
     */
    public Optional<Range> inMoon(Range range) {
        return range.last() < certainUpTo ? Optional.of(new Range(numbers[range.first()], numbers[range.last()])) : Optional.empty();
    }

    /** Whether a passage can start or end with it. */
    static boolean isLetter(int code) {
        return !key(code).isEmpty();
    }

    /** The text of a passage, with the hyphens and line ends that it has in a book. */
    public String text(Range range) {
        StringBuilder text = new StringBuilder();
        characters.subList(range.first(), range.last() + 1).forEach(each -> text.append(each.code() == LINE_END_HYPHEN ? "-\r\n" : Character.toString(each.code())));
        return text.toString();
    }

    static boolean isBlank(int code) {
        return code == ' ' || code == '\t' || code == 0xA0;
    }

    /** What both libraries have of a text, whether it is Moon+'s or PDFium's. */
    public static String lettersOf(String text) {
        return text.codePoints().mapToObj(PdfPageText::key).collect(Collectors.joining());
    }

    /** What both libraries have of a character: nothing of a blank or a line's end, and a ligature's letters. */
    private static String key(int code) {
        if (code == LINE_END_HYPHEN || code == 0xFFFE) {
            return "-";
        }
        if (isBlank(code) || Character.isWhitespace(code) || !Character.isValidCodePoint(code)) {
            return "";
        }
        return Normalizer.normalize(Character.toString(code), Normalizer.Form.NFKD).replace(" ", "");
    }
}
