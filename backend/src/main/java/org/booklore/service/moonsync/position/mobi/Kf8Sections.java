package org.booklore.service.moonsync.position.mobi;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The sections Grimmory's reader makes of a KF8 text: each is a file of the book as it was made ({@link Kf8Text}). */
final class Kf8Sections {

    private static final Pattern DRAWING = Pattern.compile("kindle:flow:(\\w+)\\?mime=image/svg\\+xml(?![-+.\\w])");

    private final Kf8Text text;
    private final MobiTextDecoder decoder;
    private final Map<Integer, String> decodedFlows = new HashMap<>();
    private final MobiBudget decoded = new MobiBudget("text in its files", 2L * MobiBudget.TEXT);

    private Kf8Sections(Kf8Text text, MobiTextDecoder decoder) {
        this.text = text;
        this.decoder = decoder;
    }

    static List<MobiSection> of(Kf8Text text, MobiTextDecoder decoder) {
        Kf8Sections sections = new Kf8Sections(text, decoder);
        MobiBudget moved = Kf8Text.budget();
        List<MobiSection> all = new ArrayList<>();
        for (int i = 0; i < text.files().size(); i++) {
            all.add(sections.section(i, moved));
        }
        return all;
    }

    private MobiSection section(int index, MobiBudget moved) {
        Kf8Text.File file = text.files().get(index);
        if (file.fragments().isEmpty()) {
            return MobiSection.skipped(index);
        }
        decoded.spend(file.size());
        byte[] assembled = text.assembled(index, moved);
        String html = decoder.decode(assembled);
        return MobiSection.xhtml(index, html, file.size(), drawings(html), decoder.decoded(EditedBytes.of(assembled)).copies());
    }

    /** The drawings a file refers to, by the address it has for them. */
    private Map<String, String> drawings(String html) {
        Map<String, String> drawings = new HashMap<>();
        Matcher reference = DRAWING.matcher(html);
        while (reference.find()) {
            long flow;
            try {
                flow = Long.parseLong(reference.group(1), 32);
            } catch (NumberFormatException e) {
                continue;
            }
            if (flow < text.flows().size()) {
                String drawing = decodedFlows.computeIfAbsent((int) flow, number -> decoder.decode(text.flow(number)));
                if (drawings.put(reference.group(), drawing) == null) {
                    // Each address of a flow puts a copy of the drawing into the section's tree.
                    decoded.spend(drawing.length());
                }
            }
        }
        return drawings;
    }
}
