package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * readsync's {@code cfi_bridge/test/cfi.test.js} (its cases carry its test names) and {@code index.test.js}'s CFI
 * operations, then what {@link ChapterCfi} does differently.
 */
class ChapterCfiTest {

    /** Real markup from readsync's live comparison with Grimmory. */
    private static final String BISPENSIERO = "<body><p class=\"calibre1\"> <i class=\"calibre5\">Bispensiero</i> sta a "
            + "significare la capacità di condividere simultaneamente due opinioni palesemente contraddittorie e di "
            + "accettarle entrambe.</p></body>";
    private static final String SE_SI_AMAVA = "<body><p class=\"calibre1\">Dal ritmo del suo respiro, capi che Julia si stava addormentando di nuovo. "
            + "Avrebbe preferito continuare a parlar di sua madre. Non credeva, a quanto poteva ricordare, che fosse stata "
            + "una donna straordinaria, fuori del comune, insomma; e nemmeno che fosse stata particolarmente intelligente: "
            + "eppure aveva dovuto possedere una certa nobiltà, una certa purezza, perché le convenzioni cui obbediva erano "
            + "convenzioni <i class=\"calibre5\">private</i>. I suoi sentimenti erano di lei, e basta. Non potevano essere "
            + "alterati dall'esterno. Non le sarebbe passato per la testa che un'azione che rimane senza effetto rimane, "
            + "solo per questo, senza significato. Se si amava qualcuno, lo si amava, e quando non c'era rimasto più niente "
            + "da dargli, gli si continuava a dare l'amore. Quando l'ultimo pezzo di cioccolata era andato, sua madre aveva "
            + "stretto la bambina fra le braccia. Non serviva a niente, non cambiava niente, non è che facesse comparire più "
            + "cioccolato, non riusciva a rimandare o ad allontanare la morte della bambina, o anche la morte di lei stessa: "
            + "ma le sembrava, comunque, naturale fare quel gesto. La donna sfollata, nella scialuppa, aveva anch'essa "
            + "coperto il suo bambino con le braccia, che non avrebbero servito, contro le pallottole, più d'un pezzo di "
            + "carta. La cosa più terribile che aveva fatto il Partito era stata quella di persuadere la gente che i primi "
            + "impulsi, i puri sentimenti, non avevano valore, proprio mentre toglieva qualsiasi valore al mondo materiale. "
            + "Una volta negli artigli del Partito, quel che si sentiva o che non si sentiva, quel che si compiva o che si "
            + "evitava di compiere, non aveva più nessun valore. Qualsiasi cosa succedesse contraria ad esso, la gente "
            + "scompariva, e non si udiva più parlare né della persona né delle sue azioni. Si era sollevati, di peso, al "
            + "disopra del flusso della storia.</p></body>";

    private static final String TWO_PARAGRAPHS = "<body><p>alpha</p><p id=\"b\">beta<i>x</i>gamma</p>\n<p>delta</p></body>";

    private static ChapterCfi cfi(String html) {
        return new ChapterCfi(ChapterText.of(html));
    }

    private static Integer resolve(String html, String steps) {
        return cfi(html).offset(EpubCfi.parse("epubcfi(/6/2!" + steps + ")").orElseThrow().start()).orElse(null);
    }

    private static Integer resolveEnd(String html, String steps) {
        return cfi(html).offset(EpubCfi.parse("epubcfi(/6/2!" + steps + ")").orElseThrow().end()).orElse(null);
    }

    // ---- cfi.test.js ----

    @Test
    void offsetToDomPositionAndBackRoundTripAcrossMultipleParagraphs() {
        String html = "<body><p>first paragraph.</p><p>second one.</p></body>";
        for (int offset = 0; offset <= 27; offset++) {
            assertThat(resolve(html, cfi(html).point(offset).orElseThrow())).isEqualTo(offset);
        }
    }

    @Test
    void offsetToDomPositionClampsWhenOffsetIsPastTheEnd() {
        assertThat(cfi("<body><p>short</p></body>").point(999)).contains("/4/2/1:5");
    }

    @Test
    void generatePointCfiAndResolveCfiRoundTripOnASingleTextNode() {
        assertThat(cfi("<body><p>Hello world.</p></body>").point(6)).contains("/4/2/1:6");
        assertThat(resolve("<body><p>Hello world.</p></body>", "/4/2/1:6")).isEqualTo(6);
    }

