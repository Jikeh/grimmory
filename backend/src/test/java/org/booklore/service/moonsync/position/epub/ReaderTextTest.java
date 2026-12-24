package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The CFIs of Moon+ positions in files that Grimmory's reader has another tree of than an HTML parser. */
class ReaderTextTest {

    @TempDir
    Path dir;

    private static final String XHTML = "application/xhtml+xml";
    private static final String STRICT = "<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.0 Strict//EN\" \"http://www.w3.org/TR/xhtml1/DTD/xhtml1-strict.dtd\">";

    private static String page(String body) {
        return "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title/></head><body>" + body + "</body></html>";
    }

    /** As {@link #page}, but with a title an HTML parser reads too. */
    private static String titled(String body) {
        return page(body).replace("<title/>", "<title>t</title>");
    }

    /** The CFI steps Moon+'s place of {@code passage} converts to, and back. */
    private String steps(String html, String mediaType, String passage) {
        String opf = TestEpubs.opf(false, "a.xhtml").replace("application/xhtml+xml", mediaType);
        EpubPackage epub = EpubPackage.read(TestEpubs.epub(dir, opf, null, Map.of("a.xhtml", html)));
        MoonRendered moon = MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(0).orElseThrow(), epub, MoonRenderMode.DEFAULT).rendered(0);
        int offset = moon.text().indexOf(passage);
        assertThat(offset).as("'%s' in Moon+'s text '%s'", passage, moon.text()).isNotNegative();
        MoonCfiConverter converter = new MoonCfiConverter(epub, MoonRenderMode.DEFAULT);
        String cfi = converter.toCfi(0, 0, offset).orElseThrow().cfi();
        assertThat(converter.toMoon(cfi).orElseThrow().start().offset()).as("%s back in Moon+'s text", cfi).isEqualTo(offset);
        return cfi.substring("epubcfi(/6/2!".length(), cfi.length() - 1);
    }

    private MoonCfiConverter converter(String html, String mediaType) {
        String opf = TestEpubs.opf(false, "a.xhtml").replace("application/xhtml+xml", mediaType);
        return new MoonCfiConverter(EpubPackage.read(TestEpubs.epub(dir, opf, null, Map.of("a.xhtml", html))), MoonRenderMode.DEFAULT);
    }

    @Test
    void anXhtmlFileIsReadAsXml() {
        String anchor = titled("<p>one <a id=\"x\"/>two</p><p>three</p>");
        assertThat(steps(anchor, XHTML, "two")).isEqualTo("/4/2/3:0");
        assertThat(steps(anchor, "text/html", "two")).isEqualTo("/4/2/2[x]/1:0");
        assertThat(steps(anchor, XHTML, "three")).isEqualTo("/4/4/1:0");
        String table = titled("<table><tr><td>cell</td></tr></table>");
        assertThat(steps(table, XHTML, "cell")).isEqualTo("/4/2/2/2/1:0");
        assertThat(steps(table, "text/html", "cell")).isEqualTo("/4/2/2/2/2/1:0");
        String block = titled("<p>a<span>b</span><div>c</div>d</p><p>e</p>");
        assertThat(steps(block, XHTML, "d")).isEqualTo("/4/2/5:0");
        assertThat(steps(block, XHTML, "e")).isEqualTo("/4/4/1:0");
    }

    @Test
    void aFileThatIsNoXmlIsReadAsHtml() {
        assertThat(steps(titled("<p>one <a id=\"x\"/>two<br></p>"), XHTML, "two")).isEqualTo("/4/2/2[x]/1:0");
    }

    @Test
    void looseTextInATableStaysInItForXml() {
        String html = titled("<p>before</p><table>loose<tr><td>cell</td></tr></table><p>after</p>");
        assertThat(steps(html, XHTML, "loose")).isEqualTo("/4/4/1:0");
    }

    @Test
    void characterReferencesCountAsTheirCharacters() {
        String html = STRICT + titled("<p>a &amp; b&#160;c &#x1F600; d&eacute;&nbsp;e</p>");
        assertThat(steps(html, XHTML, "b\u00A0c")).isEqualTo("/4/2/1:4");
        assertThat(steps(html, XHTML, "e")).isEqualTo("/4/2/1:14");
        String mixed = titled("<p>x<a/> a &amp;amp; b &lt;i&gt; c</p>");
        assertThat(steps(mixed, XHTML, "b <i>")).isEqualTo("/4/2/3:9");
    }

    @Test
    void windowsLineEndsAreOneCharacter() {
        assertThat(steps(titled("\r\n<p>one\r\ntwo</p>\r\n<p>three<a/></p>"), XHTML, "three")).isEqualTo("/4/4/1:0");
        assertThat(steps(titled("\r\n<p>one\r\ntwo</p>\r\n<p>three<a/></p>"), XHTML, "two")).isEqualTo("/4/2/1:4");
    }

    /** The browser drops it; kept, it opens the body before the head's elements do. */
    @Test
    void aByteOrderMarkIsNoText() {
        String html = "\uFEFF" + titled("<p>one</p><p>two</p>");
        assertThat(steps(html, XHTML, "two")).isEqualTo("/4/4/1:0");
        assertThat(steps(html, "text/html", "two")).isEqualTo("/4/4/1:0");
    }

    /** An HTML parser takes everything after {@code <title/>} to be the title; Moon+ and the reader don't. */
    @Test
    void anEmptyTitleIsNotTheWholeFile() {
        assertThat(TestEpubs.plainText(page("<p>one</p><p>two</p>"))).isEmpty();
        assertThat(steps(page("<p>one</p><p>two</p>"), XHTML, "two")).isEqualTo("/4/4/1:0");
    }

    /** An HTML parser drops the line break a {@code <pre>} starts with. */
    @Test
    void aLineBreakOnlyXmlKeepsCounts() {
        assertThat(steps(titled("<pre>\ncode</pre><p>two</p>"), XHTML, "code")).isEqualTo("/4/2/1:1");
        assertThat(steps(titled("<pre>\n&lt;code</pre>"), XHTML, "code")).isEqualTo("/4/2/1:2");
        assertThat(steps(titled("<pre>\ncode</pre>"), "text/html", "code")).isEqualTo("/4/2/1:0");
    }

    /** What a {@code <template>} holds isn't in the tree, for either parser. */
    @Test
    void aTemplatesContentIsNoText() {
        String html = titled("<p>one</p><template><p>two</p></template><p>three</p>");
        assertThat(ReaderText.of(html, XHTML).text().length()).isEqualTo("onethree".length());
        assertThat(new ChapterCfi(ReaderText.of(html, XHTML).text()).point(3)).contains("/4/6/1:0");
        assertThat(new ChapterCfi(ReaderText.of(html, "text/html").text()).point(3)).contains("/4/6/1:0");
    }

    @Test
    void textAfterACdataSectionKeepsItsPlace() {
        assertThat(steps(titled("<p>one<![CDATA[ & two]]> three</p>"), XHTML, "three")).isEqualTo("/4/2/1:10");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>a</p></body></html>",
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<html xmlns=\"x\"><body/></html>",
            "<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\" \"http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd\"><html xmlns=\"x\"><body>&nbsp;</body></html>",
            "<!DOCTYPE html [<!ENTITY nbsp \"&#160;\">]><html xmlns=\"x\"><body>&nbsp;</body></html>"})
    void whatABrowserReadsAsXml(String html) {
        assertThat(WellFormedXhtml.read(html)).isEqualTo(WellFormedXhtml.Reading.XML);
    }

    /** The JDK's parser has limits of its own, which would make these HTML. */
    @Test
    void aLargeFileIsStillXml() {
        assertThat(WellFormedXhtml.read(titled("<div>".repeat(3000) + "a" + "</div>".repeat(3000)))).isEqualTo(WellFormedXhtml.Reading.XML);
        assertThat(WellFormedXhtml.read("<!DOCTYPE html [<!ENTITY nbsp \"&#160;\">]>" + titled("a&nbsp;".repeat(150_000))))
                .isEqualTo(WellFormedXhtml.Reading.XML);
        assertThat(WellFormedXhtml.read(titled("&quot;a&quot; ".repeat(150_000)))).isEqualTo(WellFormedXhtml.Reading.XML);
        String attributes = IntStream.range(0, 300).mapToObj(" a%d=\"\""::formatted).collect(Collectors.joining());
        assertThat(WellFormedXhtml.read(titled("<p" + attributes + ">a</p>"))).isEqualTo(WellFormedXhtml.Reading.XML);
    }

    @Test
    void deeplyNestedElementsStayWhereTheyAre() {
        ChapterText text = ReaderText.of(titled("<b>".repeat(3000) + "a<i/>b" + "</b>".repeat(3000)), XHTML).text();
        assertThat(new ChapterCfi(text).point(1)).contains("/4" + "/2".repeat(3000) + "/3:0");
    }

    @Test
    void entitiesThatExpandWithoutEndAreGivenUpOn() {
        StringBuilder entities = new StringBuilder("<!ENTITY e0 \"ha\">");
        for (int i = 1; i < 40; i++) {
            entities.append("<!ENTITY e%d \"&e%d;&e%d;\">".formatted(i, i - 1, i - 1));
        }
        assertThat(WellFormedXhtml.read("<!DOCTYPE html [" + entities + "]>" + titled("&e39;"))).isEqualTo(WellFormedXhtml.Reading.HTML);
    }

    /** What Chromium does with each, seen with {@code tools/reader-cfi}: it drops the name, or puts other text there. */
    @ParameterizedTest
    @ValueSource(strings = {
            "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.01//EN\" \"http://www.w3.org/TR/html4/strict.dtd\">|&nbsp;",
            "<!DOCTYPE html SYSTEM \"about:legacy-compat\">|&nbsp;",
            STRICT + "|&undefined;",
            "<!DOCTYPE html [<!ENTITY corp \"Some Corp\">]>|&corp;",
            "<!DOCTYPE html [<!ENTITY nbsp \"__\">]>|&nbsp;"})
    void aFileWithEntitiesTheReaderHasOtherTextForIsNotExact(String html) {
        String[] parts = html.split("\\|");
        String file = parts[0] + titled("<p>one" + parts[1] + "</p><p>two</p>");
        assertThat(WellFormedXhtml.read(file)).isEqualTo(WellFormedXhtml.Reading.XML_WITH_OTHER_TEXT);
        MoonCfiConverter converter = converter(file, XHTML);
        MoonCfiConverter.ReaderPosition position = converter.toCfi(0, 0, 0).orElseThrow();
        assertThat(position.exact()).isFalse();
        assertThat(converter.toMoon(position.cfi()).orElseThrow().start().exact()).isFalse();
    }

    @Test
    void aStandaloneFileHasOnlyTheNamesTheBrowserKnowsByItsDocumentType() {
        String standalone = "<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\"?>";
        assertThat(WellFormedXhtml.read(standalone + STRICT + titled("a&nbsp;b"))).isEqualTo(WellFormedXhtml.Reading.XML);
        assertThat(WellFormedXhtml.read(standalone + STRICT + titled("a&undefined;b"))).isEqualTo(WellFormedXhtml.Reading.HTML);
        assertThat(WellFormedXhtml.read(standalone + "<!DOCTYPE html SYSTEM \"x.dtd\">" + titled("a&nbsp;b"))).isEqualTo(WellFormedXhtml.Reading.HTML);
    }

    /** The reader's tree of an SVG file has no body to count from. */
    @Test
    void aPlaceInAnSvgFileIsUnresolvable() {
        MoonCfiConverter converter = converter("<svg xmlns=\"http://www.w3.org/2000/svg\"><text>one two</text></svg>", "image/svg+xml");
        assertThat(converter.toCfi(0, 0, 1)).isEmpty();
        assertThat(converter.toMoon("epubcfi(/6/2!/4/2/1:1)")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "text",
            "<html><body><p>no namespace</p></body></html>",
            "<html xmlns=\"x\"><body><p>open</body></html>",
            "<!DOCTYPE html><html xmlns=\"x\"><body>&nbsp;</body></html>",
            "<html xmlns=\"x\"><body><p epub:type=\"undeclared\"/></body></html>",
            "<html xmlns=\"x\"><body><p a=\"1\" a=\"2\"/></body></html>",
            " <?xml version=\"1.0\"?><html xmlns=\"x\"/>"})
    void whatABrowserGivesUpOn(String html) {
        assertThat(WellFormedXhtml.read(html)).isEqualTo(WellFormedXhtml.Reading.HTML);
    }

    /** What Chromium showed in the reader for each: the browser believes what the file says, although it gets UTF-8. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // XML: the declaration counts, a <meta> doesn't.
            "false | <?xml version=\"1.0\" encoding=\"windows-1252\"?>  |                                 | One \u2013 two",
            "false | <?xml version='1.0' encoding='us-ascii'?>          |                                 | One \u2013 two",
            "true  | <?xml version=\"1.0\" encoding=\"iso-8859-1\"?>    |                                 | One - two",
            "false | <?xml version=\"1.0\" encoding=\"iso-8859-1\"?>    |                                 | One &#8211; two",
            "true  | <?xml version=\"1.0\" encoding=\"utf8\"?>          |                                 | One \u2013 two",
            "true  | <?xml version=\"1.0\" encoding=\"UTF-8\"?>         | <meta charset=\"windows-1252\"/> | One \u2013 two",
            // HTML, as the <br> isn't closed: the other way round.
            "true  | <?xml version=\"1.0\" encoding=\"windows-1252\"?>  |                                 | One \u2013 two<br>",
            "false |                                                  | <meta charset=\"windows-1252\"/> | One \u2013 two<br>",
            "false |                                                  | <meta http-equiv=\"Content-Type\" content=\"text/html; charset=ISO-8859-1\"/> | One \u2013 two<br>",
            "true  |                                                  | <meta http-equiv=\"Content-Type\" content=\"text/html; charset=utf-16\"/> | One \u2013 two<br>",
            "false |                                                  |                                 | One \u2013 two<br><meta charset=\"koi8-r\"/>",
            // By the standard: not one of a browser's encodings, of which it shows nothing.
            "false | <?xml version=\"1.0\" encoding=\"hz-gb-2312\"?>    |                                 | One - two"})
    void aFileThatSaysItIsInAnotherEncodingIsNotExact(boolean exact, String declaration, String meta, String text) {
        String html = (declaration == null ? "" : declaration)
                + page("<p>" + text + "</p>").replace("<title/>", "<title>t</title>" + (meta == null ? "" : meta));
        assertThat(ReaderText.of(html, XHTML).exact()).isEqualTo(exact);
    }

    @Test
    void whatIsInANoscriptIsOtherTextInHtml() {
        String xml = titled("<p>one</p><noscript><p>two</p></noscript>");
        assertThat(ReaderText.of(xml, XHTML).exact()).isTrue();
        assertThat(ReaderText.of(xml, "text/html").exact()).isFalse();
    }

    /** The reader writes it out as it is, and the browser that reads the result takes it for a part of the line's end. */
    @ParameterizedTest
    @ValueSource(strings = {XHTML, "text/html"})
    void aReferenceToACarriageReturnInATextIsOtherText(String mediaType) {
        assertThat(ReaderText.of(titled("<p>one&#13;\ntwo</p>"), mediaType).exact()).isFalse();
        assertThat(ReaderText.of(titled("<p>one&#xD;two</p>"), mediaType).exact()).isFalse();
        // CFIs count from the last element on, whatever else is in between.
        assertThat(ReaderText.of(titled("<p>&#13;\n<!-- page 5 -->two</p>"), mediaType).exact()).isFalse();
        assertThat(ReaderText.of(titled("<p>one<!-- a -->&#13;\n<!-- b --></p>"), mediaType).exact()).isFalse();
        assertThat(ReaderText.of(titled("<p>one</p>&#13;<!-- a -->\n<p>two</p>"), mediaType).exact()).isTrue();
        assertThat(ReaderText.of(titled("<p>one</p>&#13;\n<p>two\r\nthree</p>"), mediaType).exact()).isTrue();
    }

    /** It is a blank to a browser, but opens the body or closes the columns in the tree made here. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "false | <html>&#13;<head><title>t</title></head><body><p>two</p></body></html>",
            "false | <html><head>&#xD;<title>t</title></head><body><p>two</p></body></html>",
            "false | <html><head><title>t</title>&#13;<META name=\"a\"/></head><body><p>two</p></body></html>",
            "false | <html><head></head><body><table><colgroup>&#13;<col/></colgroup><tr><td>two</td></tr></table></body></html>",
            "false | <html><head></head><body><table><colgroup><col/>&#13;<col/></colgroup><tr><td>two</td></tr></table></body></html>",
            "true  | <html><head><title>t</title></head>&#13;<body>&#13;<p>two</p>&#13;</body>&#13;</html>",
            "true  | <html><head></head><body><table>&#13;<colgroup><col/></colgroup>&#13;<tr>&#13;<td>two</td></tr></table></body></html>",
            "true  | <html><p>one</p>&#13;<p>two</p></html>"})
    void aReferenceToACarriageReturnThatMovesElementsIsNotExactInHtml(boolean exact, String html) {
        assertThat(ReaderText.of(html, "text/html").exact()).isEqualTo(exact);
        ReaderText xml = ReaderText.of(html.replace("<html>", "<html xmlns=\"http://www.w3.org/1999/xhtml\">").replace("META", "meta"), XHTML);
        assertThat(xml.xml()).isTrue();
        assertThat(xml.exact()).isTrue();
    }

    /** A browser and jsoup each move what is deeper than some 500 elements in HTML, but not from the same one on. */
    @Test
    void aVeryDeepTreeIsNotExactInHtml() {
        assertThat(ReaderText.of(titled("<div>".repeat(400) + "x" + "</div>".repeat(400)), "text/html").exact()).isTrue();
        String deep = titled("<div>".repeat(510) + "<p>x</p>" + "</div>".repeat(510));
        assertThat(ReaderText.of(deep, "text/html").exact()).isFalse();
        assertThat(ReaderText.of(deep, XHTML).exact()).isTrue();
    }

    /** What isn't closed goes on in the next paragraph: all of it in a browser, the last 12 elements in jsoup. */
    @Test
    void manyOpenFormattingElementsAreNotExactInHtml() {
        String open = "<b><i><u><s><tt><big><small><em><strong><code><strike>"; // 11
        assertThat(ReaderText.of(titled("<p>" + open + "one</p><p>two</p>"), "text/html").exact()).isTrue();
        assertThat(ReaderText.of(titled("<p>" + open + "<font size=\"4\"><font color=\"red\">one</p><p>two</p>"), "text/html").exact()).isFalse();
        String few = "<p><font size=\"4\"><b><i>".repeat(3) + "<p><font size=\"5\"><big>".repeat(3);
        assertThat(ReaderText.of(titled(few + "one<p>two</p>"), "text/html").exact()).isFalse();
    }

    /** With an old document type, a table stays in its paragraph in a browser. jsoup knows that only of a missing one. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "false | <!DOCTYPE HTML PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\">",
            "false | <!DOCTYPE html public \"-//w3c//dtd html 3.2//en\">",
            "false | <!DOCTYPE HTML PUBLIC \"-//W3C//DTD HTML 4.01 Transitional//EN\">",
            "true  | <!DOCTYPE HTML PUBLIC \"-//W3C//DTD HTML 4.01 Transitional//EN\" \"http://www.w3.org/TR/html4/loose.dtd\">",
            "true  | <!DOCTYPE HTML PUBLIC \"-//W3C//DTD HTML 4.01//EN\">",
            "true  | <!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.0 Transitional//EN\" \"http://www.w3.org/TR/xhtml1/DTD/xhtml1-transitional.dtd\">",
            "true  | <!DOCTYPE html PUBLIC \"+//ISBN 0-9673008-1-9//DTD OEB 1.2 Document//EN\" \"http://openebook.org/dtds/oeb-1.2/oebdoc12.dtd\">",
            "true  | <!DOCTYPE html>",
            "true  | "})
    void aTableAfterAnOldDocumentTypeIsNotExactInHtml(boolean exact, String type) {
        String start = (type == null ? "" : type) + "<html><head></head><body><p>one";
        assertThat(ReaderText.of(start + "<table><tr><td>cell</td></tr></table>two</p></body></html>", "text/html").exact()).isEqualTo(exact);
        assertThat(ReaderText.of(start + "</p></body></html>", "text/html").exact()).isTrue();
    }

    @Test
    void aByteOrderMarkDoesNotMakeAFileHtml() {
        assertThat(ReaderText.isXml("\uFEFF" + titled("<p>one</p>"))).isTrue();
        assertThat(ReaderText.of("\uFEFF" + titled("<p>one</p>"), XHTML).xml()).isTrue();
    }
}
