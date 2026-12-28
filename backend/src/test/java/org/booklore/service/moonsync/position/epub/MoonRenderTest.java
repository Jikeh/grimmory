package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonRender.Rules;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link MoonRender}: readsync's bridge tests ({@code cfi_bridge/test/moon_render.test.js}) under readsync's rules,
 * with their inputs and expectations, then Moon+'s own rules (decompiled 10.8 {@code HtmlToSpannedConverter}).
 */
class MoonRenderTest {

    private static final String NBSP = "\u00A0";
    private static final MoonRenderMode TRIM = new MoonRenderMode(true, false);
    private static final MoonRenderMode NO_TRIM = new MoonRenderMode(false, false);

    private static MoonRendered readsync(String html, MoonRenderMode mode) {
        return MoonRender.renderAsReadsync(html, null, mode);
    }

    private static MoonRendered moon(String html) {
        return MoonRender.render(html, null, TRIM, Rules.MOON, MoonRender.Resources.NONE);
    }

    private static MoonRendered moon(String html, MoonRenderMode mode) {
        return MoonRender.render(html, null, mode, Rules.MOON, MoonRender.Resources.NONE);
    }

    /** With images narrow enough for the line on every screen, as far as their styles don't say otherwise. */
    private static MoonRendered moonWithSmallImages(String html) {
        return MoonRender.render(html, null, TRIM, Rules.MOON, new MoonRender.Resources() {
            @Override
            public MoonCssStyle style(String tag, Element element, List<String> openTags, List<String> openClasses) {
                return MoonRender.Resources.NONE.style(tag, element, openTags, openClasses);
            }

            @Override
            public MoonRender.ImageLine imageLine(MoonRender.Image image) {
                return MoonChapterResources.imageLine(image, () -> Optional.of(new MoonChapterResources.ImageSize(20, 20)));
            }
        });
    }

    /** moon_render.test.js, one test per JavaScript test. */
    @Nested
    class Readsync {

        private static final String WORKED_EXAMPLE = "<p></p><p>Heading</p><p></p><p>Body <i>text</i><br>next&nbsp;line</p>";

        @Test
        void workedExampleMatchesTheDecompiledTrace() {
            MoonRendered rendered = MoonRender.renderAsReadsync(WORKED_EXAMPLE, "[1/3]", TRIM);
            assertThat(rendered.text()).isEqualTo("Heading\nBody text\nnext" + NBSP + "line\n[1/3]");
        }

        @Test
        void leadingAndMiddleBlankParagraphsAddNothing() {
            MoonRendered rendered = MoonRender.renderAsReadsync(WORKED_EXAMPLE, "[1/3]", TRIM);
            assertThat(rendered.text()).startsWith("Heading").doesNotContain("\n\n");
        }

        @Test
        void italicOnlyWraps() {
            assertThat(readsync("<p><i>text</i></p>", TRIM).text()).isEqualTo("text\n");
        }

        @Test
        void noBreakSpaceStaysANoBreakSpace() {
            MoonRendered rendered = readsync("<p>next&nbsp;line</p>", TRIM);
            assertThat(rendered.text()).isEqualTo("next" + NBSP + "line\n").doesNotContain(" ");
        }

        @Test
        void finalChunkGetsNoMarker() {
            assertThat(readsync("<p>Body text</p>", TRIM).text()).isEqualTo("Body text\n");
        }

        @Test
        void markerBreakCollapsesIntoAPrecedingNewline() {
            assertThat(MoonRender.renderAsReadsync("<p>Body text</p>", "[2/5]", TRIM).text())
                    .isEqualTo("Body text\n[2/5]");
        }

        @Test
        void softHyphenIsRemoved() {
            assertThat(readsync("<p>hyphen\u00ADated</p>", TRIM).text()).isEqualTo("hyphenated\n");
        }

        @Test
        void softHyphenStillAdvancesThePlainOffset() {
            MoonRendered rendered = readsync("<p>ab\u00ADcd</p>", TRIM);
            assertThat(rendered.text()).isEqualTo("abcd\n");
            assertThat(rendered.sourceLength()).isEqualTo(5);
            assertThat(rendered.toMoon(2)).isEqualTo(2);
            assertThat(rendered.toMoon(3)).isEqualTo(2);
            assertThat(rendered.toMoon(5)).isEqualTo(4);
        }

        @Test
        void whitespaceRunsCollapseToOneSpace() {
            assertThat(readsync("<p>a   b\t\tc\n\nd</p>", TRIM).text()).isEqualTo("a b c d\n");
        }

        @Test
        void collapsingLooksAcrossElements() {
            assertThat(readsync("<p>a <i> </i>b</p>", TRIM).text()).isEqualTo("a b\n");
        }

        @Test
        void trimmingDropsAnInterTagNewline() {
            assertThat(readsync("<p>a</p>\n<p>b</p>", TRIM).text()).isEqualTo("a\nb\n");
        }

        @Test
        void withoutTrimmingEveryBreakIsKept() {
            assertThat(readsync("<p>a</p>\n<p>b</p>", NO_TRIM).text()).isEqualTo("a\n\nb\n\n");
        }

        @Test
        void consecutiveParagraphsAreOneNewlineApart() {
            assertThat(readsync("<p>First</p><p>Second</p><p>Third</p>", TRIM).text())
                    .isEqualTo("First\nSecond\nThird\n");
        }

        @Test
        void leadingEmptyParagraphAddsNothing() {
            assertThat(readsync("<p></p><p>First</p>", TRIM).text()).isEqualTo("First\n");
        }

        @Test
        void withoutTrimmingParagraphsAreABlankLineApart() {
            assertThat(readsync("<p>First</p><p>Second</p>", NO_TRIM).text()).isEqualTo("First\n\nSecond\n\n");
        }

        @Test
        void brIsOneNewline() {
            assertThat(readsync("<p>a<br>b</p>", TRIM).text()).isEqualTo("a\nb\n");
        }

        @Test
        void consecutiveBrsCollapseWithTrimming() {
            assertThat(readsync("<p>a<br><br>b</p>", TRIM).text()).isEqualTo("a\nb\n");
        }

