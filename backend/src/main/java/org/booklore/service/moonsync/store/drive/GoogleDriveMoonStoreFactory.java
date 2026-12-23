package org.booklore.service.moonsync.store.drive;

import lombok.RequiredArgsConstructor;
import org.booklore.config.AppProperties;
import org.booklore.service.moonsync.store.MoonConnection;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.net.http.HttpClient;
import java.time.Clock;
import java.util.List;

@Component
@RequiredArgsConstructor
public class GoogleDriveMoonStoreFactory implements MoonStoreFactory {

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final AppProperties appProperties;

    /** The last client, kept for its access token. */
    private DriveClient client;
    private String clientFile;

    @Override
    public synchronized MoonStore open(MoonConnection connection) {
        String file = serviceAccountFile(connection);
        if (client == null || !file.equals(clientFile)) {
            client = newClient(file);
            clientFile = file;
        }
        return new GoogleDriveMoonStore(client, connection.folderId());
    }

    @Override
    public String account(MoonConnection connection) {
        return ServiceAccountKey.read(serviceAccountFile(connection), objectMapper).email();
    }

    @Override
    public FolderInfo inspect(MoonConnection connection) {
        GoogleDriveMoonStore store = new GoogleDriveMoonStore(newClient(serviceAccountFile(connection)), connection.folderId());
        GoogleDriveMoonStore.Folder folder = store.folder();
        List<String> names = store.list().stream().map(MoonFile::name).toList();
        return new FolderInfo(folder.name(), folder.writable(),
                (int) names.stream().filter(MoonFile::isPosition).count(),
                (int) names.stream().filter(MoonFile::isNotes).count());
    }

    private DriveClient newClient(String serviceAccountFile) {
        return new DriveClient(httpClient, objectMapper, Clock.systemUTC(), Thread::sleep, DriveClient.REQUEST_TIMEOUT, serviceAccountFile);
    }

    private String serviceAccountFile(MoonConnection connection) {
        String file = connection.serviceAccountFile();
        if (file == null || file.isBlank()) {
            file = appProperties.getMoonSync().getServiceAccountFile();
        }
        return file == null ? "" : file.strip();
    }
}
