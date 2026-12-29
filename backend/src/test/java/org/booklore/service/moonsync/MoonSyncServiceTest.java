package org.booklore.service.moonsync;

import org.booklore.config.AppProperties;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.APIException;
import org.booklore.model.dto.moonsync.MoonConnectionTestResult;
import org.booklore.model.dto.settings.AppSettingKey;
import org.booklore.model.dto.settings.AppSettings;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.repository.UserRepository;
import org.booklore.service.NotificationService;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.moonsync.store.FakeMoonStoreFactory;
import org.booklore.service.moonsync.store.InMemoryMoonStore;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MoonSyncServiceTest {

    @Mock
    private AppSettingService appSettingService;
    @Mock
    private UserRepository userRepository;
    @Mock
    private AuthenticationService authenticationService;
    @Mock
    private MoonBookLinkService linkService;
    @Mock
    private MoonProgressService progressService;
    @Mock
    private MoonHighlightService highlightService;
    @Mock
    private DeletedHighlights deletedHighlights;
    @Mock
    private MoonSyncHistory history;
    @Mock
    private MoonWarningService warnings;
    @Mock
    private MoonSyncAll syncAll;
    @Mock
    private MoonInspector inspector;
    @Mock
    private NotificationService notificationService;

    private final AppProperties appProperties = new AppProperties();
    private final FakeMoonStoreFactory storeFactory = new FakeMoonStoreFactory(new InMemoryMoonStore(Clock.systemUTC()));
    private MoonSyncSettings stored = new MoonSyncSettings();
    private MoonSyncService service;

    @BeforeEach
    void setUp() {
        when(appSettingService.getAppSettings()).thenAnswer(_ -> AppSettings.builder().moonSyncSettings(stored).build());
        doAnswer(call -> stored = call.getArgument(1)).when(appSettingService).updateSetting(eq(AppSettingKey.MOON_SYNC_SETTINGS), any());
        when(userRepository.existsById(7L)).thenReturn(true);
        service = new MoonSyncService(appSettingService, appProperties, userRepository, authenticationService, storeFactory, linkService,
                progressService, highlightService, deletedHighlights, history, warnings, syncAll, inspector, notificationService);
    }

    @Test
    void linksBooksWhenTurnedOn() {
        MoonSyncSettings settings = connected();

        service.saveSettings(settings);

        assertThat(stored).isEqualTo(settings);
        verify(linkService).linkNewBooksInBackground(settings);
    }

    @Test
    void turningOffEndsTheLinkingUnderWay() {
        stored = connected();
        MoonSyncSettings settings = connected();
        settings.getConnection().setEnabled(false);

        service.saveSettings(settings);

        verify(linkService).linkNewBooksInBackground(settings);
    }

    @Test
    void doesNotLookThroughTheFolderForOtherSwitches() {
        stored = connected();
        MoonSyncSettings settings = connected();
        settings.getProgress().setEnabled(true);

        service.saveSettings(settings);

        assertThat(stored.getProgress().isEnabled()).isTrue();
        verify(linkService, never()).linkNewBooksInBackground(any());
    }

    @Test
    void tellsOpenPagesWhenWarningsMayNotCountAnyMore() {
        stored = connected();
        stored.getProgress().setEnabled(true);
        MoonSyncSettings dryRun = connected();
        dryRun.getProgress().setEnabled(true);
        dryRun.getRunning().setDryRun(true);
        service.saveSettings(dryRun);
        verify(warnings, never()).tell(7L);

        service.saveSettings(connected());

        verify(warnings).tell(7L);
    }

    @Test
    void syncsEachBookOnceWhenThatIsTurnedOn() {
        stored = connected();
        stored.getConnection().setEnabled(false);
        service.saveSettings(connected());
        verify(syncAll, never()).start();

        MoonSyncSettings withProgress = connected();
        withProgress.getProgress().setEnabled(true);
        service.saveSettings(withProgress);
        verify(syncAll).start();

        MoonSyncSettings otherSwitch = connected();
        otherSwitch.getProgress().setEnabled(true);
        otherSwitch.getProgress().getExactToMoon().setEpub(true);
        service.saveSettings(otherSwitch);
        verify(syncAll).start();

        MoonSyncSettings otherFolder = connected();
        otherFolder.getProgress().setEnabled(true);
        otherFolder.getConnection().setDriveFolderId("another");
        service.saveSettings(otherFolder);
        verify(syncAll, times(2)).start();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "1AbC_d-9",
            " 1AbC_d-9 ",
            "https://drive.google.com/drive/folders/1AbC_d-9",
            "https://drive.google.com/drive/u/0/folders/1AbC_d-9?usp=sharing",
            "https://drive.google.com/open?id=1AbC_d-9&usp=drive_fs"
    })
    void takesTheFolderIdOrItsLink(String input) {
        MoonSyncSettings settings = connected();
        settings.getConnection().setDriveFolderId(input);

        service.saveSettings(settings);

        assertThat(stored.getConnection().getDriveFolderId()).isEqualTo("1AbC_d-9");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Books/Moon+", "https://example.com/folders/1AbC", "a' or 'b' in parents"})
    void refusesWhatCannotBeAFolderId(String input) {
        MoonSyncSettings settings = connected();
        settings.getConnection().setDriveFolderId(input);

        assertRefused(settings);
    }

    @Test
    void cannotBeTurnedOnHalfConnected() {
        MoonSyncSettings withoutFolder = connected();
        withoutFolder.getConnection().setDriveFolderId(" ");
        MoonSyncSettings withoutUser = connected();
        withoutUser.getConnection().setLinkedUserId(null);
        MoonSyncSettings withUnknownUser = connected();
        withUnknownUser.getConnection().setLinkedUserId(8L);

        assertRefused(withoutFolder);
        assertRefused(withoutUser);
        assertRefused(withUnknownUser);
    }

    @Test
    void aDeletedLinkedUserDoesNotKeepSettingsFromBeingSaved() {
        stored = connected();
        when(userRepository.existsById(7L)).thenReturn(false);
        MoonSyncSettings switched = connected();
        switched.getRunning().setDryRun(true);
        MoonSyncSettings off = connected();
        off.getConnection().setEnabled(false);

        service.saveSettings(switched);
        assertThat(stored.getRunning().isDryRun()).isTrue();
        service.saveSettings(off);
        assertThat(stored.getConnection().isEnabled()).isFalse();
    }

    @Test
    void cannotBeTurnedOnForADeletedUser() {
        stored = connected();
        stored.getConnection().setEnabled(false);
        when(userRepository.existsById(7L)).thenReturn(false);

        assertRefused(connected());
    }

    @Test
    void aFailedTestStillSaysWhomToShareTheFolderWith() {
        storeFactory.folderFailure = Problem.FOLDER_NOT_SHARED;

        assertThat(service.testConnection(new MoonSyncSettings.Connection()))
                .isEqualTo(new MoonConnectionTestResult(FakeMoonStoreFactory.ACCOUNT, null, Problem.FOLDER_NOT_SHARED));
    }

    @Test
    void testsAConnectionThatIsNotSaved() {
        MoonSyncSettings.Connection connection = new MoonSyncSettings.Connection();
        connection.setDriveFolderId("https://drive.google.com/drive/folders/1AbC");

        assertThat(service.testConnection(connection).problem()).isNull();
        assertThat(service.testConnection(connection).folder().folderName()).isEqualTo("1AbC");
        storeFactory.failure = Problem.CREDENTIALS_NOT_FOUND;
        assertThat(service.testConnection(connection).problem()).isEqualTo(Problem.CREDENTIALS_NOT_FOUND);
        verify(appSettingService, never()).updateSetting(any(), any());
    }

    private void assertRefused(MoonSyncSettings settings) {
        assertThatThrownBy(() -> service.saveSettings(settings)).isInstanceOf(APIException.class);
        verify(appSettingService, never()).updateSetting(any(), any());
    }

    private static MoonSyncSettings connected() {
        MoonSyncSettings settings = new MoonSyncSettings();
        settings.getConnection().setEnabled(true);
        settings.getConnection().setLinkedUserId(7L);
        settings.getConnection().setDriveFolderId("1AbC");
        return settings;
    }
}
