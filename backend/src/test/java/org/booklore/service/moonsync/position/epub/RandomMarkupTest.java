package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pages of the reader in small books made of what is seldom next to each other in real ones: pictures, hidden text, blanks and players, with chapters that start
 * anywhere. Each page has to lead to the first thing that Moon+ shows from there on. What that is goes by how the book was made, not by the converter.
 */
class RandomMarkupTest {

    private static final int BOOKS = 1500;
    private static final int MOST_ELEMENTS = 9;
    private static final String OWN_LINE = "style=\"display:block\"";
    private static final String HIDDEN = "style=\"display:none\"";
    private static final String PICTURE = "#";
    /** Moon+ has the same character for one as for a picture. The reader doesn't say what is in it, so a page can also be at what comes after it. */
    private static final String PLAYER = "#player";

    /**
     * @param shown what Moon+ shows of it, in this order: texts, {@link #PICTURE} and {@link #PLAYER}
     * @param end   the steps to its end, as the reader gives them for a page that ends with it; empty when it shows nothing
     */
    private record Element(String html, List<String> shown, String end) {
    }

    /** What a chapter shows, with the element that each is from. */
    private record Shown(int file, int element, String what) {
    }

    @Test
    void aPageStartsWithTheFirstThingThatIsShownFromThereOn(@TempDir Path directory) throws Exception {
        List<String> wrong = new ArrayList<>();
        int pages = 0;
        // Not the number of the book: from small numbers, the first ones that are drawn are nearly the same.
        Random seeds = new Random(1);
        for (int i = 1; i <= BOOKS; i++) {
            pages += check(new Random(seeds.nextLong()), Files.createDirectory(directory.resolve(String.valueOf(i))), "book " + i, wrong);
        }
        assertThat(wrong).as("of %d pages", pages).isEmpty();
        assertThat(pages).isGreaterThan(3 * BOOKS);
    }

