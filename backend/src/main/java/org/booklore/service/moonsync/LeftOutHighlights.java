package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonHighlightChanges.LeftOut;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder;

import java.util.ArrayList;
import java.util.List;

/** The highlights that didn't come to the other side, for the history. */
final class LeftOutHighlights {

    private static final int EXAMPLES = 20;
    private static final int LONGEST_EXAMPLE = 100;

    private final List<LeftOut> all = new ArrayList<>();

    void add(String text, MoonHighlightFinder.Failure failure) {
        add(text, switch (failure) {
            case OTHER_TEXT -> MoonHighlightProblem.OTHER_TEXT;
            case NO_PLACE -> MoonHighlightProblem.NO_PLACE;
        });
    }

    void add(String text, MoonHighlightProblem problem) {
        all.add(new LeftOut(start(text.replace('\n', ' '), LONGEST_EXAMPLE), problem));
    }

    int count() {
        return all.size();
    }

    boolean has(MoonHighlightProblem problem) {
        return all.stream().anyMatch(one -> one.problem() == problem);
    }

    List<LeftOut> examples() {
        return all.stream().limit(EXAMPLES).toList();
    }

    /** Not half a character, which can't be stored. */
    static String start(String text, int longest) {
        if (text.length() <= longest) {
            return text;
        }
        return text.substring(0, Character.isHighSurrogate(text.charAt(longest - 1)) ? longest - 1 : longest);
    }
}
