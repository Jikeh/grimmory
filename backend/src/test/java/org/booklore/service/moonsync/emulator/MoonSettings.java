package org.booklore.service.moonsync.emulator;

/**
 * How the emulated Moon+ is set up.
 *
 * @param syncManually      Moon+'s "Sync via cloud buttons on reader bar manually only": nothing is uploaded on
 *                          close or downloaded on open ({@code ActivityTxt.onPause}, {@code ActivityTxt.loadNotes})
 * @param ignoreOwnDeviceId whether an automatic download ignores a position with this phone's own device id. The
 *                          code does ({@code Sync.notifyNewCloudPosition}) and so did the phone, but positions readsync
 *                          wrote with a borrowed id have been applied in practice, so tests can turn it off
 * @param webView           Moon+'s WebView reading mode, which saves a scroll offset next to the position
 * @param largeLineSpacing  line spacing so large that Moon+ saves the start of the page's second line instead of its
 *                          first (seen on the device at line spacing 12)
 */
public record MoonSettings(boolean syncManually, boolean ignoreOwnDeviceId, boolean webView, boolean largeLineSpacing) {

    /** Moon+ 10.8 set up like the phone the device findings come from. */
    public static MoonSettings likeThePhone() {
        return new MoonSettings(false, true, false, false);
    }

    public MoonSettings withSyncManually(boolean newSyncManually) {
        return new MoonSettings(newSyncManually, ignoreOwnDeviceId, webView, largeLineSpacing);
    }

    public MoonSettings withIgnoreOwnDeviceId(boolean newIgnoreOwnDeviceId) {
        return new MoonSettings(syncManually, newIgnoreOwnDeviceId, webView, largeLineSpacing);
    }

    public MoonSettings withWebView(boolean newWebView) {
        return new MoonSettings(syncManually, ignoreOwnDeviceId, newWebView, largeLineSpacing);
    }

    public MoonSettings withLargeLineSpacing(boolean newLargeLineSpacing) {
        return new MoonSettings(syncManually, ignoreOwnDeviceId, webView, newLargeLineSpacing);
    }
}
