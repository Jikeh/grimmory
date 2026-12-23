package org.booklore.service.moonsync.matching;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * How alike two texts are, from 0 to 100: rapidfuzz's {@code fuzz.WRatio}, which readsync's 90% threshold was chosen
 * for. Texts are expected normalized ({@link TitleText#normalize}).
 */
final class FuzzyRatio {

    private static final double UNBASE_SCALE = 0.95;

    private FuzzyRatio() {
    }

    static double weighted(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) {
            return 0;
        }
        double lengthA = a.codePointCount(0, a.length());
        double lengthB = b.codePointCount(0, b.length());
        double lengthRatio = Math.max(lengthA, lengthB) / Math.min(lengthA, lengthB);
        double plain = ratio(a, b);
        if (lengthRatio < 1.5) {
            return Math.max(plain, wordRatio(a, b) * UNBASE_SCALE);
        }
        double partialScale = lengthRatio <= 8.0 ? 0.9 : 0.6;
        return Math.max(Math.max(plain, partialRatio(a, b) * partialScale),
                partialWordRatio(a, b) * UNBASE_SCALE * partialScale);
    }

    private static double ratio(String a, String b) {
        int[] codePoints = b.codePoints().toArray();
        return new Pattern(a.codePoints().toArray()).ratio(codePoints, 0, codePoints.length);
    }

    /** The best {@link #ratio} of the shorter text with any part of the longer one. */
    private static double partialRatio(String a, String b) {
        int[] first = a.codePoints().toArray();
        int[] second = b.codePoints().toArray();
        if (first.length == second.length) {
            return Math.max(bestWindow(first, second), bestWindow(second, first));
        }
        return first.length < second.length ? bestWindow(first, second) : bestWindow(second, first);
    }

    private static double bestWindow(int[] shorter, int[] longer) {
        if (shorter.length == 0) {
            return longer.length == 0 ? 100 : 0;
        }
        Pattern pattern = new Pattern(shorter);
        double best = 0;
        // Windows cut short by the start of the longer text, then whole ones, then those cut short by its end.
        for (int start = 1 - shorter.length; start < longer.length && best < 100; start++) {
            int from = Math.max(start, 0);
            int to = Math.min(start + shorter.length, longer.length);
            // A window that moves an unknown character over the edge can't beat the one before or after it.
            if (pattern.contains(longer[to == longer.length ? from : to - 1])) {
                best = Math.max(best, pattern.ratio(longer, from, to));
            }
        }
        return best;
    }

    /** {@code token_ratio}: the words sorted, or only those that aren't in both. */
    private static double wordRatio(String a, String b) {
        Words words = new Words(a, b);
        return Math.max(wordSetRatio(words), ratio(words.sortedA, words.sortedB));
    }

    private static double wordSetRatio(Words words) {
        if (!words.common.isEmpty() && (words.onlyA.isEmpty() || words.onlyB.isEmpty())) {
            return 100;
        }
        int[] onlyA = join(words.onlyA).codePoints().toArray();
        int[] onlyB = join(words.onlyB).codePoints().toArray();
        int common = join(words.common).codePoints().toArray().length;
        int separator = common == 0 ? 0 : 1;
        int withA = common + separator + onlyA.length;
        int withB = common + separator + onlyB.length;
        double best = similarity(new Pattern(onlyA).distance(onlyB, 0, onlyB.length), withA + withB);
        if (common == 0) {
            return best;
        }
        return Math.max(best, Math.max(
                similarity(separator + onlyA.length, common + withA),
                similarity(separator + onlyB.length, common + withB)));
    }

    /** {@code partial_token_ratio}. */
    private static double partialWordRatio(String a, String b) {
        Words words = new Words(a, b);
        if (!words.common.isEmpty()) {
            return 100;
        }
        return Math.max(partialRatio(words.sortedA, words.sortedB), partialRatio(join(words.onlyA), join(words.onlyB)));
    }

    private static double similarity(int distance, int length) {
        return length == 0 ? 100 : 100 - 100.0 * distance / length;
    }

    private static String join(Collection<String> words) {
        return String.join(" ", words);
    }

    private static final class Words {
        final String sortedA;
        final String sortedB;
        final Set<String> common;
        final Set<String> onlyA;
        final Set<String> onlyB;

        Words(String a, String b) {
            String[] wordsA = a.split(" ");
            String[] wordsB = b.split(" ");
            Arrays.sort(wordsA);
            Arrays.sort(wordsB);
            sortedA = String.join(" ", wordsA);
            sortedB = String.join(" ", wordsB);
            onlyA = new TreeSet<>(Arrays.asList(wordsA));
            onlyB = new TreeSet<>(Arrays.asList(wordsB));
            common = new TreeSet<>(onlyA);
            common.retainAll(onlyB);
            onlyA.removeAll(common);
            onlyB.removeAll(common);
        }
    }

    /**
     * One text, prepared for finding its longest common subsequence with many others: Hyyrö's bit-parallel
     * algorithm, one bit per character. A library has thousands of titles, too many for the textbook table.
     */
    private static final class Pattern {
        private final int length;
        private final int blocks;
        private final Map<Integer, long[]> positions = new HashMap<>();

        Pattern(int[] text) {
            length = text.length;
            blocks = (length + Long.SIZE - 1) / Long.SIZE;
            for (int i = 0; i < length; i++) {
                positions.computeIfAbsent(text[i], _ -> new long[blocks])[i / Long.SIZE] |= 1L << i;
            }
        }

        boolean contains(int character) {
            return positions.containsKey(character);
        }

        double ratio(int[] other, int from, int to) {
            int total = length + to - from;
            // rapidfuzz scales to 0..1 first; the order matters for a score right at the threshold.
            return total == 0 ? 100 : (1 - (double) distance(other, from, to) / total) * 100;
        }

        /** Characters to delete and insert to turn one text into the other. */
        int distance(int[] other, int from, int to) {
            return length + to - from - 2 * commonSubsequence(other, from, to);
        }

        private int commonSubsequence(int[] other, int from, int to) {
            long[] state = new long[blocks];
            Arrays.fill(state, -1L);
            for (int i = from; i < to; i++) {
                long[] matches = positions.get(other[i]);
                if (matches == null) {
                    continue;
                }
                long carry = 0;
                for (int block = 0; block < blocks; block++) {
                    long before = state[block];
                    long matched = before & matches[block];
                    long sum = before + matched;
                    long carryOut = Long.compareUnsigned(sum, before) < 0 ? 1 : 0;
                    long withCarry = sum + carry;
                    carryOut |= Long.compareUnsigned(withCarry, sum) < 0 ? 1 : 0;
                    state[block] = withCarry | (before - matched);
                    carry = carryOut;
                }
            }
            int count = 0;
            for (int block = 0; block < blocks; block++) {
                int bits = Math.min(Long.SIZE, length - block * Long.SIZE);
                long mask = bits == Long.SIZE ? -1L : (1L << bits) - 1;
                count += Long.bitCount(~state[block] & mask);
            }
            return count;
        }
    }
}
