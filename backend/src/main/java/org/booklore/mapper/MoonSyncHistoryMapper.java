package org.booklore.mapper;

import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.entity.MoonSyncHistoryEntity;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface MoonSyncHistoryMapper {

    @Mapping(source = "bookFile.id", target = "bookFileId")
    @Mapping(source = "bookFile.fileName", target = "fileName")
    @Mapping(source = "bookFile.book.id", target = "bookId")
    @Mapping(source = "bookFile.book.metadata.title", target = "bookTitle")
    @Mapping(source = "shownPercent", target = "grimmoryPercent")
    MoonSyncHistoryEntry toDto(MoonSyncHistoryEntity entity);
}
