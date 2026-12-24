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
 *   <li>The names have to be equal to the letter, except that the phone's may end in a number. {@code Dune_230.epub} is
 *       a copy of {@code Dune.epub} only as long as nothing says that it is another volume: a {@code Dune_230.epub} in
 *       Grimmory, or a {@code Dune.epub} in Moon+'s folder. A match made before is undone then.</li>
 *   <li>A name that several books have is not matched, unless the linked user can open only one of them.</li>
 *   <li>A file the linked user can't open is never matched, but it keeps the Moon+ book of its name: volume 2 isn't
 *       volume 1 because it is in another library.</li>
 *   <li>Of several copies of one file, the one with the newer {@code .po} wins.</li>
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
    private final Map<String, Long> otherCopies = new LinkedHashMap<>();

    private MoonBookMatcher(Collection<MoonBookFile> moonBooks, Collection<GrimmoryBookFile> bookFiles, Collection<MoonMatch> known) {
        this.moonBooks = moonBooks.stream().collect(Collectors.toMap(MoonBookFile::name, Function.identity()));
        this.bookFilesByName = bookFiles.stream().collect(Collectors.groupingBy(GrimmoryBookFile::fileName));
        Map<Long, String> namesById = bookFiles.stream().collect(Collectors.toMap(GrimmoryBookFile::bookFileId, GrimmoryBookFile::fileName));
        Map<Boolean, List<MoonMatch>> byOtherVolume = known.stream()
                // Renamed since, the book file can have exactly this name by now.
                .map(match -> match.moonFileName().equals(namesById.get(match.bookFileId()))
                        ? new MoonMatch(match.moonFileName(), match.bookFileId(), false) : match)
                .collect(Collectors.partitioningBy(match -> match.numberIgnored() && isOtherVolume(match.moonFileName())));
        this.undone = byOtherVolume.get(true);
        this.known = byOtherVolume.get(false).stream().collect(Collectors.toMap(MoonMatch::bookFileId, Function.identity()));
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
        // The phone's file without the number can be linked to another book file than the one of that name.
        otherCopies.values().removeIf(bookFileId -> !found.containsKey(bookFileId) && !hasLiveMatch(bookFileId));
        return new MoonMatches(List.copyOf(found.values()), unmatched, otherCopies, undone);
    }

    private void decide(MoonBookFile book) {
        boolean numberIgnored = !bookFilesByName.containsKey(book.name());
        List<GrimmoryBookFile> sameName = bookFilesByName.getOrDefault(numberIgnored ? withoutNumber(book.name()) : book.name(), List.of());
        if (sameName.isEmpty()) {
            unmatched.put(book.name(), Reason.NO_CANDIDATE);
            return;
        }
        // Of two books with one name, the one in a library of theirs is the user's.
        List<GrimmoryBookFile> candidates = onePerBook(sameName.stream().filter(GrimmoryBookFile::accessible).toList());
        if (numberIgnored && isOtherVolume(book.name())) {
            unmatched.put(book.name(), Reason.OTHER_COPY);
            if (candidates.size() == 1) {
                otherCopies.put(book.name(), candidates.getFirst().bookFileId());
            }
            return;
        }
        if (candidates.size() != 1) {
            unmatched.put(book.name(), candidates.isEmpty() ? Reason.NO_ACCESS : Reason.AMBIGUOUS);
            return;
        }
        long bookFileId = candidates.getFirst().bookFileId();
        // Newer books come first, so whoever has the file from this run already is a newer copy than this one.
        if (found.containsKey(bookFileId) || !isBetterThanKnown(book, numberIgnored, bookFileId)) {
            addOtherCopy(book.name(), bookFileId);
            return;
        }
        if (hasLiveMatch(bookFileId)) {
            addOtherCopy(known.get(bookFileId).moonFileName(), bookFileId);
        }
        found.put(bookFileId, new MoonMatch(book.name(), bookFileId, numberIgnored));
    }

    private void addOtherCopy(String moonFileName, long bookFileId) {
        unmatched.put(moonFileName, Reason.OTHER_COPY);
        otherCopies.put(moonFileName, bookFileId);
    }

    private static String withoutNumber(String fileName) {
        return COPY_NUMBER.matcher(fileName).replaceFirst("");
    }

    /** Whether a name that ends in a number is not that of a copy: Grimmory has it too, or Moon+'s folder the one without. */
    private boolean isOtherVolume(String moonFileName) {
        return bookFilesByName.containsKey(moonFileName) || moonBooks.containsKey(withoutNumber(moonFileName));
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

    private boolean isBetterThanKnown(MoonBookFile book, boolean numberIgnored, long bookFileId) {
        if (!hasLiveMatch(bookFileId)) {
            return true;
        }
        MoonMatch match = known.get(bookFileId);
        return match.numberIgnored()
                && (!numberIgnored || NEWEST_FIRST.compare(book, moonBooks.get(match.moonFileName())) < 0);
    }
}
