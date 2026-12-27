package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.PdfPositions;
import org.booklore.service.moonsync.position.format.MoonPosition;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.Map;

/**
 * Comparison {@code pdf-po-push}: Moon+'s position in a PDF, brought to Grimmory and sent back from there; reference side
 * {@code reference/harness/pdf_po_push.py}, which defines the positions.
 */
final class PdfPoPushComparison implements HarnessComparison {

    private static final String PAGE_IN_GRIMMORY = "grimmoryPage";

    @Override
    public String name() {
        return "pdf-po-push";
    }

    @Override
    public JsonNode run(HarnessInput input) {
        MoonPosition from = MoonPosition.parse(input.text());
        PdfPositions.Sent sent = PdfPositions.thereAndBack(from, input.spec().get("pages").asInt());
        return JsonNodeFactory.instance.objectNode().put("device", sent.position().deviceId()).put("page", sent.position().page())
                .put("percent", sent.position().percent()).put(PAGE_IN_GRIMMORY, sent.pageInGrimmory());
    }

    @Override
    public Map<String, String> ignoredFields(HarnessInput input, JsonNode reference, JsonNode java) {
        return reference.path(PAGE_IN_GRIMMORY).asInt(-1) == java.path(PAGE_IN_GRIMMORY).asInt(-1) - 1
                ? Map.of("/" + PAGE_IN_GRIMMORY, "readsync gives Grimmory Moon+'s number, which counts from 0, so Grimmory opens the page before") : Map.of();
    }
}
