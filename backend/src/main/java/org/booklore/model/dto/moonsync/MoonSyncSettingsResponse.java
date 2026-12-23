package org.booklore.model.dto.moonsync;

import org.booklore.model.dto.settings.MoonSyncSettings;

/** @param defaultServiceAccountFile the path the environment sets, used while the settings have none; may be null */
public record MoonSyncSettingsResponse(MoonSyncSettings settings, String defaultServiceAccountFile) {
}
