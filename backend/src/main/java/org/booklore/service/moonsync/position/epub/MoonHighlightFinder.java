package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPassage;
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
        /** The other side can't have it: it goes over two files of the book, or two parts of Moon+'s, or no places are known in its chapter. */
        NO_PLACE
    }

    /** One of both is null. */
    public record Found(@Nullable ReaderSelection place, @Nullable Failure failure) {
    }

    /** One of both is null. */
    public record FoundInMoon(@Nullable MoonPassage passage, @Nullable Failure failure) {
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
        if (isAt(highlight, shown)) {
            Found found = found(highlight, (int) highlight.offset(), highlight.length());
            // Where Moon+'s text isn't certain, a short one can be there by chance.
            boolean certain = converter.isCertainInMoon(highlight.chapter(), highlight.split(), (int) highlight.offset() + highlight.length() - 1)
                    || onlyPlace(highlight.highlightedText(), shown).isPresent();
            return certain || found.place() == null ? found : new Found(found.place().inexact(), null);
        }
        return onlyPlace(highlight.highlightedText(), shown).map(range -> found(highlight, range.start(), range.end() - range.start()))
                .orElseGet(() -> new Found(null, Failure.OTHER_TEXT));
    }

    /** @param end after its last character */
    private record Range(int start, int end) {
    }

    /** Going by what can be seen: an older version of Moon+ had other blanks and line breaks between paragraphs. */
    private static Optional<Range> onlyPlace(String text, String shown) {
        int only = onlyOccurrence(text, shown);
        return only >= 0 ? Optional.of(new Range(only, only + text.length())) : onlyPlace(HighlightText.of(text).visible(), HighlightText.of(shown));
    }

    private static Optional<Range> onlyPlace(String visible, HighlightText whole) {
        int only = onlyOccurrence(visible, whole.visible());
        return only < 0 ? Optional.empty() : Optional.of(new Range(whole.placeOf(only), whole.placeOf(only + visible.length() - 1) + 1));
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
     * in the same file. Empty where the book has no certain places.
     */
    public Optional<ReaderSelection> find(String cfi, String text) {
        Optional<ReaderSelection> named = converter.selection(cfi);
        if (named.filter(place -> isSameText(converter.textOf(place), text)).isPresent()) {
            return named;
        }
        return converter.sectionWithPlacesOf(cfi).flatMap(section -> onlyPassage(cfi, section, text)).or(() -> named);
    }

    /**
     * Where Moon+ has a highlight of Grimmory's. Only where it shows the same text: a highlight on other words would be wrong there, and
     * come back as another one. Text in between that is hidden doesn't count: the reader has it in what someone selects, but shows it as little.
     */
    public FoundInMoon findInMoon(String cfi, String text) {
        ReaderSelection place = find(cfi, text).orElse(null);
        if (place == null) {
            return new FoundInMoon(null, Failure.NO_PLACE);
        }
        boolean asInReader = isSameText(converter.textOf(place), text);
        MoonPassage passage = converter.toMoon(place).orElse(null);
        if (passage == null) {
            return new FoundInMoon(null, asInReader ? Failure.NO_PLACE : Failure.OTHER_TEXT);
        }
        // One that was made on the phone has Moon+'s text.
        boolean asInMoon = isSameText(passage.text(), text);
        return asInReader && asInMoon || (asInReader || asInMoon) && converter.isAllThatIsShownOf(place, passage) ? new FoundInMoon(passage, null)
                : new FoundInMoon(null, Failure.OTHER_TEXT);
    }

    /** What the reader has there, also what neither app shows. */
    public String textInReader(ReaderSelection place) {
        return converter.textOf(place);
    }

    private Optional<ReaderSelection> onlyPassage(String cfi, int section, String text) {
        return converter.sectionText(section).flatMap(whole -> {
            HighlightText visible = sections.computeIfAbsent(section, _ -> HighlightText.of(whole));
            return onlyPlace(HighlightText.key(text), visible).map(range -> new ReaderSelection(cfi, section, range.start(), range.end(),
                    converter.isCertainInReader(section)));
        });
    }

    /** Negative when it isn't there, or several times. */
    private static int onlyOccurrence(String text, String whole) {
        int first = text.isEmpty() ? -1 : whole.indexOf(text);
        return first >= 0 && whole.indexOf(text, first + 1) < 0 ? first : -1;
    }

    /** Where there is nothing but lines, they have to be the same. */
    private static boolean isSameText(String a, String b) {
        String key = HighlightText.key(a);
        return key.equals(HighlightText.key(b)) && (!key.isEmpty() || HighlightText.keyInMoon(a).equals(HighlightText.keyInMoon(b)));
    }
}
