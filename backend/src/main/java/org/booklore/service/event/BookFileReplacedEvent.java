package org.booklore.service.event;

/**
 * A book file's content was changed on disk by something other than Grimmory. Grimmory's own changes, such as writing
 * metadata into the file, don't publish it.
 *
 * @param bookFileId the file, which keeps its id
 */
public record BookFileReplacedEvent(Long bookFileId) {
}
