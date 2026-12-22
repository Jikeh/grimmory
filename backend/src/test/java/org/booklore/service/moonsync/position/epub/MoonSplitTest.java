package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * {@link MoonSplit}: readsync's chunking ({@code moon_split.js}, with the bridge's {@code describeMoonSplitMap}
 * tests from {@code cfi.test.js}), then Moon+'s own ({@code A.createSplitHtmls}, decompiled 10.8).
 */
class MoonSplitTest {

    @Test
    void smallChapterIsOneChunk() {
        String html = "<body><p>Hello world.</p></body>";
        assertThat(MoonSplit.rawBoundaries(html)).containsExactly(0, html.length());
        assertThat(MoonSplit.chunkCount(html)).isEqualTo(1);
    }

    @Test
    void cutsAtTheFirstParagraphOrDivAfterTheTrigger() {
        String filler = "x".repeat(MoonSplit.SPLIT_TRIGGER);
        String html = "<body><p>" + filler + "</p><div>tail</div><p>end</p></body>";
        int cut = html.indexOf("<div>tail");
        assertThat(MoonSplit.rawBoundaries(html)).containsExactly(0, cut, html.length());
    }

    @Test
    void fallsBackToAfterTheNextTagWhenNoParagraphIsNear() {
        String html = "<body><p>" + "x".repeat(MoonSplit.SPLIT_TRIGGER) + "<i>italic</i>"
                + "y".repeat(MoonSplit.SPLIT_SEARCH_WINDOW + 10) + "<p>late</p></body>";
        int cut = html.indexOf("<i>") + "<i>".length();
        assertThat(MoonSplit.rawBoundaries(html).get(1)).isEqualTo(cut);
    }

    @Test
    void anUnclosedDivIsCarriedIntoTheNextChunk() {
        assertThat(MoonSplit.findCarriedDiv("<div class=\"a\"><p>x")).isEqualTo("<div class=\"a\">");
        assertThat(MoonSplit.findCarriedDiv("<div class=\"a\"><p>x</div>")).isEmpty();
        assertThat(MoonSplit.findCarriedDiv("<p>x")).isEmpty();
    }

    @Test
    void aCarriedDivCountsTowardsTheNextTriggerInReadsync() {
        String div = "<div class=\"" + "c".repeat(136) + "\">"; // 150 characters
        String paragraph = "<p>" + "x".repeat(93) + "</p>"; // 100 characters
        String html = "<body>" + div + paragraph.repeat(2500) + "</body>";
        int first = "<body>".length() + div.length() + 999 * paragraph.length();
        // Without the carried tag the second chunk would hold 1,000 paragraphs.
        assertThat(MoonSplit.rawBoundaries(html)).containsExactly(0, first, first + 999 * paragraph.length(), html.length());
    }

    @Test
    void bodyRangeIsBetweenTheBodyTagAndTheLastBodyEnd() {
        String html = "<html><BODY class=x>a</body>b</Body></html>";
        int[] range = MoonSplit.bodyContentRange(html);
        assertThat(html.substring(range[0], range[1])).isEqualTo("a</body>b");
        assertThat(MoonSplit.bodyContentRange("<bodyx>a")).containsExactly(0, 8);
    }

