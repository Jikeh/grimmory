package org.booklore.service.moonsync.position.mobi;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.function.Function;

/**
 * What a MOBI-family file has, before Grimmory's reader ({@link MobiBook}) or Moon+'s library ({@link LibmobiFiles}) makes
 * anything of it. Of a joint file, which has the book twice, that is the KF8 half, as both take it.
 *
 * @param file    all records of the file, in a joint one those of both halves
 * @param first   the header of the file, in a joint one that of the MOBI6 half
 * @param records those of the half that is read
 * @param text    decompressed
 * @param kf8     the parts of the text, {@code null} for MOBI6
 */
record MobiSource(Path path, MobiRecords file, MobiHeader first, MobiRecords records, MobiHeader header, byte[] text,
                  @Nullable Kf8Text kf8) {

    /**
     * @param use what is done with it while the file is open
     * @throws MobiContentException when the book can't be decoded
     */
    static <T> T read(Path path, Function<MobiSource, T> use) {
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            return use.apply(of(path, MobiRecords.of(file)));
        } catch (IOException | UncheckedIOException | ArithmeticException e) {
            throw new MobiContentException("can't read " + path.getFileName(), e);
        }
    }

    private static MobiSource of(Path path, MobiRecords file) {
        MobiHeader first = MobiHeader.of(file.record(0));
        Integer second = first.isKf8() ? null : first.kf8Record();
        MobiHeader kf8 = second == null ? null : kf8Half(file, second);
        if (kf8 != null && !kf8.isKf8()) {
            throw new MobiContentException("the second half of the book isn't KF8");
        }
        MobiHeader header = kf8 == null ? first : kf8;
        MobiRecords records = kf8 == null ? file : file.from(second);
        // Grimmory's reader doesn't look, and shows the encrypted text as it is.
        if (header.isProtected()) {
            throw new MobiContentException("the book is protected");
        }
        if (header.isKf8() && !header.hasExth()) {
            throw new MobiContentException("a KF8 book without EXTH header, which Grimmory's reader can't open");
        }
        byte[] text = MobiTextRecords.read(records, header);
        return new MobiSource(path, file, first, records, header, text,
                header.kf8() == null ? null : Kf8Text.of(text, records, header.kf8()));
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

    MobiTextDecoder decoder() {
        return MobiTextDecoder.of(header.encoding());
    }
}
