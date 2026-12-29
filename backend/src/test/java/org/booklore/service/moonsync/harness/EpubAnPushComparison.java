package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.SentHighlights;
import org.booklore.service.moonsync.harness.EpubHighlightsComparison.Sample;
import org.booklore.service.moonsync.position.epub.ChapterCfi;
import org.booklore.service.moonsync.position.epub.ChapterText;
import org.booklore.service.moonsync.position.epub.EpubCfi;
import org.booklore.service.moonsync.position.epub.EpubContentException;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonChapterAssembly;
import org.booklore.service.moonsync.position.epub.MoonChapterText;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.epub.MoonSplit;
import org.booklore.service.moonsync.position.epub.Passages;
import org.booklore.service.moonsync.position.epub.ReaderText;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import static org.booklore.service.moonsync.harness.EpubHighlightsComparison.visible;

/**
 * Comparison {@code epub-an-push}: what readsync adds to Moon+'s {@code .an} for a highlight of Grimmory's, against what Grimmory
 * adds ({@link SentHighlights}); reference side {@code reference/harness/epub_an_push.py}, which defines the highlights.
 *
 * <p>Moon+'s offsets count the text Moon+ shows, which readsync doesn't know ({@link EpubPoPushComparison}), so the place and the
 * length can differ. Such a difference is only a known one when Moon+ shows exactly the passage there. Everything else in the record
 * has to be the same.
 */
final class EpubAnPushComparison implements EpubHarnessComparison {

    /** The reference's {@code AN}, {@code COLOR} and {@code CHANGED}. */
    private static final String AN = String.join("\n", "1000", "indent:true", "trim:true", "#", "7", "A Book", "/sdcard/Books/a.epub", "/sdcard/books/a.epub",
            "99999", "0", "1", "4", "1996532479", "1700000000000", "", "", "Moon", "0", "0", "0");
    private static final String COLOR = "#FACC15";
    private static final Instant CHANGED = Instant.parse("2026-12-24T10:00:00Z");
    private static final int COLUMNS = 12;
    private static final int FIRST_OF_PLACE = 4;
    private static final int LAST_OF_PLACE = 7;

