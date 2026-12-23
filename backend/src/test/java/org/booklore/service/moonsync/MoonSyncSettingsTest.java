package org.booklore.service.moonsync;

import org.booklore.model.dto.settings.MoonSyncSettings;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MoonSyncSettingsTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @Test
    void everySwitchStartsOff() {
        List<String> on = new ArrayList<>();
        JsonNode json = objectMapper.valueToTree(new MoonSyncSettings());
        collectSwitches(json, on);

        assertThat(on).isEmpty();
        assertThat(new MoonSyncSettings().getProgress().getDeviceId()).isEqualTo(MoonSyncSettings.DeviceId.GRIMMORY);
    }

    @Test
    void settingsStoredBeforeASwitchExistedLeaveItOff() {
        MoonSyncSettings settings = objectMapper.readValue("""
                {"connection": {"enabled": true, "linkedUserId": 7}, "progress": {"exactToMoon": null}, "highlights": null}
                """, MoonSyncSettings.class);

        assertThat(settings.getConnection().isEnabled()).isTrue();
        assertThat(settings.getProgress()).isEqualTo(new MoonSyncSettings.Progress());
        assertThat(settings.getHighlights()).isEqualTo(new MoonSyncSettings.Highlights());
        assertThat(settings.getRunning().getSweepIntervalMinutes()).isEqualTo(60);
    }

    private static void collectSwitches(JsonNode node, List<String> on) {
        node.properties().forEach(property -> {
            if (property.getValue().isBoolean() && property.getValue().asBoolean()) {
                on.add(property.getKey());
            }
            collectSwitches(property.getValue(), on);
        });
    }
}
