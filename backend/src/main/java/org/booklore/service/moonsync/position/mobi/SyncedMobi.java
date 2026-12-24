package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.EpubContentException;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.MoonHtml;
import org.booklore.service.moonsync.position.epub.SyncedBook;
import org.booklore.service.moonsync.position.epub.WrittenText;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A MOBI-family book as Moon+ and Grimmory's reader each have it, for {@code MoonCfiConverter}. Both cut the same text of the
 * book into HTML and change it in their own ways: Moon+'s library rewrites the links ({@link LibmobiFiles}), the reader puts
 * in anchors and takes out page breaks ({@link MobiBook}), and then writes out and parses its HTML twice
 * ({@link ReaderTree}). Each remembers which byte of the book's text is where, and that is how a place in one is found in
 * the other.
 *
 * <p>A KF8 book has the same files on both sides. Of a MOBI6 book, Moon+ has a single file, which is cut here where the
 * reader's sections start.
 *
 * <p>Not thread-safe.
 */
public final class SyncedMobi implements SyncedBook {

    /** Characters that both sides have, as places in HTML with a line feed for each line end. */
    private record Shared(int reader, int moon, int length) {

        int readerEnd() {
            return reader + length;
        }
    }

    /**
     * A section in Moon+'s HTML.
     *
     * @param file      which has it
     * @param firstByte where it starts in the file as the library made it, before that was put into UTF-8
     */
    private record Place(int file, int firstByte, Part part) {
    }

    private final MobiBook reader;
    private final MobiTextDecoder encoding;
    private final EpubPackage moonFiles;
    private final List<EditedBytes> moonHtml;
    private final List<Place> places;
    private final List<Part> parts;
    /** Of a MOBI6 book, whose sections are all in it. */
    private final @Nullable String onlyFile;
    private final Map<Integer, Boolean> hasPlaces = new HashMap<>();

    private SyncedMobi(MobiSource source) {
        this.reader = MobiBook.of(source);
        this.encoding = source.decoder();
        LibmobiFiles files = LibmobiFiles.of(source);
        this.moonFiles = EpubPackage.ofMobi(files, LibmobiFiles.PACKAGE);
        this.moonHtml = files.html();
        this.onlyFile = reader.format() == MobiBook.Format.MOBI6 ? moonFiles.spineContent(0) : null;
        this.places = onlyFile == null ? reader.sections().stream().map(section -> new Place(section.index(), 0, Part.whole(section.index()))).toList()
                : placesIn(onlyFile);
        this.parts = places.stream().map(Place::part).toList();
    }

    /**
     * @throws MobiContentException when the book can't be read, or Moon+'s library makes something of it that isn't known
     */
    public static SyncedMobi read(Path path) {
        try {
            return MobiSource.read(path, SyncedMobi::new);
        } catch (EpubContentException e) {
            throw new MobiContentException("can't read what Moon+ has of " + path.getFileName(), e);
        }
    }

    private List<Place> placesIn(String file) {
        List<Place> found = new ArrayList<>();
        TextBytes bytes = new TextBytes(file, encoding);
        int original = 0;
        int firstByte = 0;
        int start = 0;
        for (MobiSection section : reader.sections()) {
            original += section.size();
            boolean last = section.index() == reader.sections().size() - 1;
            int nextByte = last ? moonHtml.getFirst().bytes().length() : moonHtml.getFirst().startOf(original);
            int end = last ? Integer.MAX_VALUE : bytes.characterAt(nextByte);
            found.add(new Place(0, firstByte, new Part(start, end, section.index())));
            firstByte = nextByte;
            start = end;
        }
        return found;
    }

    @Override
    public EpubPackage moonFiles() {
        return moonFiles;
    }

    @Override
    public List<Part> partsOf(int file) {
        return onlyFile == null ? List.of(parts.get(file)) : parts;
    }

    @Override
    public int sectionCount() {
        return places.size();
    }

    @Override
    public String cfi(int section) {
        return reader.sections().get(section).cfi();
    }

    @Override
    public String href(int section) {
        return "";
    }

    @Override
    public long size(int section) {
        return reader.sections().get(section).size();
    }

