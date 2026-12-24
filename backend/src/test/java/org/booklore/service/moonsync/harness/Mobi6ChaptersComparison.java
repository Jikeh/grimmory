package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.position.epub.ChapterCfi;
import org.booklore.service.moonsync.position.epub.ChapterText;
import org.booklore.service.moonsync.position.epub.EpubCfi;
import org.booklore.service.moonsync.position.epub.EpubContentException;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonChapterAssembly;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.epub.NavPoint;
import org.booklore.service.moonsync.position.mobi.MobiBook;
import org.booklore.service.moonsync.position.mobi.MobiContentException;
import org.booklore.service.moonsync.position.mobi.SyncedMobi;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.CharacterCodingException;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.IntStream;

/**
 * Comparison {@code mobi6-chapters}: where the chapters of a MOBI6 book start in Grimmory's reader, by readsync and by
 * {@link MoonCfiConverter}. Reference side: {@code reference/harness/mobi6_chapters.py}.
 */
final class Mobi6ChaptersComparison implements HarnessComparison {

    private static final int SAMPLES = 12;
    private static final int TEXT_LENGTH = 30;
    private static final int FRONT_MATTER = -1;
    /** Of a book that Grimmory's reader can open. */
    private static final String INVALID = "what Moon+ has of it isn't known";

    @Override
    public String name() {
        return "mobi6-chapters";
    }

    @Override
    public JsonNode run(HarnessInput input) {
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        try {
            if (MobiBook.read(input.path()).format() != MobiBook.Format.MOBI6) {
                return out.put(JsonDiff.ERROR, "not what readsync reads");
            }
            SyncedMobi book;
            try {
                book = SyncedMobi.read(input.path());
            } catch (MobiContentException e) {
                return out.put(JsonDiff.ERROR, hasInvalidBytes(e) ? INVALID : e.getMessage());
            }
            List<NavPoint> navPoints = book.moonFiles().navPoints().orElse(List.of());
            if (navPoints.isEmpty()) {
                return out.put(JsonDiff.ERROR, "no table of contents");
            }
            chapters(out, book, navPoints);
        } catch (MobiContentException e) {
            return out.put(JsonDiff.ERROR, e.getMessage());
        }
        return out;
    }

    /** Whether that is why a book is refused, and nothing else. */
    private static boolean hasInvalidBytes(MobiContentException e) {
        return e.getCause() instanceof EpubContentException unread && unread.getCause() instanceof CharacterCodingException;
    }

    private static void chapters(ObjectNode out, SyncedMobi book, List<NavPoint> navPoints) {
        MoonChapterAssembly assembly = MoonChapterAssembly.of(book.moonFiles());
        int count = (int) IntStream.iterate(0, i -> assembly.chapter(i).isPresent(), i -> i + 1).count();
        int frontMatter = count - navPoints.size();
        ArrayNode order = out.putArray("order");
        IntStream.range(0, frontMatter).forEach(_ -> order.add(FRONT_MATTER));
        // Of several chapters that start at the same place, the last one has the text.
        NavigableMap<Integer, Integer> chapterAt = new TreeMap<>();
        for (int i = 0; i < navPoints.size(); i++) {
            int place = Integer.parseInt(navPoints.get(i).fragment());
            order.add(place);
            chapterAt.put(place, i + frontMatter);
        }
        MoonCfiConverter converter = new MoonCfiConverter(book, MoonRenderMode.DEFAULT);
        ArrayNode chapters = out.putArray("chapters");
        for (int place : samples(List.copyOf(chapterAt.keySet()))) {
            ObjectNode chapter = chapters.addObject().put("filepos", place);
            converter.toCfi(chapterAt.get(place), 0, 0).flatMap(at -> EpubCfi.parse(at.cfi())).ifPresent(cfi -> {
                int section = cfi.spine().getLast().index() / 2 - 1;
                chapter.put("section", section).put("text", textFrom(book.section(section).orElseThrow().text(), cfi));
            });
        }
    }

    /** As the reference side takes them. */
    private static List<Integer> samples(List<Integer> places) {
        return places.size() <= SAMPLES ? places
                : IntStream.range(0, SAMPLES).mapToObj(i -> places.get(i * (places.size() - 1) / (SAMPLES - 1))).toList();
    }

    private static String textFrom(ChapterText text, EpubCfi cfi) {
        int from = new ChapterCfi(text).offset(cfi.start()).orElseThrow();
        StringBuilder rest = new StringBuilder();
        for (ChapterText.Segment segment : text.segments()) {
            if (segment.end() > from && rest.length() < TEXT_LENGTH) {
                rest.append(segment.node().getWholeText().substring(Math.max(0, from - segment.start()))
                        .replaceAll("[\\s\\u000B\\u00A0\\uFEFF\\u2028\\u2029\\p{Zs}]+", ""));
            }
        }
        return rest.substring(0, Math.min(TEXT_LENGTH, rest.length()));
    }

    @Override
    public Optional<String> exemption(HarnessInput input, JsonNode reference, JsonNode java) {
        return !JsonDiff.isError(reference) && java.path(JsonDiff.ERROR).asString("").equals(INVALID)
                ? Optional.of("bytes that are no characters: what Moon+ makes of them isn't known, so Java gives no positions")
                : Optional.empty();
    }

    @Override
    public Map<String, String> ignoredFields(HarnessInput input, JsonNode reference, JsonNode java) {
        Map<String, String> ignored = new TreeMap<>();
        if (JsonDiff.isError(reference) || JsonDiff.isError(java)) {
            return ignored;
        }
        if (isRenumbered(reference.get("order"), java.get("order"))) {
            ignored.put("/order", "Moon+ counts the text before the first chapter, and chapters inside others in the order of the contents");
        }
        for (int i = 0; i < reference.get("chapters").size(); i++) {
            JsonNode theirs = reference.get("chapters").get(i);
            JsonNode ours = java.path("chapters").path(i);
            String at = "/chapters/" + i;
            ignored.put(at + "/atPlace", "says how exact readsync is");
            if (ours.path("section").isMissingNode() && theirs.get("text").asString().isEmpty()) {
                ignored.put(at, "nothing but a picture: Java's CFIs are places in text");
            } else if (theirs.get("atPlace").isNull() && !theirs.get("text").equals(ours.path("text"))) {
                ignored.put(at + "/text", "readsync can't find the place in the section and gives its start");
            } else if (theirs.get("atPlace").equals(ours.path("text"))) {
                ignored.put(at + "/text", "readsync gives the start of the element that the place is in");
            }
        }
        return ignored;
    }

    /** Whether both have the same chapters, but not under the same numbers. */
    private static boolean isRenumbered(JsonNode theirs, JsonNode ours) {
        return !theirs.equals(ours) && sorted(theirs).equals(sorted(ours));
    }

    private static List<Integer> sorted(JsonNode order) {
        return order.valueStream().map(JsonNode::asInt).filter(place -> place != FRONT_MATTER).sorted().toList();
    }
}
