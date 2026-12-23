package org.booklore.service.moonsync.matching;

import org.booklore.service.moonsync.matching.MoonMatches.Reason;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Finds the Grimmory book file for each of Moon+'s books, with readsync's strategies, thresholds and margin
 * ({@code core/matching.py}). Where it differs from readsync:
 * <ul>
 *   <li>Moon+'s file extension picks the file: a book's PDF is never a candidate for a Moon+ EPUB.</li>
 *   <li>File names also match without the phone's {@code _123} and with other spacing.</li>
 *   <li>A strategy is tried for every Moon+ book before the next one, so a book found by its title can't take the
 *       file of one found by its name. It isn't given the next best file either: another copy of <i>Dune</i> must not
 *       end up as <i>Dune Messiah</i>.</li>
 *   <li>A file the linked user can't open is never matched, but it keeps the Moon+ book that is most like it: volume 2
 *       isn't volume 1 because it is in another library.</li>
 *   <li>Of two Moon+ books that are the same file, the one with the newer {@code .po} wins.</li>
 * </ul>
 */
public final class MoonBookMatcher {

    /** Two candidates closer than this are as good as each other. */
    private static final double AMBIGUITY_MARGIN = 0.02;

    /** The last read copy first; a copy without a position comes after every one that has it. */
    private static final Comparator<MoonBookFile> NEWEST_FIRST = Comparator
            .comparing(MoonBookFile::positionModifiedAt, Comparator.nullsFirst(Comparator.<Instant>naturalOrder()))
            .thenComparing(MoonBookFile::notesModifiedAt, Comparator.nullsFirst(Comparator.<Instant>naturalOrder()))
            .reversed()
            .thenComparing(MoonBookFile::name);

    /** The primary file first, then the oldest. */
    private static final Comparator<GrimmoryBookFile> FILE_ORDER = Comparator
            .comparing(GrimmoryBookFile::primary).reversed()
            .thenComparing(GrimmoryBookFile::bookFileId);

    private final Map<String, MoonBookFile> moonBooks;
    private final List<Candidate> bookFiles;
    /** Confirmed matches, by book file. They are kept without scoring them again. */
    private final Map<Long, MoonMatch> known;

    private final Map<Long, MoonMatch> found = new LinkedHashMap<>();
    private final Map<String, Reason> unmatched = new LinkedHashMap<>();

    private MoonBookMatcher(Collection<MoonBookFile> moonBooks, Collection<GrimmoryBookFile> bookFiles, Collection<MoonMatch> known) {
        this.moonBooks = moonBooks.stream().collect(Collectors.toMap(MoonBookFile::name, Function.identity()));
        this.bookFiles = bookFiles.stream().map(file -> new Candidate(file, MatchKeys.of(file.identity()))).toList();
        this.known = known.stream().collect(Collectors.toMap(MoonMatch::bookFileId, Function.identity()));
    }

    /**
     * @param bookFiles every book file, also those the linked user can't open
     * @param known     the matches of earlier runs
     */
    public static MoonMatches match(Collection<MoonBookFile> moonBooks, Collection<GrimmoryBookFile> bookFiles, Collection<MoonMatch> known) {
        return new MoonBookMatcher(moonBooks, bookFiles, known).run();
    }

    private MoonMatches run() {
        Set<String> matchedNames = known.values().stream().map(MoonMatch::moonFileName).collect(Collectors.toSet());
        List<MoonBookFile> open = moonBooks.values().stream()
                .filter(book -> !matchedNames.contains(book.name()))
                .sorted(NEWEST_FIRST)
                .collect(Collectors.toCollection(ArrayList::new));
        for (MoonMatchStrategy strategy : MoonMatchStrategy.values()) {
            Set<Long> taken = new HashSet<>(found.keySet());
            open.removeIf(book -> decide(book, strategy, taken));
        }
        open.forEach(book -> unmatched.put(book.name(), Reason.NO_CANDIDATE));
        return new MoonMatches(List.copyOf(found.values()), unmatched);
    }

