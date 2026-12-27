package org.booklore.service.moonsync.position.epub;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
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
    /** Where a file or a chunk ends, there can be less to compare. */
    private static final int ENOUGH = 10;

    private final SyncedBook book;
    private final MoonChapterAssembly assembly;
    private final Map<Integer, Optional<MoonChapterText>> chapters = new HashMap<>();
    private final Map<Integer, ChapterText> files = new HashMap<>();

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

    /** One more than the highest chapter there can be: Moon+ also has one for what comes before the first of the table of contents. */
    public int chapterLimit() {
        return book.moonFiles().navPoints().map(List::size).orElse(0) + 1;
    }

    /** Whether Moon+'s text of the book starts with a line break. It does with a cover in a line of its own. */
    public boolean startsWithLineBreak() {
        return chapter(0).orElseThrow().rendered(0).text().startsWith("\n");
    }

    public String onPhone(int chapter, int split, long offset) {
        String text = chapter(chapter).orElseThrow().rendered(split).text();
        return visible(text.substring((int) Math.min(offset, text.length())));
    }

    public String inReader(String cfi) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        ChapterText text = fileOf(parsed);
        return visible(textOf(text).substring(new ChapterCfi(text).offset(parsed.start()).orElseThrow()));
    }

    /** All that a CFI of a range covers. */
    public String covered(String cfi) {
        EpubCfi parsed = EpubCfi.parse(cfi).orElseThrow();
        ChapterText text = fileOf(parsed);
        ChapterCfi cfis = new ChapterCfi(text);
        return textOf(text).substring(cfis.offset(parsed.start()).orElseThrow(), cfis.offset(parsed.end()).orElseThrow());
    }

    private ChapterText fileOf(EpubCfi cfi) {
        String path = cfi.spine().stream().map(step -> "/" + step.index()).collect(Collectors.joining());
        int file = IntStream.range(0, book.sectionCount()).filter(i -> book.cfi(i).equals(path)).findFirst().orElseThrow();
        return files.computeIfAbsent(file, i -> book.section(i).orElseThrow().text());
    }

    /**
     * How many characters before (negative) or after a place of Moon+'s the passage starts that a CFI leads to.
     *
     * @return empty when it isn't within {@code atMost} characters
     */
    public OptionalInt distance(String cfi, int chapter, int split, long offset, int atMost) {
        String passage = inReader(cfi);
        String text = chapter(chapter).orElseThrow().rendered(split).text();
        if (isSame(passage, onPhone(chapter, split, offset))) {
            return OptionalInt.of(0);
        }
        return IntStream.rangeClosed(1, atMost).flatMap(d -> IntStream.of(-d, d))
                .filter(d -> offset + d >= 0 && offset + d < text.length() && isVisible(text.charAt((int) offset + d))
                        && isSame(passage, onPhone(chapter, split, offset + d)))
                .findFirst();
    }

    private static boolean isSame(String a, String b) {
        int length = Math.min(a.length(), b.length());
        return length >= ENOUGH && a.regionMatches(0, b, 0, length);
    }

    private static String textOf(ChapterText text) {
        List<ChapterText.Segment> segments = text.segments();
        return segments.stream().map(segment -> segment.node().getWholeText()).collect(Collectors.joining());
    }

    /** Without blanks, which the two apps lay out differently, what marks a picture, and characters that show nothing. */
    private static String visible(String text) {
        StringBuilder visible = new StringBuilder();
        for (int i = 0; i < text.length() && visible.length() < COMPARED; i++) {
            if (isVisible(text.charAt(i))) {
                visible.append(text.charAt(i));
            }
        }
        return visible.toString();
    }

    private static boolean isVisible(char c) {
        return !Character.isWhitespace(c) && !Character.isSpaceChar(c) && c != MoonRender.OBJECT_REPLACEMENT && Character.getType(c) != Character.FORMAT;
    }
}
