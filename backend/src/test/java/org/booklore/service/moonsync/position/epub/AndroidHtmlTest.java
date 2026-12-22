package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link AndroidHtml}: expectations read off {@code android.text.HtmlToSpannedConverter} (AOSP, Android 10 and 15). */
class AndroidHtmlTest {

    @ParameterizedTest
    @CsvSource(textBlock = """
            <p>one</p><p>two</p>,                  one||two||
            <div><p>one</p></div>two,              one||two
            one<h2>two</h2>,                       one||two||
            <ul><li>one</li><li>two</li></ul>,     one||two||
            <p>one<br/>two<br/></p>three,          one|two||three
            <p></p>one,                            one
            '<p> one  two </p>',                   'one two ||'
            one<img src="x.png"/> two,             'one\uFFFC two'
            <table><tr><td>one</td><td>two</td></tr></table>, onetwo
            a &amp; b&nbsp;,                       'a & b\u00A0'
            """)
    void blocksAreSetApartAndBlanksCollapsed(String html, String text) {
        assertThat(AndroidHtml.text(html)).isEqualTo(text.replace('|', '\n'));
    }
}
