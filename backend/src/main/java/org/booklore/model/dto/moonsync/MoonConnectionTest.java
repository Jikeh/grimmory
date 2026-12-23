package org.booklore.model.dto.moonsync;

import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreFactory.FolderInfo;

/** Either {@code folder} or {@code problem} is null. */
public record MoonConnectionTest(FolderInfo folder, MoonStoreException.Problem problem) {
}
