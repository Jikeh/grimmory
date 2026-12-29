package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.position.epub.ChapterCfi;
import org.booklore.service.moonsync.position.epub.ChapterText;
import org.booklore.service.moonsync.position.epub.EpubCfi;
import org.booklore.service.moonsync.position.epub.EpubContentException;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonChapterAssembly;
import org.booklore.service.moonsync.position.epub.MoonChapterText;
import org.booklore.service.moonsync.position.epub.MoonHtml;
import org.booklore.service.moonsync.position.epub.MoonRender;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.epub.MoonRendered;
import org.booklore.service.moonsync.position.epub.MoonSplit;
import org.booklore.service.moonsync.position.epub.ReaderText;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Comparison {@code epub-po-push}: the {@code .po} readsync writes for a page of Grimmory's reader that ends at a
 * place, against the one Grimmory pushes for a page that starts there ({@link MoonCfiConverter#startInMoon}, from the CFI
 * the reader has for it); reference side {@code reference/harness/epub_po_push.py}, which defines the places.
 *
 * <p>Moon+'s offsets count the text Moon+ shows. Grimmory renders that by Moon+'s own rules, which the device fixtures
 * prove; readsync only knows paragraphs and line breaks, so the numbers can differ. The passage is compared then: such a
 * difference is only a known one when Moon+ shows at Grimmory's place what the page of Grimmory's reader starts with, or
 * when Grimmory itself says that the place isn't exact.
 */
final class EpubPoPushComparison implements EpubHarnessComparison {

    /** The reference's {@code DEVICE}, {@code PERCENT} and {@code PARTS}. */
    private static final String DEVICE = "1738611943423";
    private static final double PERCENT = 12.34;
    private static final int PARTS = 6;
    /** As many characters say which passage it is. */
    private static final int PASSAGE = 20;
    /** Moon+'s character for one. */
    private static final String PICTURE = "\uFFFC";

    @Override
    public String name() {
        return "epub-po-push";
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
                    ChapterText shown = readerText(epub, spine);
                    ArrayNode places = file.put("length", length).putArray("places");
                    List<Integer> samples = samples(length);
                    for (int i = 0; i < samples.size(); i++) {
                        places.addObject().put("offset", samples.get(i))
                                .put("po", pushed(converter, epub, shown, spine, samples, i).map(EpubPoPushComparison::po).orElse(null));
                    }
                } catch (EpubContentException | IllegalArgumentException e) {
                    file.removeAll().put("spine", spine).put(JsonDiff.ERROR, e.getMessage());
                }
            }
        });
    }

    /** Where the page starts that shows the text from sample {@code i} to the next one. */
    private static Optional<MoonPoint> pushed(MoonCfiConverter converter, EpubPackage epub, ChapterText shown, int spine,
                                              List<Integer> samples, int i) {
        ChapterCfi cfis = new ChapterCfi(shown);
        return (i + 1 < samples.size() ? cfis.range(samples.get(i), samples.get(i + 1)) : cfis.point(samples.get(i)))
                .flatMap(steps -> converter.startInMoon(EpubCfi.write(epub.spineCfi(spine), steps), MoonCfiConverter.NO_CHAPTER));
    }

    private static String po(MoonPoint place) {
        return MoonPosition.epub(DEVICE, place.chapter(), place.split(), place.offset(), PERCENT, null).serialize();
    }

    /** The reference's {@code samples}. */
    private static List<Integer> samples(int length) {
        return IntStream.rangeClosed(0, PARTS).map(i -> (int) ((long) i * length / PARTS)).distinct().boxed().toList();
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
            JsonNode places = files.get(spine).path("places");
            List<Integer> samples = samples(files.get(spine).path("length").asInt());
            for (int i = 0; i < places.size(); i++) {
                JsonNode theirs = places.get(i).path("po");
                JsonNode ours = java.path("files").path(spine).path("places").path(i).path("po");
                if (theirs.equals(ours)) {
                    continue;
                }
                ChapterText shown = readerText(epub, spine);
                MoonPoint our = pushed(converter, epub, shown, spine, samples, i).orElse(null);
                MoonPosition.Epub their = theirs.isNull() ? null : (MoonPosition.Epub) MoonPosition.parse(theirs.asString());
                boolean asPushed = our == null ? ours.isNull() : ours.isString() && ours.asString().equals(po(our));
                String reason = asPushed ? reason(epub, assembly, spine, samples.get(i), all(shown), their, our) : null;
                if (reason != null) {
                    ignored.put("/files/" + spine + "/places/" + i + "/po", reason);
                }
            }
        }
        return ignored;
    }

    private static @Nullable String reason(EpubPackage epub, MoonChapterAssembly assembly, int spine, int sample, String reader,
                                           MoonPosition.@Nullable Epub their, @Nullable MoonPoint our) {
        String html = epub.spineContent(spine);
        int offset = Math.min(sample, reader.length());
        if (our == null) {
            return whyNotPushed(epub, assembly, html, their, passage(reader, offset));
        }
        String moon = moonText(epub, assembly, our.chapter(), our.split());
        String moonBefore = moon.substring(0, our.offset());
        String moonAfter = moon.substring(our.offset());
        if (!isSamePassage(reader, offset, moonBefore, moonAfter)) {
            if (!our.exact()) {
                return "Grimmory says that the place isn't exact";
            }
            if (visible(reader).isEmpty() && (moonAfter.startsWith(PICTURE) || moonBefore.stripTrailing().endsWith(PICTURE))) {
                return "a file without text, as a cover: Grimmory gives the place of its picture";
            }
            return isHiddenUntil(visible(moonAfter), visible(moon), visible(reader.substring(offset)), passage(reader, offset))
                    ? "Moon+ doesn't show the text there, as that of a hidden heading: Grimmory gives the place of what follows" : null;
        }
        if (their == null) {
            return "readsync has no exact place, and writes a percentage alone";
        }
        if (their.chapter() != our.chapter() || their.split() != our.split()) {
            String theirMoon = moonText(epub, assembly, their.chapter(), their.split());
            boolean endsThere = their.chapter() == our.chapter() - 1 && their.split() == MoonSplit.readsyncSplitMap(html).chunks().size() - 1
                    && visible(theirMoon.substring((int) Math.min(their.offset(), theirMoon.length()))).isEmpty();
            return endsThere && our.split() == 0 && visible(moonBefore).isEmpty() ? "a blank between two chapters: readsync gives the end of the first, Grimmory the start of the next, where the page's text is" : null;
        }
        if (!all(ChapterText.of(MoonHtml.parse(html))).startsWith(reader.substring(0, offset))) {
            return "Grimmory's reader has another text before it than an HTML parser";
        }
        return visible(readsyncTextBefore(html, sample, their)).equals(visible(moonBefore))
                ? "the same place, but Moon+ has other line breaks and blanks before it than readsync counts"
                : "the same place, but Moon+ shows text before it that readsync doesn't count, as that of a script";
    }

    private static @Nullable String whyNotPushed(EpubPackage epub, MoonChapterAssembly assembly, String html,
                                                 MoonPosition.@Nullable Epub their, String passage) {
        String moon = their == null ? "" : visible(moonText(epub, assembly, their.chapter(), their.split()));
        if (!moon.contains(passage)) {
            return "Moon+ doesn't show the text, so Grimmory pushes nothing";
        }
        return html.contains("<![CDATA[") ? "Grimmory pushes nothing from a file with a CDATA section where it can't tell the place" : null;
    }

    /** Whether Moon+ lacks the passage, but goes on with something that comes later on in the file, if anything does. */
    private static boolean isHiddenUntil(String moonAfter, String moon, String readerAfter, String passage) {
        return !moon.contains(passage) && readerAfter.contains(moonAfter.substring(0, Math.min(PASSAGE, moonAfter.length())));
    }

    /** What the page of the reader starts with; near the end of the file, its last text. */
    private static String passage(String reader, int offset) {
        String text = visible(reader);
        int start = Math.max(0, Math.min(visible(reader.substring(0, offset)).length(), text.length() - PASSAGE));
        return text.substring(start, Math.min(text.length(), start + PASSAGE));
    }

    /** By the text right after or right before it: next to a place, either side can have text that the other hasn't. */
    private static boolean isSamePassage(String reader, int offset, String moonBefore, String moonAfter) {
        return startsAlike(visible(reader.substring(offset)), visible(moonAfter))
                || startsAlike(reversed(visible(reader.substring(0, offset))), reversed(visible(moonBefore)));
    }

    private static boolean startsAlike(String a, String b) {
        int length = Math.min(PASSAGE, Math.min(a.length(), b.length()));
        return length > 0 && a.startsWith(b.substring(0, length));
    }

    private static String reversed(String text) {
        return new StringBuilder(text).reverse().toString();
    }

    private static String moonText(EpubPackage epub, MoonChapterAssembly assembly, int chapter, int split) {
        return MoonChapterText.of(assembly.chapter(chapter).orElseThrow(), epub, MoonRenderMode.DEFAULT).rendered(split).text();
    }

    /** From the start of the chapter, which readsync counts from. */
    private static String readsyncTextBefore(String html, int offset, MoonPosition.Epub position) {
        List<MoonSplit.RawChunk> chunks = MoonSplit.readsyncSplitMap(html).chunks();
        MoonSplit.RawChunk chunk = chunks.get(position.split());
        String label = position.split() == chunks.size() - 1 ? null : "[" + (position.split() + 1) + "/" + chunks.size() + "]";
        MoonRendered rendered = MoonRender.renderAsReadsync(html.substring(chunk.rawStart(), chunk.rawEnd()), label, MoonRenderMode.DEFAULT);
        int place = rendered.toMoon(offset - chunk.plainStart());
        // At the start of a file, readsync's place is the first character that isn't blank.
        return rendered.text().substring(Math.max(0, place - (int) position.offset()), place);
    }

    /** Without blanks and pictures. */
    private static String visible(String text) {
        return text.replaceAll("[\\s\\p{Z}\\uFEFF\\u200B\\u00AD\\uFFFC]+", "");
    }

    private static ChapterText readerText(EpubPackage epub, int spine) {
        return ReaderText.of(epub, spine).text();
    }

    private static String all(ChapterText text) {
        return text.segments().stream().map(segment -> segment.node().getWholeText()).collect(Collectors.joining());
    }
}
