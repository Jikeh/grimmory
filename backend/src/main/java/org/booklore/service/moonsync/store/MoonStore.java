package org.booklore.service.moonsync.store;

import java.util.List;
import java.util.Optional;

/**
 * Moon+'s sync folder: the {@code .po} and {@code .an} files Moon+ and Grimmory exchange. Files are addressed by
 * name and hold raw bytes; what they mean is up to {@code MoonPosition} and {@code MoonAnnotationFile}.
 *
 * <p>Moon+ writes to the folder at any time, so a caller that must not overwrite a newer file calls {@link #find}
 * right before {@link #write} and compares the modified time and checksum with those it last saw.
 */
public interface MoonStore {

    /** Every file in the folder, in no particular order. */
    List<MoonFile> list();

    /** The file's current modified time and checksum, or empty when it doesn't exist. */
    Optional<MoonFile> find(String name);

    /** The file's content, or empty when it doesn't exist. */
    Optional<byte[]> read(String name);

    /** Creates the file or replaces its content. The modified time moves even when the content is the same. */
    MoonFile write(String name, byte[] content);
}
