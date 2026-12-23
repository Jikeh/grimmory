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
 *   <li>Of the Moon+ books that are the same file, the one with exactly its name wins, whenever it was read: a numbered
 *       one can be another volume. Without it, the numbered one with the newer {@code .po} wins.</li>
 *   <li>A match by the exact name stays while its Moon+ file is there, whatever the book file is called later.</li>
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
    /** Matches of earlier runs that still hold, by book file. */
    private final Map<Long, MoonMatch> known;
    private final List<MoonMatch> undone;

    private final Map<Long, MoonMatch> found = new LinkedHashMap<>();
    private final Map<String, Reason> unmatched = new LinkedHashMap<>();

    private MoonBookMatcher(Collection<MoonBookFile> moonBooks, Collection<GrimmoryBookFile> bookFiles, Collection<MoonMatch> known) {
        this.moonBooks = moonBooks.stream().collect(Collectors.toMap(MoonBookFile::name, Function.identity()));
        this.bookFilesByName = bookFiles.stream().collect(Collectors.groupingBy(GrimmoryBookFile::fileName));
        Map<Long, String> namesById = bookFiles.stream().collect(Collectors.toMap(GrimmoryBookFile::bookFileId, GrimmoryBookFile::fileName));
        this.undone = known.stream().filter(match -> hasFileOfItsOwn(match, namesById.get(match.bookFileId()))).toList();
        this.known = known.stream().filter(match -> !undone.contains(match)).collect(Collectors.toMap(MoonMatch::bookFileId, Function.identity()));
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
                .sorted(Comparator.comparing((MoonBookFile book) -> !hasExactName(book)).thenComparing(NEWEST_FIRST))
                .forEach(this::decide);
        return new MoonMatches(List.copyOf(found.values()), unmatched, undone);
    }

    /** Whether the number was ignored for the match, and by now Grimmory has another file whose name has it. */
    private boolean hasFileOfItsOwn(MoonMatch match, String matchedFileName) {
        return match.numberIgnored() && bookFilesByName.containsKey(match.moonFileName())
                && !match.moonFileName().equals(matchedFileName);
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
        // The best books come first, so whoever has the file from this run already is better than this one.
        if (found.containsKey(bookFileId) || !isBetterThanKnown(book, bookFileId)) {
            unmatched.put(book.name(), Reason.OTHER_COPY);
            return;
        }
        if (hasLiveMatch(bookFileId)) {
            unmatched.put(known.get(bookFileId).moonFileName(), Reason.OTHER_COPY);
        }
        found.put(bookFileId, new MoonMatch(book.name(), bookFileId, !hasExactName(book)));
    }

    /** {@code Dune_2.epub} is the file of that name if there is one, and only otherwise a copy of {@code Dune.epub}. */
    private List<GrimmoryBookFile> filesNamedLike(String moonFileName) {
        List<GrimmoryBookFile> sameName = bookFilesByName.get(moonFileName);
        return sameName != null ? sameName
                : bookFilesByName.getOrDefault(COPY_NUMBER.matcher(moonFileName).replaceFirst(""), List.of());
    }

    private boolean hasExactName(MoonBookFile book) {
        return bookFilesByName.containsKey(book.name());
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

    private boolean isBetterThanKnown(MoonBookFile book, long bookFileId) {
        if (!hasLiveMatch(bookFileId)) {
            return true;
        }
        MoonMatch match = known.get(bookFileId);
        return match.numberIgnored()
                && (hasExactName(book) || NEWEST_FIRST.compare(book, moonBooks.get(match.moonFileName())) < 0);
    }
}
