package org.booklore.service.moonsync;

import org.booklore.service.moonsync.BookPlaces.InReader;
import org.booklore.service.moonsync.position.format.MoonPosition;

/** Positions in a PDF for the differential harness, by what a sync uses. */
public final class PdfPositions {

    /** @param position what goes back to Moon+ */
    public record Sent(MoonPosition.Pdf position, int pageInGrimmory) {
    }

    private PdfPositions() {
    }

    /** Takes Moon+'s position over into Grimmory, and sends it from there with the same device ID. */
    public static Sent thereAndBack(MoonPosition moon, int pages) {
        PdfPlaces pdf = new PdfPlaces(pages);
        InReader page = pdf.toReader(moon).orElseThrow();
        GrimmoryPlace grimmory = new GrimmoryPlace(page.position(), (float) MoonPlace.of(moon, page, pdf).percent(), null);
        MoonPosition sent = MoonPlace.positionAt(pdf.toMoon(grimmory.position(), null).orElseThrow().key(), moon.deviceId(), pdf.percentInMoon(grimmory));
        return new Sent((MoonPosition.Pdf) sent, Integer.parseInt(grimmory.position()));
    }
}