    @Test
    void noClosingTagAfterTheTriggerIsAnError() {
        assertThatThrownBy(() -> MoonSplit.rawBoundaries("<body>" + "x".repeat(MoonSplit.SPLIT_TRIGGER * 2)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void real1984SplitBoundary() throws IOException {
        Path file = TestEpubs.readsyncFixture("index_split_008_1984.html").orElse(null);
        assumeThat(file).as("readsync's index_split_008_1984.html (set MOON_READSYNC_FIXTURES)").isNotNull();
        // The real chunk begins at the blank paragraph just before the visible "CAPITOLO I" heading.
        var boundaries = MoonSplit.rawBoundaries(Files.readString(file));
        assertThat(boundaries).hasSize(4);
        assertThat(boundaries.get(1)).isEqualTo(100639);
    }

    // --- describeMoonSplitMap (cfi.test.js) ---

    @Test
    void splitMapKeepsSmallChaptersUnsplit() {
        String html = "<body><p>Hello world.</p></body>";
        MoonSplit.SplitMap map = MoonSplit.readsyncSplitMap(html);
        assertThat(map.chunks()).containsExactly(new MoonSplit.RawChunk(0, 0, html.length(), 0, "Hello world.".length()));
        assertThat(map.hasPartLabels()).isTrue();
    }

    @Test
    void splitMapReproducesTheReal1984Boundary() throws IOException {
        Path file = TestEpubs.readsyncFixture("index_split_008_1984.html").orElse(null);
        assumeThat(file).as("readsync's index_split_008_1984.html (set MOON_READSYNC_FIXTURES)").isNotNull();
        MoonSplit.SplitMap map = MoonSplit.readsyncSplitMap(Files.readString(file));
        assertThat(map.chunks()).hasSize(3);
        assertThat(map.chunks().get(1).rawStart()).isEqualTo(100639);
        assertThat(map.chunks().get(1).plainStart()).isEqualTo(93936);
        assertThat(map.chunks().get(0).plainEnd()).isEqualTo(map.chunks().get(1).plainStart());
        assertThat(map.hasPartLabels()).isTrue();
    }

    // --- Moon+ (A.createSplitHtmls) ---

    private static final MoonRenderMode TRIM = MoonRenderMode.DEFAULT;

    @Test
    void aChapterUpToTheTriggerIsOneUnmarkedChunk() {
        String html = "<p>" + "x".repeat(MoonSplit.SPLIT_TRIGGER - 7) + "</p>";
        assertThat(html).hasSize(MoonSplit.SPLIT_TRIGGER);
        assertThat(MoonSplit.moonChunks(html, TRIM)).containsExactly(new MoonSplit.Chunk(0, html.length(), "", null, html));
    }

    @Test
    void moonCutsAtTheNextParagraphAndMarksEveryChunkButTheLast() {
        String html = "<p>" + "x".repeat(MoonSplit.SPLIT_TRIGGER) + "</p><p>tail</p>";
        int cut = html.indexOf("<p>tail");
        assertThat(MoonSplit.moonChunks(html, TRIM)).containsExactly(
                new MoonSplit.Chunk(0, cut, "", "[1/2]", html.substring(0, cut)),
                new MoonSplit.Chunk(cut, html.length(), "", null, html.substring(cut)));
    }

    @Test
    void moonPrefersAParagraphToACloserDiv() {
        String html = "<p>" + "x".repeat(MoonSplit.SPLIT_TRIGGER) + "</p><div>d</div><p>" + "y".repeat(300) + "</p>";
        assertThat(MoonSplit.moonChunks(html, TRIM).get(1).rawStart()).isEqualTo(html.indexOf("<p>y"));
        // readsync takes whichever comes first.
        assertThat(MoonSplit.rawBoundaries("<body>" + html + "</body>").get(1)).isEqualTo(6 + html.indexOf("<div>d"));
    }

    @Test
    void moonCutsAfterTheNextTagWhenTheNextParagraphIsTooFar() {
        String html = "<p>" + "x".repeat(MoonSplit.SPLIT_TRIGGER) + "<i>a</i>" + "y".repeat(MoonSplit.SPLIT_SEARCH_WINDOW + 10)
                + "<div>d</div>" + "<p>" + "z".repeat(300) + "</p>";
        // A <p> exists, so <div> is never tried, even though it's within reach.
        assertThat(MoonSplit.moonChunks(html, TRIM).get(1).rawStart()).isEqualTo(html.indexOf("<i>") + 3);
    }

    @Test
    void moonUsesADivOnlyWhenNoParagraphFollows() {
        String html = "<div>" + "x".repeat(MoonSplit.SPLIT_TRIGGER) + "</div><div>" + "y".repeat(300) + "</div>";
        assertThat(MoonSplit.moonChunks(html, TRIM).get(1).rawStart()).isEqualTo(html.indexOf("<div>y"));
    }

    @Test
    void moonCarriesAnUnclosedDivWithoutShiftingTheNextCut() {
        String open = "<div class=\"c\">";
        String html = open + "<p>" + "x".repeat(MoonSplit.SPLIT_TRIGGER) + "</p><p>" + "y".repeat(MoonSplit.SPLIT_TRIGGER)
                + "</p><p>" + "z".repeat(300) + "</p></div>";
        List<MoonSplit.Chunk> chunks = MoonSplit.moonChunks(html, TRIM);
        assertThat(chunks).hasSize(3);
        assertThat(chunks.get(1).carried()).isEqualTo(open);
        assertThat(chunks.get(1).html()).isEqualTo(open + html.substring(chunks.get(1).rawStart(), chunks.get(1).rawEnd()));
        // The next search starts 100,000 after the cut, whatever was carried.
        assertThat(chunks.get(2).rawStart()).isEqualTo(html.indexOf("<p>z"));
        assertThat(chunks.get(2).carried()).isEqualTo(open); // no <div in chunk 1: the carried tag stays
    }

    @Test
    void moonCleansASliceBeforeItPutsTheCarriedDivInFront() {
        String carried = "<div>";
        String slice = "\n \u00AD <p>a\n</p>\n <br>";
        MoonRenderMode noTrim = new MoonRenderMode(false, false);
        assertThat(cleaned(new MoonSplit.Chunk(0, 0, carried, null, carried + slice), noTrim)).isEqualTo("<div><p>a\n</p>");
        assertThat(cleaned(new MoonSplit.Chunk(0, 0, carried, null, carried + slice), TRIM)).isEqualTo("<div><p>a</p>");
        // A slice that is too long isn't trimmed; the newline goes only because the carried tag ends right before it.
        String tooLong = "\n " + "x".repeat(100_000);
        assertThat(cleaned(new MoonSplit.Chunk(0, 0, carried, null, carried + tooLong), noTrim)).isEqualTo(carried + tooLong);
        assertThat(cleaned(new MoonSplit.Chunk(0, 0, carried, null, carried + tooLong), TRIM))
                .isEqualTo(carried + tooLong.substring(1));
        // The label follows the cleaned slice: newlines right before it go too, with trimming.
        assertThat(cleaned(new MoonSplit.Chunk(0, 0, "", "[1/2]", tooLong + "\r\n"), TRIM)).isEqualTo(tooLong);
        assertThat(cleaned(new MoonSplit.Chunk(0, 0, "", "[1/2]", tooLong + "\r\n"), noTrim)).isEqualTo(tooLong + "\r\n");
    }

    private static String cleaned(MoonSplit.Chunk chunk, MoonRenderMode mode) {
        return Arrays.stream(MoonSplit.keptByCleaning(chunk, mode))
                .mapToObj(i -> chunk.html().substring(i, i + 1)).collect(Collectors.joining());
    }

    @Test
    void moonDropsABlankLastChunkAndNumbersTheRest() {
        // Each search starts 100,000 after the cut, so in practice only the last chunk can be short.
        String head = "<p>" + "x".repeat(MoonSplit.SPLIT_TRIGGER) + "</p>";
        String middle = "<p>" + "y".repeat(MoonSplit.SPLIT_TRIGGER) + "</p>";
        List<MoonSplit.Chunk> chunks = MoonSplit.moonChunks(head + middle + "<p>\u3000</p>", TRIM);
        assertThat(chunks).extracting(MoonSplit.Chunk::partLabel).containsExactly("[1/2]", null);
        assertThat(chunks.get(1).rawEnd()).isEqualTo((head + middle).length());
        // One chunk left is an unsplit chapter.
        String single = head + "<p>\u3000</p>";
        assertThat(MoonSplit.moonChunks(single, TRIM))
                .containsExactly(new MoonSplit.Chunk(0, head.length(), "", null, head));
        // An entity isn't decoded by Moon+'s blank test, so it counts as text.
        assertThat(MoonSplit.moonChunks(head + "<p>&nbsp;</p>", TRIM)).hasSize(2);
        assertThat(MoonSplit.html2Text("<p>&nbsp;</p>")).isEqualTo("&nbsp; ");
    }

    @Test
    void chaptersOfTwoMillionCharactersOrMoreGetNoMarkers() {
        String atTheLimit = ("<p>" + "x".repeat(993) + "</p>").repeat(MoonSplit.PART_LABEL_LIMIT / 1000);
        assertThat(atTheLimit).hasSize(MoonSplit.PART_LABEL_LIMIT);
        assertThat(MoonSplit.moonChunks(atTheLimit, TRIM)).hasSizeGreaterThan(1)
                .allSatisfy(c -> assertThat(c.partLabel()).isNull());
        assertThat(MoonSplit.readsyncSplitMap(atTheLimit).hasPartLabels()).isFalse();

        String justBelow = atTheLimit.replaceFirst("x", "");
        assertThat(MoonSplit.moonChunks(justBelow, TRIM).getFirst().partLabel()).startsWith("[1/");
        assertThat(MoonSplit.readsyncSplitMap(justBelow).hasPartLabels()).isTrue();
    }

    @Test
    void cleaningRemovesSoftHyphensAndNewlinesAtTagsWithTrimming() {
        assertThat(MoonSplit.cleanHtml("<p>\na\u00ADb\n</p>\r\n<br>", TRIM)).isEqualTo("<p>ab</p>");
        assertThat(MoonSplit.cleanHtml("<p>\na\u00ADb\n</p>", new MoonRenderMode(false, false))).isEqualTo("<p>\nab\n</p>");
    }

    @Test
    void html2TextIsTheTrimmedTextBetweenTags() {
        assertThat(MoonSplit.html2Text("<body><p> a </p><!-- c --><p>b</p>tail")).isEqualTo("a b ");
    }
}
