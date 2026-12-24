package org.booklore.service.moonsync.store.drive;

import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreContract;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class GoogleDriveMoonStoreTest extends MoonStoreContract {

    private static final String PO = "Dune.epub.po";
    private static final String EMAIL = "moon@project.iam.gserviceaccount.com";

    private static KeyPair keys;

    @TempDir
    private Path directory;

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final FakeDrive drive = new FakeDrive(clock, objectMapper);
    private final List<Duration> waits = new ArrayList<>();
    private Duration requestTimeout = DriveClient.REQUEST_TIMEOUT;

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
    }

    @Override
    protected MoonStore newStore() {
        return store(keyFile(), FakeDrive.FOLDER);
    }

    private GoogleDriveMoonStore store(String keyFile, String folderId) {
        return new GoogleDriveMoonStore(new DriveClient(drive, objectMapper, clock, waits::add, requestTimeout, keyFile), folderId);
    }

    private String keyFile() {
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(keys.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        return file(objectMapper.writeValueAsString(
                Map.of("type", "service_account", "client_email", EMAIL, "private_key_id", "key-1", "private_key", pem)));
    }

    private String file(String content) {
        try {
            return Files.writeString(directory.resolve("service-account.json"), content).toString();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // --- files

    @Test
    void replacesTheContentUnderTheSameId() {
        FakeDrive.File file = drive.add(PO, START, "old");
        drive.requests.clear();

        store.write(PO, bytes("new"));

        assertThat(drive.files).containsOnlyKeys(file.id);
        assertThat(file.content).asString().isEqualTo("new");
        assertThat(drive.requestsTo("/upload/")).containsExactly("PATCH /upload/drive/v3/files/" + file.id);
        assertThat(drive.requests).noneMatch(request -> request.method().equals("DELETE"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void ofFilesWithOneNameTheOneWrittenLastCountsWhereverItIsListed(boolean first) {
        Instant longAgo = Instant.parse("2019-04-05T00:13:54Z");
        FakeDrive.File leftover = first ? null : drive.add(PO, longAgo, "leftover");
        FakeDrive.File current = drive.add(PO, START, "current");
        if (first) {
            leftover = drive.add(PO, longAgo, "leftover");
        }

        assertThat(store.list()).extracting(MoonFile::modifiedAt).containsExactly(START);
        assertThat(content(PO)).isEqualTo("current");

        store.write(PO, bytes("new"));

        assertThat(current.content).asString().isEqualTo("new");
        assertThat(leftover.content).asString().isEqualTo("leftover");
    }

    @Test
    void listsAFolderOfSeveralPages() {
        drive.pageSize = 2;
        for (int i = 0; i < 5; i++) {
            drive.add("Book " + i + ".epub.po", START, "abc");
        }

        assertThat(store.list()).hasSize(5);
    }

    @Test
    void aLostAnswerDoesNotMakeASecondFile() {
        drive.failures.add(FakeDrive.none()); // the look-up
        drive.failures.add(FakeDrive.none()); // the id
        drive.failures.add(FakeDrive.answerLost());

        MoonFile written = store.write(PO, bytes("abc"));

        assertThat(drive.files).hasSize(1);
        assertThat(store.find(PO)).contains(written);
    }

    // --- writing again after a failure

    @Test
    void moonsChangeWhileWaitingToWriteAgainIsKept() {
        FakeDrive.File file = drive.add(PO, START, "old");
        Optional<MoonFile> seen = store.find(PO);
        drive.failures.add(FakeDrive.none()); // the look before the write
        drive.failures.add(FakeDrive.errorWhile(503, () -> {
            clock.advance(Duration.ofSeconds(1));
            file.content = bytes("by Moon+");
            file.modifiedAt = clock.instant();
        }));

        assertThat(store.writeIfUnchanged(PO, bytes("new"), seen)).isEmpty();
        assertThat(content(PO)).isEqualTo("by Moon+");
    }

    @Test
    void aFileDeletedRightBeforeTheWriteStaysDeleted() {
        drive.add(PO, START, "old");
        Optional<MoonFile> seen = store.find(PO);
        drive.failures.add(FakeDrive.none()); // the look before the write
        drive.failures.add((next, request) -> {
            drive.files.clear();
            return next.apply(request);
        });

        assertThat(store.writeIfUnchanged(PO, bytes("new"), seen)).isEmpty();
        assertThat(store.list()).isEmpty();
    }

    @Test
    void moonsNewFileWhileWaitingToWriteAgainIsKept() {
        drive.failures.addAll(List.of(FakeDrive.none(), FakeDrive.none())); // the id and the look
        drive.failures.add(FakeDrive.errorWhile(429, () -> drive.add(PO, clock.instant(), "by Moon+")));

        assertThat(store.writeIfUnchanged(PO, bytes("new"), Optional.empty())).isEmpty();
        assertThat(drive.files.values()).singleElement().satisfies(file -> assertThat(file.content).asString().isEqualTo("by Moon+"));
    }

    @Test
    void writesAgainWhenNothingChanged() {
        drive.add(PO, START, "old");
        Optional<MoonFile> seen = store.find(PO);
        drive.failures.addAll(List.of(FakeDrive.none(), FakeDrive.error(503, "backendError")));

        assertThat(store.writeIfUnchanged(PO, bytes("new"), seen)).isEqualTo(store.find(PO)).isPresent();
        assertThat(content(PO)).isEqualTo("new");
    }

    @Test
    void itsOwnWriteIsNotSomeoneElsesChangeWhenTheAnswerWasLost() {
        drive.add(PO, START, "old");
        Optional<MoonFile> seen = store.find(PO);
        clock.advance(Duration.ofSeconds(1));
        drive.failures.addAll(List.of(FakeDrive.none(), FakeDrive.answerLost()));

        assertThat(store.writeIfUnchanged(PO, bytes("new"), seen)).isEqualTo(store.find(PO)).isPresent();
        assertThat(content(PO)).isEqualTo("new");
    }

    @Test
    void itsOwnNewFileIsNotSomeoneElsesWhenTheAnswerWasLost() {
        drive.failures.addAll(List.of(FakeDrive.none(), FakeDrive.none(), FakeDrive.answerLost()));

        assertThat(store.writeIfUnchanged(PO, bytes("new"), Optional.empty())).isEqualTo(store.find(PO)).isPresent();
        assertThat(drive.files).hasSize(1);
    }

    @Test
    void moonsChangeIsKeptWhenTheTokenIsWithdrawnAtTheWrite() {
        FakeDrive.File file = drive.add(PO, START, "old");
        Optional<MoonFile> seen = store.find(PO);
        drive.failures.addAll(List.of(FakeDrive.none(), FakeDrive.errorWhile(401, () -> file.content = bytes("by Moon+"))));

        assertThat(store.writeIfUnchanged(PO, bytes("new"), seen)).isEmpty();
        assertThat(content(PO)).isEqualTo("by Moon+");
    }

    // --- failures that pass

    @Test
    void doesNotWaitForeverForTheRestOfAnAnswer() {
        requestTimeout = Duration.ofMillis(20);
        MoonStore impatient = store(keyFile(), FakeDrive.FOLDER);
        drive.failures.add(FakeDrive.stalled());

        assertThat(impatient.list()).isEmpty();
        assertThat(waits).containsExactly(Duration.ofSeconds(1));
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 502, 503, 504})
    void triesAgainWaitingLongerEachTime(int status) {
        drive.add(PO, START, "abc");
        drive.failures.addAll(List.of(FakeDrive.error(status, "backendError"), FakeDrive.noAnswer(), FakeDrive.error(status, "backendError")));

        assertThat(store.find(PO)).isPresent();
        assertThat(waits).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));
    }

    @Test
    void givesUpAfterAFewAttempts() {
        for (int i = 0; i < 4; i++) {
            drive.failures.add(FakeDrive.noAnswer());
        }

        assertProblem(Problem.UNREACHABLE, () -> store.list());
        assertThat(waits).hasSize(3);
        assertThat(store.list()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"429, rateLimitExceeded", "403, rateLimitExceeded", "403, userRateLimitExceeded"})
    void slowsDownWhenDriveAsks(int status, String reason) {
        drive.failures.add(FakeDrive.error(status, reason));

        assertThat(store.list()).isEmpty();
        assertThat(waits).containsExactly(Duration.ofSeconds(1));
    }

    @Test
    void waitsAsLongAsDriveSays() {
        drive.failures.add(FakeDrive.retryAfter(429, 12));

        assertThat(store.list()).isEmpty();
        assertThat(waits).containsExactly(Duration.ofSeconds(12));
    }

    @Test
    void doesNotWaitForMinutes() {
        drive.failures.add(FakeDrive.retryAfter(429, 600));

        assertProblem(Problem.RATE_LIMITED, () -> store.list());
        assertThat(waits).isEmpty();
    }

    // --- signing in

    @Test
    void signsInOnceUntilTheTokenRunsOut() {
        store.list();
        store.list();
        assertThat(drive.tokensGiven).isEqualTo(1);

        clock.advance(Duration.ofMinutes(59));
        store.list();
        assertThat(drive.tokensGiven).isEqualTo(2);
    }

    @Test
    void signsInAgainWhenTheTokenIsWithdrawn() {
        store.list();
        drive.failures.add(FakeDrive.error(401, "authError"));

        assertThat(store.list()).isEmpty();
        assertThat(drive.tokensGiven).isEqualTo(2);
    }

    @Test
    void asksForATokenWithASignedRequest() throws Exception {
        store.list();

        SignedJWT jwt = SignedJWT.parse(drive.assertions.getFirst());
        assertThat(jwt.verify(new RSASSAVerifier((RSAPublicKey) keys.getPublic()))).isTrue();
        assertThat(jwt.getHeader().getKeyID()).isEqualTo("key-1");
        assertThat(jwt.getJWTClaimsSet().getIssuer()).isEqualTo(EMAIL);
        assertThat(jwt.getJWTClaimsSet().getAudience()).containsExactly("https://oauth2.googleapis.com/token");
        assertThat(jwt.getJWTClaimsSet().getStringClaim("scope")).isEqualTo("https://www.googleapis.com/auth/drive");
    }

    // --- what can be wrong with the settings

    @Test
    void readsTheFolder() {
        assertThat(store(keyFile(), FakeDrive.FOLDER).folder()).isEqualTo(new GoogleDriveMoonStore.Folder("Cache", true));
    }

    @Test
    void noFileSet() {
        assertProblem(Problem.CREDENTIALS_NOT_SET, () -> store(" ", FakeDrive.FOLDER).list());
        assertProblem(Problem.CREDENTIALS_NOT_SET, () -> store(null, FakeDrive.FOLDER).list());
    }

    @Test
    void fileMissing() {
        assertProblem(Problem.CREDENTIALS_NOT_FOUND, () -> store(directory.resolve("none.json").toString(), FakeDrive.FOLDER).list());
        assertProblem(Problem.CREDENTIALS_NOT_FOUND, () -> store(directory.toString(), FakeDrive.FOLDER).list());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "secret-looking text", "{}", "[]",
            "{\"client_email\":\"a@b\",\"private_key\":\"secret-looking text\"}",
            "{\"client_email\":\"a@b\",\"private_key\":\"c2VjcmV0\"}",
    })
    void fileIsNotAKeyAndIsNotQuoted(String content) {
        assertThatExceptionOfType(MoonStoreException.class)
                .isThrownBy(() -> store(file(content), FakeDrive.FOLDER).list())
                .satisfies(e -> assertThat(e.getProblem()).isEqualTo(Problem.CREDENTIALS_INVALID))
                .withMessageNotContaining("secret")
                .withNoCause();
    }

    @Test
    void keyRejected() {
        drive.tokenFailures.add((_, _) -> new FakeDrive.Answer(400, Map.of(), bytes("{\"error\":\"invalid_grant\"}")));

        assertProblem(Problem.CREDENTIALS_REJECTED, () -> store.list());
    }

    @Test
    void folderNotShared() {
        assertProblem(Problem.FOLDER_NOT_SHARED, () -> store(keyFile(), "folder-2").list());
        assertProblem(Problem.FOLDER_NOT_SHARED, () -> store(keyFile(), "folder-2").folder());
    }

    @Test
    void folderInTheTrash() {
        drive.trashed = true;

        assertProblem(Problem.FOLDER_NOT_SHARED, () -> store(keyFile(), FakeDrive.FOLDER).folder());
    }

    @Test
    void folderNotSet() {
        assertProblem(Problem.FOLDER_NOT_SET, () -> store(keyFile(), "").list());
        assertThat(drive.requests).isEmpty();
    }

    @Test
    void folderIsAFile() {
        FakeDrive.File file = drive.add(PO, START, "abc");

        assertProblem(Problem.NOT_A_FOLDER, () -> store(keyFile(), file.id).folder());
    }

    /** What Google documents for a service account that adds a file to a personal Drive; not seen yet. */
    @Test
    void saysWhenTheServiceAccountMayNotAddFiles() {
        // The new id, the look, the write.
        drive.failures.addAll(List.of(FakeDrive.none(), FakeDrive.none(), FakeDrive.error(403, "storageQuotaExceeded")));

        assertProblem(Problem.NO_STORAGE, () -> store.writeIfUnchanged(PO, bytes("new"), Optional.empty()));
        assertThat(waits).isEmpty();
    }

    /** A file that is there counts for its owner's storage, so this isn't about the service account. */
    @Test
    void aFullDriveIsNotTakenForAMissingFile() {
        drive.add(PO, START, "abc");
        Optional<MoonFile> seen = store.find(PO);
        drive.failures.addAll(List.of(FakeDrive.none(), FakeDrive.error(403, "storageQuotaExceeded")));

        assertProblem(Problem.UNEXPECTED, () -> store.writeIfUnchanged(PO, bytes("new"), seen));
    }

    @Test
    void folderSharedForReadingOnly() {
        drive.add(PO, START, "abc");
        drive.writable = false;

        assertThat(store(keyFile(), FakeDrive.FOLDER).folder().writable()).isFalse();
        assertProblem(Problem.READ_ONLY, () -> store.write(PO, bytes("new")));
        assertProblem(Problem.READ_ONLY, () -> store.writeIfUnchanged(PO, bytes("new"), store.find(PO)));
        assertThat(waits).isEmpty();
    }

    @Test
    void driveApiTurnedOff() {
        drive.failures.add(FakeDrive.error(403, "accessNotConfigured"));

        assertProblem(Problem.DRIVE_API_DISABLED, () -> store.list());
    }

    @Test
    void looksOnceBeforeItWrites() {
        Optional<MoonFile> seen = Optional.of(store.write(PO, bytes("old")));
        drive.requests.clear();

        store.writeIfUnchanged(PO, bytes("new"), seen);

        assertThat(drive.requests).extracting(HttpRequest::method).containsExactly("GET", "PATCH");
    }

    private static void assertProblem(Problem problem, Runnable use) {
        assertThatExceptionOfType(MoonStoreException.class).isThrownBy(use::run)
                .satisfies(e -> assertThat(e.getProblem()).isEqualTo(problem));
    }
}
