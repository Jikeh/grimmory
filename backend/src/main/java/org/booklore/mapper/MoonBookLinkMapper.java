package org.booklore.mapper;

import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonLinkState;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface MoonBookLinkMapper {

    /** @param match null for a file without one */
    @Mapping(source = "file.book.id", target = "bookId")
    @Mapping(source = "bookTitle", target = "bookTitle")
    @Mapping(source = "file.id", target = "bookFileId")
    @Mapping(source = "file.fileName", target = "fileName")
    @Mapping(source = "state", target = "state")
    @Mapping(source = "match.moonFileName", target = "moonFileName")
    @Mapping(source = "match.matchedAt", target = "matchedAt")
    @Mapping(source = "synced", target = "synced")
    @Mapping(source = "outdatedHighlights", target = "outdatedHighlights")
    MoonBookLink toDto(BookFileEntity file, String bookTitle, MoonBookMatchEntity match, MoonLinkState state, boolean synced, long outdatedHighlights);
}
