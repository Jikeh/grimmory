package org.booklore.mapper;

import org.booklore.model.dto.moonsync.MoonInspection.OpenedPlace;
import org.booklore.model.dto.moonsync.MoonInspection.StoredPlace;
import org.booklore.model.dto.moonsync.MoonInspection.SyncState;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.entity.MoonSyncStateEntity;
import org.booklore.model.entity.UserBookFileProgressEntity;
import org.booklore.model.entity.UserBookProgressEntity;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface MoonInspectionMapper {

    SyncState toDto(MoonSyncStateEntity state);

    @Mapping(source = "openedPosition", target = "position")
    @Mapping(source = "openedPercent", target = "percent")
    @Mapping(source = "openedUnsent", target = "unsent")
    OpenedPlace toOpenedPlace(MoonBookMatchEntity match);

    @Mapping(source = "positionData", target = "position")
    @Mapping(source = "positionHref", target = "href")
    @Mapping(source = "progressPercent", target = "percent")
    @Mapping(source = "lastReadTime", target = "readAt")
    StoredPlace toPlace(UserBookFileProgressEntity progress);

    /** The place that the book's EPUB, MOBI, AZW3 and FB2 files share. */
    @Mapping(source = "epubProgress", target = "position")
    @Mapping(source = "epubProgressHref", target = "href")
    @Mapping(source = "epubProgressPercent", target = "percent")
    @Mapping(source = "lastReadTime", target = "readAt")
    StoredPlace toSharedPlace(UserBookProgressEntity progress);

    /** Of a book that was read before each file had a place of its own. */
    @Mapping(source = "pdfProgress", target = "position")
    @Mapping(target = "href", ignore = true)
    @Mapping(source = "pdfProgressPercent", target = "percent")
    @Mapping(source = "lastReadTime", target = "readAt")
    StoredPlace toPdfPlace(UserBookProgressEntity progress);
}
