package org.booklore.service.moonsync.position.mobi;

/**
 * Goes through a decoded text and says which of its characters is at which byte. It only goes forward: each place asked for
 * is at or after the last one. Where the bytes weren't valid it is wrong, since they can't be told from the text.
 */
final class TextBytes {

    private final String text;
    private final MobiTextDecoder encoding;
    private int character;
    private int position;

    TextBytes(String text, MobiTextDecoder encoding) {
        this.text = text;
        this.encoding = encoding;
    }

    /** The character that starts at a byte, or the first one after it; the text's length past its end. */
    int characterAt(int bytePosition) {
        while (position < bytePosition && character < text.length()) {
            next();
        }
        return character;
    }

    /** The byte at which a character starts. */
    int positionOf(int characterIndex) {
        while (character < characterIndex) {
            next();
        }
        return position;
    }

    private void next() {
        position += encoding.length(text.charAt(character));
        character++;
    }
}