        @Test
        void consecutiveBrsStayTwoWithoutTrimming() {
            assertThat(readsync("<p>a<br><br>b</p>", NO_TRIM).text()).isEqualTo("a\n\nb\n\n");
        }

        @Test
        void scriptAndStyleAreSkipped() {
            assertThat(readsync("<p>a</p><script>ignored()</script><p>b</p>", TRIM).text()).isEqualTo("a\nb\n");
        }

        @Test
        void tableIsTheIdentityOnPlainCharacters() {
            MoonRendered rendered = readsync("<p>Hello world.</p>", TRIM);
            assertThat(rendered.text()).isEqualTo("Hello world.\n");
            for (int i = 0; i <= rendered.sourceLength(); i++) {
                assertThat(rendered.toMoon(i)).isEqualTo(i);
            }
        }

        @Test
        void offsetsInACollapsedRunMapAfterTheSurvivingSpace() {
            MoonRendered rendered = readsync("<p>a   b</p>", TRIM);
            assertThat(rendered.text()).isEqualTo("a b\n");
            assertThat(rendered.toMoon(1)).isEqualTo(1);
            assertThat(rendered.toMoon(2)).isEqualTo(2);
            assertThat(rendered.toMoon(3)).isEqualTo(2);
            assertThat(rendered.toMoon(4)).isEqualTo(2);
            assertThat(rendered.toMoon(5)).isEqualTo(3);
        }

        @Test
        void offsetPastThePlainTextClampsToItsEnd() {
            MoonRendered rendered = readsync("<p>abc</p>", TRIM);
            assertThat(rendered.text()).isEqualTo("abc\n");
            assertThat(rendered.toMoon(999)).isEqualTo(3);
        }

