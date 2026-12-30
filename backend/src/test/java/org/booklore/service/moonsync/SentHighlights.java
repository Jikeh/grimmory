package org.booklore.service.moonsync;

import org.booklore.model.dto.Annotation;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

/** What Grimmory makes of Moon+'s highlight file, for tests outside this package. */
public final class SentHighlights {

    private SentHighlights() {
    }

    /** @return the file with a highlight of Grimmory's that Moon+ doesn't have; the same when there is no place for it */
    public static MoonAnnotationFile add(MoonAnnotationFile file, MoonCfiConverter book, String cfi, String text, String color, Instant changedAt) {
        Annotation annotation = Annotation.builder().id(1L).cfi(cfi).text(text).color(color).updatedAt(LocalDateTime.ofInstant(changedAt, ZoneId.systemDefault())).build();
        return MoonHighlightSending.of(file, MoonHighlightSending.bookIn(file).orElseThrow(),
                new MoonHighlightSending.Ours(List.of(), List.of(annotation), List.of(), Set.of(), Set.of()), () -> book).toWrite();
    }
}
