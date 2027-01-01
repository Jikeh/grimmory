package org.booklore.service.moonsync;

import org.booklore.config.AppProperties;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.APIException;
import org.booklore.model.dto.moonsync.MoonConnectionTestResult;
import org.booklore.model.dto.moonsync.MoonSyncAllRun;
import org.booklore.model.dto.moonsync.MoonSyncSettingsResponse;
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
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;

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
    private MoonPdfHighlightService pdfHighlightService;
    @Mock
    private MoonRenaming renaming;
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
        when(syncAll.last()).thenReturn(MoonSyncAllRun.NONE);
        doAnswer(call -> {
            call.<Runnable>getArgument(0).run();
            return null;
        }).when(syncAll).stopAndStore(any());
        service = new MoonSyncService(appSettingService, appProperties, userRepository, authenticationService, storeFactory, linkService,
                progressService, highlightService, pdfHighlightService, renaming, deletedHighlights, history, warnings, syncAll, inspector, notificationService);
    }

    @Test
    void linksBooksWhenTurnedOn() {
        MoonSyncSettings settings = connected();

        service.saveSettings(settings, false);

        assertThat(stored).isEqualTo(settings);
        verify(linkService).linkNewBooksInBackground(settings);
    }

    @Test
    void turningOffEndsTheLinkingUnderWay() {
        stored = connected();
        MoonSyncSettings settings = connected();
        settings.getConnection().setEnabled(false);

        service.saveSettings(settings, false);

        verify(linkService).linkNewBooksInBackground(settings);
    }

    @Test
    void doesNotLookThroughTheFolderForOtherSwitches() {
        stored = connected();
        MoonSyncSettings settings = connected();
        settings.getProgress().setEnabled(true);

        service.saveSettings(settings, false);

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
        service.saveSettings(dryRun, false);
        verify(warnings, never()).tell(7L);

        service.saveSettings(connected(), false);

        verify(warnings).tell(7L);
    }

    @Test
    void syncsEachBookOnceWhenThatIsTurnedOn() {
        stored = connected();
        stored.getConnection().setEnabled(false);
        service.saveSettings(connected(), false);
        verify(syncAll, never()).start();

        MoonSyncSettings withProgress = connected();
        withProgress.getProgress().setEnabled(true);
        service.saveSettings(withProgress, false);
        verify(syncAll).start();

        MoonSyncSettings otherSwitch = connected();
        otherSwitch.getProgress().setEnabled(true);
        otherSwitch.getProgress().getExactToMoon().setEpub(true);
        service.saveSettings(otherSwitch, false);
        verify(syncAll).start();

        MoonSyncSettings otherFolder = connected();
        otherFolder.getProgress().setEnabled(true);
        otherFolder.getConnection().setDriveFolderId("another");
        service.saveSettings(otherFolder, false);
        verify(syncAll, times(2)).start();
    }

    @Test
    void asksInsteadOfSavingWhenThatWouldSendToEveryBook() {
        stored = connected();
        MoonSyncSettings before = stored;
        MoonSyncSettings settings = connected();
        settings.getHighlights().setToMoon(true);
        when(linkService.syncedBooks(settings)).thenReturn(List.of(1L, 2L));

        MoonSyncSettingsResponse response = service.saveSettings(settings, true);

        assertThat(response.booksToConfirm()).isEqualTo(2);
        assertThat(response.settings()).isEqualTo(connected());
        assertThat(stored).isSameAs(before);
        verify(syncAll, never()).start();
        verify(linkService, never()).linkNewBooksInBackground(any());

        assertThat(service.saveSettings(settings, false).booksToConfirm()).isNull();
        assertThat(stored).isSameAs(settings);
        verify(syncAll).start();
    }

    static Stream<Arguments> changesThatSendToEveryBook() {
        return Stream.of(
                change("Grimmory to Moon+", _ -> {}, now -> now.getHighlights().setToMoon(true)),
                change("Sync progress", now -> now.getProgress().getExactToMoon().setPdf(true), now -> now.getProgress().setEnabled(true)),
                change("Enable Moon+ sync", now -> {
                    now.getHighlights().setToMoon(true);
                    now.getConnection().setEnabled(false);
                }, now -> now.getConnection().setEnabled(true)),
                change("another folder", now -> now.getHighlights().setToMoon(true), now -> now.getConnection().setDriveFolderId("another")),
                change("Delete in Moon+", now -> now.getHighlights().setToMoon(true), now -> now.getHighlights().setDeleteInMoon(true)),
                change("Create highlight files", now -> now.getHighlights().setToMoon(true), now -> now.getHighlights().setCreateMoonFiles(true)),
                change("Background sync", now -> now.getHighlights().setToMoon(true), now -> now.getRunning().setSweepEnabled(true)),
                change("a format while the background sync is on", now -> {
                    now.getProgress().setEnabled(true);
                    now.getRunning().setSweepEnabled(true);
                }, now -> now.getProgress().getExactToMoon().setEpub(true)),
                change("Start books in Moon+ while the background sync is on", now -> {
                    now.getProgress().setEnabled(true);
                    now.getProgress().getExactToMoon().setEpub(true);
                    now.getRunning().setSweepEnabled(true);
                }, now -> now.getProgress().setStartInMoon(true)),
                change("Only when Moon+ downloads the book off while the background sync is on", now -> {
                    now.getProgress().setEnabled(true);
                    now.getProgress().getExactToMoon().setEpub(true);
                    now.getProgress().setStartInMoon(true);
                    now.getProgress().setStartOnDownloadOnly(true);
                    now.getRunning().setSweepEnabled(true);
                }, now -> now.getProgress().setStartOnDownloadOnly(false)),
                // Its sync goes both ways, too, and can find what was only sent in a dry run until now.
                change("Moon+ to Grimmory", now -> now.getHighlights().setToMoon(true), now -> now.getHighlights().setToGrimmory(true)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("changesThatSendToEveryBook")
    void asksOnlyOutsideADryRun(String what, Consumer<MoonSyncSettings> before, Consumer<MoonSyncSettings> change) {
        assertThat(isAskedAbout(before, change)).isTrue();
        assertThat(isAskedAbout(before, change.andThen(now -> now.getRunning().setDryRun(true)))).isFalse();
    }

    static Stream<Arguments> changesThatSendToNoBook() {
        return Stream.of(
                change("Moon+ to Grimmory", _ -> {}, now -> now.getHighlights().setToGrimmory(true)),
                change("Sync progress, which takes over only", now -> now.getProgress().getExactToGrimmory().setEpub(true), now -> now.getProgress().setEnabled(true)),
                change("Enable Moon+ sync with nothing on", now -> now.getConnection().setEnabled(false), now -> now.getConnection().setEnabled(true)),
                change("Grimmory to Moon+ while sync is off", now -> now.getConnection().setEnabled(false), now -> now.getHighlights().setToMoon(true)),
                change("Delete in Moon+ without Grimmory to Moon+", _ -> {}, now -> now.getHighlights().setDeleteInMoon(true)),
                change("Background sync, which takes over only", now -> now.getHighlights().setToGrimmory(true), now -> now.getRunning().setSweepEnabled(true)),
                change("Background sync off", now -> {
                    now.getHighlights().setToMoon(true);
                    now.getRunning().setSweepEnabled(true);
                }, now -> now.getRunning().setSweepEnabled(false)),
                change("a format off while the background sync is on", now -> {
                    now.getProgress().setEnabled(true);
                    now.getProgress().getExactToMoon().setEpub(true);
                    now.getHighlights().setToMoon(true);
                    now.getRunning().setSweepEnabled(true);
                }, now -> now.getProgress().getExactToMoon().setEpub(false)),
                change("Start books in Moon+ with no format sent", now -> {
                    now.getProgress().setEnabled(true);
                    now.getHighlights().setToMoon(true);
                    now.getRunning().setSweepEnabled(true);
                }, now -> now.getProgress().setStartInMoon(true)),
                change("Only when Moon+ downloads the book", now -> {
                    now.getProgress().setEnabled(true);
                    now.getProgress().getExactToMoon().setEpub(true);
                    now.getProgress().setStartInMoon(true);
                    now.getRunning().setSweepEnabled(true);
                }, now -> now.getProgress().setStartOnDownloadOnly(true)),
                change("a format, which waits for the next sync of a book", now -> now.getProgress().setEnabled(true), now -> now.getProgress().getExactToMoon().setEpub(true)),
                change("Grimmory to Moon+ off", now -> {
                    now.getHighlights().setToGrimmory(true);
                    now.getHighlights().setToMoon(true);
                }, now -> now.getHighlights().setToMoon(false)),
                change("Enable Moon+ sync off", now -> now.getHighlights().setToMoon(true), now -> now.getConnection().setEnabled(false)),
                change("Dry run off", now -> {
                    now.getHighlights().setToMoon(true);
                    now.getRunning().setDryRun(true);
                }, now -> now.getRunning().setDryRun(false)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("changesThatSendToNoBook")
    void savesWithoutAskingWhatSendsToNoBook(String what, Consumer<MoonSyncSettings> before, Consumer<MoonSyncSettings> change) {
        assertThat(isAskedAbout(before, change)).isFalse();
    }

    @Test
    void asksAboutAFormatThatASyncOfAllBooksUnderWayWouldSend() {
        when(syncAll.last()).thenReturn(MoonSyncAllRun.started(Instant.now(), false));

        assertThat(isAskedAbout(now -> now.getProgress().setEnabled(true), now -> now.getProgress().getExactToMoon().setEpub(true))).isTrue();
    }

    private static Arguments change(String what, Consumer<MoonSyncSettings> before, Consumer<MoonSyncSettings> change) {
        return Arguments.of(what, before, change);
    }

    private boolean isAskedAbout(Consumer<MoonSyncSettings> before, Consumer<MoonSyncSettings> change) {
        stored = connected();
        before.accept(stored);
        MoonSyncSettings settings = connected();
        before.andThen(change).accept(settings);
        boolean asked = service.saveSettings(settings, true).booksToConfirm() != null;
        assertThat(stored == settings).as("saved").isEqualTo(!asked);
        return asked;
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

        service.saveSettings(settings, false);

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

        service.saveSettings(switched, false);
        assertThat(stored.getRunning().isDryRun()).isTrue();
        service.saveSettings(off, false);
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
        assertThatThrownBy(() -> service.saveSettings(settings, false)).isInstanceOf(APIException.class);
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
