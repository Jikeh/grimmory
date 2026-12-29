package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.position.epub.MoonChapterMap;
import org.booklore.service.moonsync.position.epub.MoonHtml;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Java side of {@code epub-structure}, {@code epub-parser-parity}, {@code epub-chapter-map} and
 * {@code epub-moon-render}, on edge-cases.epub.
 */
class EpubComparisonsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static HarnessInput edgeCases() {
        Path book;
        try {
            book = Path.of(Objects.requireNonNull(EpubComparisonsTest.class.getClassLoader()
                    .getResource("moonsync/books/edge-cases.epub")).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
        return new HarnessInput(JSON.createObjectNode().put("file", "corpus/edge-cases.epub"), ref -> book);
    }

    private static HarnessInput notABook() {
        return new HarnessInput(JSON.createObjectNode().put("file", "corpus/missing.epub"), ref -> Path.of("/nonexistent.epub"));
    }

    @Test
    void structureListsSpineNavPointsAndTheirSpineIndexes() {
        JsonNode out = new EpubStructureComparison().run(edgeCases());
        assertThat(out.get("spineHrefs")).hasSize(19);
        assertThat(out.get("spinePaths").get(0).asString()).isEqualTo("OEBPS/Text/self-closing.xhtml");
        assertThat(out.get("ncxTrusted").asBoolean()).isTrue();
        JsonNode navPoints = out.get("navPoints");
        assertThat(navPoints.get(1).get("fragment").asString()).isEqualTo("nowhere");
        assertThat(navPoints.get(3).get("playOrder").isNull()).isTrue(); // playOrder="x"
        // "crlf%20file.xhtml" and "citt%C3%A0.xhtml" match their unencoded manifest hrefs; the missing file doesn't.
        assertThat(out.get("navPointSpineIndex").valueStream().map(n -> n.isNull() ? null : n.asInt()).toList())
                .containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 10, 10, null, 11, 11);
    }

    @Test
    void anUnreadableBookIsAnErrorOnEveryComparison() {
        assertThat(new EpubStructureComparison().run(notABook()).has(JsonDiff.ERROR)).isTrue();
        assertThat(new EpubParserParityComparison().run(notABook()).has(JsonDiff.ERROR)).isTrue();
        assertThat(new EpubChapterMapComparison().run(notABook()).has(JsonDiff.ERROR)).isTrue();
    }

    @Test
    void paritySignatureCoversEverySpineFile() {
        JsonNode files = new EpubParserParityComparison().run(edgeCases()).get("files");
        assertThat(files).hasSize(19);
        assertThat(files.get(0).get("digest").asString()).hasSize(64);
    }

    @Test
    void paritySignatureSeesStructureAndTextButNotComments() {
        String a = TreeSignature.of(MoonHtml.parse("<body><p>x</p></body>")).toString();
        assertThat(TreeSignature.of(MoonHtml.parse("<body><p>x</p><!-- c --></body>")).toString()).isEqualTo(a);
        assertThat(TreeSignature.of(MoonHtml.parse("<body><div>x</div></body>")).toString()).isNotEqualTo(a);
        assertThat(TreeSignature.of(MoonHtml.parse("<body><p>y</p></body>")).toString()).isNotEqualTo(a);
        assertThat(TreeSignature.events(MoonHtml.parse("<body><p id=\"i\">x</p></body>")))
                .containsExactly("<html", "<head", ">", "<body", "<p#i", "\"x", ">", ">", ">");
    }

