package org.booklore.service.moonsync.store.drive;

import lombok.extern.slf4j.Slf4j;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.springframework.util.DigestUtils;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Moon+'s sync folder on Google Drive.
 *
 * <p>Drive knows files by id, not by name:
 * <ul>
 *   <li>Two files can have one name. The one written last counts, as in readsync: the others are leftovers of an old
 *       phone or a reinstall.</li>
 *   <li>A file keeps its id when it is written. Moon+ remembers ids until it hasn't used them for 10 minutes
 *       ({@code Gdrive.getGdriveFile}), so a file that was deleted and made again would be lost on it.</li>
 * </ul>
 */
@Slf4j
public final class GoogleDriveMoonStore implements MoonStore {

    static final String FILES_URL = "https://www.googleapis.com/drive/v3/files";
    static final String UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files";

    private static final String FOLDER_TYPE = "application/vnd.google-apps.folder";
    private static final String FILE_FIELDS = "id,name,modifiedTime,md5Checksum";

    private final DriveClient drive;
    private final String folderId;

    GoogleDriveMoonStore(DriveClient drive, String folderId) {
        this.drive = drive;
        this.folderId = folderId;
    }

    private record DriveFile(String id, MoonFile file) {
    }

    /**
     * The shared folder itself.
     *
     * @param writable whether the service account may change its files
     */
    public record Folder(String name, boolean writable) {
    }

    public Folder folder() {
        requireFolderId();
        JsonNode json;
        try {
            json = drive.getJson(FILES_URL + "/" + folderId, Map.of("fields", "name,mimeType,trashed,capabilities(canEdit)"));
        } catch (DriveNotFoundException e) {
            throw notShared(e);
        }
        if (!FOLDER_TYPE.equals(json.path("mimeType").asString())) {
            throw new MoonStoreException(Problem.NOT_A_FOLDER, folderId + " is a file, not a folder");
        }
        if (json.path("trashed").asBoolean(false)) {
            throw new MoonStoreException(Problem.FOLDER_NOT_SHARED, "The folder " + folderId + " is in the trash");
        }
        return new Folder(json.path("name").asString(), json.path("capabilities").path("canEdit").asBoolean(false));
    }

    @Override
    public List<MoonFile> list() {
        return newestOfEachName(search("")).stream().map(DriveFile::file).toList();
    }

    @Override
    public Optional<MoonFile> find(String name) {
        return lookUp(name).map(DriveFile::file);
    }

    /** For tests: a file must keep its id. */
    Optional<String> idOf(String name) {
        return lookUp(name).map(DriveFile::id);
    }

    @Override
    public Optional<byte[]> read(String name) {
        return lookUp(name).flatMap(found -> {
            try {
                return Optional.of(drive.get(FILES_URL + "/" + found.id(), Map.of("alt", "media")));
            } catch (DriveNotFoundException _) {
                return Optional.empty();
            }
        });
    }

    @Override
    public MoonFile write(String name, byte[] content) {
        Optional<DriveFile> current = lookUp(name);
        // Whatever is there may go, so a request can always be sent again.
        return current.map(file -> replaceContent(file, content, () -> true))
                .orElseGet(() -> create(newId(), name, content, () -> true))
                .orElseThrow();
    }

    /**
     * Drive has no "write unless it changed", so this looks right before the write. A write that has to be sent again
     * waits first, up to half a minute each time, so it looks again as well.
     */
    @Override
    public Optional<MoonFile> writeIfUnchanged(String name, byte[] content, Optional<MoonFile> lastSeen) {
        // Asked for before looking, so nothing comes between the look and the write.
        String newId = lastSeen.isEmpty() ? newId() : null;
        Optional<DriveFile> current = lookUp(name);
        if (!current.map(DriveFile::file).equals(lastSeen)) {
            return Optional.empty();
        }
        BooleanSupplier unchanged = () -> lookUp(name).equals(current);
        if (current.isPresent()) {
            try {
                // It changed, but maybe by this write, whose answer got lost.
                return replaceContent(current.get(), content, unchanged).or(() -> lookUp(name)
                        .filter(found -> found.id().equals(current.get().id()) && found.file().md5().equals(DigestUtils.md5DigestAsHex(content)))
                        .map(DriveFile::file));
            } catch (DriveNotFoundException _) {
                // Deleted since the look.
                return Optional.empty();
            }
        }
        return create(newId, name, content, unchanged).or(() -> lookUp(name)
                .filter(found -> found.id().equals(newId))
                .map(DriveFile::file));
    }

