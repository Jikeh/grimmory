package org.booklore.mapper;

import org.booklore.model.dto.CreateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonDeletedHighlights;
import org.booklore.model.entity.MoonDeletedHighlightEntity;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.time.Instant;

@Mapper(componentModel = "spring")
public interface MoonDeletedHighlightMapper {

    @Mapping(source = "deleted.syncedAt", target = "deletedAt")
    MoonDeletedHighlights.Highlight toDto(MoonDeletedHighlightEntity deleted, Instant keptUntil);

    /** To make it anew. */
    CreateAnnotationRequest toRequest(MoonDeletedHighlightEntity deleted);
}