    @Test
    void generateRangeCfiAndResolveCfiRoundTripInASingleTextNode() {
        String text = TestEpubs.plainText(SE_SI_AMAVA);
        int start = text.indexOf("Se si amava qualcuno");
        int end = text.indexOf("pezzo di carta.") + "pezzo di carta.".length();
        assertThat(end - start).as("the real highlight's length").isEqualTo(618);
        String range = cfi(SE_SI_AMAVA).range(start, end).orElseThrow();
        assertThat(range).isEqualTo("/4/2,/3:205,/3:823"); // the CFI Grimmory has for it
        assertThat(resolve(SE_SI_AMAVA, range)).isEqualTo(start);
        assertThat(resolveEnd(SE_SI_AMAVA, range)).isEqualTo(end);
    }

    @Test
    void generateRangeCfiHandlesARangeCrossingIntoANestedElement() {
        String text = TestEpubs.plainText(BISPENSIERO);
        int start = text.indexOf("Bispensiero");
        assertThat(text.length() - start).isEqualTo(139);
        String range = cfi(BISPENSIERO).range(start, start + 139).orElseThrow();
        assertThat(range).isEqualTo("/4/2,/2/1:0,/3:128"); // 11 + 128 = 139, the real annotation's own end
        assertThat(resolve(BISPENSIERO, range)).isEqualTo(start);
        assertThat(resolveEnd(BISPENSIERO, range)).isEqualTo(start + 139);
    }

    @Test
    void generateRangeCfiRejectsAnEndBeforeItsStart() {
        assertThat(cfi("<body><p>abcdef</p></body>").range(4, 2)).isEmpty();
    }

    @Test
    void resolveCfiHandlesAnOffsetLandingExactlyAtTheEndOfTheLastTextNode() {
        assertThat(cfi("<body><p>exact</p></body>").point(5)).contains("/4/2/1:5");
        assertThat(resolve("<body><p>exact</p></body>", "/4/2/1:5")).isEqualTo(5);
    }

    /** Adapted: readsync expects 0 for the start and counts {@code /6}, which isn't there, as the paragraph before it. */
    @Test
    void resolveCfiMapsElementBoundaryRangeSidesToLinearOffsets() {
        String html = "<body><p>alpha</p><p>beta</p><p>gamma</p></body>";
        assertThat(resolve(html, "/4,/4,/6/1:2")).isEqualTo(5);
        assertThat(resolveEnd(html, "/4,/4,/6/1:2")).isEqualTo(11);
    }

    // ---- index.test.js ----

    /** Adapted: readsync only asks for some numbers, whatever they are, for steps this file doesn't have. */
    @Test
    void resolveCfiHandlesARealBoundaryRangeOfAnotherFile() {
        String html = "<body><p>one</p><p>two</p></body>";
        assertThat(resolve(html, "/4,/308,/370/1:117")).isNull();
        assertThat(resolveEnd(html, "/4,/308,/370/1:117")).isNull();
        String whole = "<body>" + "<p>x</p>".repeat(184) + "<p>" + "y".repeat(200) + "</p></body>";
        assertThat(resolve(whole, "/4,/308,/370/1:117")).isEqualTo(153);
        assertThat(resolveEnd(whole, "/4,/308,/370/1:117")).isEqualTo(184 + 117);
    }

    @Test
    void generateRangeThenResolveRoundTrips() {
        String html = "<body><p>Hello world.</p></body>";
        String range = cfi(html).range(0, 5).orElseThrow();
        assertThat(range).isEqualTo("/4/2,/1:0,/1:5");
        assertThat(resolveEnd(html, range)).isEqualTo(5);
    }

    // ---- snapToRenderedText (readsync has no test of its own for it) ----

    @Test
    void aPointInTheGapBetweenTwoParagraphsIsTheNextOnesFirstCharacter() {
        String html = "<body><p>one two</p>\n\n  <p> <b>\u00A0three</b></p></body>";
        assertThat(cfi(html).point(7)).contains("/4/4/2/1:1");
        assertThat(cfi(html).point(9)).contains("/4/4/2/1:1");
        assertThat(cfi(html).point(3)).as("a blank in a paragraph").contains("/4/2/1:3");
    }

    @Test
    void aPointInTheBlankTextAtTheEndIsAfterTheLastCharacterShown() {
        String html = "<body><p>one\u00A0 </p>\n\n</body>";
        assertThat(cfi(html).point(3)).contains("/4/2/1:3");
        assertThat(cfi(html).point(6)).contains("/4/2/1:3");
        assertThat(cfi(html).point(99)).contains("/4/2/1:3");
        assertThat(cfi("<body><img src=\"x\"/>\n\n</body>").point(1)).as("no character to be after").contains("/4/3:1");
    }

