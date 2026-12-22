package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonChapterAssembly.ChapterHtml;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.IntFunction;

/**
 * Moon+'s text of one chapter, chunk by chunk, and the map between a Moon+ position in it ({@code split},
 * {@code offset}) and a spine file's plain-text offset ({@link ChapterText}), which is what an EPUB CFI addresses.
 *
 * <p>The chapter is Moon+'s own assembly ({@link MoonChapterAssembly}: its spine files, the markup Moon+ inserts
 * between them), cut into Moon+'s chunks ({@link MoonSplit#moonChunks}) and rendered with Moon+'s rules
 * ({@link MoonRender}). A rendered offset goes to the chunk's plain offset ({@link MoonRendered#toSource}), and from
 * there, through the assembly's {@link MappedHtml.Piece}s, to the spine file it was copied from. Text Moon+ inserted
 * itself (an empty chapter's title) maps to no file.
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
    }

    /** A position in the HTML of a chunk or of a spine file. */
    private record Place(int owner, int position) {
    }

    private final ChapterHtml chapter;
    private final MoonRenderMode mode;
    private final MoonRender.Resources resources;
    private final IntFunction<String> spineContent;
    private final List<MoonSplit.Chunk> chunks;
    private final Map<Integer, MoonRendered> rendered = new HashMap<>();
    private final Map<Integer, List<Span>> spans = new HashMap<>();
    private final Map<Integer, String> files = new HashMap<>();
    private final Map<Place, Integer> chunkPlainBefore = new HashMap<>();
    private final Map<Place, Integer> filePlainBefore = new HashMap<>();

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
        List<Span> chunkSpans = spans(split);
        for (int i = 0; i < chunkSpans.size(); i++) {
            Span span = chunkSpans.get(i);
            boolean last = i == chunkSpans.size() - 1;
            if (plain >= span.chunkStart() && (plain < span.chunkEnd() || (last && plain == span.chunkEnd()))) {
                if (!span.mapped()) {
                    return Optional.empty();
                }
                // Right where the uncertain text starts, everything before it is certain, and so is the plain offset.
                // The other way round (toMoon), what Moon+ may have inserted there would move the character itself.
                return Optional.of(new SpinePosition(span.spineIndex(), span.spineStart() + plain - span.chunkStart(),
                        offset <= text.exactLength() || text.inexactReason().isEmpty()));
            }
        }
        return Optional.empty();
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
        for (int split = 0; split < chunks.size(); split++) {
            for (Span span : spans(split)) {
                int length = span.chunkEnd() - span.chunkStart();
                if (span.spineIndex() == spineIndex && offset >= span.spineStart() && offset <= span.spineStart() + length) {
                    if (offset == span.spineStart() + length && length > 0 && continues(split, span)) {
                        continue; // the next span starts there
                    }
                    MoonRendered text = rendered(split);
                    int moon = text.toMoon(span.chunkStart() + offset - span.spineStart());
                    return Optional.of(new ChunkPosition(split, moon, text.isExactCharacter(moon)));
                }
            }
        }
        return Optional.empty();
    }

    /** Whether the file text right after {@code span} is in this chapter too. */
    private boolean continues(int split, Span span) {
        for (int s = split; s < chunks.size(); s++) {
            for (Span next : spans(s)) {
                if (next != span && next.spineIndex() == span.spineIndex()
                        && next.spineStart() == span.spineStart() + span.chunkEnd() - span.chunkStart()) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<Span> spans(int split) {
        return spans.computeIfAbsent(split, this::buildSpans);
    }

    /**
     * The chunk's plain text, piece by piece: each piece's slice of the chunk and of its spine file, compared by
     * plain length (text parsed up to each boundary, as readsync measures chunk starts). A piece whose two lengths
     * differ (markup that parses differently cut out of its file) maps to no file rather than to a guess.
     */
    private List<Span> buildSpans(int split) {
        MoonSplit.Chunk chunk = chunks.get(split);
        String html = chunk.html();
        int sliceEnd = html.length();
        List<Span> out = new ArrayList<>();
        for (MappedHtml.Piece piece : chapter.pieces()) {
            int from = Math.max(piece.at(), chunk.rawStart());
            int to = Math.min(piece.end(), chunk.rawEnd());
            if (from >= to) {
                continue;
            }
            int chunkFrom = Math.min(chunk.carried().length() + from - chunk.rawStart(), sliceEnd);
            int chunkTo = Math.min(chunk.carried().length() + to - chunk.rawStart(), sliceEnd);
            int start = chunkPlainBefore(split, html, chunkFrom);
            int end = chunkPlainBefore(split, html, chunkTo);
            if (piece.synthetic()) {
                out.add(new Span(start, end, Span.NO_FILE, 0));
                continue;
            }
            String file = files.computeIfAbsent(piece.spineIndex(), spineContent::apply);
            int fileFrom = piece.sourceStart() + from - piece.at();
            int fileTo = fileFrom + (to - from);
            int spineStart = filePlainBefore(piece.spineIndex(), file, fileFrom);
            int spineEnd = filePlainBefore(piece.spineIndex(), file, fileTo);
            boolean sameLength = spineEnd - spineStart == end - start;
            out.add(new Span(start, end, sameLength ? piece.spineIndex() : Span.NO_FILE, sameLength ? spineStart : 0));
        }
        return List.copyOf(out);
    }

    private int chunkPlainBefore(int split, String html, int position) {
        return chunkPlainBefore.computeIfAbsent(new Place(split, position),
                k -> ChapterText.of(MoonChunkParser.BODY + html.substring(0, position)).length());
    }

    private int filePlainBefore(int spineIndex, String file, int position) {
        MoonChapterAssembly.BodyRange body = MoonChapterAssembly.htmlBody(file);
        // Moon+'s chapter holds the body only: text after </body> (which the HTML parser moves into it) isn't in it.
        int at = Math.min(position, body.end());
        return filePlainBefore.computeIfAbsent(new Place(spineIndex, at), k -> plainLength(file, at));
    }

    private static int plainLength(String html, int position) {
        return position == 0 ? 0 : ChapterText.of(html.substring(0, position)).length();
    }
}
