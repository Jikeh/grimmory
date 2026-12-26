package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** What the scenarios compare the two sides by has to notice when they are apart. */
class PassagesTest {

    /** Where page 13 of XII starts on the phone ({@code device/ulysses.json}), and in the reader. */
    private static final int PAGE_13 = 24956;

    private final Passages passages = Passages.of(TestEpubs.resource("moonsync/books/ulysses.epub"));
    private final String cfi = new MoonCfiConverter(EpubPackage.read(TestEpubs.resource("moonsync/books/ulysses.epub")), MoonRenderMode.DEFAULT)
            .toCfi(15, 0, PAGE_13).orElseThrow().cfi();

    @Test
    void findsThePassageWhereItIs() {
        assertThat(passages.distance(cfi, 15, 0, PAGE_13, 0)).hasValue(0);
        assertThat(passages.inReader(cfi)).isEqualTo(passages.onPhone(15, 0, PAGE_13)).hasSize(40);
    }

    @Test
    void saysHowFarAwayItIs() {
        assertThat(passages.distance(cfi, 15, 0, PAGE_13 + 45, 60)).hasValue(-45);
        assertThat(passages.distance(cfi, 15, 0, PAGE_13 - 45, 60)).hasValue(45);
    }

    @Test
    void doesNotFindItAnywhereElse() {
        assertThat(passages.distance(cfi, 15, 0, PAGE_13 + 1, 0)).isEmpty();
        assertThat(passages.distance(cfi, 15, 0, PAGE_13 + 70, 60)).isEmpty();
        assertThat(passages.distance(cfi, 14, 0, PAGE_13, 60)).isEmpty();
    }
}
