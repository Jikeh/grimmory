package org.booklore.service.moonsync;

import org.booklore.model.dto.Annotation;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What can be changed about a highlight on both sides, as Grimmory has it.
 *
 * @param color {@code #RRGGBB}: Grimmory has no opacity
 * @param note  to the letter, also blanks at its end; empty without one
 */
record MoonHighlightContent(String color, String style, String note) {

    private static final String HIGHLIGHT = "highlight";
    private static final Pattern COLOR = Pattern.compile("#[0-9A-Fa-f]{6}");
    /** That of a highlight made without one ({@code AnnotationService}). */
    private static final String DEFAULT_COLOR = "#FFFF00";
    /** As in the phone's own highlights. */
    static final int HIGHLIGHT_OPACITY = 0x77000000;
    /** As Moon+'s own colour for lines ({@code A.underline_color}). */
    private static final int LINE_OPACITY = 0xFF000000;

    static MoonHighlightContent inMoon(MoonAnnotationRecord highlight) {
        return new MoonHighlightContent(String.format(Locale.ROOT, "#%06X", highlight.color() & 0xFFFFFF), style(highlight), highlight.noteText());
    }

    /** Moon+'s four styles, of which a highlight has one ({@code ActivityTxt.doHighlight2}). */
    private static String style(MoonAnnotationRecord highlight) {
        if (isOn(highlight.underline())) {
            return "underline";
        }
        if (isOn(highlight.strikethrough())) {
            return "strikethrough";
        }
        return isOn(highlight.bak()) ? "squiggly" : HIGHLIGHT;
    }

    private static boolean isOn(String flag) {
        return flag.startsWith("1");
    }

    /** As it would come back from Moon+, so that nothing is taken for a change that can't be stored there. */
    static MoonHighlightContent inGrimmory(Annotation annotation) {
        boolean hasColor = annotation.getColor() != null && COLOR.matcher(annotation.getColor()).matches();
        return new MoonHighlightContent(hasColor ? annotation.getColor().toUpperCase(Locale.ROOT) : DEFAULT_COLOR,
                annotation.getStyle() == null ? HIGHLIGHT : annotation.getStyle(),
                annotation.getNote() == null ? "" : MoonAnnotationRecord.noteAsKept(annotation.getNote()));
    }

    /**
     * One of Moon+'s highlights with this content. It keeps its opacity as long as it keeps its style. Moon+ draws highlights over the
     * text, half transparent, and lines in full.
     */
    MoonAnnotationRecord putInto(MoonAnnotationRecord highlight) {
        int opacity = style.equals(style(highlight)) ? highlight.color() & 0xFF000000 : style.equals(HIGHLIGHT) ? HIGHLIGHT_OPACITY : LINE_OPACITY;
        MoonAnnotationRecord changed = highlight.withLook(opacity | Integer.parseInt(color.substring(1), 16),
                flag(style.equals("underline")), flag(style.equals("strikethrough")), flag(style.equals("squiggly")));
        return note.equals(highlight.noteText()) ? changed : changed.withNoteText(note);
    }

    private static String flag(boolean on) {
        return on ? "1" : "0";
    }

    /** With the other's note if this has none. */
    MoonHighlightContent orNoteOf(MoonHighlightContent other) {
        return note.isEmpty() ? withNote(other.note) : this;
    }

    /** This colour and style, with a note. */
    MoonHighlightContent withNote(String other) {
        return new MoonHighlightContent(color, style, other);
    }

    String lookHash() {
        return MoonHighlightKey.hash(color + "\n" + style);
    }

    String noteHash() {
        return MoonHighlightKey.hash(note);
    }
}