    private static int check(Random random, Path directory, String name, List<String> wrong) {
        List<List<Element>> files = new ArrayList<>();
        Map<String, String> written = new LinkedHashMap<>();
        StringBuilder toc = new StringBuilder();
        List<List<Shown>> chapters = new ArrayList<>();
        String between = List.of("", "", " ", "\n").get(random.nextInt(4));
        int filesOfBook = 1 + random.nextInt(3);
        for (int file = 0; file < filesOfBook; file++) {
            List<Element> elements = new ArrayList<>();
            StringBuilder body = new StringBuilder(between);
            // Moon+ leaves out what a file has before its first chapter. Without one, the file goes on with the last chapter.
            boolean hasChapters = file == 0 || random.nextBoolean();
            int elementsOfFile = 1 + random.nextInt(MOST_ELEMENTS);
            for (int i = 0; i < elementsOfFile; i++) {
                String id = "f" + file + "e" + i;
                Element element = element(random, id);
                if (hasChapters && (i == 0 || random.nextInt(4) == 0)) {
                    chapters.add(new ArrayList<>());
                    toc.append(TestEpubs.navPoint(String.valueOf(chapters.size()), "Chapter " + chapters.size(), file + ".xhtml" + (i == 0 ? "" : "#" + id)));
                }
                int number = i;
                int inFile = file;
                element.shown().forEach(what -> chapters.getLast().add(new Shown(inFile, number, what)));
                body.append(element.html().replaceFirst(">", " id=\"" + id + "\">")).append(between);
                elements.add(element);
            }
            files.add(elements);
            written.put(file + ".xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title></head><body>" + body + "</body></html>");
        }
        Path book = TestEpubs.epub(directory, TestEpubs.opf(true, written.keySet().toArray(String[]::new)), TestEpubs.ncx(toc.toString()), written);
        MoonChapterAssembly assembly = MoonChapterAssembly.of(EpubPackage.read(book));
        // Moon+ makes other chapters of a book whose table of contents has a single entry.
        if (chapters.size() == 1 || assembly.unsupportedReason().isPresent()) {
            return 0;
        }
        MoonCfiConverter converter = new MoonCfiConverter(EpubPackage.read(book), MoonRenderMode.DEFAULT);
        Map<Shown, String> places = placesInReader(converter, chapters, name + "%n%s%n%s".formatted(written, toc), wrong);
        int pages = 0;
        for (int file = 0; file < files.size(); file++) {
            for (int element = 0; element < files.get(file).size(); element++) {
                int from = element;
                int inFile = file;
                List<Shown> next = chapters.stream().flatMap(List::stream).filter(shown -> shown.file() == inFile && shown.element() >= from).toList();
                int first = IntStream.range(0, next.size()).filter(i -> !next.get(i).what().equals(PLAYER)).findFirst().orElse(-1);
                if (first < 0) {
                    continue; // nothing but blanks up to the end of the file
                }
                String cfi = "epubcfi(/6/%d!/4,/%d,/%d)".formatted(2 * file + 2, 2 * element + 2, 2 * files.get(file).size());
                pages++;
                MoonPoint point = converter.startInMoon(cfi, MoonCfiConverter.NO_CHAPTER).orElse(null);
                Shown there = point == null ? null : shownAt(converter, chapters, point);
                for (int to = element; to < files.get(file).size(); to++) {
                    String end = files.get(file).get(to).end();
                    int last = to;
                    String page = "epubcfi(/6/%d!/4,/%d,/%d%s)".formatted(2 * file + 2, 2 * element + 2, 2 * to + 2, end);
                    chapters.stream().flatMap(List::stream).filter(shown -> !end.isEmpty() && shown.file() == inFile && places.get(shown) != null
                            && converter.covers(page, places.get(shown)) != (shown.element() >= from && shown.element() <= last))
                            .forEach(shown -> wrong.add("%s: whether %s has %s (%s)%n%s%n%s".formatted(name, page, places.get(shown), shown, written, toc)));
                    // And the page that someone was on before, or is on now.
                    for (int other = 0; other < files.get(file).size() && !end.isEmpty(); other++) {
                        if (files.get(file).get(other).shown().equals(List.of(PLAYER))) {
                            continue;
                        }
                        String otherPage = "epubcfi(/6/%d!/4,/%d,/%d%s)".formatted(2 * file + 2, 2 * other + 2, 2 * other + 2, files.get(file).get(other).end());
                        if (!files.get(file).get(other).end().isEmpty() && converter.covers(page, otherPage) != (other >= from && other <= last)) {
                            wrong.add("%s: whether %s has the start of %s%n%s%n%s".formatted(name, page, otherPage, written, toc));
                        }
                    }
                }
                if (next.subList(0, first + 1).stream().noneMatch(shown -> shown == there)) {
                    wrong.add("%s: %s is at %s (%s), not at %s in \"%s\"%n%s%n%s".formatted(name, cfi, there, point, next.get(first),
                            point == null ? "" : converter.textInMoon(point.chapter(), point.split()).orElseThrow(), written, toc));
                }
            }
        }
        return pages;
    }

    /** The other way round: whatever comes first on Moon+'s page leads to its element, and from there back to where it was. */
    private static Map<Shown, String> placesInReader(MoonCfiConverter converter, List<List<Shown>> chapters, String book, List<String> wrong) {
        Map<Shown, String> places = new IdentityHashMap<>();
        for (int chapter = 0; chapter < chapters.size(); chapter++) {
            String text = converter.textInMoon(chapter, 0).orElse("");
            int at = 0;
            for (Shown shown : chapters.get(chapter)) {
                String what = shown.what().startsWith(PICTURE) ? "\uFFFC" : shown.what();
                int found = text.indexOf(what, at);
                // Also from the line breaks and the lines that Moon+ has before it: a page can start with one of them.
                for (int from = at; from <= found && !shown.what().equals(PLAYER); from++) {
                    String cfi = converter.toCfi(chapter, 0, from).map(ReaderPosition::cfi).orElse(null);
                    if (cfi == null || !cfi.matches("epubcfi\\(/6/%d!/4/%d\\[.*".formatted(2 * shown.file() + 2, 2 * shown.element() + 2))
                            || shownAt(converter, chapters, converter.startInMoon(cfi, MoonCfiConverter.NO_CHAPTER).orElseThrow()) != shown) {
                        wrong.add("%d@0#%d, %s, is at %s in \"%s\", %s".formatted(chapter, from, shown, cfi, text, book));
                    } else if (from == found) {
                        places.put(shown, cfi);
                    }
                }
                at = found + what.length();
            }
        }
        return places;
    }

