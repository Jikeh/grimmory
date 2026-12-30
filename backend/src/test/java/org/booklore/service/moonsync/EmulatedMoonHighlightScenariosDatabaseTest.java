package org.booklore.service.moonsync;

import org.booklore.service.moonsync.emulator.EmulatedMoonReader;
import org.booklore.service.moonsync.emulator.MoonNote;
import org.booklore.service.moonsync.emulator.MoonPage;
import org.booklore.service.moonsync.emulator.MoonPassage;
import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.emulator.MoonReader.DeleteWay;
import org.booklore.service.moonsync.emulator.MoonSettings;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The scenarios with the emulated Moon+ and its folder in memory, with every EPUB of {@link EmulatedMoonScenariosDatabaseTest}:
 * {@code just api test-moon-scenarios}.
 */
@DatabaseTest
@ParameterizedClass(name = "{0}")
@MethodSource("books")
class EmulatedMoonHighlightScenariosDatabaseTest extends MoonHighlightScenariosDatabaseTest {

    @Parameter
    ScenarioBook book;

    static Stream<ScenarioBook> books() throws IOException {
        return EmulatedMoonScenariosDatabaseTest.books().filter(book -> book.unsuitable() == null && book.toString().toLowerCase().endsWith(".epub"));
    }

    @Override
    Path book() {
        return book.path();
    }

    @Override
    MoonStore folder() {
        return store;
    }

    @Override
    MoonReader phone() {
        return new EmulatedMoonReader(folder, drive, "1738611943423", MoonSettings.likeThePhone());
    }

    /** Grimmory notes the real time of a change to a highlight. The phone's clock can't be behind that, however long the tests before took. */
    @BeforeEach
    @Override
    void setUp() throws IOException {
        drive.advance(Duration.between(drive.instant(), Instant.now()));
        super.setUp();
    }

    @Override
    void timePasses() {
        drive.advance(Duration.ofMinutes(1));
    }

    /** At the phone's time, which runs ahead here. */
    @Override
    void deleteHere(MoonPassage passage) {
        super.deleteHere(passage);
        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE MoonDeletedHighlightEntity h SET h.deletedAt = :at").setParameter("at", drive.instant()).executeUpdate());
    }

    @Override
    MoonPassage first() {
        return passageAt(book.at(20), 0, 45);
    }

    /** From one paragraph into the next. It doesn't start with a blank, which wouldn't be sent. */
    @Override
    MoonPassage second() {
        MoonPosition.Epub at = parse(book.at(20));
        String shown = shown(at);
        int start = shown.indexOf('\n', (int) at.offset() + 100) - 20;
        while (Character.isWhitespace(shown.charAt(start))) {
            start++;
        }
        return passageAt(book.at(20), start - (int) at.offset(), 45);
    }

    @Override
    MoonPage page() {
        MoonPosition.Epub at = parse(book.at(20));
        return MoonPage.of(at.chapter(), at.split(), at.offset(), 20);
    }

    @Test
    void highlightsFromAllOverTheBookAreOnTheirPassages() {
        List<MoonPassage> all = book.spread().stream().distinct().map(place -> passageAt(place, 0, 60)).toList();
        onPhone(() -> all.forEach(passage -> highlight(passage, "")));
        link();

        assertThat(pullChanges().added()).isEqualTo(all.size());

        all.forEach(this::highlightOn);
    }

    /** Where Moon+ shows them says nothing of Grimmory's code: the passages come from the chapters' own text. */
    @Test
    void highlightsFromGrimmoryAreOnTheirPassagesInMoon() {
        sendToMoon();
        onPhone(() -> highlight(first(), ""));
        link();
        pull();
        List<MoonPassage> all = book.spread().stream().distinct().map(place -> withoutBlankEnd(passageAt(place, 0, 60)))
                .filter(passage -> !isAt(passage, first())).toList();
        all.forEach(passage -> highlightHere(passage, "a note"));

        assertThat(sentChanges()).isEqualTo(sent(all.size(), 0));

        phone.open(onPhone);
        List<MoonNote> shown = ((EmulatedMoonReader) phone).highlights();
        all.forEach(passage -> assertThat(shown).filteredOn(note -> note.chapter() == passage.chapter() && note.split() == passage.split()
                && note.position() == passage.offset()).as("Moon+'s highlights on \"%s\"", passage.text()).singleElement().satisfies(note -> {
            assertThat(note.original()).isEqualTo(passage.text());
            assertThat(note.length()).isEqualTo(passage.text().length());
            assertThat(note.note()).isEqualTo("a note");
        }));
        phone.close();
    }

    /** Moon+ can't read its own record of that, and nothing that comes after it. */
    @Test
    void aDeletedNoteOfSeveralLinesDoesNotKeepHighlightsFromThePhone() {
        sendToMoon();
        onPhone(() -> {
            highlight(first(), "");
            highlight(second(), "one\ntwo\nthree");
        });
        link();
        pull();
        onPhone(() -> {
            phone.deleteHighlight(second(), DeleteWay.TRASH_BIN);
            highlighted.remove(second());
        });
        pull();
        MoonPassage passage = book.spread().stream().map(place -> withoutBlankEnd(passageAt(place, 0, 60))).filter(one -> !isAt(one, first())).findFirst().orElseThrow();
        highlightHere(passage, "a note");
        assertThat(sentChanges()).isEqualTo(sent(1, 0));

        phone.open(onPhone);
        assertThat(((EmulatedMoonReader) phone).highlights()).extracting(MoonNote::original).contains(passage.text());
        phone.close();
    }

    /** Moon+ says nothing when it doesn't take them. Once it has made a file of its own, with its own size, they get there with that. */
    @ParameterizedTest
    @ValueSource(ints = {-100_001, -100_000, 100_000, 100_001})
    void aFileThatGrimmoryMadeIsOnlyForABookOfAboutTheSameSize(int larger) throws IOException {
        long size = Files.size(book()) + larger;
        assumeTrue(size > 0, "The book is too small");
        makeFilesInMoon();
        onPhone = RealPhone.onPhone(bookFileName(), size);
        phone.open(onPhone);
        phone.close();
        link();
        MoonPassage passage = withoutBlankEnd(second());
        highlightHere(passage, "a note");
        assertThat(sentChanges()).isEqualTo(sent(1, 0));

        phone.open(onPhone);
        assertThat(((EmulatedMoonReader) phone).highlights()).extracting(MoonNote::original)
                .isEqualTo(Math.abs(larger) > 100_000 ? List.of() : List.of(passage.text()));
        phone.close();

        onPhone(() -> highlight(first(), ""));
        sync();
        phone.open(onPhone);
        assertThat(((EmulatedMoonReader) phone).highlights()).extracting(MoonNote::original).contains(passage.text(), first().text());
        phone.close();
    }

    private static boolean isAt(MoonPassage one, MoonPassage other) {
        return one.chapter() == other.chapter() && one.split() == other.split() && one.offset() == other.offset();
    }

    /** @param from in characters after the place */
    private MoonPassage passageAt(String place, int from, int length) {
        MoonPosition.Epub at = parse(place);
        int start = (int) at.offset() + from;
        return new MoonPassage(at.chapter(), at.split(), start, shown(at).substring(start, start + length));
    }

    private String shown(MoonPosition.Epub at) {
        return passages.chapter(at.chapter()).orElseThrow().rendered(at.split()).text();
    }

    private static MoonPosition.Epub parse(String place) {
        return (MoonPosition.Epub) MoonPosition.parse("1*" + place + ":0.0%");
    }
}
