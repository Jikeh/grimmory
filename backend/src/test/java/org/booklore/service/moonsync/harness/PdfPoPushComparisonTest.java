package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.harness.HarnessJudge.CaseResult;
import org.booklore.service.moonsync.harness.HarnessJudge.Status;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** The Java side of {@code pdf-po-push}, and the one difference from readsync that it knows. */
class PdfPoPushComparisonTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static CaseResult judge(String readsyncs) {
        HarnessInput input = new HarnessInput(JSON.createObjectNode().put("text", "1738611943423*22:6.8%").put("pages", 338), _ -> null);
        return HarnessJudge.judge(new PdfPoPushComparison(), "page 23", input, JSON.readTree(readsyncs));
    }

    @Test
    void readsyncGivesGrimmoryThePageBefore() {
        CaseResult result = judge("{\"device\": \"1738611943423\", \"page\": 22, \"percent\": 6.8, \"grimmoryPage\": 22}");

        assertThat(result.status()).isEqualTo(Status.SAME);
        assertThat(result.ignored()).containsOnlyKeys("/grimmoryPage");
        assertThat(result.java().get("grimmoryPage").asInt()).isEqualTo(23);
    }

    @Test
    void anythingElseIsADifference() {
        assertThat(judge("{\"device\": \"1738611943423\", \"page\": 23, \"percent\": 6.8, \"grimmoryPage\": 22}").status()).isEqualTo(Status.DIFFERENT);
        assertThat(judge("{\"device\": \"1738611943423\", \"page\": 22, \"percent\": 6.9, \"grimmoryPage\": 22}").status()).isEqualTo(Status.DIFFERENT);
        assertThat(judge("{\"device\": \"1738611943423\", \"page\": 22, \"percent\": 6.8, \"grimmoryPage\": 24}").status()).isEqualTo(Status.DIFFERENT);
    }
}
