package org.booklore.service.moonsync;

import org.booklore.model.dto.Annotation;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;

import java.util.Locale;

/**
 * What can be changed about a highlight on both sides, as Grimmory has it.
 *
 * @param color {@code #RRGGBB}: Grimmory has no opacity
 * @param note  to the letter, also blanks at its end; empty without one
 */
record MoonHighlightContent(String color, String style, String note) {

    private static final String HIGHLIGHT = "highlight";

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

    static MoonHighlightContent inGrimmory(Annotation annotation) {
        return new MoonHighlightContent(annotation.getColor() == null ? "" : annotation.getColor().toUpperCase(Locale.ROOT),
                annotation.getStyle() == null ? HIGHLIGHT : annotation.getStyle(), annotation.getNote() == null ? "" : annotation.getNote());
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
