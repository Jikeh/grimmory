package org.booklore.service.moonsync.matching;

import org.booklore.service.moonsync.matching.MoonMatches.Reason;

import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Finds the Grimmory book file for each of Moon+'s books, by file name only: a book that isn't linked is better than one
 * linked to the wrong file. readsync also compares titles and authors, which takes <i>Dune Messiah</i> for <i>Dune</i>.
 * <ul>
 *   <li>The names have to be equal to the letter, except that the phone's may end in a number: {@code Dune_230.epub} is
 *       {@code Dune.epub}, unless Grimmory has a {@code Dune_230.epub}. A match made before that file came is undone.</li>
 *   <li>A name that several books have is not matched.</li>
 *   <li>A file the linked user can't open is never matched, but it keeps the Moon+ book of its name: volume 2 isn't
 *       volume 1 because it is in another library.</li>
 *   <li>Of two Moon+ books that are the same file, the one with the newer {@code .po} wins.</li>
 * </ul>
 */
public final class MoonBookMatcher {

    /** The number some files carry on the phone, before the extension. */
    private static final Pattern COPY_NUMBER = Pattern.compile("_\\d+(?=\\.[^.]*$)");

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
    private final Map<String, List<GrimmoryBookFile>> bookFilesByName;
    /** Confirmed matches that still hold, by book file. They stay, whatever the files are called by now. */
    private final Map<Long, MoonMatch> known;
    private final List<MoonMatch> outdated;

    private final Map<Long, MoonMatch> found = new LinkedHashMap<>();
    private final Map<String, Reason> unmatched = new LinkedHashMap<>();

    private MoonBookMatcher(Collection<MoonBookFile> moonBooks, Collection<GrimmoryBookFile> bookFiles, Collection<MoonMatch> known) {
        this.moonBooks = moonBooks.stream().collect(Collectors.toMap(MoonBookFile::name, Function.identity()));
        this.bookFilesByName = bookFiles.stream().collect(Collectors.groupingBy(GrimmoryBookFile::fileName));
        Map<Long, String> namesById = bookFiles.stream().collect(Collectors.toMap(GrimmoryBookFile::bookFileId, GrimmoryBookFile::fileName));
        Map<Boolean, List<MoonMatch>> byOutdated = known.stream()
                .collect(Collectors.partitioningBy(match -> isOutdated(match, namesById.get(match.bookFileId()))));
        this.outdated = byOutdated.get(true);
        this.known = byOutdated.get(false).stream().collect(Collectors.toMap(MoonMatch::bookFileId, Function.identity()));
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
        moonBooks.values().stream()
                .filter(book -> !matchedNames.contains(book.name()))
                .sorted(NEWEST_FIRST)
                .forEach(this::decide);
        return new MoonMatches(List.copyOf(found.values()), unmatched, outdated);
    }

    /** Whether the match ignored the number of the phone's file, and Grimmory has the file with that number by now. */
    private boolean isOutdated(MoonMatch match, String bookFileName) {
        String withoutNumber = withoutCopyNumber(match.moonFileName());
        return !withoutNumber.equals(match.moonFileName()) && withoutNumber.equals(bookFileName)
                && bookFilesByName.containsKey(match.moonFileName());
    }

    private void decide(MoonBookFile book) {
        List<GrimmoryBookFile> sameName = filesNamedLike(book.name());
        if (sameName.isEmpty()) {
            unmatched.put(book.name(), Reason.NO_CANDIDATE);
            return;
        }
        // Of two books with one name, the one in a library of theirs is the user's.
        List<GrimmoryBookFile> candidates = onePerBook(sameName.stream().filter(GrimmoryBookFile::accessible).toList());
        if (candidates.size() != 1) {
            unmatched.put(book.name(), candidates.isEmpty() ? Reason.NO_ACCESS : Reason.AMBIGUOUS);
            return;
        }
        long bookFileId = candidates.getFirst().bookFileId();
        // Newer books come first, so whoever has the file from this run already is newer than this one.
        if (found.containsKey(bookFileId) || !isNewerThanKnown(book, bookFileId)) {
            unmatched.put(book.name(), Reason.OLDER_COPY);
            return;
        }
        if (hasLiveMatch(bookFileId)) {
            unmatched.put(known.get(bookFileId).moonFileName(), Reason.OLDER_COPY);
        }
        found.put(bookFileId, new MoonMatch(book.name(), bookFileId));
    }

    /** {@code Dune_2.epub} is the file of that name if there is one, and only otherwise a copy of {@code Dune.epub}. */
    private List<GrimmoryBookFile> filesNamedLike(String moonFileName) {
        List<GrimmoryBookFile> sameName = bookFilesByName.get(moonFileName);
        return sameName != null ? sameName : bookFilesByName.getOrDefault(withoutCopyNumber(moonFileName), List.of());
    }

    private static String withoutCopyNumber(String fileName) {
        return COPY_NUMBER.matcher(fileName).replaceFirst("");
    }

    /** Two files of one book can have one name, in different folders. The primary one stands for the book, or else the oldest. */
    private static List<GrimmoryBookFile> onePerBook(List<GrimmoryBookFile> files) {
        Map<Long, GrimmoryBookFile> byBook = new LinkedHashMap<>();
        for (GrimmoryBookFile file : files) {
            byBook.merge(file.bookId(), file, (a, b) -> FILE_ORDER.compare(a, b) <= 0 ? a : b);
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
}
