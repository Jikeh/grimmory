package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonChapterText.ChunkPosition;
import org.booklore.service.moonsync.position.epub.MoonChapterText.PictureOfFile;
import org.booklore.service.moonsync.position.epub.MoonPlaceTrace.Failure;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;

import org.jsoup.nodes.Element;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * What is written at a place in a book: by Moon+'s coordinates in the text that Moon+ shows, and by a CFI in the text that
 * Grimmory's reader has. The two are looked up apart from each other, without {@link MoonCfiConverter}, so that comparing
 * them says whether both sides are at the same passage. That each text is what the app shows is checked elsewhere: Moon+'s in
 * {@link MoonChapterTextDeviceTest} and {@link MoonMobiDeviceTest}, the reader's in {@link ReaderCaptureTest} and
 * {@code MobiReaderCaptureTest}.
 */
public final class Passages {

    /** In visible characters: long enough that it isn't found by chance in the line before or after. */
    private static final int COMPARED = 40;
    private static final int TRIES = 20;
    /** A section that there is none of. */
    private static final int NOT_IN_BOOK = -1;
    /** In visible characters: more than a number of a page, or the like. A few more would do for some other text to have the same letters in the same order. */
    private static final int HIDDEN = 40;
    /** In characters of a file: how much is looked through for text that isn't hidden. */
    private static final int FAR = 5000;
    private static final Set<Failure> NOT_IN_LIST = Set.of(Failure.NO_CHAPTER, Failure.BOOK_UNSUPPORTED);

    private final SyncedBook book;
    private final MoonChapterAssembly assembly;
    private final Map<Integer, Optional<MoonChapterText>> chapters = new HashMap<>();
    private final Map<Integer, ChapterText> files = new HashMap<>();
    /** By section. */
    private final Map<Integer, List<Integer>> chaptersWith = new HashMap<>();
    /** By section and offset, whether Moon+ shows the character. */
    private final Map<Integer, Map<Integer, Boolean>> inMoon = new HashMap<>();

    private Passages(SyncedBook book) {
        this.book = book;
        this.assembly = MoonChapterAssembly.of(book);
    }

    public static Passages of(Path book) {
        return new Passages(SyncedBooks.read(book));
    }

    /** Why Moon+'s chapters of the book aren't known, if so. */
    public Optional<String> unsupportedReason() {
        return assembly.unsupportedReason();
    }

    /** Empty when Moon+ has no such chapter. */
    public Optional<MoonChapterText> chapter(int number) {
        return chapters.computeIfAbsent(number, _ -> assembly.chapter(number)
                .map(chapter -> MoonChapterText.of(chapter, book.moonFiles(), MoonRenderMode.DEFAULT, section -> book.section(section).orElseThrow().written())));
    }

    /** One more than the highest chapter there is. Not all below it have a text. */
    public int chapterLimit() {
        return IntStream.iterate(0, i -> i + 1).filter(i -> NOT_IN_LIST.contains(assembly.whyMissing(i).failure())).findFirst().orElseThrow();
    }

    /** Whether Moon+'s text of the book starts with a line break. It does with a cover in a line of its own. */
    public boolean startsWithLineBreak() {
        return chapter(0).orElseThrow().rendered(0).text().startsWith("\n");
    }

    /** Without what Moon+ adds itself, such as the line it draws for an {@code <hr>} or the number of a part at its end. */
    public String onPhone(int chapter, int split, long offset) {
        return at(chapter, split, offset).after();
    }

    String beforeOnPhone(int chapter, int split, long offset) {
        return at(chapter, split, offset).before();
    }

    /** Whether Moon+ goes on with another file after what {@link #onPhone(int, int, long)} gives, and before what {@link #beforeOnPhone} gives. */
    boolean endsFileOnPhone(int chapter, int split, long offset) {
        return at(chapter, split, offset).endsFile();
    }

    boolean startsFileOnPhone(int chapter, int split, long offset) {
        return at(chapter, split, offset).startsFile();
    }

    /** All that Moon+ shows of the book in a passage, without blanks. */
    String onPhone(int chapter, int split, int offset, int length) {
        MoonRendered text = rendered(chapter, split);
        return shown(text, offset, Math.min(offset + length, text.text().length()));
    }

    public String inReader(String cfi) {
        return at(cfi).after();
    }

