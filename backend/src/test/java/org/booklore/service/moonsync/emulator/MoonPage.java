package org.booklore.service.moonsync.emulator;

import org.jspecify.annotations.Nullable;

/**
 * A page on Moon+'s screen. Moon+'s layout isn't emulated, so whoever turns the page says where it starts.
 *
 * @param chapter          Moon+'s chapter index; 0 for a PDF
 * @param split            chunk within the chapter; 0 for a PDF
 * @param offset           rendered-text offset of the first visible character; for a PDF, the 0-based page
 * @param percent          how far into the book the page is, 0 to 100; 100 only at the end of the book
 * @param secondLineOffset offset of the page's second line, for {@link MoonSettings#largeLineSpacing()}
 * @param scrollY          scroll offset, for {@link MoonSettings#webView()}; -1 in a book whose scroll offset was never saved
 */
public record MoonPage(int chapter, int split, long offset, double percent, @Nullable Long secondLineOffset, int scrollY) {

    public static MoonPage of(int chapter, int split, long offset, double percent) {
        return new MoonPage(chapter, split, offset, percent, null, 0);
    }

    /** A PDF page; {@code page} is 0-based and {@code percent} is (page + 1) / pages, as the device writes it. */
    public static MoonPage pdf(int page, int pages) {
        return of(0, 0, page, 100.0 * (page + 1) / pages);
    }

    /** The page with another start, which says nothing about its second line. */
    MoonPage withOffset(long newOffset) {
        return new MoonPage(chapter, split, newOffset, percent, null, scrollY);
    }

    public MoonPage withSecondLineOffset(long newSecondLineOffset) {
        return new MoonPage(chapter, split, offset, percent, newSecondLineOffset, scrollY);
    }

    public MoonPage withScrollY(int newScrollY) {
        return new MoonPage(chapter, split, offset, percent, secondLineOffset, newScrollY);
    }

    boolean isInSameChunkAs(MoonPage other) {
        return chapter == other.chapter && split == other.split;
    }

    /** Whether this is a chapter's first page. Its offset is 1 when the chapter opens with an image. */
    boolean startsChapter() {
        return split == 0 && offset <= 1;
    }
}
