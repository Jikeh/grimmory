package org.booklore.service.moonsync.store.drive;

import lombok.extern.slf4j.Slf4j;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * Requests to Google Drive's REST API as a service account. A request that fails for now is sent again, waiting longer
 * each time, or as long as Google asks (up to {@link #LONGEST_WAIT}); one that fails for good throws a {@link MoonStoreException}.
 */
@Slf4j
final class DriveClient {

    /** So that tests don't wait. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String SCOPE = "https://www.googleapis.com/auth/drive";

    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final int ATTEMPTS = 4;
    private static final Duration FIRST_WAIT = Duration.ofSeconds(1);
    /** Someone may be waiting for the answer: when Google asks for more than this, give up and say so. */
    private static final Duration LONGEST_WAIT = Duration.ofSeconds(30);
    /** A token this close to its end may not last until the request arrives. */
    private static final Duration TOKEN_MARGIN = Duration.ofMinutes(1);

    private static final BooleanSupplier ALWAYS = () -> true;
    private static final Set<Integer> TEMPORARY = Set.of(408, 500, 502, 503, 504);
    private static final Set<String> RATE_LIMITS = Set.of("rateLimitExceeded", "userRateLimitExceeded");

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Sleeper sleeper;
    private final Duration requestTimeout;
    private final String serviceAccountFile;

    private String token;
    private Instant tokenExpiry = Instant.MIN;

    DriveClient(HttpClient httpClient, ObjectMapper objectMapper, Clock clock, Sleeper sleeper, Duration requestTimeout, String serviceAccountFile) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.sleeper = sleeper;
        this.requestTimeout = requestTimeout;
        this.serviceAccountFile = serviceAccountFile;
    }

    byte[] get(String url, Map<String, String> parameters) {
        return send(HttpRequest.newBuilder(uri(url, parameters)).GET(), ALWAYS).orElseThrow();
    }

    JsonNode getJson(String url, Map<String, String> parameters) {
        return json(get(url, parameters));
    }

    /**
     * @param sendAgain asked each time before the request is sent again, after the wait: whether it should be
     * @return the answer, or empty when {@code sendAgain} said no
     */
    Optional<JsonNode> sendJson(String method, String url, Map<String, String> parameters, String contentType, byte[] body,
                                BooleanSupplier sendAgain) {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(url, parameters))
                .method(method, BodyPublishers.ofByteArray(body));
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        return send(request, sendAgain).map(this::json);
    }

    byte[] toJson(Object value) {
        return objectMapper.writeValueAsBytes(value);
    }

    private Optional<byte[]> send(HttpRequest.Builder request, BooleanSupplier sendAgain) {
        Optional<HttpResponse<byte[]>> response = withRetries(authorized(request), sendAgain);
        if (response.isPresent() && response.get().statusCode() == 401) {
            // Google can withdraw a token before its time.
            forgetToken();
            HttpRequest.Builder again = authorized(request);
            response = sendAgain.getAsBoolean() ? withRetries(again, sendAgain) : Optional.empty();
        }
        response.filter(answer -> answer.statusCode() / 100 != 2).ifPresent(answer -> {
            throw failure(answer);
        });
        return response.map(HttpResponse::body);
    }

    private HttpRequest.Builder authorized(HttpRequest.Builder request) {
        return request.copy().header("Authorization", "Bearer " + token());
    }

    private synchronized String token() {
        if (token == null || !clock.instant().isBefore(tokenExpiry.minus(TOKEN_MARGIN))) {
            Instant now = clock.instant();
            // Read again each time, so a replaced key file is picked up.
            ServiceAccountKey key = ServiceAccountKey.read(serviceAccountFile, objectMapper);
            HttpResponse<byte[]> response = withRetries(HttpRequest.newBuilder(URI.create(TOKEN_URL))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(BodyPublishers.ofString(form(Map.of(
                            "grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer",
                            "assertion", key.signedRequest(SCOPE, TOKEN_URL, now))))), ALWAYS).orElseThrow();
            if (response.statusCode() != 200) {
                throw tokenFailure(response, key);
            }
            JsonNode json = json(response.body());
            token = json.path("access_token").asString();
            tokenExpiry = now.plusSeconds(json.path("expires_in").asLong(0));
        }
        return token;
    }

    private synchronized void forgetToken() {
        token = null;
    }

    /** The answer, once it is one that sending the request again wouldn't change; empty when it shouldn't be sent again. */
    private Optional<HttpResponse<byte[]>> withRetries(HttpRequest.Builder builder, BooleanSupplier sendAgain) {
        HttpRequest request = builder.build();
        Duration wait = FIRST_WAIT;
        for (int attempt = 1; ; attempt++) {
            Duration asked = Duration.ZERO;
            MoonStoreException failure;
            try {
                HttpResponse<byte[]> response = exchange(request);
                boolean rateLimited = isRateLimited(response);
                if (!rateLimited && !TEMPORARY.contains(response.statusCode())) {
                    return Optional.of(response);
                }
                asked = retryAfter(response);
                failure = new MoonStoreException(rateLimited ? Problem.RATE_LIMITED : Problem.UNREACHABLE,
                        "Google answered " + response.statusCode() + " to " + describe(request));
            } catch (IOException e) {
                failure = new MoonStoreException(Problem.UNREACHABLE, "No answer to " + describe(request) + ": " + e, e);
            } catch (InterruptedException e) {
                throw interrupted(e);
            }
            if (attempt == ATTEMPTS || asked.compareTo(LONGEST_WAIT) > 0) {
                throw failure;
            }
            Duration next = asked.compareTo(wait) > 0 ? asked : wait;
            log.debug("Moon+ sync: {}; attempt {} of {}, again in {}", failure.getMessage(), attempt, ATTEMPTS, next);
            try {
                sleeper.sleep(next);
            } catch (InterruptedException e) {
                throw interrupted(e);
            }
            wait = wait.multipliedBy(2);
            if (!sendAgain.getAsBoolean()) {
                return Optional.empty();
            }
        }
    }

    /** With a time limit for the whole answer: {@link HttpRequest#timeout()} ends once the headers are there. */
    private HttpResponse<byte[]> exchange(HttpRequest request) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<byte[]>> answer = httpClient.sendAsync(request, BodyHandlers.ofByteArray());
        try {
            return answer.get(requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException _) {
            answer.cancel(true);
            throw new HttpTimeoutException("no complete answer within " + requestTimeout);
        } catch (InterruptedException e) {
            answer.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
        }
    }

    private static MoonStoreException interrupted(InterruptedException e) {
        Thread.currentThread().interrupt();
        return new MoonStoreException(Problem.UNREACHABLE, "Interrupted while waiting for Google", e);
    }

    private boolean isRateLimited(HttpResponse<byte[]> response) {
        return response.statusCode() == 429 || response.statusCode() == 403 && RATE_LIMITS.contains(reason(response));
    }

    private static Duration retryAfter(HttpResponse<byte[]> response) {
        try {
            return response.headers().firstValue("Retry-After").map(Long::parseLong).map(Duration::ofSeconds).orElse(Duration.ZERO);
        } catch (NumberFormatException _) {
            // The other form is a date, which Google doesn't use.
            return Duration.ZERO;
        }
    }

    private MoonStoreException failure(HttpResponse<byte[]> response) {
        String reason = reason(response);
        Problem problem = switch (response.statusCode()) {
            case 401 -> Problem.CREDENTIALS_REJECTED;
            case 403 -> switch (reason) {
                case "accessNotConfigured" -> Problem.DRIVE_API_DISABLED;
                case "insufficientFilePermissions", "insufficientParentPermissions", "forbidden" -> Problem.READ_ONLY;
                // For a file that is there already, it is its owner's storage that is full.
                case "storageQuotaExceeded" -> response.request().method().equals("POST") ? Problem.NO_STORAGE : Problem.UNEXPECTED;
                case "dailyLimitExceeded" -> Problem.RATE_LIMITED;
                default -> Problem.UNEXPECTED;
            };
            default -> Problem.UNEXPECTED;
        };
        String message = "Google Drive answered " + response.statusCode() + " " + reason + " to " + describe(response.request());
        return switch (response.statusCode()) {
            case 404 -> new DriveNotFoundException(message);
            case 409 -> new DriveConflictException(message);
            default -> new MoonStoreException(problem, message);
        };
    }

    private MoonStoreException tokenFailure(HttpResponse<byte[]> response, ServiceAccountKey key) {
        String error = tryJson(response.body()).path("error").asString("");
        return new MoonStoreException(Problem.CREDENTIALS_REJECTED,
                "Google gives no token to " + key.email() + ": " + response.statusCode() + " " + error);
    }

    private String reason(HttpResponse<byte[]> response) {
        return tryJson(response.body()).path("error").path("errors").path(0).path("reason").asString("");
    }

    private JsonNode json(byte[] body) {
        try {
            return objectMapper.readTree(body);
        } catch (JacksonException e) {
            throw new MoonStoreException(Problem.UNEXPECTED, "Google's answer isn't JSON", e);
        }
    }

    private JsonNode tryJson(byte[] body) {
        try {
            return objectMapper.readTree(body);
        } catch (JacksonException _) {
            return objectMapper.createObjectNode();
        }
    }

    private static String describe(HttpRequest request) {
        return request.method() + " " + request.uri().getPath();
    }

    private static URI uri(String url, Map<String, String> parameters) {
        return URI.create(parameters.isEmpty() ? url : url + "?" + form(parameters));
    }

    private static String form(Map<String, String> parameters) {
        return parameters.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }
}
