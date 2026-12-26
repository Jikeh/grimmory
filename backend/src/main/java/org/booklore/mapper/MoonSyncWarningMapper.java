package org.booklore.mapper;

import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.entity.MoonSyncWarningEntity;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface MoonSyncWarningMapper {

    @Mapping(source = "match.bookFile.book.id", target = "bookId")
    @Mapping(source = "match.bookFile.book.metadata.title", target = "bookTitle")
    @Mapping(source = "match.bookFile.id", target = "bookFileId")
    @Mapping(source = "match.bookFile.fileName", target = "fileName")
    @Mapping(source = "match.moonFileName", target = "moonFileName")
    MoonSyncWarning toDto(MoonSyncWarningEntity entity);
}
