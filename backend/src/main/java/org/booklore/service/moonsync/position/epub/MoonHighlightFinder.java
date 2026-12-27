package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderSelection;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Where highlights are in a book: Moon+'s, for making them in Grimmory, and those that Grimmory has, to tell which are the
 * same.
 *
 * <p>A highlight comes with its text, so its place is only taken where the book has that text. When it doesn't, because
 * Moon+ showed the book in another way then, or readsync was off by some words, the text says where it is if it is there only
 * once.
 *
 * <p>Not thread-safe, like {@link MoonCfiConverter}.
 */
public final class MoonHighlightFinder {

    public enum Failure {
        /** The book has another text there, and this one nowhere near, or several times. */
        OTHER_TEXT,
        /** Grimmory's reader can't have it: it goes over two files of the book, or its chapter can't be read. */
        NO_PLACE
    }

    /** One of both is null. */
    public record Found(@Nullable ReaderSelection place, @Nullable Failure failure) {
    }

    private final MoonCfiConverter converter;
    private final Map<Integer, HighlightText> sections = new HashMap<>();

    public MoonHighlightFinder(MoonCfiConverter converter) {
        this.converter = converter;
    }

    public Found find(MoonAnnotationRecord highlight) {
        String shown = converter.textInMoon(highlight.chapter(), highlight.split()).orElse(null);
        if (shown == null) {
            return new Found(null, Failure.NO_PLACE);
        }
        String text = highlight.highlightedText();
        if (isAt(highlight, shown)) {
            return found(highlight, (int) highlight.offset(), highlight.length());
        }
        int only = onlyOccurrence(text, shown);
        return only < 0 ? new Found(null, Failure.OTHER_TEXT) : found(highlight, only, text.length());
    }

    private static boolean isAt(MoonAnnotationRecord highlight, String shown) {
        long end = highlight.offset() + highlight.length();
        return highlight.offset() >= 0 && highlight.length() > 0 && end <= shown.length()
                && isSameText(shown.substring((int) highlight.offset(), (int) end), highlight.highlightedText());
    }

    private Found found(MoonAnnotationRecord highlight, int offset, int length) {
        return converter.toSelection(highlight.chapter(), highlight.split(), offset, length)
                .map(place -> new Found(isSameText(converter.textOf(place), highlight.highlightedText()) ? place : place.inexact(), null))
                .orElse(new Found(null, Failure.NO_PLACE));
    }

    /**
     * The passage of a highlight that Grimmory has: that of its CFI, unless the book has another text there and this one only once
     * in the same file.
     */
    public Optional<ReaderSelection> find(String cfi, String text) {
        Optional<ReaderSelection> named = converter.selection(cfi);
        if (named.filter(place -> isSameText(converter.textOf(place), text)).isPresent()) {
            return named;
        }
        return converter.sectionOf(cfi).flatMap(section -> onlyPassage(cfi, section, text)).or(() -> named);
    }

    private Optional<ReaderSelection> onlyPassage(String cfi, int section, String text) {
        return converter.sectionText(section).flatMap(whole -> {
            HighlightText visible = sections.computeIfAbsent(section, _ -> HighlightText.of(whole));
            String wanted = HighlightText.key(text);
            int only = onlyOccurrence(wanted, visible.visible());
            return only < 0 ? Optional.empty()
                    : Optional.of(new ReaderSelection(cfi, section, visible.placeOf(only), visible.placeOf(only + wanted.length() - 1) + 1, true));
        });
    }

    /** Negative when it isn't there, or several times. */
    private static int onlyOccurrence(String text, String whole) {
        int first = text.isEmpty() ? -1 : whole.indexOf(text);
        return first >= 0 && whole.indexOf(text, first + 1) < 0 ? first : -1;
    }

    private static boolean isSameText(String a, String b) {
        return HighlightText.key(a).equals(HighlightText.key(b));
    }
}
