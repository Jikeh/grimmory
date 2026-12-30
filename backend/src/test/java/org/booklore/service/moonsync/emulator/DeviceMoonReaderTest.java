package org.booklore.service.moonsync.emulator;

import org.booklore.service.moonsync.emulator.DeviceMoonReader.KnownPage;
import org.booklore.service.moonsync.emulator.DeviceMoonReader.Line;
import org.booklore.service.moonsync.emulator.MoonReader.DeleteWay;
import org.booklore.service.moonsync.emulator.MoonReader.PromptAnswer;
import org.booklore.service.moonsync.emulator.MoonReader.SyncDownMode;
import org.booklore.service.moonsync.emulator.MoonReader.TurnDirection;
import org.booklore.service.moonsync.position.epub.DeviceCaptures;
import org.booklore.service.moonsync.position.epub.Passages;
import org.booklore.service.moonsync.store.InMemoryMoonStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/** What the adapter for a real phone asks the driver to do, without a phone. */
class DeviceMoonReaderTest {

    private static final String NAME = "TEST - Book.epub";
    private static final MoonBook BOOK = new MoonBook("/sdcard/Books/" + NAME, "Book", 1);
    private static final MoonPassage PASSAGE = new MoonPassage(2, 0, 396, "a passage");

    private final List<String> commands = new ArrayList<>();
    private final Map<String, String> results = new HashMap<>();
    private final Map<String, Runnable> effects = new HashMap<>();
    private final InMemoryMoonStore folder = new InMemoryMoonStore(Clock.systemUTC());
    private final DeviceMoonReader phone = new DeviceMoonReader(this::run, folder, Set.of(NAME), chapter -> "Chapter " + chapter,
            Map.of(PASSAGE, new Line(110, 618, 690, 618)), Duration.ofMillis(200));

    /** Scenarios look for the passages by these places. The phone says whether the coordinates are right. */
    @ParameterizedTest
    @MethodSource("knownPages")
    void theKnownPassagesAreInTheirBooks(String fixture, KnownPage page) {
        Path book = DeviceCaptures.of(fixture).book();
        assumeThat(book).as("%s (not committed; set MOON_LOCAL_BOOKS to a folder holding it)", fixture).isNotNull();
        for (MoonPassage passage : List.of(page.first(), page.second())) {
            String shown = Passages.of(book).chapter(passage.chapter()).orElseThrow().rendered(passage.split()).text();
            assertThat(shown.indexOf(passage.text())).as(passage.text()).isEqualTo((int) passage.offset());
        }
    }

    static Stream<Arguments> knownPages() {
        return Stream.of(arguments("pride-and-prejudice", DeviceMoonReader.PRIDE_PAGE), arguments("alice-azw", DeviceMoonReader.ALICE_AZW_PAGE),
                arguments("alice-mobi", DeviceMoonReader.ALICE_MOBI_PAGE));
    }

    @Test
    void eachActionIsACommandOfTheDriver() {
        phone.open(BOOK);
        phone.readTo(MoonPage.of(2, 0, 3900, 1));
        phone.turn(TurnDirection.PREV, MoonPage.of(2, 0, 1900, 1));
        phone.addHighlight(PASSAGE, "a note");
        phone.editNote(PASSAGE, "another");
        phone.changeColor(PASSAGE);
        phone.changeColor(PASSAGE);
        phone.changeColor(PASSAGE);
        phone.deleteHighlight(PASSAGE, DeleteWay.TRASH_BIN);
        phone.deleteHighlight(PASSAGE, DeleteWay.NOTE_POPUP);
        phone.addBookmark("here");
        phone.deleteListed("here");
        phone.syncUp();
        phone.syncDown(SyncDownMode.FORCED);
        phone.answerPrompt(PromptAnswer.CANCEL);
        phone.pauseAndResume();
        phone.close();
        phone.restart(BOOK);

        assertThat(commands).containsExactly("open " + NAME, "read-to " + NAME + " Chapter 2 2", "turn " + NAME + " 1 prev",
                "add-highlight " + NAME + " 110 618 690 618 a note", "edit-note " + NAME + " 400 618 another", "change-color " + NAME + " 400 618 2",
                "change-color " + NAME + " 400 618 3", "change-color " + NAME + " 400 618 2",
                "delete-highlight " + NAME + " 400 618 trash", "delete-highlight " + NAME + " 400 618 note-popup",
                "add-bookmark " + NAME + " here", "delete-listed " + NAME + " here", "sync-up " + NAME, "sync-down " + NAME + " forced",
                "answer-prompt " + NAME + " cancel", "pause " + NAME, "resume " + NAME, "close", "force-stop", "open " + NAME);
    }

