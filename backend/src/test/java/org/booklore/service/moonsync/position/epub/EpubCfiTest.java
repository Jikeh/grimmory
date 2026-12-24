package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.EpubCfi.Step;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The shapes are those found in a real Grimmory's stored progress and annotations. */
class EpubCfiTest {

    private static EpubCfi parse(String cfi) {
        return EpubCfi.parse(cfi).orElseThrow();
    }

    @Test
    void aPointIsItsSpineStepsAndItsStepsInTheFile() {
        EpubCfi cfi = parse("epubcfi(/6/20!/4/245:3)");
        assertThat(cfi.spine()).containsExactly(new Step(6, null, null), new Step(20, null, null));
        assertThat(cfi.start()).containsExactly(new Step(4, null, null), new Step(245, null, 3));
        assertThat(cfi.end()).isEqualTo(cfi.start());
        assertThat(cfi.range()).isFalse();
    }

    @Test
    void bothEndsOfARangeGoOnFromTheSharedSteps() {
        EpubCfi cfi = parse("epubcfi(/6/4!/4,/452,/488/1:321)");
        assertThat(cfi.range()).isTrue();
        assertThat(cfi.start()).containsExactly(new Step(4, null, null), new Step(452, null, null));
        assertThat(cfi.end()).containsExactly(new Step(4, null, null), new Step(488, null, null), new Step(1, null, 321));
    }

    /** The reader writes this for a range from an element to something in it. readsync's CFI library fails on it. */
    @Test
    void aRangeCanStartAtTheSharedSteps() {
        EpubCfi cfi = parse("epubcfi(/6/8!/4/2[copyright],,/2[copyright-text]/30/2/1:16)");
        assertThat(cfi.start()).containsExactly(new Step(4, null, null), new Step(2, "copyright", null));
        assertThat(cfi.end()).hasSize(6).startsWith(cfi.start().toArray(Step[]::new));
    }

    @Test
    void idsAreReadWithTheirEscapesAndWithoutTheirParameters() {
        assertThat(parse("epubcfi(/6/8[chap^]1]!/4/2[a^,b^^c;s=b]/1:0)").start())
                .containsExactly(new Step(4, null, null), new Step(2, "a,b^c", null), new Step(1, null, 0));
        assertThat(parse("epubcfi(/6/8[chap^]1]!/4)").spine().getLast()).isEqualTo(new Step(8, "chap]1", null));
        assertThat(parse("epubcfi(/6/8!/4/2[;s=b]/1:0)").start().get(1).id()).isNull();
        assertThat(parse("epubcfi(/6/8!/4/2[a^^;s=b]/1:0)").start().get(1).id()).isEqualTo("a^");
        String id = "a[b](c),d;e^f=g";
        assertThat(EpubCfi.escape(id)).as("as the reader does").isEqualTo("a^[b^]^(c^)^,d^;e^^f^=g");
        assertThat(parse("epubcfi(/6/2!/4[" + EpubCfi.escape(id) + "]/1:0)").start().getFirst().id()).isEqualTo(id);
    }

    /** What Grimmory's reader saves in a book with a fixed layout. */
    @Test
    void oneThatOnlyNamesTheFileIsItsStart() {
        EpubCfi cfi = parse("epubcfi(/6/8)");
        assertThat(cfi.spine()).extracting(Step::index).containsExactly(6, 8);
        assertThat(cfi.start()).isEqualTo(cfi.end()).containsExactly(new Step(0, null, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"epubcfi(/6/8!/4/20:35)", "epubcfi(/6/8!/4/20:0)"})
    void oneWithAnOffsetIntoAnElementIsFromKoreader(String cfi) {
        assertThat(EpubCfi.isFromKoreader(cfi)).isTrue();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"epubcfi(/6/2!/4/2)", "epubcfi(/6/2!/4)", "epubcfi(/6/8!/4/20/1:35)", "epubcfi(/6/2!/4/2[titlepage],,/2)", "epubcfi(/6/8!/4,/20,/24)", "epubcfi(/6/8)", "1738*1@0#5:1%"})
    void grimmorysOwnAreNot(String cfi) {
        assertThat(EpubCfi.isFromKoreader(cfi)).isFalse();
    }

    @Test
    void aLongIdIsRead() {
        String id = "a^]".repeat(50_000);
        assertThat(parse("epubcfi(/6/2!/4[" + id + "]/1:0)").start().getFirst().id()).isEqualTo("a]".repeat(50_000));
        assertThat(EpubCfi.parse("epubcfi(/6/2!/4[" + id + "/1:0)")).isEmpty();
    }

    @Test
    void whatDoesNotSayWhereInTheTextIsReadOver() {
        assertThat(parse("epubcfi(/6/2!/4/2/1:7[,then;s=a])").start().getLast()).isEqualTo(new Step(1, null, 7));
        assertThat(parse("epubcfi(/6/2!/4/2~2.5@50:75)").start().getLast()).isEqualTo(new Step(2, null, null));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "not a cfi",
            "1538849237101*10@1#56325:50.0%", // a Moon+ position that ended up in a real EPUB progress
            "epubcfi()", "epubcfi(/6/8!)", "epubcfi(!/4)x", "epubcfi(/6/8!/4", "epubcfi(/6/8!/x)",
            "epubcfi(/6/8!/4,/2)", "epubcfi(/6/8!/4,/2,/4,/6)", "epubcfi(/6/8!,,)", "epubcfi(/6/8,!/4,!/6)",
            "epubcfi(/6/8!/4/2!/4/2)", // into a file in the file
            "epubcfi(/6/8!/4[open/1:0)", "epubcfi(/6/8!/99999999999999999999)", "epubcfi(/6/8!/4/1:99999999999999999999)"})
    void anythingElseIsNoCfi(String text) {
        assertThat(EpubCfi.parse(text)).isEmpty();
    }

    @Test
    void theStepsBeforeTheFileMayBeMissing() {
        assertThat(parse("epubcfi(!/4)").spine()).isEqualTo(List.of());
    }
}
