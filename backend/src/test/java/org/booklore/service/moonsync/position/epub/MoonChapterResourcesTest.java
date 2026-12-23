package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonChapterResources.ImageSize;
import org.booklore.service.moonsync.position.epub.MoonRender.Image;
import org.booklore.service.moonsync.position.epub.MoonRender.ImageLine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link MoonChapterResources}, seen through the chapter's text: which stylesheets a chapter gets
 * ({@code Epub.getCSS}) and which of its images take a line ({@code startImg}). The wide image alone in its paragraph
 * is Pride and Prejudice's cover on the device (probe {@code P0a}).
 */
class MoonChapterResourcesTest {

    private static final String LINK = "<link rel=\"stylesheet\" href=\"%s\"/>";
    private static final String LINES = "<p>a<span>b</span>c</p>";

    private static final Optional<ImageSize> SMALL = square(20);
    private static final Optional<ImageSize> WIDE = square(1200);

    @TempDir
    Path dir;

    private final Map<String, byte[]> files = new LinkedHashMap<>();

    private MoonRendered render(String head, String body) {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", bytes(TestEpubs.CONTAINER_XML));
        entries.put("OEBPS/content.opf", bytes(TestEpubs.opf(true, "text/a.xhtml", "text/b.xhtml")));
        entries.put("OEBPS/toc.ncx", bytes(TestEpubs.ncx(TestEpubs.navPoint("1", "A", "text/a.xhtml")
                + TestEpubs.navPoint("2", "B", "text/b.xhtml"))));
        entries.put("OEBPS/text/a.xhtml", bytes("<html><head>" + head + "</head><body>" + body + "</body></html>"));
        entries.put("OEBPS/text/b.xhtml", bytes("<html><body><p>B</p></body></html>"));
        entries.putAll(files);
        EpubPackage epub = EpubPackage.read(TestEpubs.zipBytes(dir, "book.epub", entries));
        return MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(0).orElseThrow(), epub, MoonRenderMode.DEFAULT)
                .rendered(0);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static Optional<ImageSize> square(int pixels) {
        return Optional.of(new ImageSize(pixels, pixels));
    }

    private static byte[] png(int width) {
        return png(width, 10);
    }

    private static byte[] png(int width, int height) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void aLinkedStylesheetAppliesWhereverItIsInTheBook() {
        files.put("OEBPS/css/main.css", bytes("span { display: block }"));
        assertThat(render(LINK.formatted("../css/main.css"), LINES).text()).isEqualTo("a\nb\nc");
        assertThat(render("", LINES).text()).isEqualTo("abc");
        assertThat(render(LINK.formatted("missing.css"), LINES).text()).isEqualTo("abc");
    }

