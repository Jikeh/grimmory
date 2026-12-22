package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Which {@link MoonRenderMode} Moon+ used for a book, inferred from its existing highlights: readsync's
 * {@code infer_render_mode} ({@code interops/moon_render_mode.py}).
 *
 * <p>Neither the {@code .an} header's {@code trim:} flag nor one fixed mode can be trusted: on one book readsync saw
 * 2016 highlights that only match with trimming off and current ones that only match with it on. So each candidate
 * mode renders the chunk of a real Moon+ highlight, and the first mode whose text at the highlight's offset is the
 * highlighted text wins, newest highlight first. Two guards keep the evidence honest:
 * <ul>
 *   <li>Highlights in a minority colour (when one colour holds more than half) are left out, before anything else:
 *       Moon+'s own highlights share its default colour, while highlights written from Grimmory carry Grimmory's,
 *       and their text matches whatever mode wrote them, so they would confirm a wrong mode for good.</li>
 *   <li>Highlights older than {@value #FRESH_DAYS} days don't count: they may predate a change in Moon+'s rendering.
 *       With none fresh enough, {@link MoonRenderMode#DEFAULT} is returned uncalibrated.</li>
 * </ul>
 *
 * <p>Deviations from readsync: the chunk is Moon+'s assembled chapter ({@link MoonChapterText}), not the spine file
 * of the same number; only highlights count, for the colours too, where readsync takes in bookmarks that have a
 * text; and a highlight's offset and length count UTF-16 units, as Moon+'s do, not code points.
 */
public final class MoonRenderModeInference {

    static final int FRESH_DAYS = 365;

    /** The inferred mode; {@code calibrated} when a real highlight confirmed it, else it is the default guess. */
    public record Result(MoonRenderMode mode, boolean calibrated) {
    }

    /** Chunk {@code split} of chapter {@code chapter} as Moon+ renders it in {@code mode}, if it can be rendered. */
    @FunctionalInterface
    public interface ChunkText {
        Optional<String> text(int chapter, int split, MoonRenderMode mode);
    }

    private MoonRenderModeInference() {
    }

    /**
     * Never throws: a chunk that can't be rendered (or throws) is skipped, and no match gives the uncalibrated
     * default.
     */
    public static Result infer(List<MoonAnnotationRecord> records, ChunkText chunks, Instant now) {
        List<MoonAnnotationRecord> usable = new ArrayList<>();
        for (MoonAnnotationRecord record : records) {
            if (record.kind() == MoonAnnotationRecord.Kind.HIGHLIGHT && !record.text().isEmpty()) {
                usable.add(record);
            }
        }
        usable = majorityColour(usable);
        List<MoonAnnotationRecord> fresh = new ArrayList<>();
        for (MoonAnnotationRecord record : usable) {
            if (Duration.between(Instant.ofEpochMilli(record.time()), now).toDays() <= FRESH_DAYS) {
                fresh.add(record);
            }
        }
        if (fresh.isEmpty()) {
            return new Result(MoonRenderMode.DEFAULT, false);
        }
        fresh.sort(Comparator.comparingLong(MoonAnnotationRecord::time).reversed());
        for (MoonAnnotationRecord record : fresh) {
            for (MoonRenderMode candidate : MoonRenderMode.CANDIDATES) {
                if (matches(record, candidate, chunks)) {
                    return new Result(candidate, true);
                }
            }
        }
        return new Result(MoonRenderMode.DEFAULT, false);
    }

    /** Only the colour more than half the highlights share, when there is one. */
    private static List<MoonAnnotationRecord> majorityColour(List<MoonAnnotationRecord> records) {
        Map<Integer, Integer> counts = new HashMap<>();
        for (MoonAnnotationRecord record : records) {
            counts.merge(record.color(), 1, Integer::sum);
        }
        // Python's Counter.most_common(1): the highest count, first seen on a tie.
        Integer majority = null;
        int best = 0;
        for (MoonAnnotationRecord record : records) {
            int count = counts.get(record.color());
            if (count > best) {
                best = count;
                majority = record.color();
            }
        }
        if (majority == null || best * 2 <= records.size()) {
            return records;
        }
        int colour = majority;
        return records.stream().filter(r -> r.color() == colour).toList();
    }

    private static boolean matches(MoonAnnotationRecord record, MoonRenderMode mode, ChunkText chunks) {
        Optional<String> text;
        try {
            text = chunks.text(record.chapter(), record.split(), mode);
        } catch (RuntimeException e) {
            return false; // try the next highlight or mode
        }
        if (text.isEmpty() || record.offset() < 0) {
            return false;
        }
        String rendered = text.get();
        int start = (int) Math.min(record.offset(), rendered.length());
        int end = (int) Math.min((long) start + Math.max(record.length(), 0), rendered.length());
        return rendered.substring(start, end).equals(record.text().replace("<BR>", "\n"));
    }
}
