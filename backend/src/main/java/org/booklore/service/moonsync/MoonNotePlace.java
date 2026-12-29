package org.booklore.service.moonsync;

import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Where one of Moon+'s notes starts, which is all that Moon+ tells its notes apart by. Bookmarks have one, too. */
record MoonNotePlace(int chapter, int split, long position) {

    private static final String SEPARATOR = " ";
    private static final String PART_SEPARATOR = "/";

    static MoonNotePlace of(MoonAnnotationRecord note) {
        return new MoonNotePlace(note.chapter(), note.split(), note.offset());
    }

    static MoonNotePlace of(MoonHighlightKey key) {
        return new MoonNotePlace(key.chapter(), key.split(), key.position());
    }

    static MoonNotePlace of(MoonHighlightEntity known) {
        return of(MoonHighlightKey.of(known));
    }

    /** Of all the notes that the phone had when it wrote the file. */
    static Set<MoonNotePlace> ofLive(List<MoonAnnotationRecord> records) {
        return records.stream().filter(record -> !MoonHighlightSending.isRemains(record)).map(MoonNotePlace::of).collect(Collectors.toSet());
    }

    /** To store them, for {@link #parse}. */
    static String format(Set<MoonNotePlace> places) {
        return places.stream().map(place -> place.chapter + PART_SEPARATOR + place.split + PART_SEPARATOR + place.position).sorted().collect(Collectors.joining(SEPARATOR));
    }

    /** @return null for null: nobody looked yet */
    static @Nullable Set<MoonNotePlace> parse(@Nullable String places) {
        if (places == null) {
            return null;
        }
        return Arrays.stream(places.split(SEPARATOR)).filter(place -> !place.isEmpty()).map(place -> place.split(PART_SEPARATOR))
                .map(parts -> new MoonNotePlace(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Long.parseLong(parts[2]))).collect(Collectors.toSet());
    }
}
