package org.booklore.service.moonsync.matching;

import org.booklore.model.enums.MoonNameMatch;
import org.booklore.service.moonsync.matching.MoonMatches.Reason;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Finds the Grimmory book file for each of Moon+'s books, by file name only: a book that isn't linked is better than one
 * linked to the wrong file. readsync also compares titles and authors, which takes <i>Dune Messiah</i> for <i>Dune</i>.
 * <ul>
 *   <li>The names have to be equal to the letter, with two exceptions, and a file of exactly the name comes first:
 *       <ul>
 *         <li>The phone's can be the one that Moon+ gives a download from Grimmory's catalog, see {@link MoonDownloadName}.</li>
 *         <li>It may end in a number. {@code Dune_230.epub} is a copy of {@code Dune.epub} only as long as nothing says that it is
 *             another volume: a {@code Dune_230.epub} in Grimmory, or a {@code Dune.epub} in Moon+'s folder. A match made before is
 *             undone then.</li>
 *       </ul></li>
 *   <li>A name that several books have is not matched, unless the linked user can open only one of them. Of several that
 *       would only get the name as a download, the one that Moon+ is known to have downloaded is taken.</li>
 *   <li>A file the linked user can't open is never matched, but it keeps the Moon+ book of its name: volume 2 isn't
 *       volume 1 because it is in another library.</li>
 *   <li>Of several copies of one file, the one that Moon+ downloaded last wins, then the one with the exact name, and then the one with the newer
 *       {@code .po}.</li>
 *   <li>A match by the exact name stays while its Moon+ file is there, whatever the book file is called later, unless Moon+ has the file as a download
 *       since.</li>
 *   <li>A match by the name of a download stays, too, unless Moon+ has downloaded another file under that name since.</li>
 *   <li>A file that Grimmory made, and Moon+ never wrote to, only keeps its match until the phone turns out to have the book under
 *       another name. If Moon+ has just downloaded the book under this one, that is the one it has.</li>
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
    private final Map<String, List<GrimmoryBookFile>> bookFilesByDownloadName = new HashMap<>();
    /** Matches of earlier runs that still hold, by book file. */
    private final Map<Long, MoonMatch> known;
    private final List<MoonMatch> undone;

    private final Map<Long, MoonMatch> found = new LinkedHashMap<>();
    private final Map<String, Reason> unmatched = new LinkedHashMap<>();
    private final Map<String, Long> otherCopies = new LinkedHashMap<>();

    private MoonBookMatcher(Collection<MoonBookFile> moonBooks, Collection<GrimmoryBookFile> bookFiles, Collection<MoonMatch> known) {
        this.moonBooks = moonBooks.stream().collect(Collectors.toMap(MoonBookFile::name, Function.identity()));
        this.bookFilesByName = bookFiles.stream().collect(Collectors.groupingBy(GrimmoryBookFile::fileName));
        bookFiles.forEach(file -> file.downloadNames().forEach(name -> bookFilesByDownloadName.computeIfAbsent(name, _ -> new ArrayList<>()).add(file)));
        Map<Long, GrimmoryBookFile> filesById = bookFiles.stream().collect(Collectors.toMap(GrimmoryBookFile::bookFileId, Function.identity()));
        Map<Boolean, List<MoonMatch>> byWrong = known.stream()
                // Renamed since, the book file can have exactly this name by now.
                .map(match -> filesById.containsKey(match.bookFileId()) && match.moonFileName().equals(filesById.get(match.bookFileId()).fileName())
                        ? new MoonMatch(match.moonFileName(), match.bookFileId(), MoonNameMatch.EXACT) : match)
                .collect(Collectors.partitioningBy(match -> switch (match.by()) {
                    case EXACT -> false;
                    case DOWNLOAD -> isReplacedByAnotherDownload(match.moonFileName(), filesById.get(match.bookFileId()));
                    case NUMBER_IGNORED -> isOtherVolume(match.moonFileName());
                }));
        this.undone = byWrong.get(true);
        this.known = byWrong.get(false).stream().collect(Collectors.toMap(MoonMatch::bookFileId, Function.identity()));
    }

    /**
     * @param bookFiles every book file, also those the linked user can't open
     * @param known     the matches of earlier runs
     */
    public static MoonMatches match(Collection<MoonBookFile> moonBooks, Collection<GrimmoryBookFile> bookFiles, Collection<MoonMatch> known) {
        return new MoonBookMatcher(moonBooks, bookFiles, known).run();
    }

    /** Whether a file can have a name on the phone. Only {@link #match} knows whether it is that file: others can have the name, too. */
    public static boolean canBe(String moonFileName, GrimmoryBookFile file) {
        return nameMatch(moonFileName, file) != null;
    }

    /** How a name on the phone can be a file's, or null when it can't. */
    private static @Nullable MoonNameMatch nameMatch(String moonFileName, GrimmoryBookFile file) {
        if (file.fileName().equals(moonFileName)) {
            return MoonNameMatch.EXACT;
        }
        if (file.downloadNames().contains(MoonDownloadName.withoutRandomNumber(moonFileName))) {
            return MoonNameMatch.DOWNLOAD;
        }
        return file.fileName().equals(withoutNumber(moonFileName)) ? MoonNameMatch.NUMBER_IGNORED : null;
    }

    private MoonMatches run() {
        Set<String> matchedNames = known.values().stream().map(MoonMatch::moonFileName).collect(Collectors.toSet());
        moonBooks.values().stream()
                .filter(book -> !matchedNames.contains(book.name()))
                .sorted(Comparator.comparing((MoonBookFile book) -> !isLastDownload(book)).thenComparing(MoonBookFile::madeHere)
                        .thenComparing(book -> bestMatch(book.name())).thenComparing(NEWEST_FIRST))
                .forEach(this::decide);
        // The phone's file without the number can be linked to another book file than the one of that name.
        otherCopies.values().removeIf(bookFileId -> !found.containsKey(bookFileId) && fileOfMatch(bookFileId) == null);
        Set<Long> unforeseen = found.values().stream().filter(this::isUnforeseen).map(MoonMatch::bookFileId).collect(Collectors.toSet());
        return new MoonMatches(List.copyOf(found.values()), unmatched, otherCopies, unforeseen, undone);
    }

    /** {@link MoonMatches#unforeseen} */
    private boolean isUnforeseen(MoonMatch match) {
        return match.by() == MoonNameMatch.DOWNLOAD
                && (!isWholeName(match.moonFileName()) || filesNamed(match.moonFileName()).stream().filter(GrimmoryBookFile::accessible).count() > 1);
    }

    private void decide(MoonBookFile book) {
        List<GrimmoryBookFile> named = filesNamed(book.name());
        if (named.isEmpty()) {
            // One made here can have the name that the book had until its title was changed.
            unmatched.put(book.name(), isLeftOver(book) ? Reason.LEFT_OVER : Reason.NO_CANDIDATE);
            return;
        }
        MoonNameMatch best = bestMatch(book.name());
        // Of two books with one name, the one in a library of theirs is the user's.
        List<GrimmoryBookFile> accessible = named.stream().filter(GrimmoryBookFile::accessible).toList();
        List<GrimmoryBookFile> withBest = accessible.stream().filter(file -> nameMatch(book.name(), file) == best).toList();
        // When only files that they can't open have the name, it can still be one that their Moon+ is known to have got under it.
        List<GrimmoryBookFile> candidates = onePerBook(book.name(), !withBest.isEmpty() ? withBest
                : accessible.stream().filter(file -> isDownloadedAs(book.name(), file)).toList());
        if (best == MoonNameMatch.NUMBER_IGNORED && isOtherVolume(book.name())) {
            unmatched.put(book.name(), Reason.OTHER_COPY);
            if (candidates.size() == 1) {
                otherCopies.put(book.name(), candidates.getFirst().bookFileId());
            }
            return;
        }
        if (best == MoonNameMatch.DOWNLOAD && candidates.size() > 1 && isWholeName(book.name())) {
            List<GrimmoryBookFile> downloaded = candidates.stream().filter(file -> isDownloadedAs(book.name(), file)).toList();
            candidates = downloaded.isEmpty() ? candidates : downloaded;
        }
        if (book.madeHere()) {
            candidates = candidates.stream().filter(file -> book.madeFor().equals(file.bookFileId())).toList();
            if (candidates.isEmpty() || isLeftOver(book)) {
                unmatched.put(book.name(), Reason.LEFT_OVER);
                return;
            }
        }
        if (candidates.size() != 1) {
            unmatched.put(book.name(), candidates.isEmpty() ? Reason.NO_ACCESS : Reason.AMBIGUOUS);
            return;
        }
        long bookFileId = candidates.getFirst().bookFileId();
        MoonNameMatch by = nameMatch(book.name(), candidates.getFirst());
        // The last download comes first, then better names and newer books, so whoever has the file from this run already is a better copy than this one.
        if (found.containsKey(bookFileId) || !isBetterThanKnown(book, by, candidates.getFirst())) {
            addOtherCopy(book.name(), bookFileId);
            return;
        }
        MoonBookFile before = fileOfMatch(bookFileId);
        if (before != null && before.madeHere()) {
            unmatched.put(before.name(), Reason.LEFT_OVER);
        } else if (before != null) {
            addOtherCopy(before.name(), bookFileId);
        }
        found.put(bookFileId, new MoonMatch(book.name(), bookFileId, by));
    }

    /** Whether the book that Grimmory made a file for has another one. Those made here come last, so that is known by then. */
    private boolean isLeftOver(MoonBookFile book) {
        return book.madeHere() && (found.containsKey(book.madeFor()) || known.containsKey(book.madeFor()));
    }

    /** Every file that can have a name on the phone. */
    private List<GrimmoryBookFile> filesNamed(String moonFileName) {
        return Stream.of(bookFilesByName.get(moonFileName), bookFilesByDownloadName.get(MoonDownloadName.withoutRandomNumber(moonFileName)),
                bookFilesByName.get(withoutNumber(moonFileName))).filter(Objects::nonNull).flatMap(List::stream).distinct().toList();
    }

    /** The best way in which a name on the phone is that of any file; the last one when it is none's. */
    private MoonNameMatch bestMatch(String moonFileName) {
        return filesNamed(moonFileName).stream().map(file -> nameMatch(moonFileName, file)).min(Comparator.naturalOrder()).orElse(MoonNameMatch.NUMBER_IGNORED);
    }

    private void addOtherCopy(String moonFileName, long bookFileId) {
        unmatched.put(moonFileName, Reason.OTHER_COPY);
        otherCopies.put(moonFileName, bookFileId);
    }

    /** Whether Moon+ has downloaded another file under the name since, which is the one that the phone has now. */
    private boolean isReplacedByAnotherDownload(String moonFileName, @Nullable GrimmoryBookFile linked) {
        return isWholeName(moonFileName) && linked != null && !isDownloadedAs(moonFileName, linked)
                && filesNamed(moonFileName).stream().anyMatch(file -> file.accessible() && isDownloadedAs(moonFileName, file));
    }

    /** Whether the phone can have only one download of the name. Long ones get a random number, so it can have several that Grimmory can't tell apart. */
    private static boolean isWholeName(String moonFileName) {
        return MoonDownloadName.isWhole(MoonDownloadName.withoutRandomNumber(moonFileName));
    }

    /** Whether Moon+ is known to have downloaded a file under the name, and that isn't exactly the name of another one. */
    private boolean isLastDownload(MoonBookFile book) {
        String moonFileName = book.name();
        List<GrimmoryBookFile> named = filesNamed(moonFileName);
        return named.stream().noneMatch(file -> file.fileName().equals(moonFileName))
                && named.stream().anyMatch(file -> file.accessible() && isOnPhoneAsDownload(book, file));
    }

    /** Not one from long ago that only Grimmory has made a file for: it can have been cancelled, or be gone from the phone. */
    private static boolean isOnPhoneAsDownload(MoonBookFile book, GrimmoryBookFile file) {
        return isDownloadedAs(book.name(), file) && (file.download().isRecent() || !book.madeHere());
    }

    private static boolean isDownloadedAs(String moonFileName, GrimmoryBookFile file) {
        return MoonDownloadName.withoutRandomNumber(moonFileName).equals(file.downloadedAs());
    }

    private static String withoutNumber(String fileName) {
        return COPY_NUMBER.matcher(fileName).replaceFirst("");
    }

    /** Whether a name that ends in a number is not that of a copy: Grimmory has it too, or Moon+'s folder the one without. */
    private boolean isOtherVolume(String moonFileName) {
        return bookFilesByName.containsKey(moonFileName) || moonBooks.containsKey(withoutNumber(moonFileName));
    }

    /**
     * Two files of one book can have one name, in different folders, or as downloads. The one that was downloaded under it stands for
     * the book, or else the primary one, or the oldest.
     */
    private static List<GrimmoryBookFile> onePerBook(String moonFileName, List<GrimmoryBookFile> files) {
        Comparator<GrimmoryBookFile> order = Comparator.<GrimmoryBookFile, Boolean>comparing(file -> !isDownloadedAs(moonFileName, file)).thenComparing(FILE_ORDER);
        Map<Long, GrimmoryBookFile> byBook = new LinkedHashMap<>();
        for (GrimmoryBookFile file : files) {
            byBook.merge(file.bookId(), file, (a, b) -> order.compare(a, b) <= 0 ? a : b);
        }
        return List.copyOf(byBook.values());
    }

    /** Moon+'s file of the match that a book file had before this run, or null without one, or when it is gone. */
    private @Nullable MoonBookFile fileOfMatch(long bookFileId) {
        MoonMatch match = known.get(bookFileId);
        return match == null ? null : moonBooks.get(match.moonFileName());
    }

    /**
     * A match whose Moon+ file is gone is open to any other file, and so is one whose file was made here, unless Moon+ has downloaded the book under that name, and
     * nobody has read in another copy since. It stays as it is until one matches.
     */
    private boolean isBetterThanKnown(MoonBookFile book, MoonNameMatch by, GrimmoryBookFile file) {
        MoonBookFile before = fileOfMatch(file.bookFileId());
        if (before == null) {
            return true;
        }
        boolean isDownload = isOnPhoneAsDownload(book, file);
        if (isDownload != isOnPhoneAsDownload(before, file)) {
            // The phone's last copy of the book, whatever an older one is called.
            return isDownload;
        }
        if (before.madeHere()) {
            return !isDownloadedAs(before.name(), file) || file.download().isBeforeReading(book);
        }
        int comparison = by.compareTo(known.get(file.bookFileId()).by());
        return comparison < 0 || comparison == 0 && by != MoonNameMatch.EXACT && NEWEST_FIRST.compare(book, before) < 0;
    }
}
