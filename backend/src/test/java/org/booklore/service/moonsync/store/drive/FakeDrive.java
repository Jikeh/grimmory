package org.booklore.service.moonsync.store.drive;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Flow;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Google Drive behind an {@link HttpClient}: the endpoints {@link GoogleDriveMoonStore} uses, with one shared folder and
 * those in it, and failures on request. As a service account sees it, which can't add files.
 */
final class FakeDrive extends HttpClient {

    static final String FOLDER = "folder-1";
    private static final String FOLDER_TYPE = "application/vnd.google-apps.folder";
    private static final Pattern IN_PARENTS = Pattern.compile("'([^']+)' in parents");

    /** What happens to a request instead of, or after, being answered normally. */
    @FunctionalInterface
    interface Failure {
        Answer answer(Function<HttpRequest, Answer> drive, HttpRequest request) throws IOException;
    }

    record Answer(int status, Map<String, List<String>> headers, byte[] body) {
    }

    private static final Answer STALLED = new Answer(200, Map.of(), new byte[0]);

    static final class File {
        final String id;
        String name;
        String parent;
        Instant modifiedAt;
        /** Null for a folder. */
        byte[] content;
        boolean trashed;

        File(String id, String name, String parent, Instant modifiedAt, byte[] content) {
            this.id = id;
            this.name = name;
            this.parent = parent;
            this.modifiedAt = modifiedAt;
            this.content = content;
        }
    }

    final Map<String, File> files = new LinkedHashMap<>();
    /** Applied to the next requests to Drive, one each. */
    final Deque<Failure> failures = new ArrayDeque<>();
    final Deque<Failure> tokenFailures = new ArrayDeque<>();
    final List<HttpRequest> requests = new ArrayList<>();
    final List<String> assertions = new ArrayList<>();
    int tokensGiven;
    int pageSize = 1000;
    boolean writable = true;
    boolean trashed;

    private final Clock clock;
    private final ObjectMapper objectMapper;
    private int nextId = 1;

    FakeDrive(Clock clock, ObjectMapper objectMapper) {
        this.clock = clock;
        this.objectMapper = objectMapper;
    }

    static Failure error(int status, String reason) {
        return (_, _) -> new Answer(status, Map.of(),
                ("{\"error\":{\"code\":" + status + ",\"errors\":[{\"reason\":\"" + reason + "\"}]}}").getBytes(UTF_8));
    }

    static Failure retryAfter(int status, long seconds) {
        return (_, _) -> new Answer(status, Map.of("Retry-After", List.of(Long.toString(seconds))), new byte[0]);
    }

    /** The answer begins and never ends. */
    static Failure stalled() {
        return (_, _) -> STALLED;
    }

    static Failure noAnswer() {
        return (_, _) -> {
            throw new IOException("connection reset");
        };
    }

    /** Drive does what was asked, but nobody hears of it. */
    static Failure answerLost() {
        return (drive, request) -> {
            drive.apply(request);
            throw new IOException("connection reset");
        };
    }

    static Failure none() {
        return Function::apply;
    }

    /** Drive fails, and meanwhile someone else does something. */
    static Failure errorWhile(int status, Runnable meanwhile) {
        return (drive, request) -> {
            meanwhile.run();
            return error(status, "backendError").answer(drive, request);
        };
    }

    File add(String name, Instant modifiedAt, String content) {
        return add(FOLDER, name, modifiedAt, content.getBytes(UTF_8));
    }

    /** @return its id */
    String addFolder(String parent, String name) {
        return add(parent, name, clock.instant(), null).id;
    }

    File addSpare(String folder, String name) {
        return add(folder, name, clock.instant(), "spare".getBytes(UTF_8));
    }

    private File add(String parent, String name, Instant modifiedAt, byte[] content) {
        File file = new File("id-" + nextId++, name, parent, modifiedAt, content);
        files.put(file.id, file);
        return file;
    }

    /** What is in the shared folder itself, without its folders. */
    List<File> inFolder() {
        return files.values().stream().filter(file -> file.parent.equals(FOLDER) && file.content != null).toList();
    }

