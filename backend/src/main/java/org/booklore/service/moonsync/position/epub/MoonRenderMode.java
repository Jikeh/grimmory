package org.booklore.service.moonsync.position.epub;

import java.util.List;

/**
 * The two of Moon+'s settings that change what its rendered text contains and that positions are converted with: "trim
 * blank space" ({@code A.trimBlankSpace}) and "indent paragraph" ({@code A.indentParagraph}). Positions count characters
 * of that text, so both sides of a conversion must use the mode Moon+ used.
 *
 * <p>The {@code .an} header's {@code trim:}/{@code indent:} flags can't be trusted for this, and the effective mode
 * changed across Moon+ versions: readsync found a 2016 batch of highlights that only matches with trimming off and
 * current ones that only match with it on, in the same book. The mode is therefore inferred from an existing
 * highlight ({@link MoonRenderModeInference}); {@link #DEFAULT} is the calibrated assumption for current Moon+ when
 * there is none (readsync {@code interops/moon_render_mode.py}). Only trimming is inferred: "indent paragraph" is
 * taken to be off. When on, Moon+ drops an ideographic space that opens a piece of text, and without trimming an
 * indented paragraph no longer makes the text uncertain, but the first heading does.
 */
public record MoonRenderMode(boolean trimBlankSpace, boolean indentParagraph) {

    /** readsync's {@code DEFAULT_RENDER_MODE}: trimming on, the mode current Moon+ (10.6+) was calibrated with. */
    public static final MoonRenderMode DEFAULT = new MoonRenderMode(true, false);

    /** The candidates calibration tries, in readsync's order. */
    public static final List<MoonRenderMode> CANDIDATES = List.of(DEFAULT, new MoonRenderMode(false, false));
}
