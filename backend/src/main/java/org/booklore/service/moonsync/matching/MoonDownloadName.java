package org.booklore.service.moonsync.matching;

import org.booklore.model.enums.BookFileType;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The name that Moon+ gives a file it downloads from Grimmory's OPDS catalog: the title and the authors, whatever the file is called
 * here. By 10.8's {@code NetBookInfo.getDownloadTo}, {@code T.deleteSpecialChar} and {@code OpdsEntries.XmlHandler}; the same in 11.0.
 */
public final class MoonDownloadName {

    /** {@code T.deleteSpecialChar}. Full stop, hyphen and underscore stay. */
    private static final Pattern SPECIAL = Pattern.compile("[\"`~!@#$%^&*()+=|{}':;,\\[\\]<>/?！￥…（）—【】‘；：”“’。，、？]");
    /** What the feed has an entity for, and line breaks: Moon+'s parser gives the text in parts there, and each is trimmed. */
    private static final Pattern PART_ENDS = Pattern.compile("[&<>\"'\\r\\n]");
    /** Moon+ cuts a longer name, extension not counted, and adds a random number from 0 to 99. */
    private static final int LONGEST = 100;
    private static final Pattern CUT = Pattern.compile("\\A(.{" + LONGEST + "})\\d{1,2}(\\.[^.]*)\\z", Pattern.DOTALL);

    private MoonDownloadName() {
    }

    /**
     * As far as it is {@link #known}.
     *
     * @param authors in the feed's order
     * @return empty without a title, and for a format that Moon+ can't download as what it is: it takes an AZW3 for a DjVu file, by the
     *         type in the feed
     */
    public static Optional<String> of(@Nullable String title, List<String> authors, BookFileType type) {
        String extension = switch (type) {
            case EPUB -> ".epub";
            case MOBI -> ".mobi";
            case PDF -> ".pdf";
            default -> null;
        };
        if (extension == null || title == null || title.isBlank()) {
            return Optional.empty();
        }
        String author = authors.stream().map(MoonDownloadName::asParsed).collect(Collectors.joining()).trim();
        String name = SPECIAL.matcher(asParsed(title).trim() + " - " + author).replaceAll("").trim();
        return Optional.of((name.length() > LONGEST ? name.substring(0, LONGEST) : name) + extension);
    }

    private static String asParsed(String text) {
        return PART_ENDS.splitAsStream(text).map(String::trim).collect(Collectors.joining());
    }

    /** What Grimmory can know of the name of a file on the phone, if that is one of these: a long one without its random number. */
    public static String known(String moonFileName) {
        return CUT.matcher(moonFileName).replaceFirst("$1$2");
    }

    /** Whether a {@link #known} name is the whole one. One that is just as long as Moon+ allows is taken for a cut one. */
    public static boolean isWhole(String known) {
        return known.lastIndexOf('.') < LONGEST;
    }
}
