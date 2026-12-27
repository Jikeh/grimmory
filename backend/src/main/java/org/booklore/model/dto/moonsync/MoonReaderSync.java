package org.booklore.model.dto.moonsync;

/**
 * @param synced      whether Moon+ is to be asked for its position before the reader opens the file
 * @param waitSeconds how long the reader waits for the answer
 * @param highlights  whether the file's highlights are to be synced, either way. The reader doesn't wait for that
 */
public record MoonReaderSync(boolean synced, int waitSeconds, boolean highlights) {
}