    @Override
    public boolean hasPlaces(int section) {
        return hasPlaces.computeIfAbsent(section, i -> reader.hasPlaces(reader.sections().get(i)));
    }

    @Override
    public Optional<Section> section(int number) {
        MobiSection section = reader.sections().get(number);
        Place place = places.get(number);
        String file;
        try {
            file = onlyFile == null ? moonFiles.spineContent(place.file()) : onlyFile;
        } catch (EpubContentException e) {
            return Optional.empty();
        }
        String moon = file.substring(place.part().start(), Math.min(file.length(), place.part().end()));
        WrittenText inReader = new WrittenText(section.html(), List.of());
        List<Shared> shared = shared(section, place, moon, inReader);
        ReaderTree.Traced traced = ReaderTree.traced(section.html(), !section.xml(), section.drawings());
        List<MoonHtml.TextRun> runs = traced.runs().stream().flatMap(run -> inMoon(run, inReader, shared).stream()).toList();
        return Optional.of(new Section(traced.text(), new WrittenText(moon, runs), hasPlaces(number)));
    }

    /** What of a section's HTML is from the same bytes of the book as some of Moon+'s. */
    private List<Shared> shared(MobiSection section, Place place, String moon, WrittenText inReader) {
        List<Shared> shared = new ArrayList<>();
        WrittenText inMoon = new WrittenText(moon, List.of());
        TextBytes readerBytes = new TextBytes(section.html(), encoding);
        TextBytes moonBytes = new TextBytes(moon, encoding);
        List<EditedBytes.Copy> theirs = moonHtml.get(place.file()).copies();
        int next = 0;
        for (EditedBytes.Copy ours : section.copies()) {
            while (next < theirs.size() && theirs.get(next).originalEnd() <= ours.from()) {
                next++;
            }
            for (int i = next; i < theirs.size() && theirs.get(i).from() < ours.originalEnd(); i++) {
                EditedBytes.Copy copy = theirs.get(i);
                int from = Math.max(ours.from(), copy.from());
                int to = Math.min(ours.originalEnd(), copy.originalEnd());
                int readerStart = readerBytes.characterAt(ours.at() + from - ours.from());
                int readerEnd = readerBytes.characterAt(ours.at() + to - ours.from());
                int moonStart = moonBytes.characterAt(copy.at() + from - copy.from() - place.firstByte());
                int length = inReader.position(readerEnd) - inReader.position(readerStart);
                int moonAt = inMoon.position(moonStart);
                // Not where bytes weren't valid, so that they are other characters on one side.
                if (inReader.html().regionMatches(inReader.position(readerStart), inMoon.html(), moonAt, length)) {
                    shared.add(new Shared(inReader.position(readerStart), moonAt, length));
                }
            }
        }
        return shared;
    }

    /** A piece of the section's text where Moon+'s HTML has it, {@code -1} for what isn't from the book's text. */
    private static List<MoonHtml.TextRun> inMoon(MoonHtml.TextRun run, WrittenText reader, List<Shared> shared) {
        List<MoonHtml.TextRun> runs = new ArrayList<>();
        WrittenText.Stretch whole = new WrittenText.Stretch(run, 0);
        int at = 0;
        for (int i = run.start() < 0 ? shared.size() : firstAfter(shared, run.start()); i < shared.size() && shared.get(i).reader() < run.end(); i++) {
            Shared both = shared.get(i);
            int from = Math.max(run.start(), both.reader());
            int to = Math.min(run.end(), both.readerEnd());
            int start = reader.plainOffset(whole, from);
            int end = reader.plainOffset(whole, to);
            if (start > at) {
                runs.add(new MoonHtml.TextRun(-1, -1, run.text().substring(at, start)));
            }
            if (end > start) {
                int shift = both.moon() - both.reader();
                runs.add(new MoonHtml.TextRun(from + shift, to + shift, run.text().substring(start, end)));
            }
            at = Math.max(at, end);
        }
        if (at < run.text().length()) {
            runs.add(new MoonHtml.TextRun(-1, -1, run.text().substring(at)));
        }
        return runs;
    }

    /** The first one that ends after a place. */
    private static int firstAfter(List<Shared> shared, int place) {
        int low = 0;
        int high = shared.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (shared.get(middle).readerEnd() <= place) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }
}
