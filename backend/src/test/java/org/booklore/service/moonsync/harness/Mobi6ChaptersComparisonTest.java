package org.booklore.service.moonsync.harness;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/** The Java side of {@code mobi6-chapters}, and what it leaves out of the comparison with readsync. */
class Mobi6ChaptersComparisonTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Mobi6ChaptersComparison COMPARISON = new Mobi6ChaptersComparison();

    private static HarnessInput input(String book) {
        return new HarnessInput(JSON.createObjectNode().put("file", "corpus/" + book), _ -> {
            try {
                return Path.of(Objects.requireNonNull(Mobi6ChaptersComparisonTest.class.getClassLoader()
                        .getResource("moonsync/books/" + book)).toURI());
            } catch (URISyntaxException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static JsonNode run(String book) {
        return COMPARISON.run(input(book));
    }

    @Test
    void chaptersLeadToTheirText() {
        JsonNode out = run("edge-cases-mobi6-valid.mobi");
        assertThat(out.get("order")).hasSize(4);
        assertThat(out.get("chapters").valueStream().map(chapter -> chapter.path("section").asInt(-1) + " " + chapter.path("text").asString("")))
                .containsExactly("0 EdgecasesThefirstsectiongetsno", "2 One“Quotes”andadash—areonebyte", "2 middleofasentence.Thesameplace", "6 TwoThesecondsectionbeforethiso");
    }

    @Test
    void booksThatReadsyncDoesntReadAreErrors() {
        assertThat(run("alice-azw.azw").has(JsonDiff.ERROR)).as("both formats").isTrue();
        assertThat(run("edge-cases-kf8.azw3").has(JsonDiff.ERROR)).as("KF8").isTrue();
        assertThat(run("ulysses.epub").has(JsonDiff.ERROR)).as("an EPUB").isTrue();
    }

    @Test
    void onlyABookWithBytesThatAreNoCharactersIsExempt() {
        JsonNode resolved = JSON.readTree("{\"order\": [0], \"chapters\": []}");
        JsonNode invalid = run("edge-cases-mobi6.mobi");
        assertThat(COMPARISON.exemption(input("edge-cases-mobi6.mobi"), resolved, invalid)).isPresent();
        assertThat(COMPARISON.exemption(input("edge-cases-mobi6.mobi"), JSON.readTree("{\"error\": \"\"}"), invalid)).isEmpty();
        assertThat(COMPARISON.exemption(input("alice-azw.azw"), resolved, run("alice-azw.azw"))).isEmpty();
    }

    @Test
    void aBookRefusedForAnotherReasonIsADifference(@TempDir Path folder) throws IOException {
        byte[] book = Files.readAllBytes(input("edge-cases-mobi6-valid.mobi").path());
        ByteBuffer buffer = ByteBuffer.wrap(book);
        buffer.putInt(buffer.getInt(78) + 40, 1); // the index of a dictionary's words
        Path dictionary = Files.write(folder.resolve("dictionary.mobi"), book);
        HarnessInput input = new HarnessInput(JSON.createObjectNode().put("file", "corpus/dictionary.mobi"), _ -> dictionary);
        JsonNode refused = COMPARISON.run(input);
        assertThat(refused.get(JsonDiff.ERROR).asString()).contains("dictionary");
        assertThat(COMPARISON.exemption(input, JSON.readTree("{\"order\": [0], \"chapters\": []}"), refused)).isEmpty();
    }

    @Test
    void theTextIsOnlyLeftOutWhereReadsyncIsKnownNotToHaveThePlace() {
        String another = "\"section\": 1, \"text\": \"b\"";
        assertThat(ignored("[0]", "[0]", "null", another)).as("not found").contains("/chapters/0/text");
        assertThat(ignored("[0]", "[0]", "\"b\"", another)).as("further into the element").contains("/chapters/0/text");
        assertThat(ignored("[0]", "[0]", "\"c\"", another)).doesNotContain("/chapters/0/text");
    }

    @Test
    void aChapterWithoutAPlaceIsNeverLeftOut() {
        JsonNode java = JSON.readTree("{\"order\": [0], \"chapters\": [{\"filepos\": 0}]}");
        assertThat(ignored("[0]", "a", "null", java)).doesNotContain("/chapters/0", "/chapters/0/section");
        assertThat(ignored("[0]", "", "null", java)).as("nothing but a picture").doesNotContain("/chapters/0", "/chapters/0/section");
    }

    @Test
    void theNumbersAreOnlyLeftOutWhereTheChaptersAreTheSame() {
        String same = "\"section\": 1, \"text\": \"a\"";
        assertThat(ignored("[0, 9, 5]", "[-1, 0, 5, 9]", "null", same)).contains("/order");
        assertThat(ignored("[0, 9, 5]", "[-1, 0, 5]", "null", same)).doesNotContain("/order");
        assertThat(ignored("[0, 9]", "[0, 9]", "null", same)).doesNotContain("/order");
    }

    private static Iterable<String> ignored(String theirOrder, String ourOrder, String atPlace, String ours) {
        return ignored(theirOrder, "a", atPlace, JSON.readTree("{\"order\": %s, \"chapters\": [{%s}]}".formatted(ourOrder, ours)));
    }

    private static Iterable<String> ignored(String theirOrder, String text, String atPlace, JsonNode java) {
        JsonNode reference = JSON.readTree("{\"order\": %s, \"chapters\": [{\"section\": 1, \"text\": \"%s\", \"atPlace\": %s}]}"
                .formatted(theirOrder, text, atPlace));
        return COMPARISON.ignoredFields(input("edge-cases-mobi6-valid.mobi"), reference, java).keySet();
    }
}
