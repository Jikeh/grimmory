package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.Map;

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
        assertThat(WellFormedXhtml.isWellFormed(html)).isTrue();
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
        assertThat(WellFormedXhtml.isWellFormed(html)).isFalse();
    }
}
