package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.position.epub.EpubContentException;
import org.booklore.service.moonsync.position.epub.MoonRender;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.epub.MoonRendered;
import org.booklore.service.moonsync.position.epub.MoonSplit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Comparison {@code epub-moon-render}: readsync's split map and rendered text, against {@link MoonSplit#readsyncSplitMap}
 * and {@link MoonRender} with {@link MoonRender.Rules#READSYNC}, per spine file, chunk and render mode; reference side
 * {@code reference/harness/epub_moon_render.py}, which defines the modes and the sampled offsets.
 *
 * <p>This checks the Java renderer's shared core (whitespace, paragraph and line-break handling, both trim modes,
 * soft hyphens, {@code <pre>}, the offset maps) against readsync. Where Moon+'s own rules differ from readsync's
 * ({@link MoonRender.Rules#MOON}), the device fixtures are the reference, not readsync.
 */
final class EpubMoonRenderComparison implements HarnessComparison {

    /** The reference's {@code MODES}, in its order. */
    static final Map<String, MoonRenderMode> MODES = modes();
    private static final int SAMPLES = 16;

    private static Map<String, MoonRenderMode> modes() {
        Map<String, MoonRenderMode> modes = new LinkedHashMap<>();
        modes.put("trim", new MoonRenderMode(true, false));
        modes.put("trim-indent", new MoonRenderMode(true, true));
        modes.put("notrim", new MoonRenderMode(false, false));
        modes.put("notrim-indent", new MoonRenderMode(false, true));
        return modes;
    }

    @Override
    public String name() {
        return "epub-moon-render";
    }

    @Override
    public JsonNode run(HarnessInput input) {
        return EpubBooks.withEpub(input, (epub, out) -> {
            ArrayNode files = out.putArray("files");
            for (int spine = 0; spine < epub.spineLength(); spine++) {
                ObjectNode file = files.addObject().put("spine", spine);
                String html;
                MoonSplit.SplitMap split;
                try {
                    html = epub.spineContent(spine);
                    split = MoonSplit.readsyncSplitMap(html);
                } catch (EpubContentException | IllegalArgumentException e) {
                    file.put(JsonDiff.ERROR, e.getMessage());
                    continue;
                }
                file.set("split", splitMap(file, split));
                ArrayNode chunks = file.putArray("chunks");
                int count = split.chunks().size();
                for (MoonSplit.RawChunk chunk : split.chunks()) {
                    String chunkHtml = html.substring(chunk.rawStart(), chunk.rawEnd());
                    int index = chunk.subIndex();
                    String label = index == count - 1 ? null : "[" + (index + 1) + "/" + count + "]";
                    ObjectNode modes = chunks.addObject().put("subIndex", index).putObject("modes");
                    MODES.forEach((name, mode) -> render(modes.putObject(name),
                            MoonRender.render(chunkHtml, label, mode, MoonRender.Rules.READSYNC),
                            chunk.plainEnd() - chunk.plainStart()));
                }
            }
        });
    }

    private static ObjectNode splitMap(ObjectNode parent, MoonSplit.SplitMap split) {
        ObjectNode out = parent.objectNode()
                .put("rawLength", split.rawLength())
                .put("renderedLength", split.plainLength())
                .put("hasPartLabels", split.hasPartLabels());
        ArrayNode chunks = out.putArray("chunks");
        for (MoonSplit.RawChunk chunk : split.chunks()) {
            chunks.addObject()
                    .put("subIndex", chunk.subIndex())
                    .put("rawStart", chunk.rawStart())
                    .put("rawEnd", chunk.rawEnd())
                    .put("renderedStart", chunk.plainStart())
                    .put("renderedEnd", chunk.plainEnd());
        }
        return out;
    }

    private static void render(ObjectNode out, MoonRendered rendered, int plainLength) {
        out.put("length", rendered.text().length()).put("sha256", digest(rendered.text()));
        ArrayNode moon = out.putArray("moonOffsets");
        samples(plainLength).forEach(offset -> moon.add(rendered.toMoon(offset)));
        ArrayNode source = out.putArray("sourceOffsets");
        samples(rendered.text().length()).forEach(offset -> source.add(rendered.toSource(offset)));
    }

    /** The reference's {@code samples}. */
    static List<Integer> samples(int length) {
        TreeSet<Integer> picked = new TreeSet<>(List.of(0, 1, length - 1, length, length + 5));
        for (int i = 1; i < SAMPLES; i++) {
            picked.add((int) ((long) i * length / SAMPLES));
        }
        return picked.stream().filter(offset -> offset >= 0).toList();
    }

    /** SHA-256 of the text's UTF-16LE code units (lone surrogates included, as Python's {@code surrogatepass}). */
    static String digest(String text) {
        ByteBuffer bytes = ByteBuffer.allocate(text.length() * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < text.length(); i++) {
            bytes.putChar(text.charAt(i));
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.array()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