        @Test
        void negativeOffsetThrows() {
            MoonRendered rendered = readsync("<p>abc</p>", TRIM);
            assertThatThrownBy(() -> rendered.toMoon(-1)).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void reverseMapRoundTripsOnPlainCharacters() {
            MoonRendered rendered = readsync("<p>Hello world.</p>", TRIM);
            for (int i = 0; i <= rendered.sourceLength(); i++) {
                assertThat(rendered.toSource(rendered.toMoon(i))).isEqualTo(i);
            }
        }

        @Test
        void reverseMapTakesTheLowestPlainOffsetOfACollapsedRun() {
            MoonRendered rendered = readsync("<p>a   b</p>", TRIM);
            assertThat(rendered.toSource(0)).isEqualTo(0);
            assertThat(rendered.toSource(1)).isEqualTo(1);
            assertThat(rendered.toSource(2)).isEqualTo(2);
            assertThat(rendered.toSource(3)).isEqualTo(5);
        }

        @Test
        void reverseMapPastTheTextClampsToThePlainLength() {
            MoonRendered rendered = readsync("<p>abc</p>", TRIM);
            assertThat(rendered.toSource(999)).isEqualTo(rendered.sourceLength());
        }

        @Test
        void reverseMapNegativeOffsetThrows() {
            MoonRendered rendered = readsync("<p>abc</p>", TRIM);
            assertThatThrownBy(() -> rendered.toSource(-1)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    /** Moon+'s rules ({@code HtmlToSpannedConverter}), each pinned on the smallest markup that shows it. */
    @Nested
    class Moon {

        @Test
        void workedExampleIsTheSame() {
            String html = "<p></p><p>Heading</p><p></p><p>Body <i>text</i><br>next&nbsp;line</p>";
            assertThat(MoonRender.render(html, "[1/3]", TRIM, Rules.MOON, MoonRender.Resources.NONE).text())
                    .isEqualTo("Heading\nBody text\nnext" + NBSP + "line\n[1/3]");
        }

        @Test
        void markerTextIsNotPlainText() {
            MoonRendered rendered = MoonRender.render("<p>abc</p>", "[1/2]", TRIM, Rules.MOON, MoonRender.Resources.NONE);
            assertThat(rendered.text()).isEqualTo("abc\n[1/2]");
            assertThat(rendered.sourceLength()).isEqualTo(3);
            assertThat(rendered.exactLength()).isEqualTo(rendered.text().length());
        }

        @Test
        void divsBreakLinesOnce() {
            assertThat(moon("<div>a</div><div>b</div>", NO_TRIM).text()).isEqualTo("a\nb");
            assertThat(moon("<div>a<div>b</div>c</div>").text()).isEqualTo("a\nb\nc");
        }

        @Test
        void aHeadingIsFollowedByABlankLineWithTrimming() {
            assertThat(moon("<h2>Chapter 2</h2><p>Text</p>").text()).isEqualTo("Chapter 2\n\nText");
            assertThat(moon("<p>Before</p><h2>Title</h2><p>After</p>").text()).isEqualTo("Before\n\nTitle\n\nAfter");
        }

        @Test
        void aTableCellEndsWithAnIdeographicSpace() {
            assertThat(moon("<table><tr><td>a</td><td>b</td></tr></table><p>c</p>").text())
                    .isEqualTo("a\u3000 b\u3000 \nc");
        }

        @Test
        void aTwoColumnTableWithSeveralRowsIsPaddedSoTheTextIsExactOnlyUpToIt() {
            String table = "<table><tr><td>one</td><td>x</td></tr><tr><td>three</td><td>y</td></tr></table>";
            MoonRendered rendered = moon("<p>before</p>" + table);
            assertThat(rendered.exactLength()).isEqualTo("before\n".length());
            assertThat(rendered.inexactReason()).hasValueSatisfying(reason -> assertThat(reason).contains("table"));
        }

        @Test
        void aOneRowTableIsNotPadded() {
            assertThat(moon("<table><tr><td>a</td><td>b</td></tr></table>").inexactReason()).isEmpty();
        }

        @Test
        void listItemsAreLinesAndWhitespaceInsideAListIsIgnored() {
            // handleBrSingle breaks a line even at the very start of the text.
            assertThat(moon("<ul>\n  <li>a</li>\n  <li>b</li>\n</ul><p>c</p>").text()).isEqualTo("\na\nb\nc");
            assertThat(moon("<p>x</p><ul>\n  <li>a</li>\n  <li>b</li>\n</ul>").text()).isEqualTo("x\na\nb");
        }

        @Test
        void aChunkStartingInsideATableGetsTheTableTagSoupImplies() {
            assertThat(moon("<p>x</p><tr><td>a</td><td>b</td></tr></table><p>y</p>").text())
                    .isEqualTo("x\na\u3000 b\u3000 \ny");
        }

        @Test
        void aRuleIsThreeBoxCharactersOnItsOwnLine() {
            assertThat(moon("<p>a</p><hr/><p>b</p>").text()).isEqualTo("a\n\u2500\u2500\u2500\nb");
        }

        @Test
        void anImageIsOneObjectReplacementCharacter() {
            MoonRendered rendered = moon("<p>a<img src=\"x.png\"/>b</p>");
            assertThat(rendered.text()).isEqualTo("a\uFFFCb");
            assertThat(rendered.toMoon(1)).isEqualTo(2); // 'b', after the image
            assertThat(rendered.toSource(1)).isEqualTo(1); // the image: the next plain character
            assertThat(rendered.toSource(2)).isEqualTo(1);
        }

        @Test
        void anImageWithoutASourceIsNothing() {
            assertThat(moon("<p>a<img alt=\"x\"/>b</p>").text()).isEqualTo("ab");
        }

        @Test
        void blankTextShorterThanFiveCharactersAfterALineBreakIsDropped() {
            MoonRendered rendered = moon("<p>a</p><p>&nbsp;</p><p>b</p>");
            assertThat(rendered.text()).isEqualTo("a\nb");
            assertThat(moon("<p>a</p><p>" + NBSP.repeat(5) + "</p><p>b</p>").text())
                    .isEqualTo("a\n" + NBSP.repeat(5) + "\nb");
            assertThat(moon("<p>a</p><p>&nbsp;</p><p>b</p>", NO_TRIM).text()).isEqualTo("a\n\n" + NBSP + "\n\nb");
        }

        @Test
        void styleRpAndFootnoteAsidesAreDropped() {
            assertThat(moon("<p>a</p><style>p{}</style><p>b</p>").text()).isEqualTo("a\nb");
            assertThat(moon("<p>a<rp>(</rp>b</p>").text()).isEqualTo("ab");
            assertThat(moon("<p>a</p><aside epub:type=\"footnote\">note</aside><p>b</p>").text()).isEqualTo("a\nb");
            assertThat(moon("<p>a</p><aside>side</aside><p>b</p>").text()).isEqualTo("a\nside\nb");
        }

        @Test
        void aScriptsTextIsShownButIsNoPlainText() {
            MoonRendered rendered = moon("<p>a</p><script>x()</script><p>b</p>");
            assertThat(rendered.text()).isEqualTo("a\nx()\nb");
            assertThat(rendered.sourceLength()).isEqualTo(2);
        }

        @Test
        void trailingBlanksAreTrimmed() {
            assertThat(moon("<p>a</p><p>b&nbsp;</p>").text()).isEqualTo("a\nb");
        }

        @Test
        void inlineDisplayNoneDropsTheText() {
            assertThat(moon("<p>a<span style=\"display:none\">hidden</span>b</p>").text()).isEqualTo("ab");
            assertThat(moon("<p>a</p><div style=\"visibility: hidden\">hidden</div><p>b</p>").text())
                    .isEqualTo("a\nb");
        }

        @Test
        void aBlockSpanIsALineAndAnInlineDivIsNot() {
            assertThat(moon("<p>a<span style=\"display:block\">b</span>c</p>").text()).isEqualTo("a\nb\nc");
            assertThat(moon("<p>a</p><div style=\"display:inline\">b</div>c").text()).isEqualTo("a\nbc");
        }

        @Test
        void centredTextEndsItsLine() {
            assertThat(moon("<center>a</center>b").text()).isEqualTo("a\nb");
            assertThat(moon("<center><p>a</p></center><p>b</p>").text()).isEqualTo("a\nb");
            assertThat(moon("x<center> </center>b").text()).isEqualTo("x b");
            assertThat(moon("x<center><img src=\"i.png\"></center>b").text()).isEqualTo("x\uFFFCb");
            assertThat(moon("<center>a<br></center>b").text()).isEqualTo("a\nb");
        }

        @Test
        void aParagraphsMarginsChangeNothingWithTrimmingAndAreUncertainWithout() {
            String html = "<p style=\"margin: 1em\">First</p><p style=\"margin: 1em\">Second</p>";
            MoonRendered trimmed = moon(html, TRIM);
            assertThat(trimmed.text()).isEqualTo("First\nSecond");
            assertThat(trimmed.exactLength()).isEqualTo(trimmed.text().length());
            MoonRendered untrimmed = moon(html, NO_TRIM);
            assertThat(untrimmed.text()).isEqualTo("First\n\nSecond");
            assertThat(untrimmed.exactLength()).isEqualTo("First\n".length());
        }

        @Test
        void anAlignedSectionEndsItsLineButNotInATableAndAnAlignedSpanDoesNot() {
            assertThat(moon("<p>x</p><section align=\"center\">a</section>b").text()).isEqualTo("x\na\nb");
            assertThat(moon("<p>x</p><section style=\"text-align: right\">a</section>b").text()).isEqualTo("x\na\nb");
            assertThat(moon("<p>x</p><section>a</section>b").text()).isEqualTo("x\nab");
            // TagSoup never closes an element it doesn't know that opens the chunk.
            assertThat(moon("<section align=\"center\">a</section>b").text()).isEqualTo("ab");
            assertThat(moon("<p>x</p><span align=\"right\">a</span>b").text()).isEqualTo("x\nab");
            assertThat(moon("<table><tr><td><section align=\"center\">a</section>b</td></tr></table>").text())
                    .isEqualTo("ab");
        }

        @Test
        void aHiddenListIsSkipped() {
            assertThat(moon("<p>a</p><ul hidden=\"hidden\"><li>x</li></ul><p>b</p>").text()).isEqualTo("a\nb");
        }

        @Test
        void preKeepsSpacesAndNewlines() {
            assertThat(moon("<pre>a  b\nc</pre>", NO_TRIM).text()).isEqualTo("a  b\nc");
        }

        @Test
        void aParagraphInsideACellAddsNoBreak() {
            assertThat(moon("<p>x</p><table><tr><td><p>a</p></td></tr></table><p>y</p>").text())
                    .isEqualTo("x\na\u3000 \ny");
        }

        @Test
        void rubyMakesTheWholeChunkInexact() {
            MoonRendered rendered = moon("<p>a<ruby>b<rt>c</rt></ruby></p>");
            assertThat(rendered.exactLength()).isZero();
        }

        @Test
        void anEpubPageBreakMakesTheTextInexactFromThere() {
            MoonRendered rendered = moon("<p>abc</p><span epub:type=\"pagebreak\" id=\"page12\"></span><p>d</p>");
            assertThat(rendered.exactLength()).isEqualTo("abc\n".length());
        }

        /** On the phone (Moon+ 11.0, "EPUB page numbers" on), text after 17 marks like the second was 188 characters further on than without. */
        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
                "<p>abc</p><span epub:type='pagebreak' id='page12'></span><p>d</p> | abc//Page 12 /d",
                "<p>abc</p><div><a id='page106'></a></div><p>d</p>                | abc//Page 106 /d",
                "<p>abc <a id='page_7'></a>def</p>                                | abc //Page 7 /def",
                "<a id='page1'></a><p>abc</p>                                     | Page 1 /abc",
                "<p>abc</p><a id='pagexii'></a><p>d</p>                           | abc//pagexii /d",
                "<p>abc</p><a id='page-12'></a><p>d</p>                           | abc//page-12 /d",
                "<p>abc</p><a id='page0'></a><p>d</p>                             | abc//page0 /d",
                "<p>abc</p><a id='page99999999999'></a><p>d</p>                   | abc//page99999999999 /d",
                "<p>abc</p><a id='page1' href='#x'></a><p>d</p>                   | abc/d",
                "<p>abc</p><a id='page1'>1</a><p>d</p>                            | abc/1/d",
                "<p>abc</p><a id='p1'></a><p>d</p>                                | abc/d"})
        void aPageBreakShowsItsPrintPageNumber(String html, String shown) {
            assertThat(moon(html).text()).isEqualTo(shown.replace('/', '\n'));
        }

        @Test
        void aPrintPageNumberIsNotPlainText() {
            MoonRendered rendered = moon("<p>abc</p><div><a id=\"page106\"></a></div><p>def</p>");
            assertThat(rendered.toMoon(3)).isEqualTo(rendered.text().indexOf("def"));
            assertThat(rendered.toSource(rendered.text().indexOf("def") + 1)).isEqualTo(4);
            assertThat(rendered.toSource(rendered.text().indexOf("106"))).isEqualTo(3);
            assertThat(rendered.isFromSource(rendered.text().indexOf("106"))).isFalse();
        }

        @Test
        void softHyphensAndNewlinesAtTagsAreCleanedAway() {
            MoonRendered rendered = moon("<p>\nab\u00ADc\n</p>\n<p>d</p>");
            assertThat(rendered.text()).isEqualTo("abc\nd");
            assertThat(rendered.sourceLength()).isEqualTo("\nab\u00ADc\n\nd".length());
        }

        @Test
        void everyCharacterReferenceStartsAPieceOfItsOwn() {
            // TagSoup reports five pieces of one blank each: each is shorter than five characters.
            assertThat(moon("<p>a</p><p>" + "&nbsp;".repeat(5) + "</p><p>b</p>").text()).isEqualTo("a\nb");
            MoonRendered rendered = moon("<p>a</p><p>&nbsp;&nbsp;&nbsp;Text</p><p>b</p>");
            assertThat(rendered.text()).isEqualTo("a\n" + NBSP + "Text\nb");
            assertThat(rendered.toSource(2)).isEqualTo(3); // the third of the blanks
            assertThat(rendered.toMoon(4)).isEqualTo(3);
            assertThat(rendered.exactLength()).isEqualTo(rendered.text().length());
        }

        @Test
        void referencedControlCharactersAreDroppedButArePlainText() {
            MoonRendered rendered = moon("<p>a</p>&#13;\n<p>b</p>");
            assertThat(rendered.text()).isEqualTo("a\nb");
            assertThat(rendered.sourceLength()).isEqualTo("a\r\nb".length());
            assertThat(rendered.toMoon(3)).isEqualTo(2);
            assertThat(moon("<p>a&#13;\nb&#10;c</p>").text()).isEqualTo("a bc");
        }

        @Test
        void referencesKeepTheirPlainOffsets() {
            MoonRendered rendered = moon("<p>a &amp; b &lt;c&gt; &#x1F600;d &unknown; e</p>");
            assertThat(rendered.text()).isEqualTo("a & b <c> \uD83D\uDE00d &unknown; e");
            assertThat(rendered.exactLength()).isEqualTo(rendered.text().length());
            for (int i = 0; i < rendered.text().length(); i++) {
                assertThat(rendered.toSource(i)).isEqualTo(i);
                assertThat(rendered.toMoon(i)).isEqualTo(i);
            }
        }

        @Test
        void aReferenceOnlyAnHtmlParserKnowsMakesTheTextInexactFromThere() {
            MoonRendered rendered = moon("<p>ab&NotEqualTilde;c</p>");
            assertThat(rendered.exactLength()).isEqualTo(2);
            assertThat(rendered.text()).isEqualTo("ab&NotEqualTilde;c");
        }

        @Test
        void aSelfClosedElementEndsAtOnce() {
            MoonRendered anchor = moon("<p>a</p><p><a id=\"page12\"/>Text</p>");
            assertThat(anchor.text()).isEqualTo("a\n\nPage 12 \nText");
            assertThat(anchor.exactLength()).isEqualTo(2);
            assertThat(moon("<p>a</p><p><a id=\"page12\">x</a>Text</p>").inexactReason()).isEmpty();
            assertThat(moon("<h2/>a").text()).isEqualTo("\na");
        }

        @Test
        void tagSoupsNestingDecidesWhereAHeadingEnds() {
            assertThat(moon("<p>x</p><h6><blockquote>a</blockquote></h6><p>b</p>").text()).isEqualTo("x\n\n\na\nb");
            assertThat(moon("<p>a<ol><li>i</li></ol>text</p>\n\n  <p>b</p>").text()).isEqualTo("a\ni\ntext \nb");
        }

        @Test
        void aPreKeepsItsFirstNewlineWhichIsNoPlainText() {
            MoonRendered rendered = moon("<pre>\n a</pre>", NO_TRIM);
            assertThat(rendered.text()).isEqualTo("\n a");
            assertThat(rendered.sourceLength()).isEqualTo(2);
            assertThat(rendered.toMoon(1)).isEqualTo(2);
        }

        @Test
        void cleaningOnlyKnowsNewlinesAndCarriageReturnsBeforeThem() {
            assertThat(moon("<p>x<b>\r\n\r\ny</b></p>").text()).isEqualTo("xy");
            MoonRendered rendered = moon("<p>x<b>\r\r\ny</b></p>");
            assertThat(rendered.text()).isEqualTo("x y");
            assertThat(rendered.sourceLength()).isEqualTo("x\n\ny".length());
            assertThat(rendered.toMoon(3)).isEqualTo(2);
        }

        @Test
        void audioAndVideoHaveALineOfTheirOwn() {
            assertThat(moon("<p>x<audio src=\"s.mp3\"></audio>y</p>").text()).isEqualTo("x\n\uFFFC\ny");
            assertThat(moon("<p>x<video><source src=\"s.mp4\"/>no player</video>y</p>").text())
                    .isEqualTo("x\n\uFFFC\ny");
            assertThat(moon("<p>x<audio></audio>y</p>").text()).isEqualTo("xy");
        }

        @Test
        void aHiddenPlayerIsNothingAndAFloatedOneIsUncertain() {
            assertThat(moon("<p>x<audio src=\"s.mp3\" style=\"display:none\"></audio>y</p>").text()).isEqualTo("xy");
            MoonRendered floated = moon("<p>a</p><p>x<video src=\"s.mp4\" style=\"float:left\"></video>y</p>");
            assertThat(floated.inexactReason()).hasValueSatisfying(reason -> assertThat(reason).contains("floated"));
            assertThat(floated.exactLength()).isBetween("a\n".length(), "a\nx".length());
        }

        @Test
        void referencesMoonsTagSoupDoesNotKnowStayAsWritten() {
            MoonRendered rendered = moon("<p>ab&COPY;c &copy; &phi;</p>");
            assertThat(rendered.text()).startsWith("ab&COPY;c \u00A9 ");
            assertThat(rendered.exactLength()).isEqualTo(2);
            assertThat(moon("<p>a &copy; &phi; b</p>").inexactReason()).isEmpty();
        }

        @Test
        void textAfterTheBodysEndIsUncertainAndWhatIsBeforeItIsNot() {
            for (String html : List.of("<p>a&amp;b</p></html>\n", "<p>a&amp;b</p></body><p>c</p>",
                    "<p>a&amp;b</p></body>c", "<p>a&amp;b</p></body><table>&#13;x&amp;<tr><td>y</td></tr></table>")) {
                MoonRendered rendered = moon(html);
                assertThat(rendered.text()).as(html).startsWith("a&b");
                assertThat(rendered.exactLength()).as(html).isGreaterThanOrEqualTo("a&b".length());
                assertThat(rendered.toSource(2)).as(html).isEqualTo(2);
            }
            assertThat(moon("<p>a</p></body>c").inexactReason()).isPresent();
            assertThat(moon("w</html> y</html>").exactLength()).isEqualTo(1);
        }

        @Test
        void anElementAfterTheBodysEndIsReadAsAnyOther() {
            MoonRendered rendered = moon("<p>a</p></body></html><p>c<b>d</b></p>");
            assertThat(rendered.text()).isEqualTo(moon("<p>a</p><p>c<b>d</b></p>").text());
            assertThat(rendered.inexactReason()).isEmpty();
            assertThat(rendered.toSource(rendered.text().indexOf("d"))).isEqualTo("ac".length());
        }

        @Test
        void aLessThanSignThatMayBeATagToMoonIsUncertain() {
            assertThat(moon("<p>a < b &amp; c</p>").inexactReason()).isEmpty();
            for (String html : List.of("<p>a &amp; <& b</p><p>next</p>", "<p>a &amp; <3 b</p>", "<p>a &amp; 1<2&#10;<dl>n</dl></p>")) {
                assertThat(moon(html).exactLength()).as(html).isEqualTo("a ".length());
            }
        }

        @Test
        void aStyleOpenAtTheEndTakesTheLabelInAsMoonDoes() {
            MoonRendered rendered = MoonRender.render("<p>a</p><style/>", "[1/2]", TRIM, Rules.MOON, MoonRender.Resources.NONE);
            // Its markup is the style's text by then, up to the label's own end tags.
            assertThat(rendered.text()).isEqualTo("a\n<br/><span align=\"right\"><font color=#6060EE>[1/2]");
        }

        @Test
        void anImageWithADuokanClassAndAnAltMayTakeTheLinesHeight() {
            assertThat(moonWithSmallImages("<p>a<img class=\"duokan-image\" alt=\"\" src=\"i.png\"/>b</p>").inexactReason()).isPresent();
            assertThat(moonWithSmallImages("<p>a<img class=\"duokan-image\" src=\"i.png\"/>b</p>").inexactReason()).isEmpty();
        }

        @Test
        void aFloatOrDropCapNextToUncertainTextIsUncertain() {
            String page = "<a id=\"page5\"></a>";
            assertThat(moon("<aside style=\"float:right\">&nbsp;B" + page + "</aside>").exactLength()).isEqualTo(0);
            assertThat(moon("<h2 style=\"float:left\">n</h2>n<li>" + page + "</li><h2 style=\"float:left\"></h2>").exactLength())
                    .isEqualTo(0);
        }

        @Test
        void aFloatStraightAfterAnImageOfUnknownWidthIsUncertain() {
            String html = "<li><img src=\"i.png\" style=\"height:30px\"/><h2 style=\"float:left\">a</h2></li>";
            assertThat(moon(html, NO_TRIM).exactLength()).isEqualTo(moon(html, NO_TRIM).text().indexOf('\uFFFC'));
        }

        @Test
        void aNewlineBeforeTheLabelIsCleanedAway() {
            assertThat(MoonRender.render("x\n\u00a0 ", "[1/2]", TRIM, Rules.MOON, MoonRender.Resources.NONE).text())
                    .isEqualTo("x\n[1/2]");
        }

        @Test
        void aParagraphAfterAnImageInAListIsUncertainWithoutTrimming() {
            String html = "<ul><li><img src=\"i.png\" style=\"height:30px\"/><p>r</p></li></ul>";
            assertThat(moon(html, NO_TRIM).exactLength()).isLessThanOrEqualTo(moon(html, NO_TRIM).text().indexOf('\uFFFC') + 1);
        }

        @Test
        void aBorderFromSeveralPropertiesMakesParagraphsUncertainWithoutTrimming() {
            for (String css : List.of("border-style:solid;border-width:1px", "border-top-style:solid", "background-image:none")) {
                String html = "<p style=\"" + css + "\">one</p><p>two</p>";
                assertThat(moon(html, NO_TRIM).exactLength()).as(css).isEqualTo("one\n".length());
                assertThat(moon(html, TRIM).inexactReason()).as(css).isEmpty();
            }
        }

        @Test
        void onlyMoonKnowsTheEntityRace() {
            assertThat(moon("<p>a&race b</p>").text()).isEqualTo("a\u29DA b");
            assertThat(moon("<p>a&race b</p>").exactLength()).isLessThanOrEqualTo(1);
        }

        @Test
        void aByteOrderMarkThatOpensTheChunkIsPlainTextOnly() {
            MoonRendered rendered = moon("\uFEFFab");
            assertThat(rendered.text()).isEqualTo("ab");
            assertThat(rendered.toMoon(1)).isEqualTo(0);
            assertThat(rendered.toMoon(2)).isEqualTo(1);
            assertThat(moon("<p>\uFEFFab</p>").text()).isEqualTo("\uFEFFab");
        }

        @Test
        void aScriptOrStyleThatEndsElsewhereForAnHtmlParserEndsWhatIsCertain() {
            assertThat(moon("<p>a</p><STYLE>b</STYLE><p>d</p><script src=\"s.js\"/></script><p>e</p>").inexactReason()).isEmpty();
            assertThat(moon("<script><style></script>a").text()).isEqualTo("<style>a");
            for (String html : List.of("<p>a</p><textarea>b<style>c</style></textarea><p>d</p>",
                    "<p>a</p><iframe><script>b</script></iframe><p>d</p>",
                    "<p>a</p><math><style>b</style></math><p>d</p>",
                    "<p>a</p><svg><script>b</script></svg><p>d</p>", "<p>a</p><svg><style/>b</svg><p>d</p>")) {
                MoonRendered rendered = moon(html);
                assertThat(rendered.text()).as(html).doesNotContain("moon-piece");
                assertThat(rendered.inexactReason()).as(html).isPresent();
                assertThat(rendered.exactLength()).as(html).isBetween(1, "a\nb".length());
            }
            assertThat(moon("a<p<script>v</i>").exactLength()).isEqualTo(1);
        }

        @Test
        void aScriptWhoseEndTagSoupMissesEndsWhatIsCertain() {
            String longScript = "x = 1; ".repeat(100);
            for (String script : List.of("<script><</script>", "<script>document.write(\"</b\")</script>",
                    "<script>" + longScript + "<</script>", "<styl<e/>")) {
                for (String text : List.of("d", "word ".repeat(60))) {
                    MoonRendered rendered = moon("<p>a</p>" + script + "<p>" + text + "</p>");
                    assertThat(rendered.inexactReason()).as(script).isPresent();
                    assertThat(rendered.exactLength()).as(script).isBetween(1, "a\n".length());
                }
            }
            assertThat(moon("<p>a</p><script>" + longScript + "</script><p>d</p>").inexactReason()).isEmpty();
        }

        @Test
        void aHiddenImageDoesNotHideWhatTheImageBeforeItLeavesOpen() {
            String open = "<p>t</p><p><img src=\"a\" style=\"width:3em\"/>";
            assertThat(moonWithSmallImages(open + "c</p>").exactLength()).isEqualTo(2);
            for (String hidden : List.of("<img src=\"b\" style=\"width:80%\"/>", "<img src=\"b\"/>",
                    "<img src=\"b\" style=\"width:3em\"/>", "x<img src=\"b\" style=\"width:80%\"/>y")) {
                MoonRendered rendered = moonWithSmallImages(open + "<span style=\"display:none\">" + hidden + "</span>c</p>");
                assertThat(rendered.text()).as(hidden).isEqualTo("t\n\uFFFCc");
                assertThat(rendered.exactLength()).as(hidden).isEqualTo(2);
            }
        }

        @Test
        void longTextKeepsItsOffsetsHoweverTagSoupCutsIt() {
            // A blank in a later piece is judged with what is already there: nothing changes and offsets stay exact.
            String text = "word ".repeat(200).strip();
            MoonRendered rendered = moon("<p>" + text + "</p>");
            assertThat(rendered.text()).isEqualTo(text);
            assertThat(rendered.toMoon(777)).isEqualTo(777);
            assertThat(rendered.inexactReason()).isEmpty();
        }

        @Test
        void aSecondFloatInADropCapsLinePutsTheFirstOnesTextBack() {
            MoonRendered nested = moon("<p><span style=\"float:left\"><span style=\"float:left\">T</span></span>here</p>");
            assertThat(nested.text()).isEqualTo("TThere");
            assertThat(nested.inexactReason()).isEmpty();
            assertThat(nested.toMoon(0)).isZero();
            assertThat(nested.toMoon(1)).isEqualTo(2);
            assertThat(nested.toSource(2)).isEqualTo(1);
            assertThat(moon("<p><span style=\"float:left\">T</span>here<span style=\"float:right\">12</span> x</p>").text())
                    .isEqualTo("TThere12 x");
        }

        @Test
        void anUndoneDropCapBringsBackTheAlignmentThatStartedWithIt() {
            String text = "<span style=\"float:left\">T</span>he end</p><center><img align=\"left\" src=\"i.png\"/></center>text";
            assertThat(moonWithSmallImages("<p align=\"center\">" + text).text()).isEqualTo("TThe end\n\uFFFC\ntext");
            assertThat(moonWithSmallImages("<p align=\"center\">" + text).inexactReason()).isEmpty();
            assertThat(moonWithSmallImages("<p>" + text).text()).isEqualTo("TThe end\n\uFFFCtext");
        }

        @Test
        void theLastAlignmentEndsWhicheverElementItIsFrom() {
            // The inner </aside> ends the skipping, so the </center> ends the alignment of the section around it.
            assertThat(moon("<section align=\"center\"><section align=\"center\"><aside epub:type=\"footnote\"><center>"
                    + "<aside>n</aside></center></aside>foo</section>bar</section>").text()).isEqualTo("foobar");
        }

        @Test
        void aFloatInAnotherLineLeavesTheDropCapAlone() {
            assertThat(moon("<p><span style=\"float:left\">T</span>here</p><p><span style=\"float:left\">A</span>nd</p>").text())
                    .isEqualTo("There\nAnd");
        }

        @Test
        void aFloatedImageIsInexactFromTheLineItMayTake() {
            MoonRendered rendered = moon("<p>x</p><p>y<img style=\"float:left;display:block\" src=\"i.png\"/></p>");
            assertThat(rendered.exactLength()).isEqualTo("x\ny".length());
        }

        @Test
        void aFloatedImageInADropCapsLineIsAnOrdinaryOne() {
            assertThat(moon("<p><span style=\"float:left\">T</span>here<img src=\"i.png\" align=\"left\"/></p>").text())
                    .isEqualTo("TThere\uFFFC");
        }

        @Test
        void anOlHidesWhichElementEnds() {
            // Moon+ never takes an <ol> off its stack: the outer element ends the inner one's style, so it stays shown.
            assertThat(moon("<div style=\"display:none\"><div><ol><li>x</li></ol></div>hidden</div><p>y</p>").text())
                    .isEqualTo("\nx\nhidden\ny");
        }

        @Test
        void anUnstyledTitleNeverEndsItsAlignment() {
            assertThat(moon("<p>x</p><section epub:type=\"title\">a</section>b").text()).isEqualTo("x\nab");
            assertThat(moon("<p>x</p><section epub:type=\"title\" style=\"color:red\">a</section>b").text())
                    .isEqualTo("x\na\nb");
        }

        /** {@code startCSS}: since Moon+ 11.0; 10.8 took a title page for a title. */
        @Test
        void aTitlePageIsNotATitle() {
            for (String type : List.of("titlepage", "halftitlepage", "frontmatter titlepage")) {
                assertThat(moon("<p>x</p><section epub:type=\"" + type + "\" style=\"color:red\">a</section>b").text())
                        .as(type).isEqualTo("x\nab");
            }
        }

        @Test
        void anAlignedListItemEndsItsLine() {
            String html = "<p>x</p><section><li style=\"text-align:%s\">a</li></section>b";
            assertThat(moon(html.formatted("center")).text()).isEqualTo("x\na\nb");
            assertThat(moon(html.formatted("inherit")).text()).isEqualTo("x\nab");
        }

        @Test
        void anImageThatOpensALineCountsAsAlignedText() {
            assertThat(moon("<p>x</p><p><img src=\"i.png\" style=\"display:none\"/><section align=\"center\"> </section>y</p>").text())
                    .isEqualTo("x\ny");
            assertThat(moonWithSmallImages("<p>x</p><p><img src=\"i.png\"/><section align=\"center\"> </section>y</p>").text())
                    .isEqualTo("x\n\uFFFC \ny");
        }

        @Test
        void aHeadingWithoutAStartAddsNoBlankLine() {
            assertThat(moon("<nav hidden=\"hidden\"><h4><nav></nav></h4></nav>a").text()).isEqualTo("a");
        }

        @Test
        void aBlockImageHasALineOfItsOwnWhateverItsSize() {
            assertThat(moon("<p>x<img src=\"i.png\" style=\"display:block\"/>y</p>").text()).isEqualTo("x\n\uFFFC\ny");
        }

        @Test
        void anImageOnTheWebIsUncertainForMoonsLabelAfterIt() {
            MoonRendered rendered = moon("<p>a</p><p><img src=\"https://example.org/a.png\"/></p><p>b</p>");
            assertThat(rendered.exactLength()).isEqualTo("a\n".length());
            assertThat(rendered.inexactReason()).hasValueSatisfying(reason -> assertThat(reason).contains("web"));
        }

        @Test
        void anImageInAFootnoteLinkMayTakeTheLinesHeight() {
            assertThat(moonWithSmallImages("<p>a<a class=\"footnote\" href=\"#n\"><img src=\"i.png\"/></a>b</p>").exactLength())
                    .isEqualTo(0);
            assertThat(moonWithSmallImages("<p>a<a href=\"#n\"><img src=\"i.png\"/></a>b</p>").inexactReason()).isEmpty();
            String own = "<img class=\"footnote-icon\" src=\"i.png\"/>";
            assertThat(moonWithSmallImages("<p>a<a href=\"#n\">" + own + "</a>b</p>").exactLength()).isEqualTo(0);
            assertThat(moonWithSmallImages("<p>a" + own + "b</p>").inexactReason()).isEmpty();
        }

        @Test
        void aHiddenImageThatMayBeDrawnAgainMakesWhatFollowsInexact() {
            MoonRendered rendered = moon("<p>a</p><span style=\"display:none\"><img src=\"i.png\"/></span>b");
            assertThat(rendered.text()).isEqualTo("a\nb");
            assertThat(rendered.exactLength()).isEqualTo("a\n".length());
        }

        @Test
        void aBreakThatIsHiddenAgainLeavesTheImageBeforeItInDoubt() {
            MoonRendered rendered = moon("<p>a</p><p><img src=\"i.png\"/><span style=\"display:none\"><br/></span>b</p>");
            assertThat(rendered.text()).isEqualTo("a\n\uFFFCb");
            assertThat(rendered.exactLength()).isEqualTo("a\n".length());
        }

        @Test
        void whatIsStillOpenMovesWhenTheTextBeforeItIsHidden() {
            // A hidden element that holds one of its own kind ends early, so its outer element ends while others are open.
            String hidden = "<div style=\"display:none\">";
            assertThat(moon(hidden + "aaaaaaaa<li style=\"text-align:center\"><div>k<nav hidden=\"hidden\"><nav></nav></nav></div>c"
                    + "</li></div>dd").text()).isEqualTo("c\ndd");
            MoonRendered rendered = moon("<p>before</p>" + hidden + "hidden text long enough<center><div>one"
                    + "<ul style=\"display:none\"><li>two<ul><li>three</li></ul></li></ul></div>c</center>x</div>dd");
            assertThat(rendered.text()).isEqualTo("before\nc\nx\ndd");
            assertThat(rendered.inexactReason()).isEmpty();
        }

        @Test
        void theLastOpenLinkDecidesAboutAPageNumberWhicheverEnds() {
            assertThat(moon("<p>x</p><a id=\"page3\"><nav hidden=\"hidden\"><a><nav></nav></a></nav></a>").exactLength())
                    .isEqualTo("x\n".length());
            assertThat(moon("<p>x</p><a id=\"page3\"><nav hidden=\"hidden\"><a><nav></nav></a></nav></a>").inexactReason())
                    .isPresent();
            assertThat(moon("<p>x</p><a><nav hidden=\"hidden\"><a id=\"page3\"><nav></nav></a></nav></a>").inexactReason())
                    .isEmpty();
        }

        @Test
        void aBreakAfterAnImageOfUnknownWidthMayStandBeforeWhatStartsThere() {
            // Moon+ with the first image in its own line: "\n\uFFFC\n\uFFFCe".
            MoonRendered aligned = moonWithSmallImages("<figure><img src=\"i.png\" style=\"width:3em\"/><center><br/>"
                    + "<img src=\"i.png\"/></center>e</figure>");
            assertThat(aligned.text()).isEqualTo("\n\uFFFC\n\uFFFC\ne");
            assertThat(aligned.exactLength()).isEqualTo("\n\uFFFC\n\uFFFC".length());

            String image = "<p>x</p><p><img src=\"i.png\"/>";
            MoonRendered link = moon(image + "<a id=\"page3\"><br/></a>y</p>");
            assertThat(link.exactLength()).isEqualTo("x\n\uFFFC\n".length());
            assertThat(moon(image + "<a id=\"note\"><br/></a>y</p>").inexactReason()).isEmpty();
            assertThat(moon(image + "<a id=\"page3\"><br/>z</a>y</p>").inexactReason()).isEmpty();
        }

        @Test
        void aCellAfterAnImageOfUnknownWidthMayStartAfterTheImagesBreak() {
            // Moon+ with the image in its own line: "\n\uFFFC\nB", the paragraph being the cell's first. In a <nav>, unlike
            // elsewhere, TagSoup puts no table around the cell.
            MoonRendered rendered = moon("<nav></nav><img src=\"i.png\"/><td><div><p>B</p></div></td>", NO_TRIM);
            assertThat(rendered.text()).isEqualTo("\n\uFFFC\n\nB");
            assertThat(rendered.exactLength()).isEqualTo("\n\uFFFC\n".length());
        }

        @Test
        void aDropCapUndoneAfterSomethingUncertainLeavesTheFloatAroundItInDoubt() {
            // Moon+ puts a page number after the "B", so that no drop cap brings the figure's float back, and the div's
            // float ends as its own.
            String floated = " style=\"float:left\"";
            assertThat(moonWithSmallImages("<div" + floated + "><li><img src=\"i.png\"/></li><figure" + floated + "><h2" + floated
                    + ">B<a id=\"page7\"></a></h2></figure></div>").exactLength()).isZero();
        }

        @Test
        void anImageOfUnknownWidthStaysInDoubtWhereItsOwnBreakWouldNotBeAbsorbed() {
            String hiddenBreak = "<p>x</p><div style=\"white-space:pre-wrap\"><img src=\"i.png\"/>"
                    + "<aside><div style=\"display:none\"></div>\n</aside></div>B";
            assertThat(moon(hiddenBreak, NO_TRIM).exactLength()).isLessThanOrEqualTo("x\n\n\uFFFC".length());
            // A drop cap that is hidden again still keeps breaks away.
            String dropCap = "<div><img src=\"i.png\"/><div style=\"display:none\"><blockquote style=\"float:left\">B"
                    + "</blockquote></div></div><img src=\"j.png\" style=\"display:block\"/>";
            assertThat(moon(dropCap).text()).isEqualTo("\uFFFC\uFFFC");
            assertThat(moon(dropCap).exactLength()).isZero();
        }

        @Test
        void aSecondFloatAfterSomethingUncertainMakesTheDropCapUncertain() {
            MoonRendered rendered = moon("<p>x</p><p><span style=\"float:left\">T</span>here<img src=\"i.png\"/>y"
                    + "<span style=\"float:left\">z</span></p>");
            assertThat(rendered.exactLength()).isEqualTo("x\n".length());
        }

        @Test
        void aPresFirstNewlineIsReadWithTheTextAfterIt() {
            MoonRenderMode indented = new MoonRenderMode(false, true);
            assertThat(moon("<pre>\n\u3000z</pre>", indented).text()).isEqualTo("\n\u3000z");
        }

        @Test
        void textTheHtmlParserMovesOutOfATableIsInexact() {
            MoonRendered rendered = moon("<p>x</p><table><tr><td>a</td></tr><tr>stray<td>b</td></tr></table>");
            assertThat(rendered.inexactReason()).isPresent();
            assertThat(rendered.exactLength()).isGreaterThanOrEqualTo("x\n".length());
        }
    }
}
