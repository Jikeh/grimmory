package org.booklore.service.event;

/**
 * A book file's content was changed on disk by something other than Grimmory. Grimmory's own changes, such as writing
 * metadata into the file, don't publish it; only a cover written into the files of an audiobook folder can.
 *
 * @param bookFileId  the file, which keeps its id
 * @param contentHash what it holds now
 */
public record BookFileReplacedEvent(Long bookFileId, String contentHash) {
}
