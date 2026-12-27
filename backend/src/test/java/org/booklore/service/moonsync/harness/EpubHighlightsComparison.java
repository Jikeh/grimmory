package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.position.epub.ChapterCfi;
import org.booklore.service.moonsync.position.epub.ChapterText;
import org.booklore.service.moonsync.position.epub.EpubCfi;
import org.booklore.service.moonsync.position.epub.EpubContentException;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderSelection;
import org.booklore.service.moonsync.position.epub.MoonChapterAssembly;
import org.booklore.service.moonsync.position.epub.MoonChapterText;
import org.booklore.service.moonsync.position.epub.MoonHtml;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.epub.MoonSplit;
import org.booklore.service.moonsync.position.epub.ReaderText;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Comparison {@code epub-highlights}: the CFI range that readsync gives a highlight of Moon+'s, against Grimmory's ({@link
 * MoonCfiConverter#toSelection}); reference side {@code reference/harness/epub_highlights.py}, which defines the passages. Each side
 * brings a passage to Moon+'s coordinates itself: they count differently there ({@link EpubPoPushComparison}).
 *
 * <p>Two CFIs can name the same passage, so a difference is a known one when Grimmory's covers exactly the text of the passage,
 * looked up without the code that made it.
 */
final class EpubHighlightsComparison implements EpubHarnessComparison {

    /** The reference's {@code PARTS} and {@code LONGEST}. */
    private static final int PARTS = 12;
    private static final int LONGEST = 60;
    private static final int CONTEXT = 20;
    private static final String NOT_SHOWN = "Moon+ doesn't show the text, or shows another one in between, as that of a script";

    /** A passage in the text of a spine file. */
    record Sample(int start, int end) {
    }

    /** Where Moon+ has the first and the last character of a passage. */
    private record InMoon(MoonPoint first, MoonPoint last) {

        boolean isInOnePart() {
            return first.chapter() == last.chapter() && first.split() == last.split();
        }

        boolean exact() {
            return first.exact() && last.exact();
        }
    }

    @Override
    public String name() {
        return "epub-highlights";
    }

    @Override
    public JsonNode run(HarnessInput input) {
        return EpubBooks.withEpub(input, (epub, out) -> {
            MoonCfiConverter converter = new MoonCfiConverter(epub, MoonRenderMode.DEFAULT);
            ArrayNode files = out.putArray("files");
            for (int spine = 0; spine < epub.spineLength(); spine++) {
                ObjectNode file = files.addObject().put("spine", spine);
                try {
                    int length = MoonSplit.readsyncSplitMap(epub.spineContent(spine)).plainLength();
                    ChapterText shown = ReaderText.of(epub, spine).text();
                    ArrayNode highlights = file.put("length", length).putArray("highlights");
                    for (Sample sample : samples(length)) {
                        highlights.addObject().put("offset", sample.start()).put("end", sample.end())
                                .put("cfi", thereAndBack(converter, epub, shown, spine, sample).orElse(null));
                    }
                } catch (EpubContentException | IllegalArgumentException e) {
                    file.removeAll().put("spine", spine).put(JsonDiff.ERROR, e.getMessage());
                }
            }
        });
    }

    /** The reference's {@code samples}. */
    static Iterable<Sample> samples(int length) {
        return IntStream.range(0, PARTS).map(i -> (int) ((long) i * length / PARTS)).distinct().filter(start -> start < length)
                .mapToObj(start -> new Sample(start, Math.min(start + LONGEST, length))).toList();
    }

    private static Optional<String> thereAndBack(MoonCfiConverter converter, EpubPackage epub, ChapterText shown, int spine, Sample sample) {
        return inMoon(converter, epub, shown, spine, sample).filter(InMoon::isInOnePart).flatMap(place -> converter.toSelection(place.first().chapter(),
                place.first().split(), place.first().offset(), place.last().offset() - place.first().offset() + 1)).map(ReaderSelection::cfi);
    }

    /** Without the blanks around the passage: nobody can select those between two paragraphs. */
    private static Optional<InMoon> inMoon(MoonCfiConverter converter, EpubPackage epub, ChapterText shown, int spine, Sample sample) {
        String text = all(shown);
        int[] visible = IntStream.range(sample.start(), Math.min(sample.end(), text.length())).filter(i -> !visible(text.substring(i, i + 1)).isEmpty()).toArray();
        if (visible.length == 0) {
            return Optional.empty();
        }
        return inMoon(converter, epub, shown, spine, visible[0], MoonCfiConverter.NO_CHAPTER).flatMap(first ->
                inMoon(converter, epub, shown, spine, visible[visible.length - 1], first.chapter()).map(last -> new InMoon(first, last)));
    }

    private static Optional<MoonPoint> inMoon(MoonCfiConverter converter, EpubPackage epub, ChapterText shown, int spine, int offset, int chapter) {
        return new ChapterCfi(shown).selection(offset, offset).flatMap(steps -> converter.startInMoon(EpubCfi.write(epub.spineCfi(spine), steps), chapter));
    }

    @Override
    public Map<String, String> ignoredFields(HarnessInput input, JsonNode reference, JsonNode java) {
        Map<String, String> ignored = new TreeMap<>();
        EpubPackage epub;
        try {
            epub = EpubPackage.read(input.path());
        } catch (EpubContentException e) {
            return ignored;
        }
        MoonCfiConverter converter = new MoonCfiConverter(epub, MoonRenderMode.DEFAULT);
        MoonChapterAssembly assembly = MoonChapterAssembly.of(epub);
        JsonNode files = reference.path("files");
        for (int spine = 0; spine < files.size(); spine++) {
            JsonNode highlights = files.get(spine).path("highlights");
            for (int i = 0; i < highlights.size(); i++) {
                JsonNode theirs = highlights.get(i);
                JsonNode ours = java.path("files").path(spine).path("highlights").path(i).path("cfi");
                if (!theirs.path("cfi").equals(ours)) {
                    String reason = reason(converter, assembly, epub, spine, theirs, ours.isString() ? ours.asString() : null);
                    if (reason != null) {
                        ignored.put("/files/" + spine + "/highlights/" + i + "/cfi", reason);
                    }
                }
            }
        }
        return ignored;
    }

    private static @Nullable String reason(MoonCfiConverter converter, MoonChapterAssembly assembly, EpubPackage epub, int spine, JsonNode theirs,
                                           @Nullable String ours) {
        ChapterText shown = ReaderText.of(epub, spine).text();
        ChapterText parsed = ChapterText.of(MoonHtml.parse(epub.spineContent(spine)));
        String passage = textOf(shown, theirs);
        if (passage.isEmpty()) {
            return ours == null ? "nothing but blanks" : null;
        }
        if (ours == null || !covered(shown, ours).equals(passage)) {
            return whyNotInMoon(converter, assembly, epub, shown, spine, new Sample(theirs.path("offset").asInt(), theirs.path("end").asInt()), passage);
        }
        if (theirs.path("cfi").isNull()) {
            return "readsync has no place for it";
        }
        if (!textOf(parsed, theirs).equals(passage)) {
            return "Grimmory's reader has another text there than an HTML parser";
        }
        return covered(parsed, theirs.path("cfi").asString()).equals(passage) ? "the same text, in other words of a CFI" : "readsync's covers another text";
    }

    /**
     * Why Moon+ has no place for a passage, or none that is certain.
     *
     * @param passage the visible text of the sample
     * @return null when it should have one
     */
    static @Nullable String whyNotInMoon(MoonCfiConverter converter, MoonChapterAssembly assembly, EpubPackage epub, ChapterText shown, int spine, Sample sample,
                                         String passage) {
        InMoon place = inMoon(converter, epub, shown, spine, sample).orElse(null);
        return place == null ? whyNoPlace(assembly, epub, spine, visibleUntil(shown, sample.end(), passage.length() + CONTEXT))
                : whyNotCovered(assembly, epub, passage, place);
    }

    /** @param passage with some text before it, as a short one can be in the book twice */
    private static @Nullable String whyNoPlace(MoonChapterAssembly assembly, EpubPackage epub, int spine, String passage) {
        if (IntStream.iterate(0, number -> assembly.chapter(number).isPresent(), number -> number + 1)
                .noneMatch(number -> moonText(assembly, epub, number).contains(passage))) {
            return NOT_SHOWN;
        }
        return epub.spineContent(spine).contains("<![CDATA[") ? "Grimmory can't tell the place in a file with a CDATA section" : null;
    }

    /** Then there can be no such highlight in Moon+, or the place alone doesn't say where it is ({@code MoonHighlightFinder}). */
    private static @Nullable String whyNotCovered(MoonChapterAssembly assembly, EpubPackage epub, String passage, InMoon place) {
        if (!moonText(assembly, epub, place.first().chapter()).contains(passage)) {
            return NOT_SHOWN;
        }
        if (!place.isInOnePart()) {
            return "it goes over two of Moon+'s chapters, or parts of one, where a highlight can't";
        }
        return place.exact() ? null : "Grimmory says that the place isn't exact, and goes by the text of a highlight there";
    }

    private static String visibleUntil(ChapterText text, int end, int length) {
        String all = all(text);
        String before = visible(all.substring(0, Math.min(end, all.length())));
        return before.substring(Math.max(0, before.length() - length));
    }

    private static String moonText(MoonChapterAssembly assembly, EpubPackage epub, int chapter) {
        MoonChapterText text = MoonChapterText.of(assembly.chapter(chapter).orElseThrow(), epub, MoonRenderMode.DEFAULT);
        return IntStream.range(0, text.chunkCount()).mapToObj(split -> visible(text.rendered(split).text())).collect(Collectors.joining());
    }

    private static String textOf(ChapterText text, JsonNode sample) {
        String all = all(text);
        return visible(all.substring(Math.min(sample.path("offset").asInt(), all.length()), Math.min(sample.path("end").asInt(), all.length())));
    }

    private static String covered(ChapterText text, String cfi) {
        EpubCfi range = EpubCfi.parse(cfi).orElseThrow();
        ChapterCfi cfis = new ChapterCfi(text);
        return cfis.offset(range.start()).flatMap(start -> cfis.offset(range.end()).filter(end -> end >= start).map(end -> visible(all(text).substring(start, end)))).orElse("");
    }

    /** Without blanks and pictures. */
    static String visible(String text) {
        return text.replaceAll("[\\s\\p{Z}\\uFEFF\\u200B\\u00AD\\uFFFC]+", "");
    }

    static String all(ChapterText text) {
        return text.segments().stream().map(segment -> segment.node().getWholeText()).collect(Collectors.joining());
    }
}
