package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.position.epub.ChapterCfi;
import org.booklore.service.moonsync.position.epub.ChapterText;
import org.booklore.service.moonsync.position.epub.EpubCfi;
import org.booklore.service.moonsync.position.epub.EpubContentException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Comparison {@code epub-cfi}: readsync's {@code cfi.js} against {@link ChapterCfi}, both ways, at sampled offsets of
 * every spine file; reference side {@code reference/harness/cfi_samples.js}, which defines the samples and the shape.
 *
 * <p>Both count in the tree of an HTML parser here. For the CFIs it gives Grimmory's reader, the library counts in the
 * reader's own tree, which {@code ReaderCaptureTest} checks against the reader.
 */
final class EpubCfiComparison implements EpubHarnessComparison {

    @Override
    public String name() {
        return "epub-cfi";
    }

    @Override
    public JsonNode run(HarnessInput input) {
        return EpubBooks.withEpub(input, (epub, out) -> {
            ArrayNode files = out.putArray("files");
            for (int spine = 0; spine < epub.spineLength(); spine++) {
                ChapterText text;
                try {
                    text = ChapterText.of(epub.spineContent(spine));
                } catch (EpubContentException e) {
                    files.addNull();
                    continue;
                }
                sampled(files.addObject(), text, epub.spineCfi(spine));
            }
        });
    }

    /**
     * Three things readsync has wrong. It leaves a point in the blank at the end of a file there, where Java goes back to
     * the last character shown. Its CFI library goes to the first element with a step's id, whatever the step's number,
     * so in a file that gives several elements the same one it reads its own CFIs back as another place; and it
     * miscounts in a text that the tree has in two pieces. Only an answer that Java has right is left out: what a range,
     * or a point in the blank at the end, should be read back as is known; another point can't be read back before the
     * place it was made for nor after the next one, and its CFI is compared.
     */
    @Override
    public Map<String, String> ignoredFields(HarnessInput input, JsonNode reference, JsonNode java) {
        Map<String, String> ignored = new TreeMap<>();
        JsonNode files = reference.path("files");
        for (int file = 0; file < files.size(); file++) {
            JsonNode theirs = files.get(file);
            String at = "/files/" + file;
            JsonNode ours = java.path("files").path(file);
            ignorePoints(ignored, theirs, ours.path("points"), at + "/points/");
            ignoreRanges(ignored, theirs, ours.path("ranges"), at + "/ranges/");
        }
        return ignored;
    }

    private static void ignorePoints(Map<String, String> ignored, JsonNode file, JsonNode ours, String at) {
        int shownLength = file.path("shownLength").asInt(0);
        boolean blankEnd = shownLength > 0 && shownLength < file.path("length").asInt(0);
        JsonNode points = file.path("points");
        for (int i = 0; i < points.size(); i++) {
            int offset = Math.min(points.get(i).get(0).asInt(), file.path("length").asInt(0));
            String cfi = points.get(i).get(1).asString("");
            int readBack = ours.path(i).path(2).asInt(-1);
            boolean inOrder = readBack >= offset && readBack <= ours.path(i + 1).path(2).asInt(Integer.MAX_VALUE);
            for (JsonNode id : file.path("duplicateIds")) {
                if (inOrder && cfi.contains("[" + EpubCfi.escape(id.asString()) + "]")) {
                    ignored.put(at + i + "/2", "several elements have the same id");
                }
            }
            if (blankEnd && offset >= shownLength && readBack == shownLength) {
                ignored.put(at + i + "/1", "a point in the blank at the end of the file");
                ignored.put(at + i + "/2", "a point in the blank at the end of the file");
            }
        }
    }

    private static void ignoreRanges(Map<String, String> ignored, JsonNode file, JsonNode ours, String at) {
        int length = file.path("length").asInt(0);
        JsonNode ranges = file.path("ranges");
        for (int i = 0; i < ranges.size(); i++) {
            for (int end = 0; end < 2; end++) {
                int madeFor = Math.min(ranges.get(i).get(end).asInt(), length);
                boolean right = ours.path(i).path(3 + end).asInt(-1) == madeFor;
                if (right && ranges.get(i).get(3 + end).asInt(-1) != madeFor) {
                    ignored.put(at + i + "/" + (3 + end), "readsync reads its own CFI back as another place");
                }
            }
        }
    }

    /** The length of the text without the blank at its end, as JavaScript's {@code trimEnd} takes it off. */
    private static int shownLength(ChapterText text) {
        String all = text.segments().stream().map(segment -> segment.node().getWholeText()).collect(Collectors.joining());
        return all.replaceFirst("[\\s\\u000B\\u00A0\\uFEFF\\u2028\\u2029\\p{Zs}]+$", "").length();
    }

    private static void sampled(ObjectNode file, ChapterText text, String spineCfi) {
        ChapterCfi cfis = new ChapterCfi(text);
        file.put("length", text.length());
        file.put("shownLength", shownLength(text));
        Set<String> ids = new HashSet<>();
        Set<String> duplicates = new TreeSet<>();
        for (String id : text.document().getElementsByAttribute("id").eachAttr("id")) {
            if (!id.isEmpty() && !ids.add(id)) {
                duplicates.add(id);
            }
        }
        ArrayNode duplicateIds = file.putArray("duplicateIds");
        duplicates.forEach(duplicateIds::add);
        List<Integer> offsets = EpubMoonRenderComparison.samples(text.length());
        ArrayNode points = file.putArray("points");
        for (int offset : offsets) {
            Optional<String> cfi = cfis.point(offset).map(steps -> EpubCfi.write(spineCfi, steps));
            points.addArray().add(offset).add(cfi.orElse(null))
                    .add(cfi.flatMap(EpubCfi::parse).flatMap(parsed -> cfis.offset(parsed.start())).orElse(null));
        }
        ArrayNode ranges = file.putArray("ranges");
        for (int i = 1; i < offsets.size(); i++) {
            Optional<String> cfi = cfis.range(offsets.get(i - 1), offsets.get(i)).map(steps -> EpubCfi.write(spineCfi, steps));
            Optional<EpubCfi> parsed = cfi.flatMap(EpubCfi::parse);
            ranges.addArray().add(offsets.get(i - 1)).add(offsets.get(i)).add(cfi.orElse(null))
                    .add(parsed.flatMap(range -> cfis.offset(range.start())).orElse(null))
                    .add(parsed.flatMap(range -> cfis.offset(range.end())).orElse(null));
        }
    }
}
