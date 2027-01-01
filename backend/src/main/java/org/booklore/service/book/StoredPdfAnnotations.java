package org.booklore.service.book;

import org.booklore.model.dto.request.PdfAnnotationChanges;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * The annotations of a PDF as the reader stores them ({@code annotation-converter.ts}): {@code {format: "embedpdf", version: 1, annotations: [{annotation: {id, …}, ctx}]}}.
 * Whatever isn't changed stays as the reader wrote it.
 */
final class StoredPdfAnnotations {

    private static final String FORMAT = "embedpdf";

    private final ObjectMapper mapper;
    private final ObjectNode root;
    private final Map<String, JsonNode> byId = new LinkedHashMap<>();

    private StoredPdfAnnotations(ObjectNode root, ObjectMapper mapper) {
        this.root = root;
        this.mapper = mapper;
        root.path("annotations").forEach(item -> byId.put(idOf(item), item));
    }

    /**
     * @param data null when there are none yet
     * @throws OldFormatException for the annotations of the former pdf.js reader, which have no ids, or anything else that isn't in this format
     */
    static StoredPdfAnnotations parse(@Nullable String data, ObjectMapper mapper) {
        if (data == null) {
            return new StoredPdfAnnotations(mapper.createObjectNode().put("format", FORMAT).put("version", 1), mapper);
        }
        try {
            if (mapper.readTree(data) instanceof ObjectNode root && FORMAT.equals(root.path("format").asString("")) && root.path("annotations").isArray()) {
                return new StoredPdfAnnotations(root, mapper);
            }
        } catch (JacksonException | IllegalArgumentException _) {
            // Not in this format either.
        }
        throw new OldFormatException();
    }

    void apply(PdfAnnotationChanges changes) {
        changes.created().forEach(item -> byId.put(idOf(item), item));
        changes.updated().forEach(item -> byId.computeIfPresent(idOf(item), (_, _) -> item));
        changes.deleted().forEach(byId::remove);
    }

    /** Whether those that are to be changed or deleted are still what someone saw when working that out. */
    boolean isAsSeen(PdfAnnotationChanges changes, List<JsonNode> seen) {
        Map<String, JsonNode> before = new HashMap<>();
        seen.forEach(item -> before.put(idOf(item), item));
        return Stream.concat(changes.updated().stream().map(StoredPdfAnnotations::idOf), changes.deleted().stream()).allMatch(id -> Objects.equals(before.get(id), byId.get(id)));
    }

    /** As the reader stores each, in its order. */
    List<JsonNode> items() {
        return List.copyOf(byId.values());
    }

    String toJson() {
        ArrayNode annotations = mapper.createArrayNode();
        byId.values().forEach(annotations::add);
        root.set("annotations", annotations);
        return mapper.writeValueAsString(root);
    }

    private static String idOf(JsonNode item) {
        String id = item.path("annotation").path("id").asString("");
        if (id.isBlank()) {
            throw new IllegalArgumentException("An annotation has no id");
        }
        return id;
    }

    static final class OldFormatException extends RuntimeException {
        OldFormatException() {
            super("The annotations aren't in the format of the PDF reader");
        }
    }
}
