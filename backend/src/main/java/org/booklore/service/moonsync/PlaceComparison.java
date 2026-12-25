package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Where places in one book are to each other. By their exact places if they have one, or else by their percentages, which
 * Moon+, Grimmory's reader and {@link #fraction} each count a bit differently.
 */
@RequiredArgsConstructor
final class PlaceComparison {

    /** For a book that wasn't read yet, or can't be: there are only percentages. */
    static final PlaceComparison BY_PERCENT = new PlaceComparison(null);

    /** What a percentage may be off by after it was rounded and stored as a float. */
    private static final double PERCENT_TOLERANCE = 0.1;
    /** In percentage points: how far off a page can seem that the reader opened by a percentage. */
    private static final double PAGE_TOLERANCE = 1;

    private final @Nullable MoonCfiConverter converter;

    static boolean isSamePercent(double a, double b) {
        return Math.abs(a - b) <= PERCENT_TOLERANCE;
    }

    boolean isSamePlace(GrimmoryPlace grimmory, MoonPlace moon) {
        if (!grimmory.exists()) {
            return false;
        }
        return moon.place() != null && definite(grimmory).cfi() != null ? isOnPage(grimmory.cfi(), moon.place().cfi())
                : isSamePercent(grimmory.percent(), moon.percent());
    }

    /** Whether Moon+ is in the line that a page of Grimmory's reader starts with, or next to it: it can give the one before as its place. */
    boolean isAtTopOf(GrimmoryPlace page, MoonPlace moon) {
        return converter != null && page.cfi() != null && converter.startInMoon(page.cfi(), moon.position().chapter())
                .filter(top -> MoonPlace.isNearby(top.chapter() + "@" + top.split() + "#" + top.offset(), moon.position())).isPresent();
    }

    private boolean isOnPage(String page, String cfi) {
        return page.equals(cfi) || converter != null && converter.covers(page, cfi);
    }

    boolean isElsewhere(GrimmoryPlace now, GrimmoryPlace then) {
        if (!now.exists() || !then.exists()) {
            return now.exists() != then.exists();
        }
        if (now.cfi() != null && now.cfi().equals(then.cfi())) {
            return false;
        }
        GrimmoryPlace grimmory = definite(now);
        GrimmoryPlace before = definite(then);
        if (grimmory.cfi() != null && before.cfi() != null) {
            return !isOnPage(grimmory.cfi(), before.cfi());
        }
        if (grimmory.cfi() != null) {
            // The reader went there by the percentage and saved the page it found, with the percentage at its end. That
            // can be the page next to it, as the reader rounds, and it counts in pages where fraction() counts in text.
            double start = fraction(grimmory.cfi()).orElse(grimmory.percent() / 100) * 100;
            double tolerance = Math.max(PAGE_TOLERANCE, grimmory.percent() - start);
            return before.percent() < start - tolerance || before.percent() > grimmory.percent() + tolerance;
        }
        return !isSamePercent(grimmory.percent(), before.percent());
    }

    /** Without its CFI where that leads nowhere in this book, or to no certain place. */
    GrimmoryPlace definite(GrimmoryPlace place) {
        return place.cfi() == null || converter == null || converter.leadsToAPlace(place.cfi()) ? place
                : new GrimmoryPlace(null, place.percent(), place.readAt());
    }

    /** How much further Grimmory is, in percentage points: percentages are counted differently, and Moon+'s can lag behind. */
    double percentBehind(MoonPlace moon, GrimmoryPlace grimmory) {
        OptionalDouble there = fraction(moon.place() == null ? null : moon.place().cfi());
        OptionalDouble here = fraction(grimmory.cfi());
        return there.isPresent() && here.isPresent() ? (here.getAsDouble() - there.getAsDouble()) * 100 : grimmory.percent() - moon.percent();
    }

    OptionalDouble fraction(@Nullable String cfi) {
        return converter == null ? OptionalDouble.empty() : converter.fraction(cfi);
    }

    boolean isAtStart(GrimmoryPlace grimmory) {
        Optional<Boolean> byPlace = grimmory.cfi() == null || converter == null ? Optional.empty() : converter.isAtStart(grimmory.cfi());
        return byPlace.orElseGet(() -> grimmory.exists() && grimmory.percent() < PAGE_TOLERANCE);
    }
}
