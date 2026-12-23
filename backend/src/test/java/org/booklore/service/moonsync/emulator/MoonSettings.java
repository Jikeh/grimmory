package org.booklore.service.moonsync.emulator;

/**
 * How the emulated Moon+ is set up.
 *
 * @param version           which Moon+ to behave like, where they differ
 * @param syncManually      Moon+'s "Sync via cloud buttons on reader bar manually only": nothing is uploaded on
 *                          close or downloaded on open ({@code ActivityTxt.onPause}, {@code ActivityTxt.loadNotes})
 * @param ignoreOwnDeviceId whether an automatic download ignores a position with this phone's own device id. The
 *                          code does ({@code Sync.notifyNewCloudPosition}), but positions readsync wrote with a
 *                          borrowed id have been applied in practice, so tests can turn it off
 * @param webView           Moon+'s WebView reading mode, which saves a scroll offset next to the position
 * @param largeLineSpacing  line spacing so large that Moon+ saves the start of the page's second line instead of its
 *                          first (seen on the device at line spacing 12)
 * @param indentParagraph   "Indent paragraph", written in the {@code .an} header
 * @param trimBlankSpace    "Trim blank space", written in the {@code .an} header
 */
public record MoonSettings(Version version, boolean syncManually, boolean ignoreOwnDeviceId, boolean webView,
                           boolean largeLineSpacing, boolean indentParagraph, boolean trimBlankSpace) {

    public enum Version {
        /** Keeps the deleted-notes list until the app restarts, so records reach other books' files. */
        V10_6,
        /** Empties the deleted-notes list whenever a book is opened ({@code ActivityTxt.initExtras}). */
        V10_8
    }

    /** Moon+ 10.8 set up like the phone the device findings come from. */
    public static MoonSettings likeThePhone() {
        return new MoonSettings(Version.V10_8, false, true, false, false, true, true);
    }

    public MoonSettings withVersion(Version newVersion) {
        return new MoonSettings(newVersion, syncManually, ignoreOwnDeviceId, webView, largeLineSpacing, indentParagraph, trimBlankSpace);
    }

    public MoonSettings withSyncManually(boolean newSyncManually) {
        return new MoonSettings(version, newSyncManually, ignoreOwnDeviceId, webView, largeLineSpacing, indentParagraph, trimBlankSpace);
    }

    public MoonSettings withIgnoreOwnDeviceId(boolean newIgnoreOwnDeviceId) {
        return new MoonSettings(version, syncManually, newIgnoreOwnDeviceId, webView, largeLineSpacing, indentParagraph, trimBlankSpace);
    }

    public MoonSettings withWebView(boolean newWebView) {
        return new MoonSettings(version, syncManually, ignoreOwnDeviceId, newWebView, largeLineSpacing, indentParagraph, trimBlankSpace);
    }

    public MoonSettings withLargeLineSpacing(boolean newLargeLineSpacing) {
        return new MoonSettings(version, syncManually, ignoreOwnDeviceId, webView, newLargeLineSpacing, indentParagraph, trimBlankSpace);
    }
}
