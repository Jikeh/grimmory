package org.booklore.service.moonsync.position.pdf;

import org.booklore.service.moonsync.position.pdf.PdfPageText.Range;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A page's text, and where it is on the page.
 *
 * @param left of what is shown of the page (its crop box), in the coordinates of {@link PdfCharacter}
 * @param top  the same
 */
public record PdfPage(PdfPageText text, double left, double top) {

    /** How much of the lower of two boxes has to be beside the other. */
    private static final double SAME_LINE = 0.5;
    /** How many times as high as the highest letter after it a drop cap is at least. A capital before small letters without any that reach up has about 1.5. */
    private static final double TALL = 1.9;
    /** At most, as with a quotation mark. */
    private static final int DROP_CAP_LETTERS = 2;

    /** What a highlight covers: one box for each line, or part of one. */
    public List<PdfRect> boxes(Range range) {
        List<PdfRect> boxes = new ArrayList<>();
        List<PdfRect> line = new ArrayList<>();
        PdfRect around = null;
        for (PdfCharacter character : text.characters().subList(range.first(), range.last() + 1)) {
            if (!PdfPageText.isLetter(character.code()) || character.right() <= character.left() || character.top() <= character.bottom()) {
                continue;
            }
            PdfRect box = box(character);
            if (around != null && !(isOnLine(around, box) && box.x() + box.width() > line.getLast().x())) {
                boxes.addAll(ofLine(line));
                line.clear();
                around = null;
            }
            line.add(box);
            around = around == null ? box : around.with(box);
        }
        boxes.addAll(ofLine(line));
        return boxes;
    }

    /** One box, but for a drop cap, which reaches down into the next lines: the whole line would cover those, too. */
    private static List<PdfRect> ofLine(List<PdfRect> letters) {
        for (int caps = 1; caps <= DROP_CAP_LETTERS && caps < letters.size(); caps++) {
            List<PdfRect> first = letters.subList(0, caps);
            List<PdfRect> rest = letters.subList(caps, letters.size());
            if (highest(first) > TALL * highest(rest)) {
                return List.of(around(first), around(rest));
            }
        }
        return letters.isEmpty() ? List.of() : List.of(around(letters));
    }

    private static double highest(List<PdfRect> letters) {
        return letters.stream().mapToDouble(PdfRect::height).max().orElse(0);
    }

    private static PdfRect around(List<PdfRect> letters) {
        return letters.stream().reduce(PdfRect::with).orElseThrow();
    }

    /** Also for a raised figure, or a comma. But not for the next column. The next line starts further left, also beside a drop cap. */
    private static boolean isOnLine(PdfRect line, PdfRect next) {
        double overlap = Math.min(line.y() + line.height(), next.y() + next.height()) - Math.max(line.y(), next.y());
        boolean isNear = next.x() - line.x() - line.width() < 3 * line.height();
        return overlap > SAME_LINE * Math.min(line.height(), next.height()) && next.x() + next.width() > line.x() && isNear;
    }

    private PdfRect box(PdfCharacter character) {
        return new PdfRect(character.left() - left, top - character.top(), character.right() - character.left(), character.top() - character.bottom());
    }

    /**
     * The passage that a highlight covers.
     *
     * @param boxes as the reader stores them
     * @return empty when there is no text in them, or when it isn't one passage: then there is more between its first and its last letter
     */
    public Optional<Range> passage(List<PdfRect> boxes) {
        int first = -1;
        int last = -1;
        int inside = 0;
        for (int i = 0; i < text.characters().size(); i++) {
            if (isCovered(i, boxes)) {
                first = first < 0 ? i : first;
                last = i;
                inside++;
            }
        }
        if (first < 0) {
            return Optional.empty();
        }
        int between = (int) text.characters().subList(first, last + 1).stream().filter(each -> PdfPageText.isLetter(each.code())).count();
        return between == inside ? Optional.of(new Range(first, last)) : Optional.empty();
    }

    private boolean isCovered(int i, List<PdfRect> boxes) {
        PdfCharacter character = text.characters().get(i);
        if (!PdfPageText.isLetter(character.code())) {
            return false;
        }
        PdfRect box = box(character);
        return boxes.stream().anyMatch(each -> each.contains(box.x() + box.width() / 2, box.y() + box.height() / 2));
    }
}
