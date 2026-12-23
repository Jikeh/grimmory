package org.booklore.service.moonsync.store;

/**
 * Where Moon+'s folder is and who opens it. Either may be missing; the store says so when it is used.
 *
 * @param folderId           the Drive folder's id
 * @param serviceAccountFile path of the Google service account's key file, or blank for the one of the environment
 */
public record MoonConnection(String folderId, String serviceAccountFile) {
}
