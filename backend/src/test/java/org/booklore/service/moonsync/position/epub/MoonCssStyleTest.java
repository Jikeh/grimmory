package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link MoonCssStyle} against Moon+ 10.8's decompiled {@code CSS.scanPropertyForStyle} and {@code combineStyle}. */
class MoonCssStyleTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "display: block|block", "color:red;display:none|none", "display:inline-block; x: y|inline-block",
            "my-display: block|", "visibility: hidden|none", "color: red|"})
    void theDisplayIsTheFirstWordAfterTheProperty(String css, String display) {
        assertThat(MoonCssStyle.EMPTY.with(css).display()).isEqualTo(display);
    }

    @ParameterizedTest
    @ValueSource(strings = {"margin: 0", "margin-top: 1em", "padding-left: 5px", "border: 1px solid", "background: red",
            "border-style: solid", "border-top-style:solid", "border-style: none solid", "border-style: 0",
            "border-top: 1px 0", "border-width: 0 1px", "border: inherit",
            "border: black none", "border: solid none", "border-top: #fff none", "border: solid 1px none",
            "border: 1px none solid", "border: windowtext none medium",
            "border-bottom-width:2px", "background-image: none", "background-image: url(a b.png)",
            "background: none repeat scroll 0 0 #fff", "background:url(a.png)"})
    void marginsPaddingBordersAndBackgroundsMakeABox(String css) {
        assertThat(MoonCssStyle.EMPTY.with(css).boxed()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"border: none", "border: 0", "border: 0 solid red", "border: none black",
            "border: medium none", "border: 1px none black", "border: 1px none #000", "border-top: 1px none rgb(0,0,0)",
            "border: black none 1px", "border: black 1px none", "border: #000 none 0", "border: currentColor none 0",
            "border: 1px solid none", "border: none 1px solid", "border: solid 0 red",
            "border-style: none; border-width: 0 0px",
            "border-radius: 3px", "background: transparent", "background: none repeat transparent", "background-color: inherit",
            "text-indent: 1em", "color: red"})
    void otherwiseThereIsNoBox(String css) {
        assertThat(MoonCssStyle.EMPTY.with(css).boxed()).isFalse();
    }

    /** Moon+ fails on a {@code font-family} that ends the declarations, before it gets to the {@code float}. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "float: left|true", "float: right; color: red|true", "float: none|false",
            "float: left; font-family:|false", "float: left; font-family|false", "font-family: a; float: left|true",
            "float: left; font-family:;|true", "font-family: a; float: left; font-family:|true"})
    void aFloatCountsUnlessMoonFailsBeforeIt(String css, boolean floated) {
        assertThat(MoonCssStyle.EMPTY.with(css).floated()).isEqualTo(floated);
    }

    @Test
    void whatWasReadBeforeAFailureStays() {
        MoonCssStyle style = MoonCssStyle.EMPTY.with("float: left").with("display: block; text-align: center; font-family:");
        assertThat(style.floated()).isTrue();
        assertThat(style.display()).isEqualTo("block");
        assertThat(style.aligned()).isTrue();
    }

    @Test
    void combiningKeepsWhatOnlyOneHasAndPrefersTheSecond() {
        MoonCssStyle first = MoonCssStyle.EMPTY.with("display: block; float: left; width: 10%");
        MoonCssStyle both = first.and(MoonCssStyle.EMPTY.with("display: inline; text-align: center"));
        assertThat(both.display()).isEqualTo("inline");
        assertThat(both.floated()).isTrue();
        assertThat(both.aligned()).isTrue();
        assertThat(both.width()).isEqualTo("10%");
        assertThat(first.and(null)).isEqualTo(first);
    }

    @Test
    void whiteSpaceIsLostWhenALongStyleIsFollowedByOneThatIsLongToo() {
        MoonCssStyle keeps = MoonCssStyle.EMPTY.with("color: red;".repeat(10) + "white-space: pre-wrap");
        assertThat(keeps.keepsWhiteSpace()).isTrue();
        assertThat(MoonCssStyle.EMPTY.with("color: red").and(keeps).keepsWhiteSpace()).isTrue();
        assertThat(MoonCssStyle.EMPTY.with("color: red;".repeat(20)).and(keeps).keepsWhiteSpace()).isFalse();
    }

    @Test
    void anImagesSizeIsTheLastOneNamed() {
        MoonCssStyle style = MoonCssStyle.EMPTY.with("width: 20%; height: 1em; width: 90%; max-width: 50%; height: auto");
        assertThat(style.width()).isEqualTo("90%");
        assertThat(style.height()).isEqualTo("auto");
    }
}
