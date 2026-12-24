package org.booklore.service.moonsync.harness;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/** The Java side of {@code mobi-sections}. That it says the same as the reader's own code is what a harness run checks. */
class MobiSectionsComparisonTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode run(String book) {
        return new MobiSectionsComparison().run(new HarnessInput(JSON.createObjectNode().put("file", "corpus/" + book), _ -> {
            try {
                return Path.of(Objects.requireNonNull(MobiSectionsComparisonTest.class.getClassLoader()
                        .getResource("moonsync/books/" + book)).toURI());
            } catch (URISyntaxException e) {
                throw new IllegalStateException(e);
            }
        }));
    }

    @Test
    void sectionsHaveTheirTextAndTheReadersTree() {
        JsonNode out = run("edge-cases-kf8.azw3");
        assertThat(out.get("format").asString()).isEqualTo("KF8");
        assertThat(out.get("sections")).hasSize(7);
        assertThat(out.get("sections").get(4).isNull()).as("a file without content").isTrue();
        // The last file is well-formed, but the reader has met one before it that isn't.
        assertThat(out.get("sections").valueStream().filter(s -> !s.isNull()).map(s -> s.get("type").asString()))
                .containsExactly("application/xhtml+xml", "application/xhtml+xml", "application/xhtml+xml", "application/xhtml+xml",
                        "text/html", "text/html");
        JsonNode second = out.get("sections").get(1);
        assertThat(second.get("size").asInt()).as("bytes").isEqualTo(572);
        assertThat(second.get("html").get("length").asInt()).as("characters").isEqualTo(566);
        assertThat(second.get("tree").get("elements").asInt()).isEqualTo(13);
    }

    @Test
    void aBookThatCantBeReadIsAnError() {
        assertThat(run("ulysses.epub").has(JsonDiff.ERROR)).isTrue();
    }
}
