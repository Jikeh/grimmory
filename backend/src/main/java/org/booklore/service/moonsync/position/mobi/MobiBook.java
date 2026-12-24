package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.ChapterText;
import org.booklore.service.moonsync.position.epub.ReaderText;
import org.jsoup.nodes.TextNode;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A MOBI-family book ({@code .mobi}, {@code .azw}, {@code .azw3}) as Grimmory's reader has it: a port of the parts of
 * foliate's {@code mobi.js} (the reader's copy: {@code frontend/src/assets/foliate}) that decide which text is in which
 * section, and what tree the browser makes of it. A CFI counts in that tree, so oddities of the reader are kept. The
 * differential harness ({@code mobi-sections}) compares the two.
 *
 * <p>Of a joint file, which has the book twice, the reader takes the KF8 half. So does Moon+
 * ({@code docs/moon-sync/moon-format-reference.md}, "MOBI family").
 */
public final class MobiBook {

    public enum Format { MOBI6, KF8 }

    /** Comparing a section's two trees takes time by the square of its tags. */
    private static final int MAX_COMPARED_TAGS = 20_000;

    private static final Pattern EMBEDDED_DRAWING = Pattern.compile("kindle:embed:\\w+\\?mime=image/svg\\+xml");

    /** The reader puts another address in the place of these wherever they are, in a KF8 book. */
    private static final Pattern REPLACED_ADDRESS = Pattern.compile("kindle:(?:flow|embed):\\w");

    private final Format format;
    private final List<MobiSection> sections;
    private final boolean allXml;

    private MobiBook(Format format, List<MobiSection> sections) {
        this.format = format;
        this.sections = List.copyOf(sections);
        this.allXml = sections.stream().allMatch(MobiSection::xml);
    }

    /** @throws MobiContentException when the book can't be decoded */
    public static MobiBook read(Path path) {
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            MobiRecords records = MobiRecords.of(file);
            MobiHeader header = MobiHeader.of(records.record(0));
            Integer second = header.isKf8() ? null : header.kf8Record();
            MobiHeader kf8 = second == null ? null : kf8Half(records, second);
            if (kf8 == null) {
                return of(records, header);
            }
            if (!kf8.isKf8()) {
                throw new MobiContentException("the second half of the book isn't KF8");
            }
            return of(records.from(second), kf8);
        } catch (IOException | UncheckedIOException | ArithmeticException e) {
            throw new MobiContentException("can't read " + path.getFileName(), e);
        }
    }

    /**
     * The reader falls back to the first half when the second one's header can't be read. That is certain where there is
     * no header. With a damaged one, it depends on what the reader looks at, and the book is refused.
     */
    static @Nullable MobiHeader kf8Half(MobiRecords records, int record) {
        if (!records.has(record)) {
            return null;
        }
        byte[] header = records.record(record);
        return MobiHeader.isHeader(header) ? MobiHeader.of(header) : null;
    }

    private static MobiBook of(MobiRecords records, MobiHeader header) {
        // Grimmory's reader doesn't look, and shows the encrypted text as it is.
        if (header.isProtected()) {
            throw new MobiContentException("the book is protected");
        }
        if (header.isKf8() && !header.hasExth()) {
            throw new MobiContentException("a KF8 book without EXTH header, which Grimmory's reader can't open");
        }
        byte[] text = MobiTextRecords.read(records, header);
        MobiTextDecoder decoder = MobiTextDecoder.of(header.encoding());
        MobiHeader.Kf8 kf8 = header.kf8();
        return kf8 == null ? new MobiBook(Format.MOBI6, Mobi6Sections.of(text, decoder))
                : new MobiBook(Format.KF8, Kf8Sections.of(text, decoder, records, kf8));
    }

    public Format format() {
        return format;
    }

    public List<MobiSection> sections() {
        return sections;
    }

    /**
     * Whether {@link MobiSection#text} is certainly what the reader has. It isn't:
     * <ul>
     *   <li>in a book with a KF8 file that isn't well-formed: once the reader has opened that one, it takes all it opens
     *       later as HTML too, and nobody knows what it opened before. Only sections that are the same in both ways are
     *       exact, and not too large to find out;</li>
     *   <li>where the browser has other text than what is written ({@link ReaderText#exact}): a section that says it is in
     *       another encoding than UTF-8, an XHTML name for a character that the browser doesn't know, a
     *       reference to a carriage return in a text, or in HTML a {@code <noscript>} or one of a few
     *       things jsoup reads in another way;</li>
     *   <li>with a drawing (SVG) that isn't well-formed, of which the browser shows a part and an error message, or that has
     *       other text there for the same reasons as a section or because it defines entities;</li>
     *   <li>with a drawing that is a file of its own in the book ({@code kindle:embed}), which isn't read here;</li>
     *   <li>with the address of a resource ({@code kindle:flow} or {@code kindle:embed}) in the text itself, which the reader
     *       replaces there as well.</li>
     * </ul>
     * None of the real books the decoder was compared on has such a section ({@code docs/moon-sync/mobi-decoding.md}).
     */
    public boolean isExact(MobiSection section) {
        if (EMBEDDED_DRAWING.matcher(section.html()).find() || !section.drawings().values().stream().allMatch(MobiBook::isDrawingExact)) {
            return false;
        }
        if (!section.xml()) {
            return isExactAs(null, section);
        }
        return isExactAs(ReaderText.XHTML, section) && (allXml || section.tags() <= MAX_COMPARED_TAGS && isExactAs(null, section)
                && ReaderTree.haveSamePlaces(section.tree(true), section.tree(false)));
    }

    private static boolean isDrawingExact(String drawing) {
        ReaderText text = ReaderText.of(drawing, ReaderText.XHTML);
        return text.xml() && text.exact() && !drawing.contains("<!ENTITY")
                && !hasReplacedAddress(text.text().document().nodeStream(TextNode.class));
    }

    private static boolean hasReplacedAddress(Stream<TextNode> texts) {
        return texts.anyMatch(text -> REPLACED_ADDRESS.matcher(text.getWholeText()).find());
    }

    /**
     * The text of a drawing is put into the section, and is then in the encoding that the section says as well.
     *
     * @param mediaType what the reader takes the section for, {@code null} for HTML
     */
    private boolean isExactAs(@Nullable String mediaType, MobiSection section) {
        ReaderText text = ReaderText.of(section.html(), mediaType);
        return text.exact() && (section.drawings().isEmpty() || !text.saysOtherEncoding())
                && (format == Format.MOBI6 || !hasReplacedAddress(text.text().segments().stream().map(ChapterText.Segment::node)));
    }
}
