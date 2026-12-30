package org.booklore.service.moonsync;

import java.time.Instant;
import java.util.Comparator;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * How large the phone's copy of a book is, as far as anything says that. It needn't be the size that the book has here: Grimmory can have written another cover
 * into it since.
 *
 * @param bytes the size
 * @param at    when it was that
 */
record SizeOnPhone(long bytes, Instant at) {

    static Optional<SizeOnPhone> latest(Optional<SizeOnPhone> one, Optional<SizeOnPhone> other) {
        return Stream.concat(one.stream(), other.stream()).max(Comparator.comparing(SizeOnPhone::at));
    }
}