    /** Shapes found in the real library; the expected events are jsdom's (tree_signature.js, TREE_EVENTS=1). */
    @Test
    void parserMatchesJsdomOnRealLibraryShapes() {
        // An <a/> left open: text after </body> gets a reconstructed copy of it.
        assertThat(TreeSignature.events(MoonHtml.parse("<body><div><p>x <a id=\"a1\"/> y</p></div>\n</body>\n</html>\n")))
                .containsExactly("<html", "<head", ">", "<body", "<div", "<p", "\"x ", "<a#a1", "\" y", ">", ">", ">",
                        "<a#a1", "\"\n\n\n", ">", ">", ">");
        // Character-reference whitespace in a table is foster-parented out of it.
        assertThat(TreeSignature.events(MoonHtml.parse(
                "<body><figure>\n<table>&#13;\n<tbody>&#13;\n<tr>&#13;\n<td>c</td>&#13;\n</tr></tbody></table></figure></body>")))
                .containsExactly("<html", "<head", ">", "<body", "<figure", "\"\n\r\n\r\n\r\n\r\n", "<table", "<tbody", "<tr",
                        "<td", "\"c", ">", ">", ">", ">", ">", ">", ">");
        // A <title/> runs to the end of the file; its "</html>" is text, not a place to put text after the body.
        assertThat(TreeSignature.events(MoonHtml.parse("<html><head><title/><link/></head><body><p>t</p></body></html>\n")))
                .containsExactly("<html", "<head", "<title", "\"<link/></head><body><p>t</p></body></html>\n", ">", ">",
                        "<body", ">", ">");
    }

    @Test
    void chapterMapProbesAreZeroAndEachRelaxedAnchorWithItsNeighbours() {
        var probes = EpubChapterMapComparison.probes(3, List.of(new MoonChapterMap.SpineAnchor(1, 10),
                new MoonChapterMap.SpineAnchor(1, 0), new MoonChapterMap.SpineAnchor(7, 5)));
        assertThat(probes.get(0)).containsExactly(0);
        assertThat(probes.get(1)).containsExactly(0, 1, 9, 10, 11);
        assertThat(probes.get(2)).containsExactly(0);
    }

    @Test
    void chapterMapCoversEveryChapterIndexAndReverseProbe() {
        JsonNode out = new EpubChapterMapComparison().run(edgeCases());
        assertThat(out.get("chapters")).hasSize(21); // max(16 navPoints, 19 spine items) + 2
        assertThat(out.get("chapters").get(0).get("strict").toString()).isEqualTo("[0,0]");
        assertThat(out.get("chapters").get(1).get("relaxed").isNull()).isTrue(); // #nowhere doesn't resolve
        assertThat(out.get("reverse").get(0).get("result").toString()).isEqualTo("[0,0]");
    }

    @Test
    void moonRenderSamplesAndDigestAreTheReferences() {
        assertThat(EpubMoonRenderComparison.samples(0)).containsExactly(0, 1, 5);
        assertThat(EpubMoonRenderComparison.samples(32))
                .containsExactly(0, 1, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22, 24, 26, 28, 30, 31, 32, 37);
        // Python: hashlib.sha256("a".encode("utf-16-le")).hexdigest()
        assertThat(EpubMoonRenderComparison.digest("a"))
                .isEqualTo("ffe9aaeaa2a2d5048174df0b80599ef0197ec024c4b051bc9860cff58ef7f9f3");
    }

    @Test
    void cfisAreMadeAndResolvedAtEverySampleOfEveryFile() {
        JsonNode files = new EpubCfiComparison().run(edgeCases()).get("files");
        assertThat(files).hasSize(19);
        JsonNode file = files.get(9); // two paragraphs
        int length = file.get("length").asInt();
        assertThat(file.get("points")).hasSize(EpubMoonRenderComparison.samples(length).size());
        assertThat(file.get("ranges")).hasSize(file.get("points").size() - 1);
        for (JsonNode range : file.get("ranges")) {
            assertThat(range.get(2).asString()).startsWith("epubcfi(/6/20!/4").contains(",");
            assertThat(range.get(3).asInt()).isEqualTo(range.get(0).asInt());
            assertThat(range.get(4).asInt()).isEqualTo(Math.min(range.get(1).asInt(), length));
        }
        assertThat(new EpubCfiComparison().run(notABook()).has(JsonDiff.ERROR)).isTrue();
    }

