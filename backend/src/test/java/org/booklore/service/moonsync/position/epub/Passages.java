package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonPlaceTrace.Failure;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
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
    /** Where a file or a chunk ends, there can be less to compare. With less than this, what comes before the place counts as well. */
    private static final int ENOUGH = 10;

    /** In characters of a file: how much is looked through for text that isn't hidden. */
    private static final int FAR = 1500;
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
        return at(rendered(chapter, split), offset).after();
    }

    String beforeOnPhone(int chapter, int split, long offset) {
        return at(rendered(chapter, split), offset).before();
    }

    /** All that Moon+ shows of the book in a passage, without blanks. */
    String onPhone(int chapter, int split, int offset, int length) {
        MoonRendered text = rendered(chapter, split);
        return shown(text, offset, Math.min(offset + length, text.text().length()));
    }

    public String inReader(String cfi) {
        return at(cfi).after();
    }

    /** Whether Moon+ has the section that a CFI is in, or a part of it, in any chapter. */
    boolean isInAChapter(String cfi) {
        return !assembly.chaptersWith(sectionOf(EpubCfi.parse(cfi).orElseThrow())).isEmpty();
    }

    private MoonRendered rendered(int chapter, int split) {
        return chapter(chapter).orElseThrow().rendered(split);
    }

    /** What can be seen before a place and from there on. */
    private record Around(String before, String after) {

        static Around of(String text, int offset) {
            return new Around(lastVisible(text.substring(0, offset)), visible(text.substring(offset)));
        }

        boolean startsLike(CharSequence start) {
            int length = Math.min(start.length(), after.length());
            return after.regionMatches(0, start.toString(), 0, length);
        }

        boolean startsWith(char c) {
            return after.isEmpty() || after.charAt(0) == c;
        }

        /**
         * Whether all is the same that both have: a file or a chapter can end anywhere, and a chapter can be a single word. But where the reader's file
         * goes on, Moon+'s chapter mustn't have ended before the place already.
         *
         * @param other on the phone
         */
        boolean isSame(Around other) {
            int after = Math.min(after().length(), other.after().length());
            int before = Math.min(before().length(), other.before().length());
            return after().regionMatches(0, other.after(), 0, after) && (after >= ENOUGH || after + before > 0
                    && (after > 0 || after().isEmpty())
                    && before().regionMatches(before().length() - before, other.before(), other.before().length() - before, before));
        }
    }

    private Around at(String cfi) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        ChapterText text = fileOf(parsed);
        return Around.of(textOf(text), new ChapterCfi(text).offset(parsed.start()).orElseThrow());
    }

    private static Around at(MoonRendered text, long offset) {
        int length = text.text().length();
        int at = (int) Math.min(offset, length);
        int from = at;
        for (int seen = 0; from > 0 && seen < COMPARED; from--) {
            seen += isShown(text, from - 1) ? 1 : 0;
        }
        int to = at;
        for (int seen = 0; to < length && seen < COMPARED; to++) {
            seen += isShown(text, to) ? 1 : 0;
        }
        return new Around(shown(text, from, to).substring(0, shown(text, from, at).length()), shown(text, at, to));
    }

    private static boolean isShown(MoonRendered text, int offset) {
        return text.isFromSource(offset) && isVisible(text.text().charAt(offset));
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
    boolean isSameWithoutHidden(String cfi, int chapter, int split, int offset) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        int section = sectionOf(parsed);
        String text = textOf(fileOf(parsed));
        int from = new ChapterCfi(fileOf(parsed)).offset(parsed.start()).orElseThrow();
        Around there = at(rendered(chapter, split), offset);
        StringBuilder after = new StringBuilder();
        for (int i = from; i < text.length() && after.length() < COMPARED; i++) {
            if (i - from > FAR) {
                return false;
            }
            if (isVisible(text.charAt(i)) && isInMoon(section, i)) {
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
                before.append(text.charAt(i));
            }
        }
        return new Around(before.reverse().toString(), after.toString()).isSame(there);
    }

    /** Whether any chapter of Moon+'s shows a character of a section. */
    private boolean isInMoon(int section, int offset) {
        return inMoon.computeIfAbsent(section, _ -> new HashMap<>()).computeIfAbsent(offset, _ -> chaptersWith.computeIfAbsent(section, assembly::chaptersWith).stream()
                .flatMap(number -> chapter(number).stream()).anyMatch(moon -> moon.toMoon(section, offset).filter(at -> isShown(moon.rendered(at.split()), at.offset())
                        && moon.toSpine(at.split(), at.offset()).filter(there -> there.spineIndex() == section && there.offset() == offset).isPresent()).isPresent()));
    }

    /** What a CFI of a range covers, without blanks and what no chapter of Moon+'s has. */
    String coveredInMoon(String cfi) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        int start = new ChapterCfi(fileOf(parsed)).offset(parsed.start()).orElseThrow();
        String text = covered(cfi);
        return IntStream.range(0, text.length()).filter(i -> isVisible(text.charAt(i)) && isInMoon(sectionOf(parsed), start + i))
                .mapToObj(i -> String.valueOf(text.charAt(i))).collect(Collectors.joining());
    }

    /** Whether the first thing from a place on that Moon+ shows is a picture. */
    private boolean isPictureOnPhone(int chapter, int split, int offset) {
        String text = rendered(chapter, split).text();
        return text.substring(Math.min(offset, text.length())).stripLeading().startsWith(String.valueOf(MoonRender.OBJECT_REPLACEMENT));
    }

    /**
     * Whether a place on the phone is at a picture, and the text around it is that around one in the reader. A picture can be the last thing in a
     * chapter: then only the text before it can tell, and has to.
     */
    boolean isSamePicture(String before, String after, int chapter, int split, int offset) {
        Around there = at(rendered(chapter, split), offset);
        Around here = new Around(lastVisible(before), visible(after));
        return isPictureOnPhone(chapter, split, offset)
                && (there.after().isEmpty() ? !there.before().isEmpty() && new Around(here.before(), "").isSame(there) : here.isSame(there));
    }

    /**
     * How many characters before (negative) or after a place of Moon+'s the passage starts that a CFI leads to.
     *
     * @return empty when it isn't within {@code atMost} characters
     */
    public OptionalInt distance(String cfi, int chapter, int split, long offset, int atMost) {
        return distance(at(cfi), rendered(chapter, split), offset, atMost);
    }

    /** As {@link #distance(String, int, int, long, int)}, from a passage that something else than this library read. */
    OptionalInt distance(String before, String after, int chapter, int split, long offset, int atMost) {
        return distance(new Around(lastVisible(before), visible(after)), rendered(chapter, split), offset, atMost);
    }

    private static OptionalInt distance(Around passage, MoonRendered text, long offset, int atMost) {
        if (passage.isSame(at(text, offset))) {
            return OptionalInt.of(0);
        }
        return IntStream.rangeClosed(1, atMost).flatMap(d -> IntStream.of(-d, d))
                .filter(d -> offset + d >= 0 && offset + d < text.text().length() && passage.startsWith(text.text().charAt((int) offset + d))
                        && isShown(text, (int) offset + d) && passage.isSame(at(text, offset + d)))
                .findFirst();
    }

    static String textOf(ChapterText text) {
        List<ChapterText.Segment> segments = text.segments();
        return segments.stream().map(segment -> segment.node().getWholeText()).collect(Collectors.joining());
    }

    private static String lastVisible(String text) {
        return new StringBuilder(visible(new StringBuilder(text).reverse().toString())).reverse().toString();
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

    static boolean isVisible(char c) {
        return !Character.isWhitespace(c) && !Character.isSpaceChar(c) && c != MoonRender.OBJECT_REPLACEMENT && Character.getType(c) != Character.FORMAT;
    }
}
