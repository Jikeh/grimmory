package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.position.mobi.MobiBook;
import org.booklore.service.moonsync.position.mobi.MobiContentException;
import org.booklore.service.moonsync.position.mobi.MobiSection;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Comparison {@code mobi-sections}: what {@link MobiBook} makes of a MOBI-family book against Grimmory's reader, whose own
 * code the reference side runs in Node ({@code reference/harness/foliate_mobi.mjs}, which defines the output).
 */
final class MobiSectionsComparison implements HarnessComparison {

    @Override
    public String name() {
        return "mobi-sections";
    }

    @Override
    public JsonNode run(HarnessInput input) {
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        MobiBook book;
        try {
            book = MobiBook.read(input.path());
        } catch (MobiContentException e) {
            return out.put(JsonDiff.ERROR, e.getMessage());
        }
        out.put("format", book.format().name());
        ArrayNode sections = out.putArray("sections");
        // Once the reader has met a file that isn't well-formed, it takes all it opens later as HTML too.
        boolean asHtml = false;
        for (MobiSection section : book.sections()) {
            if (!section.shown()) {
                sections.addNull();
                continue;
            }
            asHtml |= !section.isXml();
            ObjectNode each = sections.addObject();
            each.put("size", section.size());
            each.putObject("html").put("length", section.html().length()).put("digest", TreeSignature.digest(section.html()));
            each.put("type", asHtml ? "text/html" : "application/xhtml+xml");
            each.set("tree", TreeSignature.of(section.tree(asHtml)));
        }
        return out;
    }
}
