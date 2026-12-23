package org.booklore.service.moonsync.matching;

/**
 * readsync's ways to tell that two books are the same ({@code core/matching.py}), strongest first: the first one that
 * finds a candidate decides.
 */
public enum MoonMatchStrategy {

    /** Kept from readsync, but it never matches: Moon+'s files carry no ISBN. */
    ISBN(1.0) {
        @Override
        double score(MatchKeys moon, MatchKeys grimmory) {
            return moon.isbn() != null && !moon.isbn().isEmpty() && moon.isbn().equals(grimmory.isbn()) ? 1 : 0;
        }
    },

    /**
     * The same file name, whatever the case and the number of spaces. Unlike readsync, also without the {@code _123}
     * Moon+'s copy may end in; the caller prefers a file that has the number too ({@link MoonBookMatcher}).
     */
    FILE_NAME(1.0) {
        @Override
        double score(MatchKeys moon, MatchKeys grimmory) {
            return grimmory.fileName().equals(moon.fileName()) || grimmory.fileName().equals(moon.fileNameWithoutCopyNumber()) ? 1 : 0;
        }
    },

    TITLE_AUTHOR(1.0) {
        @Override
        double score(MatchKeys moon, MatchKeys grimmory) {
            if (!sameText(moon.title(), grimmory.title())) {
                return 0;
            }
            return moon.author() == null || grimmory.author() == null || sameText(moon.author(), grimmory.author()) ? 1 : 0;
        }
    },

    FUZZY_TITLE_AUTHOR(0.90) {
        @Override
        double score(MatchKeys moon, MatchKeys grimmory) {
            if (moon.title() == null || grimmory.title() == null) {
                return 0;
            }
            if (moon.author() == null || grimmory.author() == null) {
                return similarity(moon.title(), grimmory.title());
            }
            double author = 0.3 * similarity(moon.author(), grimmory.author());
            // Most authors differ too much for any title to make up for it, and titles take longer to compare.
            double best = 0.7 + author;
            return best < threshold() ? best : 0.7 * similarity(moon.title(), grimmory.title()) + author;
        }
    };

    private final double threshold;

    MoonMatchStrategy(double threshold) {
        this.threshold = threshold;
    }

    /** From 0 to 1. Exact from the threshold on; a lower one only says that it is too low. */
    abstract double score(MatchKeys moon, MatchKeys grimmory);

    /** The lowest score that counts as the same book. */
    double threshold() {
        return threshold;
    }

    /** A text of punctuation only has nothing left to compare, so it equals no other. */
    private static boolean sameText(String a, String b) {
        return a != null && !a.isEmpty() && a.equals(b);
    }

    private static double similarity(String a, String b) {
        return FuzzyRatio.weighted(a, b) / 100.0;
    }
}
