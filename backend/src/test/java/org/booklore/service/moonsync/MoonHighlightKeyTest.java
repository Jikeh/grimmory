package org.booklore.service.moonsync;

import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * readsync's {@code tests/unit/test_identity.py}, as far as it is about keys; what it has about texts is in {@code HighlightTextTest}.
 * Its keys of highlights in PDFs have no counterpart, and a key is only used within one book here.
 */
class MoonHighlightKeyTest {

    private static MoonAnnotationRecord highlight(String id, int chapter, int split, long offset, int length, String text) {
        return MoonAnnotationFile.parseText(String.join("\n", "1000", "indent:true", "trim:true", "#", id, "Book", "/a.epub", "/a.epub",
                "" + chapter, "" + split, "" + offset, "" + length, "1996532479", "1700000000000", "", "", text, "0", "0", "0", "")).records().getFirst();
    }

    private static MoonHighlightKey key(int chapter, int split, long offset, String text) {
        return MoonHighlightKey.of(highlight("1", chapter, split, offset, text.length(), text));
    }

    @Test
    void epubIdentityKeyStableAcrossReparses() {
        assertThat(key(9, 0, 10202, "Some highlighted text")).isEqualTo(key(9, 0, 10202, "Some highlighted text"));
    }

    @Test
    void epubIdentityKeyIgnoresMoonplusRunningCounter() {
        assertThat(MoonHighlightKey.of(highlight("1", 9, 0, 10202, 4, "text"))).isEqualTo(MoonHighlightKey.of(highlight("77", 9, 0, 10202, 4, "text")));
    }

    @Test
    void epubIdentityKeyDiffersForDifferentOffset() {
        assertThat(key(9, 0, 10202, "text")).isNotEqualTo(key(9, 0, 99999, "text"));
    }

    @Test
    void identityKeyNormalizesBrWithoutMutatingInput() {
        MoonAnnotationRecord highlight = highlight("1", 0, 0, 0, 1, "<BR>hi<BR>");
        assertThat(MoonHighlightKey.of(highlight)).isEqualTo(key(0, 0, 0, "hi"));
        assertThat(highlight.text()).isEqualTo("<BR>hi<BR>");
    }

    /** Its hash is in the database: were it another one for the same text some day, highlights known since long would be new ones. */
    @Test
    void staysTheSameForever() {
        assertThat(key(0, 0, 0, "One.<BR>\u2500\u2500\u2500<BR>Two").textHash()).isEqualTo(MoonHighlightKey.hash("one.\u2500\u2500\u2500two"));
        assertThat(key(0, 0, 0, "Some highlighted text.").textHash()).isEqualTo(MoonHighlightKey.hash("somehighlightedtext"));
    }

    /** Not in readsync, which leaves out the part of the chapter. */
    @Test
    void differsForAnotherPartOfTheChapterAndAnotherText() {
        assertThat(key(9, 1, 10202, "text")).isNotEqualTo(key(9, 0, 10202, "text"));
        assertThat(key(9, 0, 10202, "text and more")).isNotEqualTo(key(9, 0, 10202, "text"));
    }
}