    /**
     * At a visible character with at least {@code room} characters after it.
     *
     * @return which text, by their lengths, and where in it; null when there is none
     */
    static int @Nullable [] randomPlace(List<String> texts, int room, Random random) {
        long total = texts.stream().mapToLong(String::length).sum();
        for (int i = 0; total > 0 && i < TRIES; i++) {
            long at = random.nextLong(total);
            int text = 0;
            while (at >= texts.get(text).length()) {
                at -= texts.get(text++).length();
            }
            if (isVisible(texts.get(text).charAt((int) at)) && texts.get(text).length() - at > room) {
                return new int[]{text, (int) at};
            }
        }
        return null;
    }

    /** A place in the reader with at least so many characters after it in the file. Empty when the book has hardly any. */
    public Optional<String> randomCfi(int room, Random random) {
        List<ChapterText> sections = sections();
        int[] place = randomPlace(sections.stream().map(Passages::textOf).toList(), room, random);
        return Optional.ofNullable(place).map(at -> EpubCfi.write(book.cfi(at[0]), new ChapterCfi(sections.get(at[0])).point(at[1]).orElseThrow()));
    }

    /** The reader's. One that can't be read has no text. */
    List<ChapterText> sections() {
        return IntStream.range(0, book.sectionCount()).mapToObj(i -> book.section(i).map(SyncedBook.Section::text).orElseGet(() -> ChapterText.of(""))).toList();
    }

    /** Whether the library is certain of Moon+'s text of a passage, and of the reader's text of the section that a CFI is in. */
    public boolean isCertain(String cfi, int chapter, int split, long offset, int length) {
        MoonRendered text = rendered(chapter, split);
        return (text.inexactReason().isEmpty() || offset + length <= text.exactLength())
                && book.section(sectionOf(EpubCfi.parse(cfi).orElseThrow())).orElseThrow().exact();
    }

    /** Whether both ends of a CFI are at a text that the library has of the reader's file, or the library says itself that it isn't certain of the file, or can't read it. */
    boolean isKnownOrUncertain(String cfi) {
        return hasPlaces(cfi) || book.section(sectionOf(EpubCfi.parse(cfi).orElseThrow())).filter(SyncedBook.Section::exact).isEmpty();
    }

    /** Whether the library's text of a CFI's file is as long as the browser's, which makes one character of a line end with a carriage return ({@code &#13;}). */
    boolean hasSameLength(String cfi) {
        return textOf(fileOf(EpubCfi.parse(cfi).orElseThrow())).indexOf('\r') < 0;
    }

    /** Whether the library knows any of the reader's places in a section. It doesn't in a drawing that is a file of its own, nor where the reader's text isn't certain. */
    boolean knowsPlacesIn(int section) {
        return book.hasPlaces(section);
    }

    /** Whether a CFI names an element with several pictures, or one with a text, such as the whole body: it doesn't say where in there the page is. */
    boolean namesSeveralPlaces(String cfi) {
        Element element = EpubCfi.parse(cfi).filter(EpubCfi::isElement).map(this::elementOf).orElse(null);
        return element != null && (element.select("img, image").size() > 1 || element.wholeText().chars().anyMatch(c -> isVisible((char) c)));
    }

    /** Whether both ends of a CFI are at a text that the library has of the reader's file. */
    boolean hasPlaces(String cfi) {
        return hasPlaces(EpubCfi.parse(cfi).orElseThrow());
    }

    private boolean hasPlaces(EpubCfi cfi) {
        if (book.section(sectionOf(cfi)).isEmpty()) {
            return false;
        }
        ChapterCfi places = new ChapterCfi(fileOf(cfi));
        return places.offset(cfi.start()).isPresent() && places.offset(cfi.end()).isPresent();
    }

