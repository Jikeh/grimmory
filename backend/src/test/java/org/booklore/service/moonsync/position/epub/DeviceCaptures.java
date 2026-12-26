package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.format.MoonPosition;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.nio.file.Path;
import java.util.List;

/**
 * What Moon+ on a real phone wrote for one book ({@code moonsync/device/README.md}).
 *
 * @param bookName  the book's file name on the phone
 * @param book      null when it isn't committed, nor in {@code MOON_LOCAL_BOOKS}
 * @param positions each {@code .po} that was captured
 */
public record DeviceCaptures(String bookName, @Nullable Path book, List<Position> positions) {

    /** @param raw the file's content, byte for byte */
    public record Position(String id, String raw) {

        public MoonPosition.Epub parsed() {
            return (MoonPosition.Epub) MoonPosition.parse(raw);
        }
    }

    /** @param fixture name of the JSON file */
    public static DeviceCaptures of(String fixture) {
        JsonNode captures = TestEpubs.deviceFixture(fixture);
        List<Position> positions = captures.get("captures").valueStream().filter(capture -> capture.get("kind").asString().equals("po"))
                .map(capture -> new Position(capture.get("id").asString(), capture.get("raw").asString())).toList();
        return new DeviceCaptures(captures.at("/book/moonFileName").asString(), TestEpubs.deviceBook(captures).orElse(null), positions);
    }

    @Override
    public String toString() {
        return bookName;
    }
}