    // ---- Steps ----

    @Test
    void textAroundACommentIsOneStep() {
        String html = "<body><p>ab<!-- c -->cd<br/>ef</p></body>";
        assertThat(cfi(html).point(3)).contains("/4/2/1:3");
        assertThat(cfi(html).point(4)).contains("/4/2/3:0");
        assertThat(resolve(html, "/4/2/1:3")).isEqualTo(3);
    }

    @Test
    void stepsToAnElementWithAnIdSaySo() {
        String html = "<body id=\"b[1]\"><p id=\"x\">one</p></body>";
        assertThat(cfi(html).point(1)).contains("/4[b^[1^]]/2[x]/1:1");
        assertThat(resolve(html, "/4[b^[1^]]/2[x]/1:1")).isEqualTo(1);
    }

    @Test
    void anIdThatMovedIsFollowed() {
        assertThat(resolve(TWO_PARAGRAPHS, "/4/8[b]/1:2")).isEqualTo(7);
        assertThat(resolve(TWO_PARAGRAPHS, "/4/2[b]/1:2")).isEqualTo(7);
        assertThat(resolve(TWO_PARAGRAPHS, "/4/4[gone]/1:2")).as("the element at the step's number").isEqualTo(7);
        assertThat(resolve("<body><p id=\"b\">one</p><p id=\"b\">two</p></body>", "/4/4[b]/1:1"))
                .as("the second of two with the same id").isEqualTo(4);
    }

    @ParameterizedTest
    @CsvSource({
            "/4/2, 0", "/4/4, 5", "/4/4/2, 9", "/4/6, 16", "/4, 0", "/2, 0",
            "/4/4/1, 5", "/4/5, 15", "/4/5:1, 16", "/4/3, 5", "/4/3:1, 5",
            "/4/0, 0", "/4/1, 0", "/4/7, 21", "/4/8, 21", "/4/4/0, 5", "/4/4/4, 15"})
    void aStepWithoutACharacterIsTheFirstTextInOrAfterIt(String steps, int offset) {
        assertThat(resolve(TWO_PARAGRAPHS, steps)).isEqualTo(offset);
    }

    /** As Grimmory's KOReader sync writes a character in a paragraph. */
    @ParameterizedTest
    @CsvSource({"/4/2:0, 0", "/4/2:3, 3", "/4/4:6, 11", "/4/4[b]:4, 9", "/4/4:99, 15", "/4/6:99, 21"})
    void anOffsetIntoAnElementCountsFromItsFirstText(String steps, int offset) {
        assertThat(resolve(TWO_PARAGRAPHS, steps)).isEqualTo(offset);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/4/2/1:6", "/4/6/1:99", "/4/99/1:3", "/4/20", "/4/9", "/4/1/2", "/8/2/1:0", "/4/2/4/1:0"})
    void stepsToNothingLeadNowhere(String steps) {
        assertThat(resolve(TWO_PARAGRAPHS, steps)).isNull();
    }

    /** readsync wrote such CFIs: its HTML parser moves the blank after {@code </body>} into the body. */
    @Test
    void anOffsetPastABlankTextIsItsEnd() {
        assertThat(resolve(TWO_PARAGRAPHS, "/4/5:3")).isEqualTo(16);
        assertThat(resolve(TWO_PARAGRAPHS, "/4/7:2")).as("no text there").isEqualTo(21);
    }

    @Test
    void aFileWithoutTextHasNoPlaces() {
        assertThat(cfi("<body><img src=\"x\"/></body>").point(0)).isEmpty();
        assertThat(cfi("<body><img src=\"x\"/></body>").range(0, 0)).isEmpty();
        assertThat(cfi("<body><p>one</p></body>").point(-1)).isEmpty();
        assertThat(resolve("<body><img src=\"x\"/></body>", "/4/2")).isZero();
    }

    @Test
    void aScriptIsAnElementWithoutText() {
        String html = "<body><p>one</p><script>var x;</script><p>two</p></body>";
        assertThat(cfi(html).point(3)).contains("/4/6/1:0");
        assertThat(resolve(html, "/4/4")).isEqualTo(3);
        assertThat(resolve(html, "/4/4/1:2")).as("in the script").isEqualTo(3);
    }
}
