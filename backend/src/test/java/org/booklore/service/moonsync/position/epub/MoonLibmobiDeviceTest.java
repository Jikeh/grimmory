package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Moon+ reads a MOBI-family book as the HTML files and NCX that the library libmobi makes of it, and everything after
 * that is what it does with an EPUB. {@code alice-azw.libmobi.epub} is libmobi's output for {@code alice-azw.azw}; in it
 * the captures from the phone ({@code alice-azw.json}) must be exactly where the code for EPUBs says.
 *
 * <p>They say nothing about which half of the joint file Moon+ reads: for this book, both give the same text.
 */
class MoonLibmobiDeviceTest {

    private final EpubPackage epub = EpubPackage.read(TestEpubs.resource("moonsync/device/alice-azw.libmobi.epub"));
    private final MoonChapterAssembly assembly = MoonChapterAssembly.of(epub);

    private MoonRendered chunk(JsonNode parsed) {
        return MoonChapterText.of(assembly.chapter(parsed.get("chapter").asInt()).orElseThrow(), epub, MoonRenderMode.DEFAULT)
                .rendered(parsed.get("split").asInt());
    }

    @Test
    void everyProbeIsAtExactlyItsCapturedOffset() {
        int probes = 0;
        for (JsonNode capture : TestEpubs.deviceFixture("alice-azw").get("captures")) {
            if (capture.get("kind").asString().equals("probe")) {
                JsonNode parsed = capture.get("parsed");
                int position = parsed.get("position").asInt();
                assertThat(chunk(parsed).text().substring(position)).as(capture.get("id").asString())
                        .startsWith(capture.get("text").asString());
                probes++;
            }
        }
        assertThat(probes).isEqualTo(3);
    }

    private static JsonNode po(String id) {
        return TestEpubs.deviceFixture("alice-azw").get("captures").valueStream()
                .filter(capture -> capture.get("id").asString().equals(id)).findFirst().orElseThrow().get("parsed");
    }

    @Test
    void theChapterStartsAtItsHeading() {
        JsonNode chapter = po("po-chapter-i-start");
        assertThat(chapter.get("offset").asInt()).isZero();
        assertThat(chunk(chapter).text()).startsWith("I\u2014DOWN THE RABBIT-HOLE");
    }

    /** What its first words were wasn't written down. */
    @Test
    void theLastPageStartsInTheLastChapter() {
        JsonNode end = po("po-end-of-book");
        assertThat(chunk(end).exactLength()).isGreaterThan(end.get("offset").asInt());
        assertThat(assembly.chapter(end.get("chapter").asInt() + 1)).isEmpty();
    }
}
