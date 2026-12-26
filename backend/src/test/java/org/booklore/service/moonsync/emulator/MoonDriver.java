package org.booklore.service.moonsync.emulator;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Runs commands of {@code tools/moon-device/moon_device.py}, which operates Moon+ on a phone. */
@FunctionalInterface
interface MoonDriver {

    /** A command reported a failure. It says where the capture of the phone's screen is. */
    final class DriverException extends RuntimeException {
        DriverException(String message) {
            super(message);
        }
    }

    /** @return the command's JSON result, whether or not it is {@code ok} */
    JsonNode run(String command, List<String> arguments);

    /**
     * Through {@code moon_device.py serve-for}: the driver runs on the computer that the phone is connected to, not in the tests'
     * container.
     */
    static MoonDriver at(URI server, String token) {
        HttpClient http = HttpClient.newHttpClient();
        JsonMapper json = JsonMapper.builder().build();
        return (command, arguments) -> {
            HttpRequest request = HttpRequest.newBuilder(server).timeout(Duration.ofMinutes(5)).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("command", command, "args", arguments)))).build();
            try {
                return json.readTree(http.send(request, HttpResponse.BodyHandlers.ofString()).body());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        };
    }
}
