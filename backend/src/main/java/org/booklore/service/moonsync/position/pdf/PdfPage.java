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

    /** What a highlight covers: one box for each line, or part of one. */
    public List<PdfRect> boxes(Range range) {
        List<PdfRect> boxes = new ArrayList<>();
        PdfRect line = null;
        for (PdfCharacter character : text.characters().subList(range.first(), range.last() + 1)) {
            if (!PdfPageText.isLetter(character.code()) || character.right() <= character.left() || character.top() <= character.bottom()) {
                continue;
            }
            PdfRect box = box(character);
            if (line != null && isOnLine(line, box)) {
                line = line.with(box);
                continue;
            }
            if (line != null) {
                boxes.add(line);
            }
            line = box;
        }
        if (line != null) {
            boxes.add(line);
        }
        return boxes;
    }

    /** Also for a raised figure, or a comma. But not for the next column, or the next line, which starts further left. */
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
