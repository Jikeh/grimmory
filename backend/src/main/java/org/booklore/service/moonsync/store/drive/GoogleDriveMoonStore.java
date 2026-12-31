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
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
 *   <li>Moon+ may only see files that it made itself ({@code Gdrive.getGoogleDriveService}: {@code drive.file}), whoever
 *       owns the others, and a service account can't add files to someone's Drive anyway. But a file that Moon+ made stays
 *       visible to it when someone else moves and renames it. So Moon+ makes spare files, in folders named {@value #SPARES}, and a
 *       new file is one of those.</li>
 * </ul>
 */
@Slf4j
public final class GoogleDriveMoonStore implements MoonStore {

    static final String FILES_URL = "https://www.googleapis.com/drive/v3/files";
    static final String UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files";

    private static final String FOLDER_TYPE = "application/vnd.google-apps.folder";
    private static final String FOLDERS_ONLY = " and mimeType = '" + FOLDER_TYPE + "'";
    private static final String FILE_FIELDS = "id,name,modifiedTime,md5Checksum";
    /** In Moon+'s folder. The files can also be in folders within it. */
    private static final String SPARES = "Grimmory spares";
    private static final String SPARE_NAME = "grimmory-spare-";
    /** Two files must not come from the same spare file, neither of two books nor of one. */
    private static final ReentrantLock TAKING_A_SPARE = new ReentrantLock();

    private final DriveClient drive;
    private final String folderId;

    GoogleDriveMoonStore(DriveClient drive, String folderId) {
        this.drive = drive;
        this.folderId = folderId;
    }

    private record DriveFile(String id, MoonFile file) {
    }

    private record SpareFile(String id, String folderId) {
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
                .orElseGet(() -> create(name, content))
                .orElseThrow(() -> new MoonStoreException(Problem.UNEXPECTED, "'" + name + "' was changed while it was written"));
    }

    /**
     * Drive has no "write unless it changed", so this looks right before the write. A write that has to be sent again
     * waits first, up to half a minute each time, so it looks again as well.
     */
    @Override
    public Optional<MoonFile> writeIfUnchanged(String name, byte[] content, Optional<MoonFile> lastSeen) {
        if (lastSeen.isEmpty()) {
            return create(name, content);
        }
        Optional<DriveFile> current = lookUp(name);
        if (!current.map(DriveFile::file).equals(lastSeen)) {
            return Optional.empty();
        }
        try {
            return replaceContent(current.get(), content, () -> lookUp(name).equals(current)).or(() -> ownWrite(name, current.get().id(), content));
        } catch (DriveNotFoundException _) {
            // Deleted since the look.
            return Optional.empty();
        }
    }

    /** Without a content type, as readsync does, so the file keeps the one Moon+ gave it. */
    private Optional<MoonFile> replaceContent(DriveFile current, byte[] content, BooleanSupplier sendAgain) {
        return drive.patch(UPLOAD_URL + "/" + current.id(),
                        Map.of("uploadType", "media", "fields", FILE_FIELDS), null, content, sendAgain)
                .map(json -> parse(json).orElseThrow().file());
    }

    /** The file changed before a write was sent again, but maybe by that write, whose answer got lost. Moon+ can have written into it since. */
    private Optional<MoonFile> ownWrite(String name, String id, byte[] content) {
        return lookUp(name).filter(found -> found.id().equals(id) && found.file().md5().equals(DigestUtils.md5DigestAsHex(content))).map(DriveFile::file);
    }

    /**
     * Turns a spare file into this one, in a single request: Moon+ never finds it half done.
     *
     * @return empty when there is a file of that name by now
     */
    private Optional<MoonFile> create(String name, byte[] content) {
        TAKING_A_SPARE.lock();
        try {
            Optional<SpareFile> spare = findSpares().stream().filter(this::isStillSpare).findFirst();
            // Only now, so that Moon+ has little time left to make the file itself.
            BooleanSupplier missing = () -> lookUp(name).isEmpty();
            if (!missing.getAsBoolean()) {
                return Optional.empty();
            }
            SpareFile taken = spare.orElseThrow(() -> new MoonStoreException(Problem.NO_SPARE_FILES,
                    "No spare file is left in the folder '" + SPARES + "' to make '" + name + "' from"));
            return nameAndFill(taken.id(), name, content, Map.of("addParents", folderId, "removeParents", taken.folderId()), missing);
        } catch (DriveNotFoundException _) {
            // The spare file was deleted since the look.
            return Optional.empty();
        } finally {
            TAKING_A_SPARE.unlock();
        }
    }

    @Override
    public Optional<MoonFile> renameIfUnchanged(MoonFile lastSeen, String name, byte[] content) {
        Optional<DriveFile> current = lookUp(lastSeen.name());
        if (!current.map(DriveFile::file).equals(Optional.of(lastSeen)) || lookUp(name).isPresent()) {
            return Optional.empty();
        }
        try {
            return nameAndFill(current.get().id(), name, content, Map.of(), () -> lookUp(lastSeen.name()).equals(current) && lookUp(name).isEmpty());
        } catch (DriveNotFoundException _) {
            // Deleted since the look.
            return Optional.empty();
        }
    }

    /**
     * Gives a file its name and content in a single request.
     *
     * @param move the parameters that move it to another folder; empty when it stays
     */
    private Optional<MoonFile> nameAndFill(String id, String name, byte[] content, Map<String, String> move, BooleanSupplier sendAgain) {
        String boundary = "grimmory-" + UUID.randomUUID();
        Map<String, String> parameters = new HashMap<>(move);
        parameters.put("uploadType", "multipart");
        parameters.put("fields", FILE_FIELDS);
        return drive.patch(UPLOAD_URL + "/" + id, parameters, "multipart/related; boundary=" + boundary, multipart(boundary, name, content), sendAgain)
                .map(json -> parse(json).orElseThrow().file())
                .or(() -> ownWrite(name, id, content));
    }

    @Override
    public int spareFiles() {
        return findSpares().size();
    }

    private List<SpareFile> findSpares() {
        requireFolderId();
        List<String> folders = children(List.of(folderId), FOLDERS_ONLY, "id,name").stream()
                .filter(folder -> SPARES.equals(folder.path("name").asString())).map(folder -> folder.path("id").asString()).toList();
        if (folders.isEmpty()) {
            return List.of();
        }
        List<String> within = children(folders, FOLDERS_ONLY, "id").stream().map(folder -> folder.path("id").asString()).toList();
        return children(Stream.concat(folders.stream(), within.stream()).toList(), "", "id,name,mimeType,parents").stream()
                .filter(file -> !FOLDER_TYPE.equals(file.path("mimeType").asString("")) && hasSpareName(file))
                .map(file -> new SpareFile(file.path("id").asString(), file.path("parents").path(0).asString())).toList();
    }

    /** Google's lists can lag behind, so one that was just used or deleted may still be in them. */
    private boolean isStillSpare(SpareFile spare) {
        try {
            JsonNode file = drive.getJson(FILES_URL + "/" + spare.id(), Map.of("fields", "name,trashed"));
            return hasSpareName(file) && !file.path("trashed").asBoolean(false);
        } catch (DriveNotFoundException _) {
            return false;
        }
    }

    private static boolean hasSpareName(JsonNode file) {
        return file.path("name").asString("").startsWith(SPARE_NAME);
    }

    private byte[] multipart(String boundary, String name, byte[] content) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(("--" + boundary + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n").getBytes(UTF_8));
        body.writeBytes(drive.toJson(Map.of("name", name)));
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
        return children(List.of(folderId), condition, FILE_FIELDS).stream().flatMap(file -> parse(file).stream()).toList();
    }

    /** What is directly in any of these folders. */
    private List<JsonNode> children(List<String> folderIds, String condition, String fields) {
        Map<String, String> parameters = new HashMap<>(Map.of(
                "q", folderIds.stream().map(id -> "'" + id + "' in parents").collect(Collectors.joining(" or ", "(", ")")) + " and trashed = false" + condition,
                "fields", "nextPageToken,files(" + fields + ")",
                "pageSize", "1000"));
        List<JsonNode> files = new ArrayList<>();
        while (true) {
            JsonNode page;
            try {
                page = drive.getJson(FILES_URL, parameters);
            } catch (DriveNotFoundException e) {
                throw notShared(e);
            }
            page.path("files").forEach(files::add);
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
