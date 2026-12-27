package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Where places in one book are to each other. By their exact places if they have one, or else by their percentages, which
 * Moon+, Grimmory's reader and {@link BookPlaces#percent} each count a bit differently.
 */
@RequiredArgsConstructor
final class PlaceComparison {

    /** For a book that wasn't read yet, or can't be: there are only percentages. */
    static final PlaceComparison BY_PERCENT = new PlaceComparison(null);

    /** What a percentage may be off by after it was rounded and stored as a float. */
    private static final double PERCENT_TOLERANCE = 0.1;
    /** In percentage points: how far off a page can seem that the reader opened by a percentage. */
    private static final double PAGE_TOLERANCE = 1;

    private final @Nullable BookPlaces book;

    static boolean isSamePercent(double a, double b) {
        return Math.abs(a - b) <= PERCENT_TOLERANCE;
    }

    boolean isSamePlace(GrimmoryPlace grimmory, MoonPlace moon) {
        if (!grimmory.exists()) {
            return false;
        }
        String page = definite(grimmory).position();
        return moon.place() != null && page != null ? isOnPage(page, moon.place().position())
                : isSamePercent(grimmory.percent(), moon.percent());
    }

    /** Whether Moon+ is in the line that a page of Grimmory's reader starts with, or next to it: it can give the one before as its place. */
    boolean isAtTopOf(GrimmoryPlace page, MoonPlace moon) {
        return book != null && page.position() != null && book.toMoon(page.position(), moon.position())
                .filter(top -> MoonPlace.isNearby(top.key(), moon.position())).isPresent();
    }

    private boolean isOnPage(String page, String position) {
        return page.equals(position) || book != null && book.covers(page, position);
    }

    boolean isElsewhere(GrimmoryPlace now, GrimmoryPlace then) {
        if (!now.exists() || !then.exists()) {
            return now.exists() != then.exists();
        }
        if (now.position() != null && now.position().equals(then.position())) {
            return false;
        }
        GrimmoryPlace grimmory = definite(now);
        GrimmoryPlace before = definite(then);
        if (grimmory.position() != null && before.position() != null) {
            return !isOnPage(grimmory.position(), before.position());
        }
        if (grimmory.position() != null) {
            // The reader went there by the percentage and saved the page it found, with the percentage at its end. That
            // can be the page next to it, as the reader rounds, and it counts in pages where percent() counts in text.
            double start = percent(grimmory.position()).orElse(grimmory.percent());
            double tolerance = Math.max(PAGE_TOLERANCE, grimmory.percent() - start);
            return before.percent() < start - tolerance || before.percent() > grimmory.percent() + tolerance;
        }
        return !isSamePercent(grimmory.percent(), before.percent());
    }

    /** As {@link BookPlaces#definite}: an exact position that leads nowhere in this book, or to no certain place, is none. */
    GrimmoryPlace definite(GrimmoryPlace place) {
        return book == null ? place : book.definite(place);
    }

    /** How much further Grimmory is, in percentage points: percentages are counted differently, and Moon+'s can lag behind. */
    double percentBehind(MoonPlace moon, GrimmoryPlace grimmory) {
        OptionalDouble there = percent(moon.place() == null ? null : moon.place().position());
        OptionalDouble here = percent(grimmory.position());
        return there.isPresent() && here.isPresent() ? here.getAsDouble() - there.getAsDouble() : grimmory.percent() - moon.percent();
    }

    /** Whether a place came with Moon+'s percentage, to the decimal that both are given with, and not with its own. */
    boolean hasPercentOfMoon(GrimmoryPlace place, double moonPercent) {
        OptionalDouble own = percent(place.position());
        long given = Math.round(place.percent() * 10);
        return own.isPresent() && given == Math.round(moonPercent * 10) && given != Math.round(own.getAsDouble() * 10);
    }

    private OptionalDouble percent(@Nullable String position) {
        return book == null ? OptionalDouble.empty() : book.percent(position);
    }

    boolean isAtStart(GrimmoryPlace grimmory) {
        String position = definite(grimmory).position();
        Optional<Boolean> byPlace = position == null || book == null ? Optional.empty() : book.isAtStart(position);
        return byPlace.orElseGet(() -> grimmory.exists() && grimmory.percent() < PAGE_TOLERANCE);
    }
}
