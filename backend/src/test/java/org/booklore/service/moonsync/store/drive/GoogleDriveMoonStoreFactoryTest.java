package org.booklore.service.moonsync.store.drive;

import org.booklore.config.AppProperties;
import org.booklore.service.moonsync.store.MoonConnection;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.booklore.service.moonsync.store.MoonStoreFactory.FolderInfo;

class GoogleDriveMoonStoreFactoryTest {

    @TempDir
    private Path directory;

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final FakeDrive drive = new FakeDrive(Clock.systemUTC(), objectMapper);
    private final AppProperties appProperties = new AppProperties();
    private final GoogleDriveMoonStoreFactory factory = new GoogleDriveMoonStoreFactory(drive, objectMapper, appProperties);

    @BeforeEach
    void setUp() throws Exception {
        appProperties.getMoonSync().setServiceAccountFile(keyFileOf("environment@example.com"));
    }

    @Test
    void theFileInTheSettingsComesBeforeTheOneInTheEnvironment() throws Exception {
        assertThat(factory.account(connection(keyFileOf("settings@example.com")))).isEqualTo("settings@example.com");
        assertThat(factory.account(connection(null))).isEqualTo("environment@example.com");
        assertThat(factory.account(connection(" "))).isEqualTo("environment@example.com");
    }

    @Test
    void withoutAnyFileThereIsNoAccount() {
        appProperties.getMoonSync().setServiceAccountFile("");

        assertThatExceptionOfType(MoonStoreException.class).isThrownBy(() -> factory.account(connection(null)))
                .satisfies(e -> assertThat(e.getProblem()).isEqualTo(Problem.CREDENTIALS_NOT_SET));
    }

    @Test
    void countsMoonsFilesInTheFolder() {
        drive.add("Dune.epub.po", Clock.systemUTC().instant(), "a");
        drive.add("Emma.epub.po", Clock.systemUTC().instant(), "b");
        drive.add("Dune.epub.an", Clock.systemUTC().instant(), "c");
        drive.add("books.sync", Clock.systemUTC().instant(), "d");
        drive.writable = false;

        assertThat(factory.inspect(connection(null))).isEqualTo(new FolderInfo("Cache", false, 2, 1));
    }

    @Test
    void signsInOnceForAllStoresOfOneKey() throws Exception {
        factory.open(connection(null)).list();
        factory.open(connection(null)).list();
        assertThat(drive.tokensGiven).isEqualTo(1);

        factory.open(connection(keyFileOf("settings@example.com"))).list();
        assertThat(drive.tokensGiven).isEqualTo(2);
    }

    @Test
    void signsInAgainWhenTheKeyFileIsReplaced() throws Exception {
        String file = keyFileOf("settings@example.com");
        factory.open(connection(file)).list();

        Files.copy(Path.of(keyFileOf("another@example.com")), Path.of(file), StandardCopyOption.REPLACE_EXISTING);
        Files.setLastModifiedTime(Path.of(file), FileTime.from(Clock.systemUTC().instant().plusSeconds(60)));
        factory.open(connection(file)).list();

        assertThat(drive.tokensGiven).isEqualTo(2);
    }

    private static MoonConnection connection(String serviceAccountFile) {
        return new MoonConnection(FakeDrive.FOLDER, serviceAccountFile);
    }

    private String keyFileOf(String email) throws IOException, NoSuchAlgorithmException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        String key = Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded());
        String pem = "-----BEGIN PRIVATE KEY-----\n" + key + "\n-----END PRIVATE KEY-----\n";
        return Files.writeString(directory.resolve(email + ".json"), objectMapper.writeValueAsString(
                Map.of("type", "service_account", "client_email", email, "private_key_id", "key-1", "private_key", pem))).toString();
    }
}
