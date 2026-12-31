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
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class GoogleDriveMoonStoreTest extends MoonStoreContract {

    private static final String PO = "Dune.epub.po";
    private static final String EMAIL = "moon@project.iam.gserviceaccount.com";

    /** The folders for spare files, those in them, the spare files, the one that is taken, and whether the file is there by now. */
    private static final List<FakeDrive.Failure> BEFORE_TAKING_A_SPARE = Collections.nCopies(5, FakeDrive.none());

    private static KeyPair keys;

    @TempDir
    private Path directory;

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final FakeDrive drive = new FakeDrive(clock, objectMapper);
    private final List<Duration> waits = new ArrayList<>();
    private Duration requestTimeout = DriveClient.REQUEST_TIMEOUT;
    private String spares;
    private FakeDrive.File spare;

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
    }

    @Override
    protected MoonStore newStore() {
        spares = drive.addFolder(FakeDrive.FOLDER, "Grimmory spares");
        spare = drive.addSpare(drive.addFolder(spares, "01"), "grimmory-spare-0001.po");
        return store(keyFile(), FakeDrive.FOLDER);
    }

    @Override
    protected void moonWrites(String name, String content) {
        drive.add(name, clock.instant(), content);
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

        assertThat(drive.inFolder()).containsExactly(file);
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

    // --- a file that isn't there yet

    /** Moon+ only sees files that it made itself, and those keep that when they are moved and renamed. */
    @Test
    void makesAFileFromASpareOneThatMoonMade() {
        MoonFile written = store.writeIfUnchanged(PO, bytes("new"), Optional.empty()).orElseThrow();

        assertThat(drive.inFolder()).containsExactly(spare);
        assertThat(spare.name).isEqualTo(PO);
        assertThat(store.find(PO)).hasValue(written);
        assertThat(content(PO)).isEqualTo("new");
        assertThat(drive.requests).noneMatch(request -> request.method().equals("POST") && request.uri().getPath().contains("/files"));
    }

    @Test
    void usesEachSpareFileOnce() {
        drive.addSpare(spares, "grimmory-spare-0002.po");
        assertThat(store.spareFiles()).isEqualTo(2);

        store.writeIfUnchanged(PO, bytes("one"), Optional.empty());
        assertThat(store.spareFiles()).isEqualTo(1);
        store.writeIfUnchanged("Other.epub.po", bytes("two"), Optional.empty());

        assertThat(content(PO)).isEqualTo("one");
        assertThat(content("Other.epub.po")).isEqualTo("two");
        assertThat(store.spareFiles()).isZero();
    }

    /** Google's lists can lag behind: a file is still in the one of its old folder, under its old name. */
    @Test
    void leavesASpareFileAloneThatOnlyTheListStillHas() {
        onlyTheListStillHasIt(() -> {
            spare.name = "Other.epub.po";
            spare.parent = FakeDrive.FOLDER;
        });
    }

    @Test
    void leavesASpareFileAloneThatWasJustPutInTheTrash() {
        onlyTheListStillHasIt(() -> spare.trashed = true);
    }

    private void onlyTheListStillHasIt(Runnable change) {
        FakeDrive.File second = drive.addSpare(spares, "grimmory-spare-0002.po");
        // The folders, those in it, the spare files; and then one of them is gone from there.
        drive.failures.addAll(List.of(FakeDrive.none(), FakeDrive.none(), (next, request) -> {
            FakeDrive.Answer list = next.apply(request);
            change.run();
            return list;
        }));

        store.writeIfUnchanged(PO, bytes("new"), Optional.empty());

        assertThat(second.name).isEqualTo(PO);
        assertThat(spare.content).asString().isEqualTo("spare");
    }

    @Test
    void takesSpareFilesFromEveryFolderOfThatName() {
        drive.files.remove(spare.id);
        FakeDrive.File other = drive.addSpare(drive.addFolder(FakeDrive.FOLDER, "Grimmory spares"), "grimmory-spare-0001.po");

        store.writeIfUnchanged(PO, bytes("new"), Optional.empty());

        assertThat(other.name).isEqualTo(PO);
    }

    @Test
    void saysWhenThereIsNoSpareFileLeft() {
        spare.name = "My notes.txt";
        drive.addFolder(spares, "grimmory-spare-files");
        drive.addSpare(FakeDrive.FOLDER, "grimmory-spare-0002.po");
        drive.addSpare(drive.addFolder(FakeDrive.FOLDER, "Something else"), "grimmory-spare-0003.po");

        assertThat(store.spareFiles()).isZero();
        assertProblem(Problem.NO_SPARE_FILES, () -> store.writeIfUnchanged(PO, bytes("new"), Optional.empty()));
        assertThat(spare.content).asString().isEqualTo("spare");
    }

    @Test
    void saysSoTooWithoutAFolderForThem() {
        drive.files.clear();

        assertThat(store.spareFiles()).isZero();
        assertProblem(Problem.NO_SPARE_FILES, () -> store.writeIfUnchanged(PO, bytes("new"), Optional.empty()));
    }

    @Test
    void moonsFileThatAppearsWhileLookingForASpareOneIsKept() {
        drive.failures.add((next, request) -> {
            drive.add(PO, clock.instant(), "by Moon+");
            return next.apply(request);
        });

        assertThat(store.writeIfUnchanged(PO, bytes("new"), Optional.empty())).isEmpty();
        assertThat(content(PO)).isEqualTo("by Moon+");
        assertThat(store.spareFiles()).isEqualTo(1);
    }

    @Test
    void aSpareFileDeletedRightBeforeTheWriteMakesNoFile() {
        drive.failures.addAll(BEFORE_TAKING_A_SPARE);
        drive.failures.add((next, request) -> {
            drive.files.remove(spare.id);
            return next.apply(request);
        });

        assertThat(store.writeIfUnchanged(PO, bytes("new"), Optional.empty())).isEmpty();
        assertThat(store.list()).isEmpty();
    }

    // --- a file that gets another name

    /** Moon+ goes on seeing it then, and no spare file is needed. */
    @Test
    void aRenamedFileKeepsItsId() {
        FakeDrive.File file = drive.add("Old.epub.po", START, "old");
        Optional<MoonFile> seen = store.find("Old.epub.po");
        drive.requests.clear();

        assertThat(store.renameIfUnchanged(seen.orElseThrow(), PO, bytes("new"))).isEqualTo(store.find(PO)).isPresent();

        assertThat(drive.inFolder()).containsExactly(file);
        assertThat(drive.requestsTo("/upload/")).as("in a single request").containsExactly("PATCH /upload/drive/v3/files/" + file.id);
        assertThat(content(PO)).isEqualTo("new");
        assertThat(store.spareFiles()).isEqualTo(1);
    }

    @Test
    void moonsNewFileOfTheNameWhileWaitingToRenameAgainIsKept() {
        drive.add("Old.epub.po", START, "old");
        Optional<MoonFile> seen = store.find("Old.epub.po");
        drive.failures.addAll(List.of(FakeDrive.none(), FakeDrive.none())); // the looks before
        drive.failures.add(FakeDrive.errorWhile(503, () -> drive.add(PO, clock.instant(), "by Moon+")));

        assertThat(store.renameIfUnchanged(seen.orElseThrow(), PO, bytes("new"))).isEmpty();
        assertThat(content(PO)).isEqualTo("by Moon+");
        assertThat(content("Old.epub.po")).isEqualTo("old");
    }

    @Test
    void aRenamedFileIsKnownWhenTheAnswerWasLost() {
        FakeDrive.File file = drive.add("Old.epub.po", START, "old");
        Optional<MoonFile> seen = store.find("Old.epub.po");
        drive.failures.addAll(List.of(FakeDrive.none(), FakeDrive.none(), FakeDrive.answerLost()));

        assertThat(store.renameIfUnchanged(seen.orElseThrow(), PO, bytes("new"))).isEqualTo(store.find(PO)).isPresent();
        assertThat(drive.inFolder()).containsExactly(file);
    }

    @Test
    void aFileDeletedRightBeforeItIsRenamedStaysDeleted() {
        drive.add("Old.epub.po", START, "old");
        Optional<MoonFile> seen = store.find("Old.epub.po");
        drive.failures.addAll(List.of(FakeDrive.none(), FakeDrive.none()));
        drive.failures.add((next, request) -> {
            drive.files.clear();
            return next.apply(request);
        });

        assertThat(store.renameIfUnchanged(seen.orElseThrow(), PO, bytes("new"))).isEmpty();
        assertThat(store.list()).isEmpty();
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
        drive.failures.addAll(BEFORE_TAKING_A_SPARE);
        drive.failures.add(FakeDrive.errorWhile(429, () -> drive.add(PO, clock.instant(), "by Moon+")));

        assertThat(store.writeIfUnchanged(PO, bytes("new"), Optional.empty())).isEmpty();
        assertThat(drive.inFolder()).singleElement().satisfies(file -> assertThat(file.content).asString().isEqualTo("by Moon+"));
        assertThat(store.spareFiles()).isEqualTo(1);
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
        drive.failures.addAll(BEFORE_TAKING_A_SPARE);
        drive.failures.add(FakeDrive.answerLost());

        assertThat(store.writeIfUnchanged(PO, bytes("new"), Optional.empty())).isEqualTo(store.find(PO)).isPresent();
        assertThat(drive.inFolder()).containsExactly(spare);
    }

    /** Moon+ sees the new file at once, and writes into it. */
    @Test
    void whatMoonWroteIntoTheNewFileWhenTheAnswerWasLostIsNotTakenForItsOwn() {
        drive.failures.addAll(BEFORE_TAKING_A_SPARE);
        drive.failures.add((next, request) -> {
            next.apply(request);
            spare.content = bytes("by Moon+");
            throw new IOException("connection reset");
        });

        assertThat(store.writeIfUnchanged(PO, bytes("new"), Optional.empty())).isEmpty();
        assertThat(content(PO)).isEqualTo("by Moon+");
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
