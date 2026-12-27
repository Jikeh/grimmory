package org.booklore.model.dto.moonsync;

import org.booklore.model.enums.MoonHighlightProblem;

import java.util.List;

/**
 * What a sync did with a book's highlights. Each is counted once; those that were the same on both sides already aren't, unless
 * they were only just recognized.
 *
 * @param added    made in Grimmory
 * @param changed  changed in Grimmory as they were in Moon+
 * @param replaced the same, but they had been changed in Grimmory, too, before that
 * @param kept     changed on both sides, and Grimmory's is the newer one
 * @param paired   were on both sides before they were ever synced
 * @param leftOut  how many of Moon+'s didn't come to Grimmory
 * @param examples the first of those
 */
public record MoonHighlightChanges(int added, int changed, int replaced, int kept, int paired, int leftOut, List<LeftOut> examples) {

    /** @param text the start of the highlighted text */
    public record LeftOut(String text, MoonHighlightProblem problem) {
    }
}
