package org.booklore.service.moonsync;

import org.booklore.service.moonsync.position.format.MoonPosition;
import org.grimmory.pdfium4j.PdfDocument;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;

/**
 * The pages of a PDF. Moon+ counts them from 0 and Grimmory from 1; both give the share of the pages up to and with this one as the
 * percentage, which Moon+ cuts to one decimal and Grimmory rounds (a phone's positions: {@code moonsync/device/cs-for-dummies-pdf.json}).
 */
final class PdfPlaces implements BookPlaces {

    private final int pages;

    PdfPlaces(int pages) {
        if (pages < 1) {
            throw new IllegalArgumentException("The PDF has no pages");
        }
        this.pages = pages;
    }

    /** @throws RuntimeException when it can't be read */
    static PdfPlaces read(Path pdf) {
        try (PdfDocument document = PdfDocument.open(pdf)) {
            return new PdfPlaces(document.pageCount());
        }
    }

    @Override
    public Optional<InReader> toReader(MoonPosition moon) {
        return moon instanceof MoonPosition.Pdf at && isSameEdition(at) ? Optional.of(new InReader(String.valueOf(at.page() + 1), null, true)) : Optional.empty();
    }

    @Override
    public Optional<InMoon> toMoon(String page, @Nullable MoonPosition last) {
        OptionalInt number = numberOf(page);
        return number.isPresent() && (last == null || isSameEdition(last)) ? Optional.of(new InMoon(String.valueOf(number.getAsInt() - 1), true)) : Optional.empty();
    }

    /** Not when Moon+ is on a page that this PDF doesn't have: that of the phone has another text on each page. */
    @Override
    public boolean isSameEdition(MoonPosition moon) {
        return !(moon instanceof MoonPosition.Pdf at) || at.page() < pages;
    }

    /** With only a percentage, Grimmory's reader opens the page that this comes to, so that page is meant. */
    @Override
    public GrimmoryPlace definite(GrimmoryPlace place) {
        if (!place.exists() || numberOf(place.position()).isPresent()) {
            return place;
        }
        return new GrimmoryPlace(String.valueOf(pageAt(place.percent())), place.percent(), place.readAt());
    }

    /** As {@code pageAt} in the reader's {@code pdf-page.ts}, to which the percentage comes with one decimal. */
    int pageAt(double percent) {
        long tenths = Math.round(percent * 10);
        return (int) Math.clamp(Math.round(tenths * pages / 1000.0), 1, pages);
    }

    @Override
    public boolean covers(String page, String position) {
        return page.equals(position);
    }

    @Override
    public OptionalDouble percent(@Nullable String position) {
        OptionalInt number = numberOf(position);
        return number.isPresent() ? OptionalDouble.of(100.0 * number.getAsInt() / pages) : OptionalDouble.empty();
    }

    /** Never 100% before the last page, which Grimmory can round to in a long book. */
    @Override
    public double percentInMoon(GrimmoryPlace place) {
        return percent(place.position()).orElseThrow();
    }

    @Override
    public Optional<Boolean> isAtStart(String position) {
        OptionalInt number = numberOf(position);
        return number.isPresent() ? Optional.of(number.getAsInt() == 1) : Optional.empty();
    }

    @Override
    public Optional<String> chapterTitle(MoonPosition moon) {
        return Optional.empty();
    }

    /** Empty when that isn't a page of this PDF. */
    private OptionalInt numberOf(@Nullable String position) {
        if (!GrimmoryPlace.isPage(position)) {
            return OptionalInt.empty();
        }
        int number = Integer.parseInt(position);
        return number >= 1 && number <= pages ? OptionalInt.of(number) : OptionalInt.empty();
    }
}
