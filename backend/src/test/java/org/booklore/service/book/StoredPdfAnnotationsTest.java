package org.booklore.service.book;

import org.booklore.model.dto.request.PdfAnnotationChanges;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StoredPdfAnnotationsTest {

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    @Test
    void aChangeLeavesEveryOtherAnnotationAsItWas() {
        String stored = stored(item("a", "one"), "{\"annotation\":{\"id\":\"ink\",\"type\":15,\"inkList\":[[1.5,2]]},\"ctx\":{\"data\":\"AQID\",\"_dataEncoding\":\"base64\"}}");

        String after = apply(stored, List.of(), List.of(item("a", "two")), List.of());

        assertThat(MAPPER.readTree(after)).isEqualTo(MAPPER.readTree(
                stored(item("a", "two"), "{\"annotation\":{\"id\":\"ink\",\"type\":15,\"inkList\":[[1.5,2]]},\"ctx\":{\"data\":\"AQID\",\"_dataEncoding\":\"base64\"}}")));
    }

    @Test
    void whatIsCreatedIsAddedAndWhatIsDeletedGoes() {
        assertThat(apply(stored(item("a", "one"), item("b", "two")), List.of(item("c", "three")), List.of(), List.of("a")))
                .isEqualTo(stored(item("b", "two"), item("c", "three")));
    }

    @Test
    void anUpdateDoesNotBringBackWhatIsGone() {
        assertThat(apply(stored(item("a", "one")), List.of(), List.of(item("gone", "edited")), List.of("gone too"))).isEqualTo(stored(item("a", "one")));
    }

    /** When the answer to a request was lost, the reader sends it again. */
    @Test
    void theSameChangesTwiceAreTheSameAsOnce() {
        String once = apply(stored(item("a", "one")), List.of(item("b", "two")), List.of(), List.of("a"));

        assertThat(apply(once, List.of(item("b", "two")), List.of(), List.of("a"))).isEqualTo(once);
    }

    @Test
    void theFirstAnnotationsOfABookStartTheList() {
        assertThat(apply(null, List.of(item("a", "one")), List.of(), List.of())).isEqualTo(stored(item("a", "one")));
    }

    @Test
    void fieldsNextToTheListStay() {
        String stored = "{\"format\":\"embedpdf\",\"version\":1,\"annotations\":[],\"later\":{\"x\":1}}";

        assertThat(MAPPER.readTree(apply(stored, List.of(item("a", "one")), List.of(), List.of())).path("later").path("x").asInt()).isEqualTo(1);
    }

    @Test
    void theOldFormatIsRefusedAsItsAnnotationsHaveNoIds() {
        assertThatThrownBy(() -> StoredPdfAnnotations.parse("[{\"annotationType\":9}]", MAPPER)).isInstanceOf(StoredPdfAnnotations.OldFormatException.class);
    }

    @Test
    void anAnnotationWithoutAnIdIsRefused() {
        assertThatThrownBy(() -> apply(stored(), List.of("{\"annotation\":{\"type\":9}}"), List.of(), List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    private static String apply(String stored, List<String> created, List<String> updated, List<String> deleted) {
        StoredPdfAnnotations annotations = StoredPdfAnnotations.parse(stored, MAPPER);
        annotations.apply(new PdfAnnotationChanges(nodes(created), nodes(updated), deleted));
        return annotations.toJson();
    }

    private static List<JsonNode> nodes(List<String> items) {
        return items.stream().map(MAPPER::readTree).toList();
    }

    private static String item(String id, String contents) {
        return "{\"annotation\":{\"id\":\"%s\",\"type\":9,\"contents\":\"%s\"}}".formatted(id, contents);
    }

    private static String stored(String... items) {
        return "{\"format\":\"embedpdf\",\"version\":1,\"annotations\":[" + String.join(",", items) + "]}";
    }
}
