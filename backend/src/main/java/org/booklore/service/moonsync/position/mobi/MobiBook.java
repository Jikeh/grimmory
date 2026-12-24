package org.booklore.service.moonsync.position.mobi;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.List;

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

    private final Format format;
    private final List<MobiSection> sections;

    private MobiBook(Format format, List<MobiSection> sections) {
        this.format = format;
        this.sections = List.copyOf(sections);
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
        } catch (IOException | ArithmeticException e) {
            throw new MobiContentException("can't read " + path.getFileName(), e);
        }
    }

    /** The reader falls back to the first half when the second one's header can't be read. */
    private static @Nullable MobiHeader kf8Half(MobiRecords records, int record) {
        try {
            return MobiHeader.of(records.record(record));
        } catch (MobiContentException e) {
            return null;
        }
    }

    private static MobiBook of(MobiRecords records, MobiHeader header) {
        if (header.isKf8() && !header.hasExth()) {
            throw new MobiContentException("a KF8 book without EXTH header, which Grimmory's reader can't open");
        }
        byte[] text = MobiTextRecords.read(records, header);
        MobiTextDecoder decoder = MobiTextDecoder.of(header.encoding());
        return header.kf8() == null ? new MobiBook(Format.MOBI6, Mobi6Sections.of(text, decoder))
                : new MobiBook(Format.KF8, Kf8Sections.of(text, decoder, records, header.kf8()));
    }

    public Format format() {
        return format;
    }

    public List<MobiSection> sections() {
        return sections;
    }
}
