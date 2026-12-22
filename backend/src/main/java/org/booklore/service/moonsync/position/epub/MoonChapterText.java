package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonChapterAssembly.ChapterHtml;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.IntFunction;
import java.util.function.Predicate;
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

    private final ChapterHtml chapter;
    private final MoonRenderMode mode;
    private final MoonRender.Resources resources;
    private final IntFunction<String> spineContent;
    private final List<MoonSplit.Chunk> chunks;
    private final Map<Integer, MoonRendered> rendered = new HashMap<>();
    private final Map<Integer, List<Span>> spans = new HashMap<>();
    private final Map<Integer, WrittenText> files = new HashMap<>();

    private MoonChapterText(ChapterHtml chapter, MoonRenderMode mode, MoonRender.Resources resources,
                            IntFunction<String> spineContent) {
        this.chapter = chapter;
        this.mode = mode;
        this.resources = resources;
        this.spineContent = spineContent;
        this.chunks = MoonSplit.moonChunks(chapter.html(), mode);
    }

    /**
     * @throws IllegalArgumentException when Moon+ itself would fail to split the chapter
     */
    public static MoonChapterText of(ChapterHtml chapter, EpubPackage epub, MoonRenderMode mode) {
        return new MoonChapterText(chapter, mode, MoonChapterResources.of(chapter, epub), epub::spineContent);
    }

    public int chunkCount() {
        return chunks.size();
    }

    /** Chunk {@code split}'s rendered text. */
    public MoonRendered rendered(int split) {
        return rendered.computeIfAbsent(split, s -> {
            MoonSplit.Chunk chunk = chunks.get(s);
            return MoonRender.render(chunk, mode, resources);
        });
    }

    /**
     * The spine file position of a Moon+ position, or empty for no such chunk or text Moon+ added itself. As in
     * {@link #toMoon}, the offset is that of a character: for the end of a range, convert its last character and add one.
     */
    public Optional<SpinePosition> toSpine(int split, int offset) {
        if (split < 0 || split >= chunks.size() || offset < 0) {
            return Optional.empty();
        }
        MoonRendered text = rendered(split);
        int plain = text.toSource(offset);
        // Right where the uncertain text starts, everything before it is certain, and so is the plain offset.
        // The other way round (toMoon), what Moon+ may have inserted there would move the character itself.
        boolean exact = offset <= text.exactLength() || text.inexactReason().isEmpty();
        return spanAt(split, plain).filter(Span::mapped)
                .map(span -> new SpinePosition(span.spineIndex(), span.spineStart() + plain - span.chunkStart(), exact));
    }

    /** The span of the chunk that holds the character at a plain offset; at the text's end, the last file's there. */
    private Optional<Span> spanAt(int split, int plain) {
        List<Span> chunkSpans = spans(split);
        return chunkSpans.stream().filter(span -> plain >= span.chunkStart() && plain < span.chunkEnd()).findFirst()
                .or(() -> chunkSpans.reversed().stream().filter(span -> span.mapped() && plain == span.chunkEnd()).findFirst());
    }

    /**
     * The Moon+ position of a spine file's plain offset, or empty when this chapter doesn't hold it. The end of the
     * chapter's text counts as held, so where one chapter ends and the next one starts in the same file, both answer:
     * a position that starts there is the next chapter's.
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
            for (Span span : spans(split)) {
                if (span.spineIndex() == spineIndex && offset >= span.spineStart() && reaches.test(span)) {
                    MoonRendered text = rendered(split);
                    int moon = text.toMoon(span.chunkStart() + offset - span.spineStart());
                    return Optional.of(new ChunkPosition(split, moon, text.isExactCharacter(moon)));
                }
            }
        }
        return Optional.empty();
    }

    /** Where the chapter's text of a spine file ends, {@code -1} without any of that file. */
    private int end(int spineIndex) {
        return IntStream.range(0, chunks.size()).boxed().flatMap(split -> spans(split).stream())
                .filter(span -> span.spineIndex() == spineIndex).mapToInt(Span::spineEnd).max().orElse(-1);
    }

    private List<Span> spans(int split) {
        return spans.computeIfAbsent(split, this::buildSpans);
    }

    /**
     * The chunk's plain text from start to end, each stretch with the place in a spine file where the same text is
     * written. Text of the chunk that isn't in its file as such (Moon+'s own, or markup that parses differently cut
     * out of its file) maps to no file rather than to a guess. A piece without text is a place in its file all the
     * same.
     */
    private List<Span> buildSpans(int split) {
        MoonSplit.Chunk chunk = chunks.get(split);
        WrittenText chunkText = new WrittenText(MoonChunkParser.BODY + chunk.html());
        int sliceStart = MoonChunkParser.BODY.length() + chunk.carried().length();
        int sliceEnd = MoonChunkParser.BODY.length() + chunk.html().length();
        List<Span> found = new ArrayList<>();
        for (MappedHtml.Piece piece : chapter.pieces()) {
            int from = Math.max(piece.at(), chunk.rawStart());
            int to = Math.min(Math.min(piece.end(), chunk.rawEnd()), chunk.rawStart() + sliceEnd - sliceStart);
            if (from < to && !piece.synthetic()) {
                WrittenText file = files.computeIfAbsent(piece.spineIndex(), i -> new WrittenText(spineContent.apply(i)));
                int fileFrom = piece.sourceStart() + from - piece.at();
                addSpans(found, piece.spineIndex(), chunkText, chunkText.position(sliceStart + from - chunk.rawStart()),
                        chunkText.position(sliceStart + to - chunk.rawStart()), file, file.position(fileFrom));
            }
        }
        found.sort(Comparator.comparingInt(Span::chunkStart));
        return withoutGaps(found, chunkText.text().length());
    }

    /** The text written in {@code [from, to)} of the chunk, which is a copy of the file's HTML from {@code fileFrom} on. */
    private static void addSpans(List<Span> spans, int spineIndex, WrittenText chunk, int from, int to,
                                 WrittenText file, int fileFrom) {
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