    @Test
    void aBookWhoseHrefsReadsyncCannotFollowIsExempt(@TempDir Path dir) throws IOException {
        assertThat(new EpubStructureComparison().exemption(edgeCases(), null, null)).isEmpty();
        assertThat(new EpubStructureComparison().exemption(notABook(), null, null)).isEmpty();
        Path book = dir.resolve("book.epub");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(book))) {
            for (Map.Entry<String, String> entry : Map.of(
                    "META-INF/container.xml", "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"a.opf\"/></rootfiles></container>",
                    "a.opf", "<package xmlns=\"http://www.idpf.org/2007/opf\"><manifest><item id=\"a\" href=\"a%20b.xhtml\"/></manifest><spine><itemref idref=\"a\"/></spine></package>",
                    "a b.xhtml", "<p>one</p>").entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        assertThat(new EpubStructureComparison().exemption(new HarnessInput(JSON.createObjectNode().put("file", "corpus/book.epub"), ref -> book), null, null)).isPresent();
    }

    @Test
    void ofTheCfisOnlyWhatReadsyncHasWrongIsLeftOut() {
        JsonNode reference = JSON.readTree("""
                {"files": [{"length": 9, "shownLength": 7, "duplicateIds": ["a"],
                  "points": [[1, "epubcfi(/6/2!/4[a]/1:1)", 0], [2, "epubcfi(/6/2!/4[a]/1:2)", 0], [6, "epubcfi(/6/2!/4/1:6)", 6],
                             [7, "epubcfi(/6/2!/4/3:0)", 7], [8, "epubcfi(/6/2!/4/3:1)", 8]],
                  "ranges": [[1, 6, "x", 0, 6], [6, 14, "x", 5, 8]]}]}""");
        JsonNode java = JSON.readTree("""
                {"files": [{"points": [[1, "epubcfi(/6/2!/4[a]/1:1)", 1], [2, "epubcfi(/6/2!/4[a]/1:2)", 1], [6, "epubcfi(/6/2!/4/1:6)", 0],
                             [7, "epubcfi(/6/2!/4/1:7)", 7], [8, "epubcfi(/6/2!/4/1:1)", 1]],
                  "ranges": [[1, 6, "x", 1, 5], [6, 14, "x", 4, 9]]}]}""");
        assertThat(new EpubCfiComparison().ignoredFields(edgeCases(), reference, java)).containsOnlyKeys(
                "/files/0/points/0/2", "/files/0/points/3/1", "/files/0/points/3/2", "/files/0/ranges/0/3", "/files/0/ranges/1/4");
    }

    @Test
    void whatIsPushedForAPageIsTheFirstCharacterOfIt() {
        JsonNode files = new EpubPoPushComparison().run(edgeCases()).get("files");
        assertThat(files).hasSize(19);
        JsonNode merged = files.get(10); // three chapters in one file
        assertThat(merged.get("places")).hasSize(7);
        assertThat(merged.get("places").get(0).get("po").asString()).isEqualTo("1738611943423*10@0#0:12.3%");
        assertThat(merged.get("places").get(3).get("po").asString()).as("cut off, not rounded").startsWith("1738611943423*11@0#").endsWith(":12.3%");
        assertThat(files.get(16).get("places")).as("a file without text").hasSize(1);
        assertThat(new EpubPoPushComparison().run(notABook()).has(JsonDiff.ERROR)).isTrue();
    }

    @Test
    void aPushedPlaceMayOnlyDifferFromReadsyncsWhereThePassageIsTheSame() {
        EpubPoPushComparison comparison = new EpubPoPushComparison();
        JsonNode java = comparison.run(edgeCases());
        String place = "/files/10/places/3/po"; // Moon+ and readsync agree on it
        String right = java.at(place).asString();
        assertThat(right).contains("*11@0#");
        assertThat(comparison.ignoredFields(edgeCases(), java, java)).isEmpty();
        assertThat(comparison.ignoredFields(edgeCases(), withPlace(java, null), java)).containsOnlyKeys(place);
        assertThat(comparison.ignoredFields(edgeCases(), withPlace(java, right.replace("*11@", "*10@")), java)).as("another chapter").isEmpty();
        assertThat(comparison.ignoredFields(edgeCases(), java, withPlace(java, right.replaceFirst("#\\d+", "#9")))).as("another passage").isEmpty();
        assertThat(comparison.ignoredFields(edgeCases(), java, withPlace(java, null))).as("nothing pushed").isEmpty();
    }

    /** The page starts with the blank after the first chapter's text. */
    @Test
    void aPageThatStartsBetweenTwoChaptersMayBeAtTheStartOfTheNext() {
        EpubPoPushComparison comparison = new EpubPoPushComparison();
        JsonNode java = comparison.run(edgeCases());
        String page = "/files/10/places/2";
        assertThat(java.at(page).get("po").asString()).isEqualTo("1738611943423*11@0#0:12.3%");
        assertThat(comparison.ignoredFields(edgeCases(), withPlace(java, page, "1738611943423*10@0#329:12.3%"), java)).as("readsync's").containsOnlyKeys(page + "/po");
        assertThat(comparison.ignoredFields(edgeCases(), withPlace(java, page, "1738611943423*10@0#300:12.3%"), java)).as("before the last words").isEmpty();
        assertThat(comparison.ignoredFields(edgeCases(), withPlace(java, page, "1738611943423*9@0#329:12.3%"), java)).as("two chapters before").isEmpty();
    }

    /** {@code output} with another {@code .po} at the fourth place of the eleventh file. */
    private static JsonNode withPlace(JsonNode output, String po) {
        return withPlace(output, "/files/10/places/3", po);
    }

    private static JsonNode withPlace(JsonNode output, String place, String po) {
        JsonNode copy = output.deepCopy();
        ((ObjectNode) copy.at(place)).put("po", po);
        return copy;
    }

    @Test
    void aHighlightComesBackFromMoonAsTheSamePassage() {
        JsonNode files = new EpubHighlightsComparison().run(edgeCases()).get("files");
        assertThat(files).hasSize(19);
        JsonNode highlight = files.at("/9/highlights/0"); // two paragraphs
        assertThat(highlight.get("offset").asInt()).isZero();
        assertThat(highlight.get("cfi").asString()).startsWith("epubcfi(/6/20!/4");
        assertThat(files.at("/16/highlights")).as("a file without text").allSatisfy(each -> assertThat(each.get("cfi").isNull()).isTrue());
        assertThat(new EpubHighlightsComparison().run(notABook()).has(JsonDiff.ERROR)).isTrue();
    }

    @Test
    void aHighlightMayOnlyDifferFromReadsyncsWhereItCoversThePassage() {
        EpubHighlightsComparison comparison = new EpubHighlightsComparison();
        JsonNode java = comparison.run(edgeCases());
        String place = "/files/9/highlights/0/cfi";
        assertThat(comparison.ignoredFields(edgeCases(), java, java)).isEmpty();
        assertThat(comparison.ignoredFields(edgeCases(), withHighlight(java, null), java)).containsOnlyKeys(place);
        String shorter = java.at("/files/9/highlights/5/cfi").asString();
        assertThat(comparison.ignoredFields(edgeCases(), withHighlight(java, shorter), java)).as("readsync's is wrong").containsOnlyKeys(place);
        assertThat(comparison.ignoredFields(edgeCases(), java, withHighlight(java, shorter))).as("Grimmory's is wrong").isEmpty();
        assertThat(comparison.ignoredFields(edgeCases(), java, withHighlight(java, null))).as("Grimmory has none").isEmpty();
    }

    /** {@code output} with another CFI for the first passage of the tenth file. */
    private static JsonNode withHighlight(JsonNode output, String cfi) {
        JsonNode copy = output.deepCopy();
        ((ObjectNode) copy.at("/files/9/highlights/0")).put("cfi", cfi);
        return copy;
    }

    @Test
    void aHighlightIsAddedToMoonsFileOnItsPassage() {
        JsonNode files = new EpubAnPushComparison().run(edgeCases()).get("files");
        assertThat(files).hasSize(19);
        JsonNode highlight = files.at("/9/highlights/0"); // two paragraphs
        assertThat(highlight.get("kept").asBoolean()).isTrue();
        assertThat(highlight.get("record").valueStream().map(JsonNode::asString).toList()).hasSize(12).startsWith("8", "A Book").contains(String.valueOf(0x77FACC15));
        assertThat(files.at("/16/highlights")).as("a file without text").allSatisfy(each -> assertThat(each.get("record").isNull()).isTrue());
        assertThat(new EpubAnPushComparison().run(notABook()).has(JsonDiff.ERROR)).isTrue();
    }

    @Test
    void anAddedHighlightMayOnlyDifferFromReadsyncsInItsPlaceAndOnThePassage() {
        EpubAnPushComparison comparison = new EpubAnPushComparison();
        JsonNode java = comparison.run(edgeCases());
        String record = "/files/9/highlights/0/record";
        assertThat(comparison.ignoredFields(edgeCases(), java, java)).isEmpty();
        assertThat(comparison.ignoredFields(edgeCases(), withRecord(java, null), java)).as("readsync has none").containsOnlyKeys(record);
        JsonNode elsewhere = java.at("/files/9/highlights/5/record");
        assertThat(comparison.ignoredFields(edgeCases(), withRecord(java, elsewhere), java)).as("readsync counts differently")
                .containsOnlyKeys(record + "/4", record + "/5", record + "/6", record + "/7");
        assertThat(comparison.ignoredFields(edgeCases(), java, withRecord(java, elsewhere))).as("Grimmory's is on another passage").isEmpty();
        assertThat(comparison.ignoredFields(edgeCases(), java, withRecord(java, null))).as("Grimmory has none").isEmpty();
    }

    /** Those around ruby text: a browser doesn't show them either, but has them in the text. */
    @Test
    void anAddedHighlightMayBeWithoutBracketsThatMoonHides() {
        EpubAnPushComparison comparison = new EpubAnPushComparison();
        JsonNode java = comparison.run(edgeCases());
        String highlight = "/files/1/highlights/8";
        assertThat(java.at(highlight).get("record").isNull()).isFalse();
        assertThat(comparison.ignoredFields(edgeCases(), withRecord(java, highlight, null), java)).as("readsync has none").containsOnlyKeys(highlight + "/record");
        JsonNode elsewhere = java.at("/files/1/highlights/9/record");
        assertThat(comparison.ignoredFields(edgeCases(), java, withRecord(java, highlight, elsewhere))).as("Grimmory's is on another passage").isEmpty();
    }

    /** {@code output} with another record for the first passage of the tenth file. */
    private static JsonNode withRecord(JsonNode output, JsonNode record) {
        return withRecord(output, "/files/9/highlights/0", record);
    }

    private static JsonNode withRecord(JsonNode output, String highlight, JsonNode record) {
        JsonNode copy = output.deepCopy();
        ((ObjectNode) copy.at(highlight)).set("record", record == null ? JSON.nullNode() : record.deepCopy());
        return copy;
    }

    @Test
    void moonRenderCoversEveryChunkInEveryMode() {
        JsonNode out = new EpubMoonRenderComparison().run(edgeCases());
        assertThat(out.get("files")).hasSize(19);
        int most = 0;
        for (JsonNode file : out.get("files")) {
            assertThat(file.get("split").get("chunks")).hasSize(file.get("chunks").size());
            for (JsonNode chunk : file.get("chunks")) {
                assertThat(chunk.get("modes").propertyNames())
                        .containsExactlyElementsOf(EpubMoonRenderComparison.MODES.keySet());
            }
            most = Math.max(most, file.get("chunks").size());
        }
        assertThat(most).as("chunks of the book's one long file").isGreaterThan(1);
        assertThat(new EpubMoonRenderComparison().run(notABook()).has(JsonDiff.ERROR)).isTrue();
    }
}