    /** The last navPoint goes back to the first file, so Moon+ appends the files after it, the other chapters' too. */
    @Test
    void aFileOfAnotherChapterBringsItsTextWithoutItsStylesheets() {
        String page = "<html><head>%s</head><body><p>one <span class=\"note\">block</span> two</p></body></html>";
        String link = "<link rel=\"stylesheet\" href=\"c.css\"/>";
        Map<String, String> files = new LinkedHashMap<>();
        StringBuilder toc = new StringBuilder();
        files.put("index.xhtml", page.formatted(""));
        files.put("pre.xhtml", page.formatted(""));
        for (int i = 1; i <= 4; i++) {
            files.put("c" + i + ".xhtml", page.formatted(link));
            toc.append(TestEpubs.navPoint(String.valueOf(i), "C" + i, "c" + i + ".xhtml"));
        }
        toc.append(TestEpubs.navPoint("5", "Index", "index.xhtml"));
        String[] spine = files.keySet().toArray(String[]::new);
        files.put("c.css", ".note { display: block }");
        EpubPackage epub = EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(true, spine), TestEpubs.ncx(toc.toString()), files));
        MoonChapterAssembly assembly = MoonChapterAssembly.of(epub);
        String own = MoonChapterText.of(assembly.chapter(1).orElseThrow(), epub, MoonRenderMode.DEFAULT).rendered(0).text();
        assertThat(own).isEqualTo("one\u0020\nblock\ntwo");
        String last = MoonChapterText.of(assembly.chapter(5).orElseThrow(), epub, MoonRenderMode.DEFAULT).rendered(0).text();
        assertThat(last.lines().filter(line -> line.equals("one block two"))).hasSize(6);
    }

    @Test
    void aTitleThatReplacesAnEmptyChapterHasNoStylesheets() {
        assertThat(titleOnly("b.xhtml#id")).isEqualTo("Two"); // <center><h2>, for a file without text
        assertThat(titleOnly("a.xhtml#missing")).isEmpty(); // <h2>, for an id that isn't there: hidden by its file's styles
    }

    /** The text of a second chapter that Moon+ only has a title for, in files that hide their headings. */
    private String titleOnly(String target) {
        String page = "<html><head><link rel=\"stylesheet\" href=\"c.css\"/></head><body>%s</body></html>";
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("a.xhtml", page.formatted("<p>one</p>"));
        entries.put("b.xhtml", page.formatted("<div id=\"id\"> </div>"));
        entries.put("c.xhtml", page.formatted("<p>three</p>"));
        entries.put("c.css", "h2 { display: none }");
        String toc = TestEpubs.navPoint("1", "One", "a.xhtml") + TestEpubs.navPoint("2", "Two", target)
                + TestEpubs.navPoint("3", "Three", "c.xhtml");
        EpubPackage epub = EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(true, "a.xhtml", "b.xhtml", "c.xhtml"),
                TestEpubs.ncx(toc), entries));
        return MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(1).orElseThrow(), epub, MoonRenderMode.DEFAULT)
                .rendered(0).text();
    }

    @Test
    void anImportedStylesheetGoesBeforeTheOneImportingIt() {
        files.put("OEBPS/css/main.css", bytes("@import \"base.css\";\nspan { display: block }"));
        files.put("OEBPS/css/base.css", bytes("span { display: none } code { display: none }"));
        assertThat(render(LINK.formatted("../css/main.css"), "<p>a<span>b</span>c<code>d</code>e</p>").text())
                .isEqualTo("a\nb\nce");
    }

    /** {@code Epub.getCssText}: Moon+ 11.0 drops the closing bracket, which 10.8 took for part of the name. */
    @ParameterizedTest
    @ValueSource(strings = {"url(base.css)", "url(\"base.css\")", "base.css"})
    void anImportIsFoundWithOrWithoutQuotes(String target) {
        files.put("OEBPS/css/main.css", bytes("@import " + target + ";\ncode { display: none }"));
        files.put("OEBPS/css/base.css", bytes("span { display: block }"));
        assertThat(render(LINK.formatted("../css/main.css"), LINES).text()).isEqualTo("a\nb\nc");
    }

    @Test
    void onlyAFilesFirstStyleBlockCounts() {
        String head = "<style>span { display: block }</style><style>span { display: none }</style>";
        assertThat(render(head, LINES).text()).isEqualTo("a\nb\nc");
    }

    @Test
    void theStyleAttributeWinsOverTheStylesheet() {
        assertThat(render("<style>span { display: block }</style>", "<p>a<span style=\"display:none\">b</span>c</p>").text())
                .isEqualTo("ac");
    }

    @Test
    void aWideImageHasItsOwnLineAndANarrowOneSharesIt() {
        files.put("OEBPS/images/wide.png", png(600));
        files.put("OEBPS/images/narrow.png", png(40));
        MoonRendered wide = render("", "<p>a <img src=\"../images/wide.png\"/>b</p>");
        assertThat(wide.text()).isEqualTo("a \n\uFFFC\nb");
        assertThat(wide.exactLength()).isEqualTo(wide.text().length());
        MoonRendered narrow = render("", "<p>a <img src=\"../images/narrow.png\"/>b</p>");
        assertThat(narrow.text()).isEqualTo("a \uFFFCb");
        assertThat(narrow.exactLength()).isEqualTo(narrow.text().length());
    }

    @Test
    void imagesWithTheSameNameAreUncertainUnlessTheyLeadToTheSame() {
        String html = "<p>a <img src=\"../images/b/x.png\"/>b</p>";
        files.put("OEBPS/images/a/x.png", png(1200));
        files.put("OEBPS/images/b/x.png", png(20));
        assertThat(render("", html).inexactReason()).isPresent();
        files.put("OEBPS/images/a/x.png", png(30));
        assertThat(render("", html).text()).isEqualTo("a \uFFFCb");
        assertThat(render("", html).inexactReason()).isEmpty();
    }

    @Test
    void anImageOfMiddlingOrUnknownWidthIsUncertainOnlyWhereItWouldMatter() {
        files.put("OEBPS/images/middle.png", png(250));
        for (String name : new String[]{"middle.png", "missing.png"}) {
            MoonRendered shared = render("", "<p>text <img src=\"../images/" + name + "\"/>b</p>");
            assertThat(shared.exactLength()).as(name).isLessThan("text \uFFFC".length());
            assertThat(shared.inexactReason()).as(name).isPresent();
            MoonRendered alone = render("", "<p>text</p><p><img src=\"../images/" + name + "\"/></p><p>b</p>");
            assertThat(alone.text()).as(name).isEqualTo("text\n\uFFFC\nb");
            assertThat(alone.exactLength()).as(name).isEqualTo(alone.text().length());
        }
    }

    @Test
    void anImagesWidthInPercentDecidesWhenMoonCanReadTheFile() {
        files.put("OEBPS/text/x.png", png(250));
        assertThat(render("", "<p>a<img style=\"width:80%\" src=\"x.png\"/>b</p>").text()).isEqualTo("a\n\uFFFC\nb");
        assertThat(render("", "<p>a<img style=\"width:80%\" src=\"missing.png\"/>b</p>").inexactReason()).isPresent();
        MoonRendered narrow = render("", "<p>a<img style=\"width:10%\" src=\"x.png\"/>b</p>");
        assertThat(narrow.text()).isEqualTo("a\uFFFCb");
        assertThat(narrow.exactLength()).isEqualTo(3);
        assertThat(render("", "<p>a<img style=\"width:9em\" src=\"x.png\"/>b</p>").inexactReason()).isPresent();
    }

    /** {@code startImg}: Moon+ 11.0 reads the attributes of an image that has a style, 10.8 only the style. */
    @ParameterizedTest
    @CsvSource({
            "250, width='80%', OWN",
            "1200, width='10%', SHARED",
            "250, width='30%', UNKNOWN",
            // Not a size that changes anything: the file's own counts.
            "1200, width='100%', OWN",
            "20, width='100%', SHARED",
            "1200, width='20', OWN",
            "20, height='900', SHARED",
            "1200, height='10%', OWN",
            "1200, width='3em', UNKNOWN",
            "1200, height='40pt', UNKNOWN",
            // The height counts only without a width, whatever that says.
            "1200, width='600' height='40pt', OWN",
            "1200, width='' height='40pt', OWN",
            "1200, width='10%' height='40pt', SHARED",
            "1200, height='40pt' style='width:auto', OWN",
            // The style's own size wins.
            "1200, width='10%' style='width:80%', OWN",
            "1200, width='10%' style='width:auto', OWN",
    })
    void aStyledImagesSizeAttributesCount(int pixels, String attributes, ImageLine expected) {
        files.put("OEBPS/text/x.png", png(pixels, pixels));
        MoonRendered rendered = render("<style>span { color: red }</style>", "<p>a<img src=\"x.png\" " + attributes + "/>b</p>");
        assertThat(rendered.inexactReason().isPresent()).isEqualTo(expected == ImageLine.UNKNOWN);
        if (expected != ImageLine.UNKNOWN) {
            assertThat(rendered.text()).isEqualTo(expected == ImageLine.OWN ? "a\n\uFFFC\nb" : "a\uFFFCb");
        }
    }

    @Test
    void anUnstyledImagesSizeAttributesDoNot() {
        files.put("OEBPS/text/x.png", png(1200, 1200));
        assertThat(render("", "<p>a<img src=\"x.png\" width=\"10%\"/>b</p>").text()).isEqualTo("a\n\uFFFC\nb");
    }

    /** {@code startImg}: {@code align} is a style too. The image is the second float in its line, so it isn't one. */
    @Test
    void anAlignedImagesSizeAttributesCountWithoutAStyle() {
        files.put("OEBPS/text/x.png", png(1200, 1200));
        MoonRendered rendered = render("", "<p>x</p><p><span style=\"float:left\">T</span>he "
                + "<img src=\"x.png\" width=\"10%\" align=\"left\"/>b</p>");
        assertThat(rendered.text()).isEqualTo("x\nTThe \uFFFCb");
        assertThat(rendered.exactLength()).isEqualTo(rendered.text().length());
    }

    @Test
    void aFloatedLetterAtALinesStartIsADropCap() {
        String head = "<style>.drop { float: left }</style>";
        MoonRendered drop = render(head, "<p>x</p><p><span class=\"drop\"> T </span> <b>he</b> rest</p>");
        assertThat(drop.text()).isEqualTo("x\nThe rest");
        assertThat(drop.exactLength()).isEqualTo(drop.text().length());
        // Only text that is blank altogether is dropped after it.
        assertThat(render(head, "<p><span class=\"drop\">T</span> he</p>").text()).isEqualTo("T he");
        assertThat(render(head, "<p>x<span class=\"drop\"> T </span>he</p>").text()).isEqualTo("x T he");
        assertThat(render(head, "<p><span class=\"drop\">Word </span>he</p>").text()).isEqualTo("Word he");
    }

    @Test
    void imageOnlyHtmlIsShortWithOneImageAndNoText() {
        assertThat(MoonChapterResources.isImageOnly("<p><img src=\"x.png\"/></p>")).isTrue();
        assertThat(MoonChapterResources.isImageOnly("<svg><image xlink:href=\"x.png\"/></svg>")).isTrue();
        assertThat(MoonChapterResources.isImageOnly("<p>text<img src=\"x.png\"/></p>")).isFalse();
        assertThat(MoonChapterResources.isImageOnly("<img src=\"x.png\"/><img src=\"y.png\"/>")).isFalse();
        assertThat(MoonChapterResources.isImageOnly("<p></p>")).isFalse();
        assertThat(MoonChapterResources.isImageOnly("<svg><image href=\"x.png\"/></svg>")).isTrue();
        // Moon+ looks for these to the letter.
        assertThat(MoonChapterResources.isImageOnly("<img src='x.png'/>")).isFalse();
        assertThat(MoonChapterResources.isImageOnly("<image width=\"1\"\n\txlink:href=\"x.png\"/>")).isFalse();
        assertThat(MoonChapterResources.isImageOnly("<p><img src=\"x.png\"/></p>" + " ".repeat(600))).isFalse();
    }

    @Test
    void anImageOnlyChapterIsCertainUnlessItsOneCharacterFollowsTheImage() {
        assertThat(render("", "<p><img src=\"x.png\"/> </p>").inexactReason()).isEmpty();
        assertThat(render("", "<p>a<img src=\"x.png\"/></p>").inexactReason()).isEmpty();
        assertThat(render("", "<p><img src=\"x.png\"/>a</p>").exactLength()).isZero();
        assertThat(render("", "<p><img src=\"x.png\"/><span style=\"display:none\"> </span></p>").exactLength()).isZero();
        assertThat(render("", "<img src=\"x.png\"/><hr/>a").exactLength()).isZero();
    }

    @Test
    void aPlayerGetsALineOfItsOwnUnlessTheChapterIsAnImageOnly() {
        assertThat(render("", "<div><img src=\"x.png\" alt=\"\"/><audio src=\"a.mp3\"></audio></div>").text())
                .isEqualTo("\uFFFC\uFFFC");
        assertThat(render("", "<audio src=\"a.mp3\"></audio><p><img src=\"x.png\"/></p>").text()).isEqualTo("\uFFFC\n\uFFFC");
        assertThat(render("", "<p>text</p><video><source src=\"a.mp4\"/></video><p>b</p>").text())
                .isEqualTo("text\n\uFFFC\nb");
        assertThat(render("", "<p>text<audio alt=\"nobreak\" src=\"a.mp3\"></audio>b</p>").text()).isEqualTo("text\uFFFCb");
        assertThat(render("", "<p>text<audio alt=\"nobreak\" style=\"display:block\" src=\"a.mp3\"></audio>b</p>").text())
                .isEqualTo("text\n\uFFFC\nb");
    }

    // --- imageLine by itself ---

    private static ImageLine line(String style, String parent, Optional<ImageSize> size) {
        return MoonChapterResources.imageLine(new Image("i.png", MoonCssStyle.EMPTY.with(style),
                MoonCssStyle.EMPTY.with(parent), false, false), () -> size);
    }

    @ParameterizedTest
    @CsvSource({
            "20, SHARED",
            "300, UNKNOWN",
            "1200, OWN",
    })
    void anUnstyledImageGoesByItsWidth(int width, ImageLine expected) {
        assertThat(line("", "", square(width))).isEqualTo(expected);
    }

    /** Taken over many screens, upright and on their side, with one page and two: Moon+ fits tall images to the page. */
    @ParameterizedTest
    @CsvSource({
            "82, 400, SHARED",
            "83, 97, UNKNOWN",
            "40, 499, SHARED",
            "40, 500, UNKNOWN",
            "40, 2300, UNKNOWN",
            "480, 305, UNKNOWN",
            "499, 300, UNKNOWN",
            "500, 300, OWN",
            "600, 1199, OWN",
            "600, 1200, UNKNOWN",
            "1200, 9000, UNKNOWN",
    })
    void aTallImageIsUncertainWhenItMayBeFittedToThePage(int width, int height, ImageLine expected) {
        assertThat(line("", "", Optional.of(new ImageSize(width, height)))).isEqualTo(expected);
    }

    @Test
    void anImagesHeightIsReadFromItsFile() {
        files.put("OEBPS/text/x.png", png(40, 2300));
        assertThat(render("", "<p>ab <img src=\"x.png\"/> cd</p>").inexactReason()).isPresent();
    }

    @ParameterizedTest
    @CsvSource({
            "width: 100%, '', OWN",
            "width: 10%, '', SHARED",
            "width: 25%, '', SHARED",
            "width: 33%, '', UNKNOWN",
            "width: 40%, '', OWN",
            // As wide as its parent.
            "width: 100%, width: 20%, SHARED",
            "width: 100%, width: 28.1%, UNKNOWN", // 313-p.epub's ornamental breaks
            "width: 100%, width: 60%, OWN",
            "width: 100%, width: 100%, OWN",
            "width: 100%, width: 20em, OWN",
            "width: 100%, width: 20%; display: block, OWN",
            "width: 50%, width: 20%, OWN",
    })
    void aWidthInPercentCountsOfThePageOrOfTheParent(String style, String parent, ImageLine expected) {
        assertThat(line(style, parent, WIDE)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "20, width: 115%, '', SHARED",
            "20, width: 100.0%, '', SHARED",
            "20, width: 100%, width: 120%, SHARED",
            "1200, width: 0.5%, '', OWN",
            "1200, width: -50%, '', OWN",
            "1200, width: 10.9%, '', SHARED",
            "1200, height: 4%, '', UNKNOWN",
            "1200, height: 4%; width: 50%, '', UNKNOWN",
            "1200, height: 80%, '', OWN",
    })
    void percentagesCountAsMoonReadsThem(int width, String style, String parent, ImageLine expected) {
        assertThat(line(style, parent, square(width))).isEqualTo(expected);
    }

    @Test
    void aBlockImageHasItsOwnLine() {
        assertThat(line("display: block", "", SMALL)).isEqualTo(ImageLine.OWN);
        assertThat(line("display: block", "", Optional.empty())).isEqualTo(ImageLine.OWN);
    }

    @Test
    void aStyleThatMaySetTheLinesHeightLeavesItOpen() {
        assertThat(line("display: inline", "", WIDE)).isEqualTo(ImageLine.UNKNOWN);
        assertThat(line("height: 1em", "", WIDE)).isEqualTo(ImageLine.UNKNOWN);
        assertThat(line("width: 3em", "", WIDE)).isEqualTo(ImageLine.UNKNOWN);
    }

    @Test
    void anImageWithoutAKnownSizeLeavesItOpen() {
        assertThat(line("width: 100%", "", Optional.empty())).isEqualTo(ImageLine.UNKNOWN);
    }

    @Test
    void altNobreakKeepsAWideImageInItsLine() {
        Image image = new Image("i.png", MoonCssStyle.EMPTY, MoonCssStyle.EMPTY, true, false);
        assertThat(MoonChapterResources.imageLine(image, () -> WIDE)).isEqualTo(ImageLine.SHARED);
        // One that may be scaled to its line is drawn again when text follows, which can cost what came in between.
        Image small = new Image("i.png", MoonCssStyle.EMPTY.with("width: 3em"), MoonCssStyle.EMPTY, true, false);
        assertThat(MoonChapterResources.imageLine(small, () -> WIDE)).isEqualTo(ImageLine.UNKNOWN);
    }

    @Test
    void altNobreakWithoutAKnownSizeIsOpenInABlockWithAWidth() {
        assertThat(unbrokenOfUnknownSize("display: block")).isEqualTo(ImageLine.SHARED);
        assertThat(unbrokenOfUnknownSize("width: 50%")).isEqualTo(ImageLine.SHARED);
        assertThat(unbrokenOfUnknownSize("display: block; width: 50%")).isEqualTo(ImageLine.UNKNOWN);
    }

    private static ImageLine unbrokenOfUnknownSize(String parent) {
        Image image = new Image("i.svg", MoonCssStyle.EMPTY.with("width: 100%"), MoonCssStyle.EMPTY.with(parent), true, false);
        return MoonChapterResources.imageLine(image, Optional::empty);
    }
}
