package org.booklore.mapper;

import org.booklore.model.dto.request.BookFileProgress;
import org.booklore.model.entity.UserBookFileProgressEntity;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface BookFileProgressMapper {

    @Mapping(source = "bookFile.id", target = "bookFileId")
    BookFileProgress toDto(UserBookFileProgressEntity entity);
}
