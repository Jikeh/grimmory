package org.booklore.model.dto.moonsync;

import org.booklore.model.enums.MoonHighlightProblem;

import java.util.List;

/**
 * What a sync did with a book's highlights, in one direction. Each is counted once; those that were the same on both sides already
 * aren't, unless they were only just recognized.
 *
 * @param added    made on the other side
 * @param changed  changed there as they were on this one
 * @param replaced the same, but they had been changed there, too, before that
 * @param kept     changed on both sides, and there later, so they stay there as they are
 * @param paired   were on both sides before they were ever synced; only to Grimmory
 * @param leftOut  how many didn't come to the other side
 * @param examples the first of those
 */
public record MoonHighlightChanges(int added, int changed, int replaced, int kept, int paired, int leftOut, List<LeftOut> examples) {

    /** To Moon+, where none had been changed. */
    public static MoonHighlightChanges sent(int added, int changed, int leftOut, List<LeftOut> examples) {
        return new MoonHighlightChanges(added, changed, 0, 0, 0, leftOut, examples);
    }

    /** @param text the start of the highlighted text */
    public record LeftOut(String text, MoonHighlightProblem problem) {
    }
}
