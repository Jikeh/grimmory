package org.booklore.service.moonsync;

import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile;
import org.booklore.service.moonsync.position.pdf.PdfMarkup;
import org.booklore.service.moonsync.position.pdf.PdfRect;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * A highlight as Grimmory's PDF reader stores it ({@code annotation-converter.ts}, EmbedPDF's {@code PdfHighlightAnnoObject} and its kin).
 *
 * @param page      from 0
 * @param text      that it covers, if the reader wrote that down
 * @param changedAt when it was made or changed last; null when it doesn't say
 * @param item      all of it, as it is stored
 */
record PdfReaderHighlight(String id, int page, List<PdfRect> boxes, MoonHighlightContent content, @Nullable String text, @Nullable Instant changedAt, JsonNode item) {

    /** Of PDF annotations. */
    private static final Map<Integer, String> STYLES = Map.of(9, "highlight", 10, "underline", 11, "squiggly", 12, "strikethrough");
    private static final Map<String, Integer> TYPES = STYLES.entrySet().stream().collect(Collectors.toMap(Map.Entry::getValue, Map.Entry::getKey));
    private static final Pattern COLOR = Pattern.compile("#[0-9A-Fa-f]{6}");
    private static final String DEFAULT_COLOR = "#FFFF00";
    /** As the reader's own. */
    private static final double HIGHLIGHT_OPACITY = 0.4;
    /** In points: the reader and Grimmory measure the letters a bit differently. */
    private static final double NEARBY = 3;

    /** @return empty for a drawing, or anything else that isn't a highlight of text */
    static Optional<PdfReaderHighlight> of(JsonNode item) {
        JsonNode annotation = item.path("annotation");
        String style = STYLES.get(annotation.path("type").asInt(0));
        String id = annotation.path("id").asString("");
        if (style == null || id.isBlank() || !annotation.path("pageIndex").isNumber()) {
            return Optional.empty();
        }
        List<PdfRect> boxes = new ArrayList<>();
        annotation.path("segmentRects").forEach(each -> boxes.add(box(each)));
        if (boxes.isEmpty()) {
            boxes.add(box(annotation.path("rect")));
        }
        String color = annotation.path("strokeColor").asString(annotation.path("color").asString(""));
        String text = annotation.path("custom").path("text").asString("");
        Instant changedAt = time(annotation.path("modified")).or(() -> time(annotation.path("created"))).orElse(null);
        return Optional.of(new PdfReaderHighlight(id, annotation.path("pageIndex").asInt(), boxes,
                new MoonHighlightContent(COLOR.matcher(color).matches() ? color.toUpperCase(Locale.ROOT) : DEFAULT_COLOR, style, noteInMoon(annotation.path("contents").asString(""))),
                text.isBlank() ? null : text, changedAt, item));
    }

    /** To be written into the PDF. */
    PdfMarkup markup(String name) {
        PdfMarkup.Style style = PdfMarkup.Style.valueOf(content.style().toUpperCase(Locale.ROOT));
        double opacity = item.path("annotation").path("opacity").asDouble(style == PdfMarkup.Style.HIGHLIGHT ? HIGHLIGHT_OPACITY : 1);
        return new PdfMarkup(page, boxes, style, name, Integer.parseInt(content.color().substring(1), 16), opacity, content.note(), changedAt);
    }

    private static PdfRect box(JsonNode rect) {
        return new PdfRect(rect.path("origin").path("x").asDouble(0), rect.path("origin").path("y").asDouble(0),
                rect.path("size").path("width").asDouble(0), rect.path("size").path("height").asDouble(0));
    }

    private static Optional<Instant> time(JsonNode value) {
        try {
            return value.isString() ? Optional.of(Instant.parse(value.asString())) : Optional.empty();
        } catch (DateTimeException _) {
            return Optional.empty();
        }
    }

    /** A note as it would come back from Moon+, so that nothing is taken for a change that can't be stored there. */
    static String noteInMoon(String note) {
        return MoonPdfAnnotationFile.withoutTags(note.replace("\r\n", "\n").replace('\r', '\n'));
    }

    /** One that the reader can show. */
    static JsonNode make(ObjectMapper mapper, String id, int page, List<PdfRect> boxes, MoonHighlightContent content, String text, Instant madeAt) {
        ObjectNode annotation = mapper.createObjectNode().put("id", id).put("type", TYPES.get(content.style())).put("pageIndex", page);
        annotation.set("rect", json(mapper, boxes.stream().reduce(PdfRect::with).orElseThrow()));
        ArrayNode segments = annotation.putArray("segmentRects");
        boxes.forEach(each -> segments.add(json(mapper, each)));
        annotation.put("strokeColor", content.color()).put("color", content.color()).put("opacity", content.style().equals("highlight") ? HIGHLIGHT_OPACITY : 1);
        if (!content.note().isEmpty()) {
            annotation.put("contents", content.note());
        }
        annotation.put("created", madeAt.toString()).put("modified", madeAt.toString());
        annotation.putObject("custom").put("text", text);
        ObjectNode item = mapper.createObjectNode();
        item.set("annotation", annotation);
        return item;
    }

    private static ObjectNode json(ObjectMapper mapper, PdfRect rect) {
        ObjectNode json = mapper.createObjectNode();
        json.putObject("origin").put("x", rect.x()).put("y", rect.y());
        json.putObject("size").put("width", rect.width()).put("height", rect.height());
        return json;
    }

    boolean isOnSameWords(PdfReaderHighlight other) {
        PdfRect ours = boxes.getFirst();
        PdfRect theirs = other.boxes.getFirst();
        return page == other.page && text != null && text.equals(other.text) && Math.abs(ours.x() - theirs.x()) < NEARBY && Math.abs(ours.y() - theirs.y()) < NEARBY;
    }

    /** With another note, color and style, and everything else as it is. */
    JsonNode with(MoonHighlightContent other, Instant at) {
        ObjectNode changed = (ObjectNode) item.deepCopy();
        ObjectNode annotation = (ObjectNode) changed.path("annotation");
        if (!other.note().equals(content.note())) {
            annotation.put("contents", other.note());
        }
        if (!other.color().equals(content.color())) {
            annotation.put("strokeColor", other.color()).put("color", other.color());
        }
        if (!other.style().equals(content.style())) {
            annotation.put("type", TYPES.get(other.style())).put("opacity", other.style().equals("highlight") ? HIGHLIGHT_OPACITY : 1);
        }
        annotation.put("modified", at.toString());
        return changed;
    }
}
