package org.booklore.service.moonsync.position.epub;

import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/** What {@code tools/reader-cfi} writes about one spine file or MOBI section, against the text and CFIs made here. */
public final class ReaderCapture {

    private ReaderCapture() {
    }

    /** Whether a capture is of a MOBI book. Its name ends with the book's ({@code alice.azw.json}); an EPUB's doesn't. */
    public static boolean isOfMobi(Path capture) {
        return capture.toString().matches("(?i).*\\.(?:mobi|azw3?)\\.json");
    }

    /**
     * How the reader's texts and CFIs differ from those of {@code text}; empty when they don't.
     *
     * @param cfi      where the CFIs of the file start
     * @param cfisOnly not to compare what is written there
     */
    public static Optional<String> difference(JsonNode captured, ChapterText text, String cfi, boolean cfisOnly) {
        List<String[]> texts = texts(text, cfi);
        for (JsonNode sample : captured.get("texts")) {
            int number = sample.get(0).asInt();
            String[] here = number < texts.size() ? texts.get(number) : new String[] {"nothing", ""};
            if (!here[0].equals(sample.get(1).asString()) || !cfisOnly && !here[1].equals(sample.get(2).asString())) {
                return Optional.of("text " + number + " is " + sample + " in the reader, " + String.join(" ", here) + " here");
            }
        }
        if (texts.size() != captured.get("count").asInt()) {
            return Optional.of(texts.size() + " texts, " + captured.get("count").asInt() + " in the reader");
        }
        return cfisOnly || digest(texts).equals(captured.get("sha256").asString()) ? Optional.empty()
                : Optional.of("another digest than in the reader");
    }

    /** The capture's {@code texts}: every text with anything to see, as the CFI of its first such character and what follows. */
    private static List<String[]> texts(ChapterText text, String fileCfi) {
        ChapterCfi cfi = new ChapterCfi(text);
        List<String[]> texts = new ArrayList<>();
        for (ChapterText.Segment segment : text.segments()) {
            String content = segment.node().getWholeText();
            int shown = 0;
            while (shown < content.length() && isSpace(content.charAt(shown))) {
                shown++;
            }
            if (shown < content.length()) {
                texts.add(new String[] {EpubCfi.write(fileCfi, cfi.point(segment.start() + shown).orElseThrow()),
                        content.substring(shown, Math.min(content.length(), shown + 40))});
            }
        }
        return texts;
    }

    private static boolean isSpace(char c) {
        return String.valueOf(c).matches("[\\s\\p{Z}\uFEFF]");
    }

    private static String digest(List<String[]> texts) {
        StringBuilder all = new StringBuilder();
        texts.forEach(text -> all.append(text[0]).append('\t').append(text[1]).append('\n'));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(all.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
