package org.booklore.controller;

import org.booklore.exception.APIException;
import org.booklore.model.dto.settings.AppSettingKey;
import org.booklore.model.dto.settings.SettingRequest;
import org.booklore.service.appsettings.AppSettingService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class AppSettingControllerTest {

    @Mock
    private AppSettingService appSettingService;
    @InjectMocks
    private AppSettingController controller;

    @Test
    void moonSyncSettingsAreNotSavedAroundTheirOwnEndpoint() {
        SettingRequest request = new SettingRequest();
        request.setName(AppSettingKey.MOON_SYNC_SETTINGS.name());
        request.setValue("{}");

        assertThatThrownBy(() -> controller.updateSettings(List.of(request))).isInstanceOf(APIException.class);
        verifyNoInteractions(appSettingService);
    }
}