    /** Without a content type, as readsync does, so the file keeps the one Moon+ gave it. */
    private Optional<MoonFile> replaceContent(DriveFile current, byte[] content, BooleanSupplier sendAgain) {
        return drive.sendJson("PATCH", UPLOAD_URL + "/" + current.id(),
                        Map.of("uploadType", "media", "fields", FILE_FIELDS), null, content, sendAgain)
                .map(json -> parse(json).orElseThrow().file());
    }

    /**
     * Under an id asked for beforehand. A request sent again because its answer got lost then can't make a second
     * file: Drive refuses the id with a 409.
     */
    private Optional<MoonFile> create(String id, String name, byte[] content, BooleanSupplier sendAgain) {
        String boundary = "grimmory-" + UUID.randomUUID();
        try {
            return drive.sendJson("POST", UPLOAD_URL, Map.of("uploadType", "multipart", "fields", FILE_FIELDS),
                            "multipart/related; boundary=" + boundary, multipart(boundary, id, name, content), sendAgain)
                    .map(json -> parse(json).orElseThrow().file());
        } catch (DriveConflictException _) {
            return Optional.of(parse(drive.getJson(FILES_URL + "/" + id, Map.of("fields", FILE_FIELDS))).orElseThrow().file());
        }
    }

    private String newId() {
        return drive.getJson(FILES_URL + "/generateIds", Map.of("count", "1", "space", "drive", "type", "files"))
                .path("ids").path(0).asString();
    }

    private byte[] multipart(String boundary, String id, String name, byte[] content) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(("--" + boundary + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n").getBytes(UTF_8));
        body.writeBytes(drive.toJson(Map.of("id", id, "name", name, "parents", List.of(folderId))));
        body.writeBytes(("\r\n--" + boundary + "\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(UTF_8));
        body.writeBytes(content);
        body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(UTF_8));
        return body.toByteArray();
    }

    private Optional<DriveFile> lookUp(String name) {
        // Drive's own comparison isn't exact, so the names are compared again.
        List<DriveFile> sameName = search(" and name = '" + name.replace("\\", "\\\\").replace("'", "\\'") + "'").stream()
                .filter(found -> found.file().name().equals(name))
                .toList();
        return newestOfEachName(sameName).stream().findFirst();
    }

    private List<DriveFile> search(String condition) {
        requireFolderId();
        Map<String, String> parameters = new HashMap<>(Map.of(
                "q", "'" + folderId + "' in parents and trashed = false" + condition,
                "fields", "nextPageToken,files(" + FILE_FIELDS + ")",
                "pageSize", "1000"));
        List<DriveFile> files = new ArrayList<>();
        while (true) {
            JsonNode page;
            try {
                page = drive.getJson(FILES_URL, parameters);
            } catch (DriveNotFoundException e) {
                throw notShared(e);
            }
            page.path("files").forEach(file -> parse(file).ifPresent(files::add));
            String next = page.path("nextPageToken").asString("");
            if (next.isEmpty()) {
                return files;
            }
            parameters.put("pageToken", next);
        }
    }

    private static Collection<DriveFile> newestOfEachName(List<DriveFile> files) {
        Map<String, DriveFile> byName = new HashMap<>();
        for (DriveFile file : files) {
            byName.merge(file.file().name(), file, (a, b) -> {
                DriveFile newest = b.file().modifiedAt().isAfter(a.file().modifiedAt()) ? b : a;
                log.debug("Moon+ sync: two Drive files are named '{}'; using {}, written last", newest.file().name(), newest.id());
                return newest;
            });
        }
        return byName.values();
    }

    /** Empty for folders and Google's own documents, which have no content of their own. */
    private static Optional<DriveFile> parse(JsonNode json) {
        String md5 = json.path("md5Checksum").asString("");
        return md5.isEmpty() ? Optional.empty() : Optional.of(new DriveFile(json.path("id").asString(),
                new MoonFile(json.path("name").asString(), Instant.parse(json.path("modifiedTime").asString()), md5)));
    }

    private void requireFolderId() {
        if (folderId == null || folderId.isBlank()) {
            throw new MoonStoreException(Problem.FOLDER_NOT_SET, "No Drive folder is set");
        }
    }

    private MoonStoreException notShared(DriveNotFoundException cause) {
        return new MoonStoreException(Problem.FOLDER_NOT_SHARED, "No folder " + folderId + " for this service account", cause);
    }
}
