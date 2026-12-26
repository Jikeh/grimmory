package org.booklore.service.moonsync.position.epub;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A novel's length of made-up text, laid out as many bought and converted EPUBs are and Ulysses isn't: something before the
 * first chapter, several chapters in one file, which start at an anchor, nested parts, and a chapter that Moon+ splits.
 * No two sentences are the same, so a passage is only found where it is.
 */
public final class MadeUpEpub {

    private static final int FILES = 6;
    private static final int CHAPTERS_IN_FILE = 4;
    /** In a file of its own, and longer than the 100,000 characters at which Moon+ splits. */
    private static final int LONG_CHAPTER = 13;

    private final Map<String, String> files = new LinkedHashMap<>();
    private final StringBuilder contents = new StringBuilder();
    private int chapter;
    private int sentence;

    private MadeUpEpub() {
    }

    /** Writes {@code book.epub}. */
    public static Path write(Path directory) {
        MadeUpEpub book = new MadeUpEpub();
        book.files.put("title.xhtml", page("<h1>The Made-up Book</h1><p>" + "Printed for the tests, and for nobody else. ".repeat(5) + "</p>"));
        for (int i = 1; i <= FILES; i++) {
            book.addFile("part" + i + ".xhtml", i);
        }
        return TestEpubs.epub(directory, TestEpubs.opf(true, book.files.keySet().toArray(String[]::new)), TestEpubs.ncx(book.contents.toString()), book.files);
    }

    private void addFile(String name, int number) {
        StringBuilder body = new StringBuilder("<p class=\"part\">Part " + number + "</p>");
        for (int i = 0; i < CHAPTERS_IN_FILE; i++) {
            chapter++;
            body.append(chapter("c" + chapter, chapter == LONG_CHAPTER ? 170 : 12));
            contents.append(TestEpubs.navPoint(String.valueOf(chapter), "Chapter " + chapter, name + "#c" + chapter)).append('\n');
        }
        files.put(name, page(body.toString()));
    }

    private String chapter(String id, int paragraphs) {
        StringBuilder text = new StringBuilder("\n<h2 id=\"" + id + "\">Chapter " + chapter + "</h2>\n");
        for (int i = 0; i < paragraphs; i++) {
            text.append(switch (i % 6) {
                case 1 -> "<p>" + sentences(3) + "<br/>" + sentences(3) + "</p>\n";
                case 3 -> "<blockquote><p>" + sentences(2) + "</p><p>" + sentences(3) + "</p></blockquote>\n";
                case 4 -> "<div><p><i>" + sentences(1) + "</i> " + sentences(5) + "</p></div>\n";
                default -> "<p>" + sentences(6) + "</p>\n";
            });
        }
        return text.toString();
    }

    private String sentences(int count) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            sentence++;
            // The number is in it often enough that any 40 characters have one.
            String number = String.valueOf(sentence);
            text.append((switch (sentence % 4) {
                case 0 -> "Sentence {n} is said to be &#8220;the <b>best</b> of {n} them&#8221;, though nobody {n} asked it.\n  ";
                case 1 -> "Sentence {n} walks down to the {n} harbour &amp; back, by the caf\u00E9 {n}, before it is {n} dark. ";
                case 2 -> "Sentence {n} has no&#160;more to say {n} than the one before it &#8212; so {n} it says that {n} again. ";
                default -> "Sentence {n} goes on for a while {n} about the weather, which was {n} fine, and then it {n} stops. ";
            }).replace("{n}", number));
        }
        return text.toString().strip();
    }

    private static String page(String body) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>The Made-up Book</title></head>\n<body>"
                + body + "</body></html>";
    }
}
