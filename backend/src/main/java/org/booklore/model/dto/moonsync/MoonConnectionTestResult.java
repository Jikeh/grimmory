package org.booklore.model.dto.moonsync;

import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreFactory.FolderInfo;

/**
 * Either {@code folder} or {@code problem} is null.
 *
 * @param account whom the folder must be shared with; null when the credentials are the problem
 */
public record MoonConnectionTestResult(String account, FolderInfo folder, MoonStoreException.Problem problem) {
}