    @Test
    void aNormalSyncDownIsClosingAndOpening() {
        phone.open(BOOK);

        phone.syncDown(SyncDownMode.NORMAL);

        assertThat(commands).containsExactly("open " + NAME, "close", "open " + NAME);
    }

    @Test
    void saysWhetherMoonAsks() {
        phone.open(BOOK);
        results.put("prompt", "{\"ok\": true, \"prompt\": null}");
        assertThat(phone.isPromptShown()).isFalse();

        results.put("prompt", "{\"ok\": true, \"prompt\": \"There is a new reading position\"}");
        assertThat(phone.isPromptShown()).isTrue();
    }

    /** Moon+ uploads after it has left the book. */
    @Test
    void closingWaitsForTheUpload() {
        folder.write(NAME + ".po", "1*1@0#0:0.0%".getBytes(UTF_8));
        phone.open(BOOK);
        effects.put("close", () -> Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            folder.write(NAME + ".po", "1*2@0#0:1.0%".getBytes(UTF_8));
        }));

        phone.close();

        assertThat(folder.read(NAME + ".po").orElseThrow()).asString(UTF_8).isEqualTo("1*2@0#0:1.0%");
    }

    @Test
    void refusesABookThatIsNotForTests() {
        assertThatThrownBy(() -> phone.open(new MoonBook("/sdcard/Books/Mine.epub", "Mine", 1))).hasMessageContaining("Mine.epub");

        assertThat(commands).isEmpty();
    }

    @Test
    void aFailedCommandSaysWhyAndShowsTheScreen() {
        results.put("open", "{\"ok\": false, \"error\": \"DriverError: not on the phone\", \"failure_capture\": \"captures/FAIL-open\"}");

        assertThatThrownBy(() -> phone.open(BOOK)).hasMessageContaining("not on the phone").hasMessageContaining("captures/FAIL-open");
        assertThatThrownBy(phone::close).as("no book was opened").isInstanceOf(IllegalStateException.class);
    }

    @Test
    void doesNotPretendToDoWhatTheDriverCannot() {
        phone.open(BOOK);

        assertThatThrownBy(() -> phone.editBookmark("here", "there")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> phone.readTo(MoonPage.of(2, 1, 0, 1))).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> phone.addHighlight(new MoonPassage(1, 0, 0, "elsewhere"), "")).hasMessageContaining("elsewhere");
    }

    @Test
    void goesToAPageOfAPdfFromTheChapterItIsIn() {
        String pdf = "TEST - A.pdf";
        DeviceMoonReader reader = new DeviceMoonReader(this::run, new InMemoryMoonStore(Clock.systemUTC()), Set.of(pdf),
                Map.of(2, "Title Page", 22, "Chapter 1")::get, Map.of(), Duration.ZERO);
        reader.open(new MoonBook("/sdcard/" + pdf, pdf, 0));

        reader.readTo(MoonPage.pdf(22, 338));
        reader.readTo(MoonPage.pdf(24, 338));
        reader.readTo(MoonPage.pdf(0, 338));

        assertThat(commands).containsExactly("open " + pdf, "read-to " + pdf + " Chapter 1 0 23", "read-to " + pdf + " Chapter 1 2 23",
                "read-to " + pdf + " Title Page 0 3", "turn " + pdf + " 2 prev");
    }

    private JsonNode run(String command, List<String> arguments) {
        commands.add(String.join(" ", arguments.isEmpty() ? List.of(command) : List.of(command, String.join(" ", arguments))));
        effects.getOrDefault(command, () -> { }).run();
        return JsonMapper.builder().build().readTree(results.getOrDefault(command, "{\"ok\": true}"));
    }
}
