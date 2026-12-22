package org.booklore.service.moonsync.position.epub;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link MoonStylesheet} against the behaviour of Moon+ 10.8's decompiled {@code CSS.scanTextForStyles} and
 * {@code MyHtml.getClassStyle}. The first test is also what the device shows (Ulysses XII, captures
 * {@code po-xii-p13}, {@code po-xii-p18} and {@code po-xii-p34}).
 */
class MoonStylesheetTest {

    /** The display of the last element of a path like {@code section.a.b p#x}, with every element still open. */
    private static @Nullable String display(MoonStylesheet sheet, String path) {
        List<String> tags = new ArrayList<>();
        List<@Nullable String> classes = new ArrayList<>();
        String id = null;
        for (String part : path.split(" ")) {
            id = part.contains("#") ? part.substring(part.indexOf('#') + 1) : null;
            String named = id == null ? part : part.substring(0, part.indexOf('#'));
            int dot = named.indexOf('.');
            tags.add(dot == -1 ? named : named.substring(0, dot));
            classes.add(dot == -1 ? null : named.substring(dot + 1).replace('.', ' '));
        }
        return sheet.resolve(tags.getLast(), id, classes.getLast(), tags, classes).display();
    }

    private static MoonStylesheet sheet(String... css) {
        MoonStylesheet sheet = new MoonStylesheet(null);
        for (String text : css) {
            sheet.add(text);
        }
        return sheet;
    }

    @Test
    void onlyTheNearestAncestorsOfASelectorAreTested() {
        MoonStylesheet sheet = sheet("section.copyright-page blockquote p span { display: block }");
        assertThat(display(sheet, "blockquote p span")).isEqualTo("block");
        assertThat(display(sheet, "section.other blockquote p span")).isEqualTo("block");
        assertThat(display(sheet, "blockquote span")).isNull();
        assertThat(display(sheet, "div p span")).isNull();
    }

    @Test
    void anElementIsFoundByItsTagClassTagAndClassOrId() {
        MoonStylesheet sheet = sheet("p{display:a} .c{display:b} div.c{display:c} #i{display:d}");
        assertThat(display(sheet, "p")).isEqualTo("a");
        assertThat(display(sheet, "p.c")).isEqualTo("b");
        assertThat(display(sheet, "div.c")).isEqualTo("c");
        assertThat(display(sheet, "div.c#i")).isEqualTo("d");
        assertThat(display(sheet, "div")).isNull();
    }

    @Test
    void allOfAnElementsClassesTogetherAreASelectorOnlyInTheirOrder() {
        MoonStylesheet sheet = sheet(".a.b { display: block }");
        assertThat(display(sheet, "p.a.b")).isEqualTo("block");
        assertThat(display(sheet, "p.b.a")).isNull();
        assertThat(display(sheet, "p.a")).isNull();
    }

    @Test
    void aSelectorListAndRepeatedRulesAreMergedWithTheLastOneWinning() {
        MoonStylesheet sheet = sheet("h1, p, .x { display: block; margin: 0 }", "p { display: inline }");
        assertThat(display(sheet, "h1")).isEqualTo("block");
        assertThat(display(sheet, "p")).isEqualTo("inline");
        assertThat(sheet.resolve("p", null, null, List.of("p"), nothing(1)).boxed()).isTrue();
    }

    @Test
    void theFirstRuleOfAMediaBlockIsLostAndTheOthersAlwaysApply() {
        MoonStylesheet sheet = sheet("@media print { p { display: a } div { display: b } } h1 { display: c }");
        assertThat(display(sheet, "p")).isNull();
        assertThat(display(sheet, "div")).isEqualTo("b");
    }

    @Test
    void pseudoClassesCommentsAndImportantAreRemoved() {
        MoonStylesheet sheet = sheet("/* p { display: a } */ p:first-child { display: b } div { display: none !important }");
        assertThat(display(sheet, "p")).isNull();
        assertThat(display(sheet, "div")).isEqualTo("none");
    }

    @Test
    void propertiesAndSelectorsAreReadInAnyCase() {
        assertThat(display(sheet("P { DISPLAY: Block }"), "p")).isEqualTo("block");
    }

    @Test
    void aChildSelectorWithoutSpacesIsReadLikeOneWithThem() {
        assertThat(display(sheet("div>p { display: block }"), "div p")).isEqualTo("block");
        assertThat(display(sheet("div > p { display: block }"), "div p")).isEqualTo("block");
    }

    /** {@code step2Fit} skips spaces only; {@code trimClassName} has made spaces of the line breaks, but not of tabs. */
    @Test
    void aSelectorPartIndentedWithATabMatchesNothing() {
        assertThat(display(sheet("div\n  blockquote p { display: none }"), "div blockquote p")).isEqualTo("none");
        assertThat(display(sheet("div\n\tblockquote p { display: none }"), "div blockquote p")).isNull();
    }

    @Test
    void theBodysClassIsNoAncestorToFind() {
        MoonStylesheet sheet = new MoonStylesheet("book");
        sheet.add(".book p { display: block }");
        assertThat(display(sheet, "div p")).isEqualTo("block");
        assertThat(display(sheet(".book p { display: block }"), "div p")).isNull();
    }

    /** Which rule wins is an accident of Moon+'s {@code HashMap}: these selectors share a bucket. */
    @Test
    void rulesThatRankTheSameApplyInTheOrderOfMoonsMap() {
        MoonStylesheet sheet = new MoonStylesheet("main");
        sheet.add(".main p { display: none } body.main p { display: inline }");
        assertThat(display(sheet, "blockquote p")).isEqualTo("inline");
        assertThat(display(sheet("body span { display: none } html span { display: block }"), "blockquote span")).isEqualTo("block");
    }

    @Test
    void aBrokenStylesheetKeepsTheRulesBeforeTheBreak() {
        MoonStylesheet sheet = sheet("p { display: block } div { display: none");
        assertThat(display(sheet, "p")).isEqualTo("block");
        assertThat(display(sheet, "div")).isNull();
        assertThat(display(sheet(""), "p")).isNull();
    }

    private static List<@Nullable String> nothing(int count) {
        List<@Nullable String> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            out.add(null);
        }
        return out;
    }
}
