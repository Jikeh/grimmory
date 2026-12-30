package org.booklore.model.dto.moonsync;

import org.booklore.model.dto.settings.MoonSyncSettings;

/**
 * @param settings                  as they are stored, also when the ones to save weren't
 * @param defaultServiceAccountFile the path the environment sets, used while the settings have none; may be null
 * @param booksToConfirm            how many linked books saving would have synced at once, some of them to Moon+, which someone has to
 *                                  confirm first; null when there is nothing to confirm
 */
public record MoonSyncSettingsResponse(MoonSyncSettings settings, String defaultServiceAccountFile, Integer booksToConfirm) {
}