    List<String> requestsTo(String path) {
        return requests.stream().filter(r -> r.uri().getPath().startsWith(path)).map(r -> r.method() + " " + r.uri().getPath()).toList();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        requests.add(request);
        boolean token = request.uri().toString().equals(DriveClient.TOKEN_URL);
        Failure failure = (token ? tokenFailures : failures).poll();
        Function<HttpRequest, Answer> drive = token ? this::giveToken : this::answer;
        try {
            Answer answer = failure == null ? drive.apply(request) : failure.answer(drive, request);
            return answer == STALLED ? new CompletableFuture<>()
                    : CompletableFuture.completedFuture((HttpResponse<T>) new Response(request, answer));
        } catch (IOException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private Answer giveToken(HttpRequest request) {
        assertions.add(parameters(new String(body(request), UTF_8)).get("assertion"));
        tokensGiven++;
        return json(200, Map.of("access_token", "token-" + tokensGiven, "expires_in", 3599));
    }

    private Answer answer(HttpRequest request) {
        if (!request.headers().firstValue("Authorization").equals(Optional.of("Bearer token-" + tokensGiven))) {
            return json(401, Map.of());
        }
        URI uri = request.uri();
        Map<String, String> parameters = parameters(uri.getRawQuery());
        String path = uri.getPath();
        String id = path.substring(path.lastIndexOf('/') + 1);
        if (path.startsWith("/upload/")) {
            return request.method().equals("PATCH") ? replace(id, parameters, body(request)) : error("storageQuotaExceeded");
        }
        if (id.equals("files")) {
            return search(parameters);
        }
        if (id.equals(FOLDER)) {
            return json(200, Map.of("name", "Cache", "mimeType", FOLDER_TYPE, "trashed", trashed,
                    "capabilities", Map.of("canEdit", writable)));
        }
        File file = files.get(id);
        if (file == null) {
            return json(404, Map.of());
        }
        return "media".equals(parameters.get("alt")) ? new Answer(200, Map.of(), file.content.clone()) : json(200, describe(file));
    }

    private Answer search(Map<String, String> parameters) {
        String query = parameters.get("q");
        List<String> parents = IN_PARENTS.matcher(query).results().map(found -> found.group(1)).toList();
        if (!query.contains("trashed = false") || !parents.stream().allMatch(this::isFolder)) {
            return json(404, Map.of());
        }
        int nameStart = query.indexOf(" and name = '");
        // Drive compares names without their case.
        List<File> found = files.values().stream()
                .filter(f -> !f.trashed && parents.contains(f.parent) && (f.content == null || !query.contains("mimeType = '" + FOLDER_TYPE + "'")))
                .filter(f -> nameStart < 0 || f.name.equalsIgnoreCase(
                        query.substring(nameStart + 13, query.length() - 1).replace("\\'", "'").replace("\\\\", "\\")))
                .toList();
        int from = Integer.parseInt(parameters.getOrDefault("pageToken", "0"));
        int to = Math.min(from + pageSize, found.size());
        Map<String, Object> page = new HashMap<>(Map.of("files", found.subList(from, to).stream().map(FakeDrive::describe).toList()));
        if (to < found.size()) {
            page.put("nextPageToken", Integer.toString(to));
        }
        return json(200, page);
    }

    private boolean isFolder(String id) {
        return id.equals(FOLDER) || files.containsKey(id) && files.get(id).content == null;
    }

    private Answer replace(String id, Map<String, String> parameters, byte[] body) {
        if (!writable) {
            return error("insufficientFilePermissions");
        }
        File file = files.get(id);
        if (file == null) {
            return json(404, Map.of());
        }
        if (parameters.get("uploadType").equals("multipart")) {
            String text = new String(body, ISO_8859_1);
            String[] parts = text.split(Pattern.quote(text.substring(0, text.indexOf("\r\n"))));
            file.name = objectMapper.readTree(content(parts[1])).path("name").asString();
            file.content = content(parts[2]);
        } else {
            file.content = body;
        }
        if (file.parent.equals(parameters.get("removeParents"))) {
            file.parent = parameters.get("addParents");
        }
        file.modifiedAt = clock.instant();
        return json(200, describe(file));
    }

    private Answer error(String reason) {
        return json(403, Map.of("error", Map.of("errors", List.of(Map.of("reason", reason)))));
    }

    private static byte[] content(String part) {
        int start = part.indexOf("\r\n\r\n") + 4;
        return part.substring(start, part.length() - 2).getBytes(ISO_8859_1);
    }

    private static Map<String, Object> describe(File file) {
        if (file.content == null) {
            return Map.of("id", file.id, "name", file.name, "mimeType", FOLDER_TYPE, "parents", List.of(file.parent));
        }
        try {
            String md5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(file.content));
            return Map.of("id", file.id, "name", file.name, "modifiedTime", file.modifiedAt.toString(), "md5Checksum", md5,
                    "parents", List.of(file.parent), "trashed", file.trashed);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Answer json(int status, Object value) {
        return new Answer(status, Map.of(), objectMapper.writeValueAsBytes(value));
    }

    private static Map<String, String> parameters(String query) {
        return Arrays.stream(query.split("&")).map(pair -> pair.split("=", 2))
                .collect(Collectors.toMap(pair -> pair[0], pair -> URLDecoder.decode(pair[1], UTF_8)));
    }

    static byte[] body(HttpRequest request) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        request.bodyPublisher().ifPresent(publisher -> publisher.subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer buffer) {
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }

            @Override
            public void onError(Throwable throwable) {
                throw new IllegalStateException(throwable);
            }

            @Override
            public void onComplete() {
                // Everything arrives while subscribing.
            }
        }));
        return bytes.toByteArray();
    }

    private record Response(HttpRequest request, Answer answer) implements HttpResponse<byte[]> {
        @Override
        public int statusCode() {
            return answer.status();
        }

        @Override
        public Optional<HttpResponse<byte[]>> previousResponse() {
            return Optional.empty();
        }

        @Override
        public HttpHeaders headers() {
            return HttpHeaders.of(answer.headers(), (_, _) -> true);
        }

        @Override
        public byte[] body() {
            return answer.body();
        }

        @Override
        public Optional<SSLSession> sslSession() {
            return Optional.empty();
        }

        @Override
        public URI uri() {
            return request.uri();
        }

        @Override
        public Version version() {
            return Version.HTTP_2;
        }
    }

    @Override
    public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler,
                                                            HttpResponse.PushPromiseHandler<T> pushPromiseHandler) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Optional<CookieHandler> cookieHandler() {
        return Optional.empty();
    }

    @Override
    public Optional<Duration> connectTimeout() {
        return Optional.empty();
    }

    @Override
    public Redirect followRedirects() {
        return Redirect.NORMAL;
    }

    @Override
    public Optional<ProxySelector> proxy() {
        return Optional.empty();
    }

    @Override
    public SSLContext sslContext() {
        throw new UnsupportedOperationException();
    }

    @Override
    public SSLParameters sslParameters() {
        throw new UnsupportedOperationException();
    }

    @Override
    public Optional<Authenticator> authenticator() {
        return Optional.empty();
    }

    @Override
    public Version version() {
        return Version.HTTP_2;
    }

    @Override
    public Optional<Executor> executor() {
        return Optional.empty();
    }
}