    @Override
    public String name() {
        return "epub-an-push";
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
                    for (Sample sample : EpubHighlightsComparison.samples(length)) {
                        addTo(highlights.addObject().put("offset", sample.start()).put("end", sample.end()), written(converter, epub, shown, spine, sample));
                    }
                } catch (EpubContentException | IllegalArgumentException e) {
                    file.removeAll().put("spine", spine).put(JsonDiff.ERROR, e.getMessage());
                }
            }
        });
    }

    private static void addTo(ObjectNode highlight, String an) {
        boolean kept = an.startsWith(AN);
        if (an.equals(AN)) {
            highlight.putNull("record");
        } else {
            ArrayNode record = highlight.putArray("record");
            List.of(an.substring(Math.min(an.length(), AN.length() + "\n#\n".length())).split("\n", -1)).stream().limit(COLUMNS).forEach(record::add);
        }
        highlight.put("kept", kept);
    }

    private static String written(MoonCfiConverter converter, EpubPackage epub, ChapterText shown, int spine, Sample sample) {
        MoonAnnotationFile file = MoonAnnotationFile.parseText(AN);
        String text = EpubHighlightsComparison.all(shown);
        int end = Math.min(sample.end(), text.length());
        if (sample.start() >= end) {
            return AN;
        }
        return new ChapterCfi(shown).selection(sample.start(), end - 1)
                .map(steps -> SentHighlights.add(file, converter, EpubCfi.write(epub.spineCfi(spine), steps), text.substring(sample.start(), end), COLOR, CHANGED))
                .orElse(file).toText();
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
        Passages passages = Passages.of(input.path());
        JsonNode files = reference.path("files");
        for (int spine = 0; spine < files.size(); spine++) {
            JsonNode highlights = files.get(spine).path("highlights");
            for (int i = 0; i < highlights.size(); i++) {
                JsonNode theirs = highlights.get(i).path("record");
                JsonNode ours = java.path("files").path(spine).path("highlights").path(i).path("record");
                if (theirs.equals(ours)) {
                    continue;
                }
                ChapterText shown = ReaderText.of(epub, spine).text();
                Sample sample = new Sample(highlights.get(i).path("offset").asInt(), highlights.get(i).path("end").asInt());
                String reason = reason(converter, assembly, epub, passages, shown, spine, sample, theirs, ours);
                if (reason == null) {
                    continue;
                }
                String path = "/files/" + spine + "/highlights/" + i + "/record";
                if (theirs.isNull() || ours.isNull()) {
                    ignored.put(path, reason);
                } else {
                    for (int column = FIRST_OF_PLACE; column <= LAST_OF_PLACE; column++) {
                        ignored.put(path + "/" + column, reason);
                    }
                }
            }
        }
        return ignored;
    }

    private static @Nullable String reason(MoonCfiConverter converter, MoonChapterAssembly assembly, EpubPackage epub, Passages passages, ChapterText shown,
                                           int spine, Sample sample, JsonNode theirs, JsonNode ours) {
        String all = EpubHighlightsComparison.all(shown);
        String passage = visible(all.substring(Math.min(sample.start(), all.length()), Math.min(sample.end(), all.length())));
        if (ours.isNull()) {
            return passage.isEmpty() ? "nothing but blanks" : EpubHighlightsComparison.whyNotInMoon(converter, assembly, epub, shown, spine, sample, passage);
        }
        if (!isOnPassage(assembly, epub, ours, passage)) {
            String cfi = new ChapterCfi(shown).selection(sample.start(), Math.min(sample.end(), all.length()) - 1).map(steps -> EpubCfi.write(epub.spineCfi(spine), steps)).orElseThrow();
            return isRecord(ours) && passages.isSamePassage(cfi, highlight(ours)) ? "Moon+ shows the passage at Grimmory's place without what it hides, as the brackets around ruby text" : null;
        }
        return theirs.isNull() ? "readsync has no place for it"
                : "Moon+ shows the passage at Grimmory's place, and has other line breaks and blanks before or in it than readsync counts";
    }

    /** Whether it has all that the record of any other highlight has. */
    private static boolean isRecord(JsonNode record) {
        List<String> columns = columns(record);
        return columns.size() == COLUMNS && columns.subList(0, FIRST_OF_PLACE).equals(List.of("8", "A Book", "/sdcard/Books/a.epub", "/sdcard/books/a.epub"))
                && columns.subList(LAST_OF_PLACE + 1, COLUMNS).equals(List.of(String.valueOf(0x77FACC15), String.valueOf(CHANGED.toEpochMilli()), "", ""));
    }

    private static List<String> columns(JsonNode record) {
        return record.valueStream().map(JsonNode::asString).toList();
    }

    private static int[] place(JsonNode record) {
        return columns(record).subList(FIRST_OF_PLACE, LAST_OF_PLACE + 1).stream().mapToInt(Integer::parseInt).toArray();
    }

    /** With only its place. */
    private static MoonAnnotationRecord highlight(JsonNode record) {
        int[] place = place(record);
        return new MoonAnnotationRecord("8", "", "", "", place[0], place[1], place[2], place[3], 0, 0, "", "", "", "0", "0", "0");
    }

    /** Looked up without the code that found the place. */
    private static boolean isOnPassage(MoonChapterAssembly assembly, EpubPackage epub, JsonNode record, String passage) {
        if (!isRecord(record)) {
            return false;
        }
        int[] place = place(record);
        String text = Optional.of(MoonChapterText.of(assembly.chapter(place[0]).orElseThrow(), epub, MoonRenderMode.DEFAULT))
                .filter(chapter -> place[1] < chapter.chunkCount()).map(chapter -> chapter.rendered(place[1]).text()).orElse("");
        return place[2] + place[3] <= text.length() && visible(text.substring(place[2], place[2] + place[3])).equals(passage);
    }
}