    /**
     * @param taken the book files matched by the strategies before this one
     * @return whether this strategy settled the book, with a match or without
     */
    private boolean decide(MoonBookFile book, MoonMatchStrategy strategy, Set<Long> taken) {
        List<Scored> all = candidates(book, strategy);
        if (all.isEmpty()) {
            return false;
        }
        List<Scored> candidates = all.stream().filter(candidate -> candidate.file().accessible()).toList();
        // Of two that are as good, one in a library of theirs is the user's.
        if (candidates.isEmpty() || candidates.getFirst().score() < all.getFirst().score()) {
            unmatched.put(book.name(), Reason.NO_ACCESS);
            return true;
        }
        Scored best = candidates.getFirst();
        if (candidates.size() > 1 && best.score() - candidates.get(1).score() < AMBIGUITY_MARGIN) {
            unmatched.put(book.name(), Reason.AMBIGUOUS);
            return true;
        }
        long bookFileId = best.file().bookFileId();
        if (taken.contains(bookFileId) || strategy != MoonMatchStrategy.FILE_NAME && hasLiveMatch(bookFileId)) {
            unmatched.put(book.name(), Reason.ALREADY_LINKED);
            return true;
        }
        // Newer books come first, so whoever has the file from this strategy already is newer than this one.
        if (found.containsKey(bookFileId) || !isNewerThanKnown(book, bookFileId)) {
            unmatched.put(book.name(), Reason.OLDER_COPY);
            return true;
        }
        if (hasLiveMatch(bookFileId)) {
            unmatched.put(known.get(bookFileId).moonFileName(), Reason.OLDER_COPY);
        }
        found.put(bookFileId, new MoonMatch(book.name(), bookFileId, strategy, best.score()));
        return true;
    }

    private List<Scored> candidates(MoonBookFile book, MoonMatchStrategy strategy) {
        MatchKeys moon = MatchKeys.of(BookIdentity.ofMoonFile(book.name()));
        List<Scored> scored = bookFiles.stream()
                .filter(candidate -> moon.extension().equals(candidate.keys().extension()))
                .map(candidate -> new Scored(candidate, strategy.score(moon, candidate.keys())))
                .filter(candidate -> candidate.score() >= strategy.threshold())
                .sorted(Comparator.comparingDouble(Scored::score).reversed())
                .toList();
        return onePerBook(strategy == MoonMatchStrategy.FILE_NAME ? preferTheWholeName(moon, scored) : scored);
    }

    /** {@code Dune_2.epub} is the file of that name if there is one, and only otherwise a copy of {@code Dune.epub}. */
    private static List<Scored> preferTheWholeName(MatchKeys moon, List<Scored> candidates) {
        List<Scored> sameName = candidates.stream()
                .filter(scored -> scored.candidate().keys().fileName().equals(moon.fileName()))
                .toList();
        return sameName.isEmpty() ? candidates : sameName;
    }

    /**
     * All the files of one book that are left score the same: titles are the book's, and two files in different folders
     * can have one name. The primary one stands for the book, or else the oldest.
     */
    private static List<Scored> onePerBook(List<Scored> candidates) {
        Map<Long, Scored> byBook = new LinkedHashMap<>();
        for (Scored candidate : candidates) {
            byBook.merge(candidate.file().bookId(), candidate, (a, b) -> FILE_ORDER.compare(a.file(), b.file()) <= 0 ? a : b);
        }
        return List.copyOf(byBook.values());
    }

    /** A match whose Moon+ file is gone is open to any other file; it stays as it is until one matches. */
    private boolean hasLiveMatch(long bookFileId) {
        MoonMatch match = known.get(bookFileId);
        return match != null && moonBooks.containsKey(match.moonFileName());
    }

    private boolean isNewerThanKnown(MoonBookFile book, long bookFileId) {
        return !hasLiveMatch(bookFileId)
                || NEWEST_FIRST.compare(book, moonBooks.get(known.get(bookFileId).moonFileName())) < 0;
    }

    private record Candidate(GrimmoryBookFile file, MatchKeys keys) {
    }

    private record Scored(Candidate candidate, double score) {
        GrimmoryBookFile file() {
            return candidate.file();
        }
    }
}
