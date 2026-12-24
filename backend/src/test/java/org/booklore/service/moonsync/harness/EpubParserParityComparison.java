package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.position.epub.EpubContentException;
import org.booklore.service.moonsync.position.epub.MoonHtml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

/**
 * Comparison {@code epub-parser-parity}: the tree {@link MoonHtml} (jsoup) builds for every spine file against the
 * one readsync's bridge builds with jsdom (parse5); reference side {@code reference/harness/tree_signature.js}, which
 * defines the signature. Offsets and CFIs computed on a different tree can't be trusted, so this has to show zero
 * differences across the corpus before the offset and CFI comparisons mean anything.
 */
final class EpubParserParityComparison implements EpubHarnessComparison {

    @Override
    public String name() {
        return "epub-parser-parity";
    }

    @Override
    public JsonNode run(HarnessInput input) {
        return EpubBooks.withEpub(input, (epub, out) -> {
            ArrayNode files = out.putArray("files");
            for (int i = 0; i < epub.spineLength(); i++) {
                String html;
                try {
                    html = epub.spineContent(i);
                } catch (EpubContentException e) {
                    files.addNull();
                    continue;
                }
                files.add(TreeSignature.of(MoonHtml.parse(html)));
            }
        });
    }
}
