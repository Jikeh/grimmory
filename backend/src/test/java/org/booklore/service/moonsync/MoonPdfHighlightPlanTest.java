package org.booklore.service.moonsync;

import org.booklore.model.entity.MoonPdfHighlightEntity;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.service.moonsync.MoonPdfHighlightPlan.Source;
import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonPdfNote;
import org.booklore.service.moonsync.position.pdf.PdfCharacter;
import org.booklore.service.moonsync.position.pdf.PdfPage;
import org.booklore.service.moonsync.position.pdf.PdfPageText;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class MoonPdfHighlightPlanTest {

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private static final String PAGE = "One line of text and another line of text";
    private static final int BLUE = 0x7700AAFF;
    private static final int RED = 0x77FF0000;
    private static final long MORNING = 1_800_000_000_000L;
    private static final long NOON = MORNING + 3_600_000;
    private static final Source ON = new Source(true, true, 5, 3, 9, true);

    private final List<MoonPdfHighlightEntity> known = new ArrayList<>();
    private List<PdfReaderHighlight> here = new ArrayList<>();

    @Test
    void aNewOneIsMadeWhereItsTextIs() {
        MoonPdfHighlightPlan plan = sync(ON, note("another", 21, BLUE, "A note", MORNING));

        PdfReaderHighlight made = here.getFirst();
        assertThat(made.content()).isEqualTo(new MoonHighlightContent("#00AAFF", "highlight", "A note"));
        assertThat(made.text()).isEqualTo("another");
        assertThat(made.boxes()).singleElement().satisfies(box -> {
            assertThat(box.x()).isEqualTo(210);
            assertThat(box.width()).isEqualTo(70);
        });
        assertThat(plan.changes().added()).isEqualTo(1);
    }

    @Test
    void theSameFileAgainChangesNothing() {
        sync(ON, note("another", 21, BLUE, "", MORNING));

        MoonPdfHighlightPlan again = sync(ON, note("another", 21, BLUE, "", MORNING), note("another", 21, BLUE, "", MORNING));

        assertThat(again.changesGrimmory()).isFalse();
        assertThat(known).hasSize(1);
    }

    @Test
    void aNoteThatIsEditedInMoonIsTakenOver() {
        sync(ON, note("another", 21, BLUE, "before", MORNING));

        MoonPdfHighlightPlan plan = sync(ON, note("another", 21, BLUE, "after", NOON));

        assertThat(here.getFirst().content().note()).isEqualTo("after");
        assertThat(plan.changes().changed()).isEqualTo(1);
        assertThat(outdated()).isZero();
    }

    @Test
    void whatIsChangedHereStaysAlthoughMoonGoesOnSendingItsOwn() {
        sync(ON, note("another", 21, BLUE, "before", MORNING));
        changeHere("here", "#FF0000", NOON);

        MoonPdfHighlightPlan plan = sync(ON, note("another", 21, BLUE, "before", MORNING));

        assertThat(plan.changesGrimmory()).isFalse();
        assertThat(here.getFirst().content()).isEqualTo(new MoonHighlightContent("#FF0000", "highlight", "here"));
        assertThat(outdated()).isEqualTo(1);
    }

    /** Grimmory puts its own version into Moon+'s file, which doesn't bring it to the page on the phone. */
    @Test
    void whatGrimmoryWroteIntoTheFileSaysNothingOfThePhone() {
        sync(ON, note("another", 21, BLUE, "before", MORNING));
        known.getFirst().setUnconfirmed(true);
        changeHere("here", "#00AAFF", NOON);

        sync(new Source(true, true, 5, 3, 9, false), note("another", 21, BLUE, "here", MORNING));

        assertThat(outdated()).isEqualTo(1);
        assertThat(known.getFirst().isUnconfirmed()).isTrue();
    }

    @Test
    void ofTwoEditsTheLaterOneCounts() {
        sync(ON, note("another", 21, BLUE, "before", MORNING));
        changeHere("here", "#00AAFF", NOON);

        assertThat(sync(ON, note("another", 21, BLUE, "there", NOON - 1)).changes().kept()).isEqualTo(1);
        assertThat(here.getFirst().content().note()).isEqualTo("here");

        assertThat(sync(ON, note("another", 21, BLUE, "there, later", NOON + 1)).changes().changed()).isEqualTo(1);
        assertThat(here.getFirst().content().note()).isEqualTo("there, later");
        assertThat(outdated()).isZero();
    }

    @Test
    void whatIsDeletedHereDoesNotComeBack() {
        sync(ON, note("another", 21, BLUE, "", MORNING));
        here.clear();

        assertThat(sync(ON, note("another", 21, BLUE, "", MORNING)).changesGrimmory()).isFalse();
        assertThat(outdated()).isEqualTo(1);
    }

    @Test
    void whatIsDeletedHereComesBackWhenSomeoneEditsItOnThePhoneAfterwards() {
        sync(ON, note("another", 21, BLUE, "", MORNING));
        here.clear();

        sync(ON, note("another", 21, BLUE, "still needed", NOON));

        assertThat(here).singleElement().satisfies(each -> assertThat(each.content().note()).isEqualTo("still needed"));
        assertThat(known).hasSize(1);
        assertThat(outdated()).isZero();
    }

    @Test
    void whatIsDeletedOnThePhoneIsDeletedHere() {
        sync(ON, note("another", 21, BLUE, "", MORNING));

        MoonPdfHighlightPlan plan = syncText(ON, deletion(0, 21, 27));

        assertThat(here).isEmpty();
        assertThat(known).isEmpty();
        assertThat(plan.changes().deleted()).isEqualTo(1);
    }

    @Test
    void whatWasChangedHereStaysWhenThePhoneDeletesIt() {
        sync(ON, note("another", 21, BLUE, "", MORNING));
        changeHere("here", "#00AAFF", NOON);

        syncText(ON, deletion(0, 21, 27));

        assertThat(here).hasSize(1);
        assertThat(known).isEmpty();
    }

    @Test
    void withoutThatSwitchNothingIsDeleted() {
        Source keeps = new Source(true, false, 5, 3, 9, true);
        sync(keeps, note("another", 21, BLUE, "", MORNING));

        syncText(keeps, deletion(0, 21, 27));

        assertThat(here).hasSize(1);
        assertThat(known).hasSize(1);
    }

    /** Moon+ can write a file without what it has, as when a book is closed right after a change. */
    @Test
    void whatIsOnlyMissingInMoonStays() {
        sync(ON, note("another", 21, BLUE, "", MORNING), note("One", 0, BLUE, "", MORNING));

        sync(ON, note("One", 0, BLUE, "", MORNING));

        assertThat(here).hasSize(2);
    }

    @Test
    void oneThatIsOnBothSidesAlreadyIsRecognized() {
        sync(ON, note("another", 21, BLUE, "", MORNING));
        known.clear();

        MoonPdfHighlightPlan plan = sync(ON, note("another", 21, BLUE, "", MORNING));

        assertThat(here).hasSize(1);
        assertThat(plan.changes().paired()).isEqualTo(1);
        assertThat(known).hasSize(1);
    }

    @Test
    void whenTheyDifferThenTheLaterOneCountsAndNoNoteIsLost() {
        sync(ON, note("another", 21, BLUE, "a note", MORNING));
        known.clear();

        sync(ON, note("another", 21, RED, "", NOON));

        assertThat(here.getFirst().content()).isEqualTo(new MoonHighlightContent("#FF0000", "highlight", "a note"));
        assertThat(outdated()).as("the phone doesn't have the note").isEqualTo(1);
    }

    @Test
    void aTextThatTheBookDoesntHaveIsLeftOut() {
        MoonPdfHighlightPlan plan = sync(ON, note("not in there", 21, BLUE, "", MORNING));

        assertThat(here).isEmpty();
        assertThat(plan.changes().examples()).singleElement().satisfies(each -> assertThat(each.problem()).isEqualTo(MoonHighlightProblem.OTHER_TEXT));
    }

    @Test
    void nothingIsTakenFromAnEditionWithOtherPages() {
        assertThat(sync(new Source(true, true, 5, 3, 10, true), note("another", 21, BLUE, "", MORNING)).changes().leftOut()).isEqualTo(1);
    }

    @Test
    void bookmarksAreNoHighlights() {
        assertThat(sync(ON, new MoonPdfNote(0, MORNING, 0, 0, 0, 0, "", "", "My bookmark")).changes().leftOut()).isZero();
        assertThat(here).isEmpty();
    }

    @Test
    void newsWaitsWhileNothingMayComeHere() {
        Source off = new Source(false, false, 5, 3, 9, true);
        sync(ON, note("another", 21, BLUE, "before", MORNING));

        sync(off, note("another", 21, BLUE, "after", NOON));
        assertThat(here.getFirst().content().note()).isEqualTo("before");

        sync(ON, note("another", 21, BLUE, "after", NOON));
        assertThat(here.getFirst().content().note()).isEqualTo("after");
    }

    @Test
    void afterTheFileCameToAnotherBookItsHighlightsAreMadeThere() {
        sync(ON, note("another", 21, BLUE, "", MORNING));
        here.clear();

        sync(new Source(true, true, 5, 4, 9, true), note("another", 21, BLUE, "", MORNING));

        assertThat(here).hasSize(1);
        assertThat(known).singleElement().satisfies(each -> assertThat(each.getBookId()).isEqualTo(4));
    }

    @Test
    void drawingsAreLeftAlone() {
        JsonNode ink = MAPPER.readTree("{\"annotation\":{\"id\":\"ink\",\"type\":15,\"pageIndex\":0}}");

        assertThat(PdfReaderHighlight.of(ink)).isEmpty();
    }

    // ---- Both sides ----

    private MoonPdfHighlightPlan sync(Source source, MoonPdfNote... notes) {
        return sync(source, MoonPdfAnnotationFile.of(9, Arrays.asList(notes)));
    }

    private MoonPdfHighlightPlan syncText(Source source, String text) {
        return sync(source, MoonPdfAnnotationFile.parseText(text));
    }

    /** As the service does: what the plan says is done. */
    private MoonPdfHighlightPlan sync(Source source, MoonPdfAnnotationFile file) {
        MoonPdfHighlightPlan plan = MoonPdfHighlightPlan.of(file, List.copyOf(known), here, page -> page == 0 ? Optional.of(page()) : Optional.empty(), source, MAPPER);
        known.removeAll(plan.toForget());
        plan.toSave().stream().filter(each -> !known.contains(each)).forEach(known::add);
        List<PdfReaderHighlight> after = new ArrayList<>(here);
        after.removeIf(each -> plan.deleted().contains(each.id()));
        plan.updated().stream().map(PdfReaderHighlight::of).flatMap(Optional::stream).forEach(each -> after.replaceAll(one -> one.id().equals(each.id()) ? each : one));
        plan.created().stream().map(PdfReaderHighlight::of).flatMap(Optional::stream).forEach(after::add);
        here = after;
        return plan;
    }

    private void changeHere(String note, String color, long at) {
        PdfReaderHighlight one = here.getFirst();
        here.set(0, PdfReaderHighlight.of(one.with(new MoonHighlightContent(color, one.content().style(), note), java.time.Instant.ofEpochMilli(at))).orElseThrow());
    }

    private long outdated() {
        return MoonPdfHighlightPlan.countOutdatedOnPhone(known, here, true);
    }

    private static MoonPdfNote note(String text, int start, int color, String note, long time) {
        return new MoonPdfNote(0, time, start, start + text.length() - 1, color, MoonPdfNote.HIGHLIGHT, note, text, "");
    }

    private static String deletion(int page, int start, int end) {
        return "#\n0\n0\n0\n0\n" + start + "\n" + end + "\n" + page + "\n0\n0\n1\n\n\n0\n0\n0\n*DELETED*\n";
    }

    /** One line, each character 10 wide. */
    private static PdfPage page() {
        return new PdfPage(PdfPageText.of(IntStream.range(0, PAGE.length()).mapToObj(i -> new PdfCharacter(PAGE.charAt(i), i * 10, 100, i * 10 + 10, 110)).toList(), List.of()), 0, 200);
    }
}
