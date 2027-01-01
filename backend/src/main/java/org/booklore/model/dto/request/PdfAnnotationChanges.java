package org.booklore.model.dto.request;

import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Objects;

/**
 * What someone did to the annotations of a PDF since the reader saved last. Only that is sent, so that a reader that has been open for a while doesn't
 * overwrite what another one, or a sync, did meanwhile.
 *
 * @param created annotations that the reader made, as it stores them
 * @param updated annotations that it changed, whole. One that is gone by now stays gone.
 * @param deleted ids
 */
public record PdfAnnotationChanges(List<JsonNode> created, List<JsonNode> updated, List<String> deleted) {

    public PdfAnnotationChanges {
        created = Objects.requireNonNullElse(created, List.of());
        updated = Objects.requireNonNullElse(updated, List.of());
        deleted = Objects.requireNonNullElse(deleted, List.of());
    }
}
