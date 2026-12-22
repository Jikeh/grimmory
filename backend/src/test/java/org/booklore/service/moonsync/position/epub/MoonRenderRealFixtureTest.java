package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * readsync's bridge test {@code moon_render_real_fixture.test.js}: nine real Moon+ highlights of an Italian 1984
 * (readsync's {@code tests/fixtures/grimmory/1984_annotation_pairs.json}, written by a 2016 Moon+ with trimming off)
 * sit at exactly their recorded offset and length, under readsync's rules on the spine file, as in readsync, and
 * under Moon+'s rules on Moon+'s chapter. Runs when {@code MOON_READSYNC_FIXTURES} holds readsync's fixtures.
 */
class MoonRenderRealFixtureTest {

    private static final MoonRenderMode MODE = new MoonRenderMode(false, true);
    private static final Map<Integer, String> CHAPTER_FILES = Map.of(
            9, "index_split_008_1984.html",
            10, "index_split_009_1984.html");

    record Pair(String id, int chapter, int split, int start, int length, String text) {
    }

    static Stream<Arguments> pairs() {
        Path file = TestEpubs.readsyncFixture("1984_annotation_pairs.json").orElse(null);
        if (file == null) {
            return Stream.of(Arguments.of((Object) null));
        }
        try {
            List<Arguments> out = new ArrayList<>();
            for (JsonNode pair : JsonMapper.builder().build().readTree(Files.readString(file)).get("pairs")) {
                out.add(Arguments.of(new Pair(pair.get("moon_annotation_id").asString(), pair.get("chapter_index").asInt(),
                        pair.get("sub_index").asInt(), pair.get("start_offset").asInt(), pair.get("span_length").asInt(),
                        pair.get("moon_text").asString())));
            }
            return out.stream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void allNinePairsArePresent() {
        assumeFixtures();
        assertThat(pairs()).hasSize(9);
    }

    @ParameterizedTest
    @MethodSource("pairs")
    void readsyncsRulesPutThePairAtItsRecordedOffset(Pair pair) throws IOException {
        assumeThat(pair).as("readsync's fixtures (set MOON_READSYNC_FIXTURES)").isNotNull();
        MoonRendered rendered = readsyncChunk(pair);
        String expected = pair.text().replace("<BR>", "\n");
        assertThat(rendered.text().substring(pair.start(), pair.start() + pair.length())).isEqualTo(expected);
    }

    /**
     * readsync's round trip: a highlight starting on a line break Moon+ inserted (its text starts with {@code <BR>})
     * comes back one character later, at the first plain character; every end comes back where it was.
     */
    @ParameterizedTest
    @MethodSource("pairs")
    void readsyncsRulesRoundTripThePairsOffsets(Pair pair) throws IOException {
        assumeThat(pair).as("readsync's fixtures (set MOON_READSYNC_FIXTURES)").isNotNull();
        MoonRendered rendered = readsyncChunk(pair);
        int end = pair.start() + pair.length();
        int expectedStart = pair.text().startsWith("<BR>") ? pair.start() + 1 : pair.start();
        assertThat(rendered.toMoon(rendered.toSource(pair.start()))).isEqualTo(expectedStart);
        assertThat(rendered.toMoon(rendered.toSource(end))).isEqualTo(end);
    }

    @ParameterizedTest
    @MethodSource("pairs")
    void moonsRulesPutThePairAtItsRecordedOffsetInMoonsChapter(Pair pair) {
        assumeThat(pair).as("readsync's fixtures (set MOON_READSYNC_FIXTURES)").isNotNull();
        Path book = TestEpubs.readsyncFixture("1984.epub").orElseThrow();
        EpubPackage epub = EpubPackage.read(book);
        MoonChapterAssembly.ChapterHtml html = MoonChapterAssembly.of(epub).chapter(pair.chapter()).orElseThrow();
        // Production assumes "indent paragraph" is off; the highlights don't depend on it.
        for (MoonRenderMode mode : List.of(MODE, new MoonRenderMode(false, false))) {
            MoonRendered rendered = MoonChapterText.of(html, epub, mode).rendered(pair.split());
            assertThat(rendered.text().substring(pair.start(), pair.start() + pair.length())).as(mode.toString())
                    .isEqualTo(pair.text().replace("<BR>", "\n"));
        }
    }

    private static MoonRendered readsyncChunk(Pair pair) throws IOException {
        String html = Files.readString(TestEpubs.readsyncFixture(CHAPTER_FILES.get(pair.chapter())).orElseThrow());
        MoonSplit.SplitMap map = MoonSplit.readsyncSplitMap(html);
        MoonSplit.RawChunk chunk = map.chunks().get(pair.split());
        boolean last = pair.split() == map.chunks().size() - 1;
        String label = last ? null : "[" + (pair.split() + 1) + "/" + map.chunks().size() + "]";
        return MoonRender.renderAsReadsync(html.substring(chunk.rawStart(), chunk.rawEnd()), label, MODE);
    }

    private static void assumeFixtures() {
        assumeThat(TestEpubs.readsyncFixture("1984_annotation_pairs.json"))
                .as("readsync's fixtures (set MOON_READSYNC_FIXTURES)").isPresent();
    }
}