    private static Element element(Random random, String id) {
        String text = "Text" + id + ".";
        String picture = "<img src=\"" + id + ".png\" " + OWN_LINE + "/>";
        return switch (random.nextInt(20)) {
            case 0, 1 -> new Element("<div>" + picture + "</div>", List.of(PICTURE), "/2");
            case 2 -> new Element("<div>" + picture + picture + "</div>", List.of(PICTURE, PICTURE), "/4");
            case 3 -> new Element("<p " + HIDDEN + ">Hidden</p>", List.of(), "");
            case 4 -> new Element("<div " + HIDDEN + ">" + picture + "</div>", List.of(), "");
            case 5 -> new Element("<p> </p>", List.of(), "");
            case 6 -> new Element("<p><span " + HIDDEN + ">Hidden</span>" + text + "</p>", List.of(text), "/3:" + text.length());
            case 7 -> new Element("<p><span " + HIDDEN + ">Hidden</span>" + picture + "</p>", List.of(PICTURE), "/4");
            case 8 -> new Element("<div><audio src=\"" + id + ".mp3\"></audio></div>", List.of(PLAYER), "/2");
            case 9 -> new Element("<div>" + picture + "<p>" + text + "</p></div>", List.of(PICTURE, text), "/4/1:" + text.length());
            case 10 -> new Element("<p>" + picture.replace(OWN_LINE, "") + text + "</p>", List.of(PICTURE, text), "/3:" + text.length());
            case 11 -> new Element("<p>" + text + picture.replace(OWN_LINE, "") + " More" + text + "</p>", List.of(text, PICTURE, "More" + text), "/3:" + (" More" + text).length());
            case 12 -> new Element("<div><svg xmlns=\"http://www.w3.org/2000/svg\"><image href=\"" + id + ".png\"/></svg></div>", List.of(PICTURE), "/2/2");
            case 13 -> new Element("<div><hr/></div>", List.of(), "");
            case 14 -> new Element("<div></div>", List.of(), "");
            case 15 -> new Element("<table><tr><td>" + text + "</td><td>" + picture + "</td></tr></table>", List.of(text, PICTURE), "/2/4/2");
            // Not as the first element of a chapter: Moon+'s parser takes that for the root, and then hides all of the chapter.
            case 16 -> new Element("<div><aside xmlns:epub=\"http://www.idpf.org/2007/ops\" epub:type=\"footnote\"><p>" + picture + "Note</p></aside></div>", List.of(), "");
            case 17 -> new Element("<ul " + HIDDEN + "><li>" + picture + "</li></ul>", List.of(), "");
            case 18 -> new Element("<div><!-- " + picture + " --></div>", List.of(), "");
            default -> new Element("<p>" + text + "</p>", List.of(text), "/1:" + text.length());
        };
    }

    /** What comes first from a place on the phone on. */
    private static Shown shownAt(MoonCfiConverter converter, List<List<Shown>> chapters, MoonPoint point) {
        String text = converter.textInMoon(point.chapter(), point.split()).orElseThrow();
        int at = 0;
        for (Shown shown : chapters.get(point.chapter())) {
            String what = shown.what().startsWith(PICTURE) ? "\uFFFC" : shown.what();
            at = text.indexOf(what, at);
            assertThat(at).as("%s in \"%s\"", shown, text).isNotNegative();
            if (at >= point.offset()) {
                return shown;
            }
            at += what.length();
        }
        return null;
    }
}