    /** Whether some chapter of Moon+'s shows the first visible character from where a CFI starts. */
    public boolean isStartInMoon(String cfi) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        String text = textOf(fileOf(parsed));
        return IntStream.range(new ChapterCfi(fileOf(parsed)).offset(parsed.start()).orElseThrow(), text.length()).filter(i -> isVisible(text.charAt(i))).limit(1)
                .anyMatch(i -> isInMoon(sectionOf(parsed), i));
    }

    /** Whether some chapter of Moon+'s shows the last visible character that the CFI of a range covers. */
    boolean isEndInMoon(String cfi) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        String text = textOf(fileOf(parsed));
        ChapterCfi cfis = new ChapterCfi(fileOf(parsed));
        int start = cfis.offset(parsed.start()).orElseThrow();
        return IntStream.iterate(cfis.offset(parsed.end()).orElseThrow() - 1, i -> i >= start, i -> i - 1).filter(i -> isVisible(text.charAt(i))).limit(1)
                .anyMatch(i -> isInMoon(sectionOf(parsed), i));
    }

    /** Whether some chapter of Moon+'s has the section that a CFI is in, or a part of it. */
    boolean isInAChapter(String cfi) {
        return !assembly.chaptersWith(sectionOf(EpubCfi.parse(cfi).orElseThrow())).isEmpty();
    }

    private MoonRendered rendered(int chapter, int split) {
        return chapter(chapter).orElseThrow().rendered(split);
    }

    /**
     * What can be seen of a file before a place and from there on.
     *
     * @param startsFile whether nothing comes before it in the file
     * @param endsFile   whether nothing comes after it in the file
     */
    private record Around(String before, String after, boolean startsFile, boolean endsFile) {

        /** Of all of a file, so where there is less than a whole {@link #COMPARED}, the file ends. */
        static Around of(String before, String after) {
            return new Around(lastVisible(before), visible(after), true, true);
        }

        boolean startsLike(CharSequence start) {
            int length = Math.min(start.length(), after.length());
            return after.regionMatches(0, start.toString(), 0, length);
        }

        boolean startsWith(char c) {
            return after.isEmpty() || after.charAt(0) == c;
        }

        /**
         * Whether all is the same, before the place and after it. Moon+ can have less, as one of its chapters can start and end anywhere in the file, and can be
         * a single word. But not where it goes on with another file. And its chapter mustn't have ended before the place already.
         *
         * @param other on the phone
         */
        boolean isSame(Around other) { // tools/reader-cfi/pages.mjs has the same rule for the places that it opens
            boolean sameAfter = other.endsFile() ? after().equals(other.after()) : after().startsWith(other.after()) && (after().isEmpty() || !other.after().isEmpty());
            boolean sameBefore = other.startsFile() ? before().equals(other.before()) : before().endsWith(other.before());
            return sameAfter && sameBefore && !(other.before() + other.after()).isEmpty();
        }
    }

    private Around at(String cfi) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        ChapterText text = fileOf(parsed);
        int offset = new ChapterCfi(text).offset(parsed.start()).orElseThrow();
        return Around.of(textOf(text).substring(0, offset), textOf(text).substring(offset));
    }

    /** Around a place on the phone, as far as it is in one section of the reader's: a chapter goes on with the next file. */
    private Around at(int chapter, int split, long offset, int section) {
        MoonRendered text = rendered(chapter, split);
        int at = (int) Math.min(offset, text.text().length());
        StringBuilder before = new StringBuilder();
        boolean startsFile = false;
        for (int i = at - 1; i >= 0 && !startsFile && before.length() < COMPARED; i--) {
            if (isShown(text, i)) {
                startsFile = !isIn(section, chapter, split, i);
                before.insert(0, startsFile ? "" : text.text().charAt(i));
            }
        }
        StringBuilder after = new StringBuilder();
        boolean endsFile = false;
        for (int i = at; i < text.text().length() && !endsFile && after.length() < COMPARED; i++) {
            if (isShown(text, i)) {
                endsFile = !isIn(section, chapter, split, i);
                after.append(endsFile ? "" : text.text().charAt(i));
            }
        }
        return new Around(before.toString(), after.toString(), startsFile, endsFile);
    }

    private boolean isIn(int section, int chapter, int split, int offset) {
        return sectionOnPhone(chapter, split, offset).equals(OptionalInt.of(section));
    }

    /** In the file that goes on there, or else that ends there. */
    private Around at(int chapter, int split, long offset) {
        MoonRendered text = rendered(chapter, split);
        int at = (int) Math.min(offset, text.text().length());
        OptionalInt next = IntStream.range(at, text.text().length()).filter(i -> isShown(text, i)).findFirst();
        OptionalInt last = IntStream.iterate(at - 1, i -> i >= 0, i -> i - 1).filter(i -> isShown(text, i)).findFirst();
        OptionalInt shown = next.isPresent() ? next : last;
        return at(chapter, split, offset, shown.isPresent() ? sectionOnPhone(chapter, split, shown.getAsInt()).orElse(NOT_IN_BOOK) : NOT_IN_BOOK);
    }

    /** Without the second time of what Moon+ shows twice: a letter that it first took for a drop cap. */
    private static boolean isShown(MoonRendered text, int offset) {
        return text.isFromSource(offset) && !text.isShownAgain(offset) && isVisible(text.text().charAt(offset));
    }

    private static String shown(MoonRendered text, int from, int to) {
        return IntStream.range(from, to).filter(i -> isShown(text, i)).mapToObj(i -> String.valueOf(text.text().charAt(i))).collect(Collectors.joining());
    }

    /** All that a CFI of a range covers. */
    public String covered(String cfi) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        ChapterText text = fileOf(parsed);
        ChapterCfi cfis = new ChapterCfi(text);
        return textOf(text).substring(cfis.offset(parsed.start()).orElseThrow(), cfis.offset(parsed.end()).orElseThrow());
    }

    private ChapterText fileOf(EpubCfi cfi) {
        return files.computeIfAbsent(sectionOf(cfi), i -> book.section(i).orElseThrow().text());
    }

    private int sectionOf(EpubCfi cfi) {
        String path = cfi.spine().stream().map(step -> "/" + step.index()).collect(Collectors.joining());
        return IntStream.range(0, book.sectionCount()).filter(i -> book.cfi(i).equals(path)).findFirst().orElseThrow();
    }

    /**
     * Whether it is the same passage as on the phone without the text that no chapter of Moon+'s has: it hides some, as a stylesheet says. The browser hides
     * that, too, and has it in the file all the same, as this library has. Whether both hide the same is for {@code tools/reader-cfi pages} to say.
     */
    public boolean isSameWithoutHidden(String cfi, int chapter, int split, int offset) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        int section = sectionOf(parsed);
        String text = textOf(fileOf(parsed));
        int from = new ChapterCfi(fileOf(parsed)).offset(parsed.start()).orElseThrow();
        Around there = at(chapter, split, offset, section);
        StringBuilder after = new StringBuilder();
        int first = NOT_IN_BOOK;
        for (int i = from; i < text.length() && after.length() < COMPARED; i++) {
            if (i - from > FAR) {
                return false;
            }
            if (isVisible(text.charAt(i)) && isInMoon(section, i)) {
                first = after.isEmpty() ? i : first;
                after.append(text.charAt(i));
                if (!there.startsLike(after)) {
                    return false;
                }
            }
        }
        StringBuilder before = new StringBuilder();
        for (int i = from - 1; i >= 0 && before.length() < COMPARED; i--) {
            if (from - i > FAR) {
                return false;
            }
            if (isVisible(text.charAt(i)) && isInMoon(section, i)) {
                before.insert(0, text.charAt(i));
            }
        }
        return Around.of(before.toString(), after.toString()).isSame(there) && isAtCharacter(first, section, chapter, split, offset);
    }

    /** Whether any chapter of Moon+'s shows a character of a section. */
    private boolean isInMoon(int section, int offset) {
        return inMoon.computeIfAbsent(section, _ -> new HashMap<>()).computeIfAbsent(offset, _ -> chaptersWith.computeIfAbsent(section, assembly::chaptersWith).stream()
                .anyMatch(number -> placeIn(number, section, offset).isPresent()));
    }

    /** What a CFI of a range covers, without blanks and what no chapter of Moon+'s has. */
    String coveredInMoon(String cfi) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        int start = new ChapterCfi(fileOf(parsed)).offset(parsed.start()).orElseThrow();
        String text = covered(cfi);
        return IntStream.range(0, text.length()).filter(i -> isVisible(text.charAt(i)) && isInMoon(sectionOf(parsed), start + i))
                .mapToObj(i -> String.valueOf(text.charAt(i))).collect(Collectors.joining());
    }

    /** Whether a CFI covers what a highlight of Moon+'s does, but for what only one side shows. */
    public boolean isSamePassage(String cfi, MoonAnnotationRecord highlight) {
        String there = onPhone(highlight.chapter(), highlight.split(), (int) highlight.offset(), highlight.length());
        return coveredInMoon(cfi).equals(there);
    }

    /** Whether a CFI covers just a text that Moon+ has, blanks and pictures aside. Where that is in Moon+ doesn't matter: the library can be uncertain of it, as after a table. */
    public boolean covers(String cfi, String text) {
        return allVisible(covered(cfi)).equals(allVisible(text));
    }

    private static String allVisible(String text) {
        return IntStream.range(0, text.length()).filter(i -> isVisible(text.charAt(i))).mapToObj(i -> String.valueOf(text.charAt(i))).collect(Collectors.joining());
    }

    /**
     * Whether a place on the phone is at the first of some pictures of a section that Moon+ shows.
     *
     * @param numbers which of the file's {@code <img>} and {@code <image>} tags they are, as the browser counts them
     * @return empty when Moon+ shows none of them, or it can't be told which is which
     */
    Optional<Boolean> isAtFirstPicture(List<Integer> numbers, int section, int chapter, int split, int offset) {
        // A chapter can end with some, and the next one start with the others.
        Map<Integer, List<int[]>> places = new HashMap<>();
        IntStream.rangeClosed(chapter - 1, chapter + 1).filter(assembly.chaptersWith(section)::contains).forEach(number -> chapter(number).ifPresent(text ->
                IntStream.range(0, text.chunkCount()).forEach(part -> text.pictures(part).stream().filter(picture -> picture.spineIndex() == section)
                        .forEach(picture -> places.computeIfAbsent(picture.number(), _ -> new ArrayList<>()).add(new int[]{number, part, picture.moonOffset()})))));
        return numbers.stream().map(number -> places.getOrDefault(number, List.of()).stream().filter(place -> place[2] >= 0).toList()).filter(shown -> !shown.isEmpty()).findFirst()
                .map(shown -> shown.stream().anyMatch(place -> place[0] == chapter && place[1] == split && place[2] == offset));
    }

    /** Whether some chapter of Moon+'s shows one of the pictures of a section. The numbers are as in {@link #isAtFirstPicture}. */
    boolean isAPictureInMoon(List<Integer> numbers, int section) {
        return assembly.chaptersWith(section).stream().flatMap(number -> chapter(number).stream()).anyMatch(text -> IntStream.range(0, text.chunkCount())
                .anyMatch(part -> text.pictures(part).stream().anyMatch(each -> each.spineIndex() == section && each.moonOffset() >= 0 && numbers.contains(each.number()))));
    }

    /** The section that a picture on the phone is in. Empty when it can't be told which one it is. */
    OptionalInt sectionOfPicture(int chapter, int split, int offset) {
        return chapter(chapter).orElseThrow().pictures(split).stream().filter(each -> each.moonOffset() == offset).mapToInt(PictureOfFile::spineIndex).findFirst();
    }

    /** Whether a CFI names the picture that is at a place on the phone. */
    boolean isPictureAt(String cfi, int chapter, int split, int offset) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        List<Element> inFile = fileOf(parsed).document().select("img, image");
        Element named = elementOf(parsed);
        return chapter(chapter).orElseThrow().pictures(split).stream().filter(each -> each.moonOffset() == offset && each.spineIndex() == sectionOf(parsed))
                .anyMatch(each -> each.number() < inFile.size() && inFile.get(each.number()) == named);
    }

    /** Which of its file's pictures a CFI names. */
    int numberOfPicture(String cfi) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        return fileOf(parsed).document().select("img, image").indexOf(elementOf(parsed));
    }

    /** Whether a place on the phone is at another picture than the one that a CFI names, or at one although the CFI leads to a character. */
    public boolean isAtOtherPicture(String cfi, int chapter, int split, int offset) {
        if (!namesPicture(cfi)) {
            return !EpubCfi.parse(cfi).orElseThrow().startsAtElement() && isBeforePictures(cfi, chapter, split, offset);
        }
        String text = rendered(chapter, split).text();
        int first = IntStream.range(Math.min(offset, text.length()), text.length()).filter(i -> !Character.isWhitespace(text.charAt(i))).findFirst().orElse(text.length());
        return !isPictureAt(cfi, chapter, split, first);
    }

    /** Whether a CFI made from a place on the phone leads to something that Moon+ shows, too: to its picture, or to a text that isn't hidden there. */
    public boolean isShownStart(String cfi, int chapter, int split, int offset) {
        return !isAtOtherPicture(cfi, chapter, split, offset) && (namesPicture(cfi) || isStartInMoon(cfi));
    }

    /** Whether it can be told which picture on the phone is which. */
    boolean knowsPictures(int chapter, int split) {
        return rendered(chapter, split).pictures().isPresent();
    }

    /** Whether a picture on the phone is one that the file of a CFI has before the place, as far as can be told. */
    private boolean isPictureBefore(EpubCfi cfi, int chapter, int split, int offset) {
        List<PictureOfFile> pictures = chapter(chapter).orElseThrow().pictures(split);
        if (pictures.isEmpty()) {
            return isIn(sectionOf(cfi), chapter, split, offset);
        }
        ChapterText file = fileOf(cfi);
        List<Element> inFile = file.document().select("img, image");
        int start = new ChapterCfi(file).offset(cfi.start()).orElseThrow();
        return pictures.stream().filter(each -> each.moonOffset() == offset && each.spineIndex() == sectionOf(cfi))
                .anyMatch(each -> each.number() >= inFile.size() || file.offsetFrom(inFile.get(each.number())) <= start);
    }

    /** Whether a CFI starts at a picture itself, as far as the numbers in it say. */
    public boolean namesPicture(String cfi) {
        Element element = elementOf(EpubCfi.parse(cfi).orElseThrow());
        return element != null && Set.of("img", "image").contains(element.normalName());
    }

    boolean endsWithPicture(String cfi) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        Element element = elementAt(parsed, parsed.end());
        return element != null && Set.of("img", "image", "svg").contains(element.normalName());
    }

    /** Whether one page ends, and another starts, in the same table. That can be wider than a page: then the end of its first row is on the page after its last one. */
    boolean areInOneTable(String page, String later) {
        EpubCfi first = EpubCfi.parse(page).orElseThrow();
        List<EpubCfi.Step> end = first.end();
        List<EpubCfi.Step> start = EpubCfi.parse(later).orElseThrow().start();
        return IntStream.rangeClosed(1, Math.min(end.size(), start.size())).takeWhile(i -> end.get(i - 1).index() == start.get(i - 1).index())
                .mapToObj(i -> elementAt(first, end.subList(0, i))).anyMatch(element -> element != null && element.normalName().equals("table"));
    }

    private @Nullable Element elementOf(EpubCfi cfi) {
        return elementAt(cfi, cfi.start());
    }

    private @Nullable Element elementAt(EpubCfi cfi, List<EpubCfi.Step> steps) {
        Element element = fileOf(cfi).document().firstElementChild();
        for (EpubCfi.Step step : steps) {
            element = element != null && step.element() && step.index() >= 2 && step.index() / 2 <= element.childrenSize() ? element.child(step.index() / 2 - 1) : null;
        }
        return element;
    }

    /** Whether a place on the phone is after a text, with none after it in its part of the chapter: so at a picture, before which the text is all there is to compare. */
    boolean isPictureAtTheEnd(String before, int section, int chapter, int split, int offset) {
        Around there = at(chapter, split, offset, section);
        return there.after().isEmpty() && !there.endsFile() && lastVisible(before).endsWith(there.before());
    }

    /** Whether Moon+ shows none of a section's text. */
    boolean isHidden(int section) {
        String text = textOf(book.section(section).orElseThrow().text());
        return IntStream.range(0, text.length()).filter(i -> isVisible(text.charAt(i))).noneMatch(i -> isInMoon(section, i));
    }

    /**
     * Whether a place on the phone is before pictures that come before the one of a CFI, with no text in between: then it isn't at the CFI's text. A picture
     * after a text that Moon+ hides, which the CFI leads to, is where it should be.
     */
    boolean isBeforePictures(String cfi, int chapter, int split, int offset) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        MoonRendered text = rendered(chapter, split);
        int length = text.text().length();
        int next = IntStream.range(Math.min(offset, length), length).filter(i -> isShown(text, i)).findFirst().orElse(length);
        return next < length && IntStream.range(Math.min(offset, length), next).anyMatch(i -> text.text().charAt(i) == MoonRender.OBJECT_REPLACEMENT
                && isPictureBefore(parsed, chapter, split, i));
    }

    /** Whether a place on the phone is where a section without a text is: after the text of the files before it, and before that of those after it. */
    boolean isAtSectionWithoutText(int section, int chapter, int split, int offset) {
        MoonRendered text = rendered(chapter, split);
        int length = text.text().length();
        int from = Math.min(offset, length);
        IntStream before = IntStream.iterate(from - 1, i -> i >= 0, i -> i - 1).filter(i -> isShown(text, i)).limit(1);
        IntStream after = IntStream.range(from, length).filter(i -> isShown(text, i)).limit(1);
        return assembly.chaptersWith(section).contains(chapter) && before.allMatch(i -> sectionOnPhone(chapter, split, i).orElseThrow() < section)
                && after.allMatch(i -> sectionOnPhone(chapter, split, i).orElseThrow() > section);
    }

    /** The section that a place on the phone is in. */
    OptionalInt sectionOnPhone(int chapter, int split, int offset) {
        return chapter(chapter).orElseThrow().toSpine(split, offset).map(at -> OptionalInt.of(at.spineIndex())).orElse(OptionalInt.empty());
    }

    /** Whether a passage of Moon+'s has its first and its last character in two of the reader's files: then no CFI can cover it. */
    public boolean goesOverTwoFiles(int chapter, int split, int first, int last) {
        OptionalInt from = sectionOnPhone(chapter, split, first);
        OptionalInt to = sectionOnPhone(chapter, split, last);
        return from.isPresent() && to.isPresent() && !from.equals(to);
    }

    /** Why this library has no text for a chapter that Moon+ has. */
    String whyMissing(int chapter) {
        return String.valueOf(assembly.whyMissing(chapter).failure());
    }

    /**
     * Where the title ends that Moon+ itself writes at the start of a chapter, from its table of contents, when the book has no text there: 0 without one. It is
     * in none of the book's files, so no place leads to it.
     */
    public int titleEnd(int chapter, int split) {
        String title = "<h2>" + assembly.title(chapter).orElse("") + "</h2>";
        String html = assembly.chapter(chapter).orElseThrow().html();
        MoonChapterText text = chapter(chapter).orElseThrow();
        if (split > 0 || !html.startsWith(title) && !html.startsWith("<center>" + title)) {
            return 0;
        }
        int length = text.rendered(0).text().length();
        return IntStream.range(0, length).filter(i -> sectionOnPhone(chapter, 0, i).isPresent()).findFirst().orElse(length);
    }

    /** A passage in one part of one of Moon+'s chapters. */
    record Part(int chapter, int split, int offset, int length) {
    }

    /** Where Moon+ shows both the first and the last visible character that the CFI of a range covers. */
    Optional<Part> partWithBothEnds(String cfi) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        int section = sectionOf(parsed);
        String text = textOf(fileOf(parsed));
        ChapterCfi cfis = new ChapterCfi(fileOf(parsed));
        int[] visible = IntStream.range(cfis.offset(parsed.start()).orElseThrow(), cfis.offset(parsed.end()).orElseThrow()).filter(i -> isVisible(text.charAt(i))).toArray();
        return visible.length == 0 ? Optional.empty() : assembly.chaptersWith(section).stream().flatMap(number -> placeIn(number, section, visible[0])
                .flatMap(first -> placeIn(number, section, visible[visible.length - 1]).filter(last -> last.split() == first.split() && last.offset() >= first.offset())
                        .map(last -> new Part(number, first.split(), first.offset(), last.offset() + 1 - first.offset()))).stream()).findFirst();
    }

    /** Where a chapter shows a character of a section. */
    private Optional<ChunkPosition> placeIn(int number, int section, int offset) {
        return chapter(number).flatMap(moon -> moon.toMoon(section, offset).filter(at -> isShown(moon.rendered(at.split()), at.offset())
                && moon.toSpine(at.split(), at.offset()).filter(there -> there.spineIndex() == section && there.offset() == offset).isPresent()));
    }

    /**
     * Whether the library has the same around a CFI as the browser read there, that is, whether it leads to the same place. The library's text can have a bit more in
     * between, as it also has what the browser hides.
     */
    boolean isReadAs(String cfi, String before, String after) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        String text = textOf(fileOf(parsed));
        int start = new ChapterCfi(fileOf(parsed)).offset(parsed.start()).orElseThrow();
        return hasInOrder(text.substring(start), visible(after))
                && hasInOrder(new StringBuilder(text.substring(0, start)).reverse().toString(), new StringBuilder(lastVisible(before)).reverse().toString());
    }

    private static boolean hasInOrder(String text, String wanted) {
        int found = 0;
        int more = 0;
        for (int i = 0; i < text.length() && found < wanted.length() && more <= HIDDEN; i++) {
            if (isVisible(text.charAt(i))) {
                boolean next = text.charAt(i) == wanted.charAt(found);
                found += next ? 1 : 0;
                more += next ? 0 : 1;
            }
        }
        return found == wanted.length();
    }

    /**
     * How many characters before (negative) or after a place of Moon+'s the passage starts that a CFI leads to.
     *
     * @return empty when it isn't within {@code atMost} characters
     */
    public OptionalInt distance(String cfi, int chapter, int split, long offset, int atMost) {
        OptionalInt distance = distance(at(cfi), sectionOf(EpubCfi.parse(cfi).orElseThrow()), chapter, split, offset, atMost);
        return distance.equals(OptionalInt.of(0)) && !isSameCharacter(cfi, chapter, split, offset) ? OptionalInt.empty() : distance;
    }

    /**
     * Whether a place on the phone has the character that a CFI leads to next. The text can be the same elsewhere: a chapter "PART" comes before "PART ONE", the
     * dots in a table of contents are all alike, and two chapters can start with the same words.
     */
    private boolean isSameCharacter(String cfi, int chapter, int split, long offset) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        String text = textOf(fileOf(parsed));
        int start = new ChapterCfi(fileOf(parsed)).offset(parsed.start()).orElseThrow();
        return isAtCharacter(IntStream.range(start, text.length()).filter(i -> isVisible(text.charAt(i))).findFirst().orElse(NOT_IN_BOOK), sectionOf(parsed), chapter, split, offset);
    }

    /** Whether a character of a section is what comes next on the phone. True when nothing of the section does. */
    private boolean isAtCharacter(int character, int section, int chapter, int split, long offset) {
        MoonRendered shown = rendered(chapter, split);
        return at(chapter, split, offset, section).after().isEmpty() || chapter(chapter).orElseThrow()
                .toSpine(split, IntStream.range((int) offset, shown.text().length()).filter(i -> isShown(shown, i)).findFirst().orElseThrow())
                .filter(at -> at.spineIndex() == section && at.offset() == character).isPresent();
    }

    /** As {@link #distance(String, int, int, long, int)}, but by the passage that the browser read at the CFI. */
    OptionalInt distance(String cfi, String before, String after, int chapter, int split, long offset, int atMost) {
        OptionalInt distance = distance(Around.of(before, after), sectionOf(EpubCfi.parse(cfi).orElseThrow()), chapter, split, offset, atMost);
        return distance.equals(OptionalInt.of(0)) && isReadAs(cfi, before, after) && !isSameCharacter(cfi, chapter, split, offset) ? OptionalInt.empty() : distance;
    }

    private OptionalInt distance(Around passage, int section, int chapter, int split, long offset, int atMost) {
        if (passage.isSame(at(chapter, split, offset, section))) {
            return OptionalInt.of(0);
        }
        MoonRendered text = rendered(chapter, split);
        return IntStream.rangeClosed(1, atMost).flatMap(d -> IntStream.of(-d, d))
                .filter(d -> offset + d >= 0 && offset + d < text.text().length() && passage.startsWith(text.text().charAt((int) offset + d))
                        && isShown(text, (int) offset + d) && passage.isSame(at(chapter, split, offset + d, section)))
                .findFirst();
    }

    static String textOf(ChapterText text) {
        List<ChapterText.Segment> segments = text.segments();
        return segments.stream().map(segment -> segment.node().getWholeText()).collect(Collectors.joining());
    }

    private static String lastVisible(String text) {
        StringBuilder visible = new StringBuilder(); // not reversed: that turns two halves of a character round
        for (int i = text.length() - 1; i >= 0 && visible.length() < COMPARED; i--) {
            if (isVisible(text.charAt(i))) {
                visible.insert(0, text.charAt(i));
            }
        }
        return visible.toString();
    }

    /** The first characters without blanks, which the two apps lay out differently, what marks a picture, and characters that show nothing. */
    private static String visible(String text) {
        StringBuilder visible = new StringBuilder();
        for (int i = 0; i < text.length() && visible.length() < COMPARED; i++) {
            if (isVisible(text.charAt(i))) {
                visible.append(text.charAt(i));
            }
        }
        return visible.toString();
    }

    /** The same as the library's {@link HighlightText#isVisible}. Not that one, as an error in it wouldn't show here then. */
    static boolean isVisible(char c) {
        return !Character.isWhitespace(c) && !Character.isSpaceChar(c) && c != MoonRender.OBJECT_REPLACEMENT && Character.getType(c) != Character.FORMAT;
    }
}
