package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonChapterAssembly.ChapterHtml;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * Moon+'s text of one chapter, chunk by chunk, and the map between a Moon+ position in it ({@code split},
 * {@code offset}) and a spine file's plain-text offset ({@link ChapterText}), which is what an EPUB CFI addresses.
 *
 * <p>The chapter is Moon+'s own assembly ({@link MoonChapterAssembly}: its spine files, the markup Moon+ inserts
 * between them), cut into Moon+'s chunks ({@link MoonSplit#moonChunks}) and rendered with Moon+'s rules
 * ({@link MoonRender}). A rendered offset goes to the chunk's plain offset ({@link MoonRendered#toSource}), and from
 * there, through the assembly's {@link MappedHtml.Piece}s, to the same text in the spine file it was copied from
 * ({@link WrittenText}). Text Moon+ inserted itself (an empty chapter's title) maps to no file.
 *
 * <p>"Spine file" here is a section of Grimmory's reader ({@link SyncedBook}): in an EPUB the two are the same.
 *
 * <p>Not thread-safe: chunks are rendered and mapped on first use.
 */
public final class MoonChapterText {

    /** A spine file's plain-text offset; {@code exact} is false where Moon+'s text isn't certain (see {@link MoonRendered}). */
    public record SpinePosition(int spineIndex, int offset, boolean exact) {
    }

    /** A Moon+ position within this chapter: its chunk and the rendered offset in it. */
    public record ChunkPosition(int split, int offset, boolean exact) {
    }

    /** Plain offsets {@code [chunkStart, chunkEnd)} of a chunk that come from spine file {@code spineIndex} at {@code spineStart}. */
    private record Span(int chunkStart, int chunkEnd, int spineIndex, int spineStart) {

        static final int NO_FILE = -1;

        boolean mapped() {
            return spineIndex != NO_FILE;
        }

        int spineEnd() {
            return spineStart + chunkEnd - chunkStart;
        }
    }

    /**
     * Where a chunk's plain text comes from.
     *
     * @param sharedUntil the plain offset from which on a file has text that isn't in the chunk's plain text, because its
     *                    markup reads differently cut out of the file (as a script, which Moon+ shows). Where that text
     *                    is on either side is only known roughly, so nothing is exact from there on.
     */
    private record Origin(List<Span> spans, int sharedUntil) {
    }

    private static final Pattern PICTURE_TAG = Pattern.compile("<(?:" + String.join("|", ChapterCfi.PICTURES) + ")\\b", Pattern.CASE_INSENSITIVE);

    private final ChapterHtml chapter;
    private final MoonRenderMode mode;
    private final MoonRender.Resources resources;
    private final IntFunction<WrittenText> spineText;
    private final List<MoonSplit.Chunk> chunks;
    private final Map<Integer, MoonRendered> rendered = new HashMap<>();
    private final Map<Integer, Origin> origins = new HashMap<>();
    private final Map<Integer, WrittenText> files = new HashMap<>();
    private final Map<Integer, List<PictureOfFile>> pictures = new HashMap<>();

    private MoonChapterText(ChapterHtml chapter, MoonRenderMode mode, MoonRender.Resources resources,
                            IntFunction<WrittenText> spineText) {
        this.chapter = chapter;
        this.mode = mode;
        this.resources = resources;
        this.spineText = spineText;
        this.chunks = MoonSplit.moonChunks(chapter.html(), mode);
    }

    /**
     * @throws IllegalArgumentException when Moon+ itself would fail to split the chapter
     */
    public static MoonChapterText of(ChapterHtml chapter, EpubPackage epub, MoonRenderMode mode) {
        return of(chapter, epub, mode, spineIndex -> new WrittenText(epub.spineContent(spineIndex)));
    }

    /**
     * As {@link #of(ChapterHtml, EpubPackage, MoonRenderMode)}, with another text of the spine files: the offsets in them
     * are those of the text {@code spineText} gives.
     */
    static MoonChapterText of(ChapterHtml chapter, EpubPackage epub, MoonRenderMode mode, IntFunction<WrittenText> spineText) {
        return new MoonChapterText(chapter, mode, MoonChapterResources.of(chapter, epub), spineText);
    }

    public int chunkCount() {
        return chunks.size();
    }

    /** Whether the chapter has the character at a spine file's plain offset, not only the end of the text before it. */
    boolean holds(int spineIndex, int offset) {
        return find(spineIndex, offset, span -> offset < span.spineEnd()).isPresent();
    }

    /** Chunk {@code split}'s rendered text. */
    public MoonRendered rendered(int split) {
        return rendered.computeIfAbsent(split, s -> {
            MoonSplit.Chunk chunk = chunks.get(s);
            return MoonRender.render(chunk, mode, resources);
        });
    }

    /** What chunk {@code split} has at a rendered offset. */
    MoonPlaceTrace.Chunk trace(int split, int offset) {
        MoonSplit.Chunk chunk = chunks.get(split);
        MoonRendered text = rendered(split);
        return new MoonPlaceTrace.Chunk(chunk.rawStart(), chunk.rawEnd(), text.text().length(), text.inexactReason().isEmpty() ? null : text.exactLength(),
                text.inexactReason().orElse(null), text.toSource(offset), MoonPlaceTrace.Excerpt.of(text.text(), offset));
    }

    /**
     * The spine file position of a Moon+ position, or empty for no such chunk, text Moon+ added itself, or text that isn't
     * in the file's plain text (all of a file that an HTML parser takes to be its {@code <title/>}). As in
     * {@link #toMoon}, the offset is that of a character: for the end of a range, convert its last character and add one.
     * An offset past the chunk's text gives the text's end, not exact: it was measured in another mode or edition.
     */
    public Optional<SpinePosition> toSpine(int split, int offset) {
        if (split < 0 || split >= chunks.size() || offset < 0) {
            return Optional.empty();
        }
        MoonRendered text = rendered(split);
        int plain = text.toSource(offset);
        boolean exact = offset <= text.text().length() && text.isExactPlainOffset(offset)
                && plain < origin(split).sharedUntil();
        return spanAt(split, plain).filter(Span::mapped)
                .map(span -> new SpinePosition(span.spineIndex(), span.spineStart() + plain - span.chunkStart(), exact));
    }

    /**
     * The first and last character of a passage that a spine file has: Moon+'s own at its ends, such as the line break after a
     * paragraph, are left out. Empty without any.
     */
    Optional<List<SpinePosition>> toSpine(int split, int offset, int length) {
        if (split < 0 || split >= chunks.size() || offset < 0) {
            return Optional.empty();
        }
        MoonRendered text = rendered(split);
        int[] own = IntStream.range(offset, Math.min(offset + length, text.text().length()))
                .filter(i -> text.isFromSource(i) && spanAt(split, text.toSource(i)).filter(Span::mapped).isPresent()).toArray();
        return own.length == 0 ? Optional.empty()
                : toSpine(split, own[0]).flatMap(first -> toSpine(split, own[own.length - 1]).map(last -> List.of(first, last)));
    }

    /**
     * A picture of a spine file in a chunk.
     *
     * @param number     which of the file's {@code <img>} and {@code <image>} tags it is, from 0
     * @param moonOffset -1 when Moon+ hides it
     */
    record PictureOfFile(int spineIndex, int number, int moonOffset) {
    }

    /** The pictures of a chunk, also hidden ones. Empty when it can't be told which is which. */
    List<PictureOfFile> pictures(int split) {
        return pictures.computeIfAbsent(split, this::findPictures);
    }

    /** Whether a picture or a player comes first from an offset on, and not a character of the book. */
    boolean startsWithPicture(int split, int offset) {
        return firstShown(split, offset).filter(i -> rendered(split).text().charAt(i) == MoonRender.OBJECT_REPLACEMENT).isPresent();
    }

    /** The picture that comes first from an offset on. Empty when a character of the book does, or a player, or when it can't be told which one it is. */
    Optional<PictureOfFile> pictureFrom(int split, int offset) {
        return firstShown(split, offset).flatMap(i -> pictures(split).stream().filter(picture -> picture.moonOffset() == i).findFirst());
    }

    /** The place of the first character or picture that Moon+ shows from an offset on. */
    Optional<SpinePosition> firstShownInFile(int split, int offset) {
        return firstShown(split, offset).flatMap(i -> toSpine(split, i));
    }

    private Optional<Integer> firstShown(int split, int offset) {
        MoonRendered shown = rendered(split);
        return IntStream.range(offset, shown.text().length()).filter(i -> shown.text().charAt(i) == MoonRender.OBJECT_REPLACEMENT || shown.isTextOfTheBook(i)).boxed().findFirst();
    }

    private List<PictureOfFile> findPictures(int split) {
        MoonSplit.Chunk chunk = chunks.get(split);
        int[] tags = pictureTags(chunk.html());
        int[] shown = rendered(split).pictures().filter(pictures -> pictures.length == tags.length).orElse(null);
        if (shown == null) {
            return List.of();
        }
        Map<Integer, int[]> tagsOfFile = new HashMap<>();
        List<PictureOfFile> found = new ArrayList<>();
        for (int i = 0; i < tags.length; i++) {
            int at = chunk.rawStart() + tags[i] - chunk.carried().length();
            MappedHtml.Piece piece = chapter.pieces().stream().filter(each -> !each.synthetic() && at >= each.at() && at < each.end()).findFirst().orElse(null);
            if (piece != null) {
                WrittenText file = files.computeIfAbsent(piece.spineIndex(), spineText::apply);
                int[] inFile = tagsOfFile.computeIfAbsent(piece.spineIndex(), _ -> pictureTags(file.html()));
                int number = Arrays.binarySearch(inFile, file.position(piece.sourceStart() + at - piece.at()));
                if (number >= 0) {
                    found.add(new PictureOfFile(piece.spineIndex(), number, shown[i]));
                }
            }
        }
        return found;
    }

    /** Not those in a comment. A pattern would look through the whole rest of the text for the end of each comment that has none. */
    static int[] pictureTags(String html) {
        IntStream.Builder tags = IntStream.builder();
        int comment = html.indexOf("<!--");
        int commentEnd = 0;
        Matcher tag = PICTURE_TAG.matcher(html);
        while (tag.find()) {
            while (comment >= 0 && comment < tag.start()) {
                int end = html.indexOf("-->", comment + 4);
                commentEnd = end < 0 ? commentEnd : end + 3;
                comment = end < 0 ? -1 : html.indexOf("<!--", commentEnd);
            }
            if (tag.start() >= commentEnd) {
                tags.add(tag.start());
            }
        }
        return tags.build().toArray();
    }

    /** Whether the pictures come in the order of their tags for an HTML parser, too. It moves one that is in a table, but in no cell, before the table. */
    static boolean staysInOrder(String html) {
        int[] tags = MoonHtml.parse(html).select(String.join(",", ChapterCfi.PICTURES)).stream().mapToInt(picture -> picture.sourceRange().startPos()).toArray();
        return Arrays.equals(tags, Arrays.stream(tags).sorted().toArray());
    }

    /** The span of the chunk that holds the character at a plain offset; at the text's end, the last file's there. */
    private Optional<Span> spanAt(int split, int plain) {
        List<Span> chunkSpans = origin(split).spans();
        return chunkSpans.stream().filter(span -> plain >= span.chunkStart() && plain < span.chunkEnd()).findFirst()
                .or(() -> chunkSpans.reversed().stream().filter(span -> span.mapped() && plain == span.chunkEnd()).findFirst());
    }

    /**
     * The Moon+ position of a spine file's plain offset, or empty when this chapter doesn't hold it, or not as the same
     * text. The end of the chapter's text counts as held, so where one chapter ends and the next one starts in the same
     * file, both answer: a position that starts there is the next chapter's.
     *
     * <p>The offset is that of a character, the one a position starts at. For the end of a range (the offset after its
     * last character) convert the last character and add one: between two paragraphs, the character after the end
     * is past Moon+'s line break, or in another chunk or chapter.
     */
    public Optional<ChunkPosition> toMoon(int spineIndex, int offset) {
        // Only the end of all the chapter has of the file counts: what follows any other span is another one's text.
        return find(spineIndex, offset, span -> offset < span.spineEnd())
                .or(() -> offset == end(spineIndex) ? find(spineIndex, offset, span -> offset == span.spineEnd())
                        : Optional.empty());
    }

    private Optional<ChunkPosition> find(int spineIndex, int offset, Predicate<Span> reaches) {
        for (int split = 0; split < chunks.size(); split++) {
            Origin origin = origin(split);
            for (Span span : origin.spans()) {
                if (span.mapped() && span.spineIndex() == spineIndex && offset >= span.spineStart() && reaches.test(span)) {
                    MoonRendered text = rendered(split);
                    int plain = span.chunkStart() + offset - span.spineStart();
                    int moon = text.toMoon(plain);
                    boolean exact = text.isExactCharacter(moon) && plain < origin.sharedUntil();
                    return Optional.of(new ChunkPosition(split, moon, exact));
                }
            }
        }
        return Optional.empty();
    }

    /** Where the chapter's text of a spine file ends, {@code -1} without any of that file. */
    private int end(int spineIndex) {
        return IntStream.range(0, chunks.size()).boxed().flatMap(split -> origin(split).spans().stream())
                .filter(span -> span.spineIndex() == spineIndex).mapToInt(Span::spineEnd).max().orElse(-1);
    }

    private Origin origin(int split) {
        return origins.computeIfAbsent(split, this::findOrigin);
    }

    /**
     * The chunk's plain text from start to end, each stretch with the place in a spine file where the same text is
     * written. Text of the chunk that isn't in its file as such (Moon+'s own, or markup that parses differently cut
     * out of its file) maps to no file rather than to a guess. A piece without text is a place in its file all the
     * same.
     */
    private Origin findOrigin(int split) {
        MoonSplit.Chunk chunk = chunks.get(split);
        WrittenText chunkText = new WrittenText(MoonChunkParser.BODY + chunk.html());
        int sliceStart = MoonChunkParser.BODY.length() + chunk.carried().length();
        int sliceEnd = MoonChunkParser.BODY.length() + chunk.html().length();
        List<Span> found = new ArrayList<>();
        int sharedUntil = Integer.MAX_VALUE;
        for (MappedHtml.Piece piece : chapter.pieces()) {
            int from = Math.max(piece.at(), chunk.rawStart());
            int to = Math.min(Math.min(piece.end(), chunk.rawEnd()), chunk.rawStart() + sliceEnd - sliceStart);
            if (from < to && !piece.synthetic()) {
                WrittenText file = files.computeIfAbsent(piece.spineIndex(), spineText::apply);
                int fileFrom = piece.sourceStart() + from - piece.at();
                int chunkFrom = chunkText.position(sliceStart + from - chunk.rawStart());
                int chunkTo = chunkText.position(sliceStart + to - chunk.rawStart());
                List<Span> shared = sharedText(piece.spineIndex(), chunkText, chunkFrom, chunkTo, file, file.position(fileFrom));
                sharedUntil = Math.min(sharedUntil, sharedUntil(shared, chunkText.plainOffsetFrom(chunkFrom), file,
                        file.position(fileFrom), file.position(fileFrom) + chunkTo - chunkFrom));
                found.addAll(shared);
            }
        }
        found.sort(Comparator.comparingInt(Span::chunkStart));
        return new Origin(withoutGaps(found, chunkText.text().length()), sharedUntil);
    }

    /** The text written in {@code [from, to)} of the chunk, which is a copy of the file's HTML from {@code fileFrom} on. */
    private static List<Span> sharedText(int spineIndex, WrittenText chunk, int from, int to,
                                         WrittenText file, int fileFrom) {
        List<Span> spans = new ArrayList<>();
        int shift = fileFrom - from;
        List<WrittenText.Stretch> written = chunk.writtenIn(from, to);
        if (written.isEmpty()) {
            int at = chunk.plainOffsetFrom(from);
            spans.add(new Span(at, at, spineIndex, file.plainOffsetFrom(fileFrom)));
        }
        for (WrittenText.Stretch inChunk : written) {
            int start = Math.max(inChunk.start(), from);
            int end = Math.min(inChunk.end(), to);
            for (WrittenText.Stretch inFile : file.writtenIn(start + shift, end + shift)) {
                int commonStart = Math.max(start, inFile.start() - shift);
                int commonEnd = Math.min(end, inFile.end() - shift);
                int chunkStart = chunk.plainOffset(inChunk, commonStart);
                int chunkEnd = chunk.plainOffset(inChunk, commonEnd);
                int spineStart = file.plainOffset(inFile, commonStart + shift);
                int spineEnd = file.plainOffset(inFile, commonEnd + shift);
                if (chunk.text().substring(chunkStart, chunkEnd).equals(file.text().substring(spineStart, spineEnd))) {
                    spans.add(new Span(chunkStart, chunkEnd, spineIndex, spineStart));
                }
            }
        }
        return spans;
    }

    /**
     * @param shared   the text of the file's {@code [fileFrom, fileTo)} that the chunk has too, as it is written
     * @param chunkEnd where the chunk's text before it ends
     * @return where the chunk's text ends before the first text that only the file has
     */
    private static int sharedUntil(List<Span> shared, int chunkEnd, WrittenText file, int fileFrom, int fileTo) {
        int next = 0;
        int before = chunkEnd;
        for (WrittenText.Stretch stretch : file.writtenIn(fileFrom, fileTo)) {
            int at = file.plainOffset(stretch, Math.max(stretch.start(), fileFrom));
            int end = file.plainOffset(stretch, Math.min(stretch.end(), fileTo));
            for (; next < shared.size() && shared.get(next).spineStart() >= at && shared.get(next).spineEnd() <= end; next++) {
                Span span = shared.get(next);
                if (!file.text().substring(at, span.spineStart()).isBlank()) {
                    return before;
                }
                at = span.spineEnd();
                before = span.chunkEnd();
            }
            if (!file.text().substring(at, end).isBlank()) {
                return before;
            }
        }
        return Integer.MAX_VALUE;
    }

    /** Spans in order, joined where one goes on where the last one ended, with the text in none as {@code NO_FILE}. */
    private static List<Span> withoutGaps(List<Span> found, int length) {
        List<Span> out = new ArrayList<>();
        int end = 0;
        for (Span span : found) {
            if (span.chunkStart() > end) {
                out.add(new Span(end, span.chunkStart(), Span.NO_FILE, 0));
            }
            Span last = out.isEmpty() ? null : out.getLast();
            if (last != null && last.spineIndex() == span.spineIndex() && last.chunkEnd() == span.chunkStart()
                    && last.spineEnd() == span.spineStart()) {
                out.set(out.size() - 1, new Span(last.chunkStart(), span.chunkEnd(), last.spineIndex(), last.spineStart()));
            } else {
                out.add(span);
            }
            end = span.chunkEnd();
        }
        if (end < length) {
            out.add(new Span(end, length, Span.NO_FILE, 0));
        }
        return List.copyOf(out);
    }
}
