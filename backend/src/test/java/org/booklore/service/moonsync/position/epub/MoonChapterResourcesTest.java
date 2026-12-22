package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link MoonChapterResources}, seen through the chapter's text: which stylesheets a chapter gets
 * ({@code Epub.getCSS}) and which of its images take a line ({@code startImg}). The wide image alone in its paragraph
 * is Pride and Prejudice's cover on the device (probe {@code P0a}).
 */
class MoonChapterResourcesTest {

    private static final String LINK = "<link rel=\"stylesheet\" href=\"%s\"/>";
    private static final String LINES = "<p>a<span>b</span>c</p>";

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

    private static byte[] png(int width) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(width, 10, BufferedImage.TYPE_INT_RGB), "png", out);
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

    @Test
    void anImportedStylesheetGoesBeforeTheOneImportingIt() {
        files.put("OEBPS/css/main.css", bytes("@import \"base.css\";\nspan { display: block }"));
        files.put("OEBPS/css/base.css", bytes("span { display: none } code { display: none }"));
        assertThat(render(LINK.formatted("../css/main.css"), "<p>a<span>b</span>c<code>d</code>e</p>").text())
                .isEqualTo("a\nb\nce");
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
    void anImagesWidthInPercentDecidesWithoutTheFile() {
        assertThat(render("", "<p>a<img style=\"width:80%\" src=\"x.png\"/>b</p>").text()).isEqualTo("a\n\uFFFC\nb");
        MoonRendered narrow = render("", "<p>a<img style=\"width:10%\" src=\"x.png\"/>b</p>");
        assertThat(narrow.text()).isEqualTo("a\uFFFCb");
        assertThat(narrow.exactLength()).isEqualTo(3);
        assertThat(render("", "<p>a<img style=\"width:9em\" src=\"x.png\"/>b</p>").inexactReason()).isPresent();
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
        assertThat(MoonChapterResources.isImageOnly("<p><img src=\"x.png\"/></p>" + " ".repeat(600))).isFalse();
    }
}
