package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.OptionalDouble;

/** Places in the text of an EPUB or a MOBI-family book: CFIs in Grimmory. */
@RequiredArgsConstructor
final class EbookPlaces implements BookPlaces {

    /** From here on Grimmory shows 100%. */
    private static final double END = 99.95;

    private final MoonCfiConverter converter;

    @Override
    public Optional<InReader> toReader(MoonPosition moon) {
        return moon instanceof MoonPosition.Epub at
                ? converter.toCfi(at.chapter(), at.split(), Math.toIntExact(at.offset())).map(EbookPlaces::inReader)
                : Optional.empty();
    }

    static InReader inReader(ReaderPosition place) {
        return new InReader(place.cfi(), place.href(), place.exact());
    }

    @Override
    public Optional<InMoon> toMoon(String page, @Nullable MoonPosition last) {
        return converter.startInMoon(page, chapterOf(last)).map(point -> new InMoon(MoonPlace.keyOf(point), point.exact()));
    }

    static int chapterOf(@Nullable MoonPosition last) {
        return last instanceof MoonPosition.Epub at ? at.chapter() : MoonCfiConverter.NO_CHAPTER;
    }

    @Override
    public GrimmoryPlace definite(GrimmoryPlace place) {
        return place.position() == null || converter.leadsToAPlace(place.position()) ? place : new GrimmoryPlace(null, place.percent(), place.readAt());
    }

    @Override
    public boolean covers(String page, String position) {
        return page.equals(position) || converter.covers(page, position);
    }

    @Override
    public OptionalDouble percent(@Nullable String position) {
        OptionalDouble fraction = converter.fraction(position);
        return fraction.isPresent() ? OptionalDouble.of(fraction.getAsDouble() * 100) : fraction;
    }

    /** The top of the last page isn't quite the end of the book, but Moon+ says 100% there, too. */
    @Override
    public double percentInMoon(GrimmoryPlace place) {
        return place.percent() >= END ? 100 : percent(place.position()).orElseThrow();
    }

    @Override
    public Optional<Boolean> isAtStart(String position) {
        return converter.isAtStart(position);
    }

    @Override
    public Optional<String> chapterTitle(MoonPosition moon) {
        return moon instanceof MoonPosition.Epub at ? converter.chapterTitle(at.chapter()) : Optional.empty();
    }
}
