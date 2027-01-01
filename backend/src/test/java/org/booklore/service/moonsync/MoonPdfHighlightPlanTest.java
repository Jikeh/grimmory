package org.booklore.service.moonsync;

import org.booklore.model.entity.MoonPdfHighlightEntity;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.service.moonsync.MoonPdfHighlightPlan.Source;
import org.booklore.service.moonsync.MoonPdfHighlightPlan.Writer;
import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonPdfNote;
import org.booklore.service.moonsync.position.pdf.PdfCharacter;
import org.booklore.service.moonsync.position.pdf.PdfLetter;
import org.booklore.service.moonsync.position.pdf.PdfPage;
import org.booklore.service.moonsync.position.pdf.PdfPageText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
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
    private static final Source ON = new Source(true, true, false, 5, 3, 9, 0, Writer.MOON);
    private static final Source ON_BOTH_WAYS = new Source(true, true, true, 5, 3, 9, 0, Writer.MOON);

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

        sync(new Source(true, true, false, 5, 3, 9, 0, Writer.GRIMMORY), note("another", 21, BLUE, "here", MORNING));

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
        Source keeps = new Source(true, false, false, 5, 3, 9, 0, Writer.MOON);
        sync(keeps, note("another", 21, BLUE, "", MORNING));

        syncText(keeps, deletion(0, 21, 27));

        assertThat(here).hasSize(1);
        assertThat(known).hasSize(1);
    }

    /** What is missing there, Grimmory took out itself. */
    @ParameterizedTest
    @EnumSource(value = Writer.class, names = "MOON", mode = EnumSource.Mode.EXCLUDE)
    void oneThatWasDeletedHereIsStillOnThePhoneWhenGrimmorysFileLacksIt(Writer writer) {
        sync(ON, note("another", 21, BLUE, "", MORNING), note("One", 0, BLUE, "", MORNING));
        here.removeIf(each -> each.text().equals("another"));

        sync(new Source(true, true, false, 5, 3, 9, 0, writer), note("One", 0, BLUE, "", MORNING));

        assertThat(outdated()).isEqualTo(1);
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
        assertThat(sync(new Source(true, true, false, 5, 3, 10, 0, Writer.MOON), note("another", 21, BLUE, "", MORNING)).changes().leftOut()).isEqualTo(1);
    }

    @Test
    void bookmarksAreNoHighlights() {
        assertThat(sync(ON, new MoonPdfNote(0, MORNING, 0, 0, 0, 0, "", "", "My bookmark")).changes().leftOut()).isZero();
        assertThat(here).isEmpty();
    }

    @Test
    void newsWaitsWhileNothingMayComeHere() {
        Source off = new Source(false, false, false, 5, 3, 9, 0, Writer.MOON);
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

        sync(new Source(true, true, false, 5, 4, 9, 0, Writer.MOON), note("another", 21, BLUE, "", MORNING));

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

    // ---- The same words again ----

    @Test
    void oneThatIsMadeAnewHereIsStillTheSameForMoon() {
        MoonPdfNote note = note("another", 21, BLUE, "", MORNING);
        sync(ON, note);
        here.clear();
        makeHere("second", "#FF0000");

        sync(ON, note);
        MoonPdfHighlightSending sending = send(MoonPdfAnnotationFile.of(9, List.of(note)));

        assertThat(known).singleElement().satisfies(one -> assertThat(one.getAnnotationId()).isEqualTo("second"));
        assertThat(sending.notes()).singleElement().satisfies(each -> assertThat(each.color() & 0xFFFFFF).isEqualTo(0xFF0000));
        assertThat(here).hasSize(1);
        assertThat(outdated()).as("the phone shows the first one").isEqualTo(1);
    }

    /** Grimmory had taken the first one out of the file, and the phone hasn't written it since. */
    @Test
    void oneThatIsMadeAnewHereGoesBackIntoTheFile() {
        sync(ON, note("another", 21, BLUE, "", MORNING));
        here.clear();
        makeHere("second", "#FF0000");

        sync(new Source(true, true, false, 5, 3, 9, 0, Writer.GRIMMORY), MoonPdfAnnotationFile.of(9, List.of()));
        send(MoonPdfAnnotationFile.of(9, List.of()));

        assertThat(known).hasSize(1);
        assertThat(here).hasSize(1);
        assertThat(outdated()).isEqualTo(1);
    }

    @Test
    void oneThatIsMadeAnewOnThePhoneComesBack() {
        sync(ON, note("another", 21, BLUE, "", MORNING));
        here.clear();
        sync(ON, note("another", 21, BLUE, "", MORNING));
        assertThat(here).isEmpty();

        sync(ON, note("another", 21, BLUE, "", NOON));
        assertThat(here).hasSize(1);
        assertThat(outdated()).isZero();
    }

    /** The phone gives all of them its own time when it takes them from the file. */
    @Test
    void oneThatAFreshCopyOnThePhoneTookFromTheFileStaysDeleted() {
        sync(ON, note("another", 21, BLUE, "", MORNING));
        here.clear();
        known.getFirst().setUnconfirmed(true);

        sync(ON, note("another", 21, BLUE, "", NOON));
        assertThat(here).isEmpty();
    }

    /** On another phone, or after Moon+ was installed again: it takes all of them from its file, and gives all of them new times. */
    @Test
    void oneThatAnotherPhoneTookFromTheFileStaysDeleted() {
        sync(ON, note("another", 21, BLUE, "", MORNING), note("One", 0, BLUE, "", MORNING));
        here.removeIf(each -> each.text().equals("another"));

        sync(ON, note("another", 21, BLUE, "", NOON), note("One", 0, BLUE, "", NOON + 1));
        assertThat(here).hasSize(1);
    }

    @Test
    void oneThatWasChangedHereBeforeThePhoneReadItIsNotOutdated() {
        makeHere("mine", "#00AAFF");
        send(MoonPdfAnnotationFile.of(9, List.of()));
        changeHere("A note", "#00AAFF", NOON + 1);
        assertThat(outdated()).as("the phone can have read the first version").isEqualTo(1);

        sync(ON, note("another", 21, BLUE, "A note", NOON + 2));
        assertThat(outdated()).isZero();
    }

    @Test
    void oneThatWasDeletedHereBeforeThePhoneReadItIsForgotten() {
        makeHere("mine", "#00AAFF");
        send(MoonPdfAnnotationFile.of(9, List.of()));
        here.clear();

        sync(ON, note("One", 0, BLUE, "", NOON));
        assertThat(outdated()).isZero();
        assertThat(known).hasSize(1);
    }

    /** The phone took the second version from the file, and didn't change anything. */
    @Test
    void oneThatWasChangedAndThenDeletedHereStaysDeleted() {
        makeHere("mine", "#00AAFF");
        MoonPdfHighlightSending first = send(MoonPdfAnnotationFile.of(9, List.of()));
        changeHere("A note", "#00AAFF", NOON + 1);
        MoonPdfHighlightSending second = send(MoonPdfAnnotationFile.of(9, first.notes()));
        assertThat(second.putRight()).hasSize(1);
        here.clear();

        sync(ON, note("another", 21, BLUE, "A note", NOON + 2));

        assertThat(here).isEmpty();
        assertThat(outdated()).as("the phone still has it").isEqualTo(1);
    }

    /** Moon+ uploaded it only after it had written the download over its PDF. */
    @Test
    void oneThatIsOlderThanTheDownloadIsMissingInThePdf() {
        sync(new Source(true, true, false, 5, 3, 9, NOON, Writer.MOON), note("another", 21, BLUE, "", MORNING), note("One", 0, BLUE, "", NOON + 1));

        assertThat(here).hasSize(2);
        assertThat(outdated()).isEqualTo(1);
    }

    @Test
    void oneThatIsMadeAnewHereAndThenDeletedOnThePhoneIsForgotten() {
        sync(ON, note("another", 21, BLUE, "", MORNING));
        here.clear();
        makeHere("second", "#00AAFF");

        MoonPdfHighlightPlan plan = sync(ON, MoonPdfAnnotationFile.parseText("9" + deletion(0, 21, 27, NOON + 1)));

        assertThat(here).isEmpty();
        assertThat(plan.toSave()).isEmpty();
    }

    // ---- Deletions on the phone ----

    @Test
    void oneThatIsDeletedOnThePhoneIsNotSentAgain() {
        makeHere("mine", "#00AAFF");
        send(MoonPdfAnnotationFile.of(9, List.of()));
        MoonPdfAnnotationFile file = MoonPdfAnnotationFile.parseText("9" + deletion(0, 21, 27, NOON + 1));

        sync(new Source(true, false, false, 5, 3, 9, 0, Writer.MOON), file);

        assertThat(here).as("without the switch it stays").hasSize(1);
        assertThat(send(file).sent()).isEmpty();
    }

    @Test
    void anOldDeletionIsNotOfANewHighlight() {
        sync(ON, note("another", 21, BLUE, "", MORNING));
        MoonPdfAnnotationFile file = MoonPdfAnnotationFile.parseText("9" + deletion(0, 21, 27));
        sync(ON, file);
        assertThat(here).isEmpty();

        makeHere("redone", "#00AAFF");
        send(file);
        sync(ON, file);
        assertThat(here).hasSize(1);
    }

    /** Moon+ says it only until the book is opened again. */
    @Test
    void oneThatIsJustMissingWasDeletedWhenAnotherIsStillThere() {
        MoonPdfNote other = note("One", 0, BLUE, "", MORNING);
        sync(ON, note("another", 21, BLUE, "", MORNING), other);
        assertThat(here).hasSize(2);

        MoonPdfHighlightPlan plan = sync(ON, other);

        assertThat(here).hasSize(1);
        assertThat(plan.deletedThere()).hasSize(1);
    }

    @Test
    void aPhoneThatLostAllOfThemDeletesNoneAndGetsThemAgain() {
        sync(ON, note("another", 21, BLUE, "", MORNING), note("One", 0, BLUE, "", MORNING));

        sync(ON, note("text", 12, BLUE, "", NOON));

        assertThat(here).hasSize(3);
        assertThat(known).filteredOn(MoonPdfHighlightEntity::isUnconfirmed).hasSize(2);
    }

    /** What a phone uploaded when the book was closed with the back button right after a deletion, without the highlights that it still had. */
    @Test
    void aFileOfDeletionsAloneDeletesOnlyWhatItNames() {
        MoonPdfNote one = note("One", 0, BLUE, "", MORNING);
        MoonPdfNote text = note("text", 12, BLUE, "", MORNING);
        sync(ON, note("another", 21, BLUE, "", MORNING), one, text);

        MoonPdfHighlightPlan plan = syncText(ON, deletion(0, 21, 27));

        assertThat(plan.deletedThere()).hasSize(1);
        assertThat(here).extracting(PdfReaderHighlight::text).containsExactlyInAnyOrder("One", "text");

        // The next whole file counts as ever.
        syncText(ON, MoonPdfAnnotationFile.of(9, List.of(one)).toText() + deletion(0, 12, 15));
        assertThat(here).extracting(PdfReaderHighlight::text).containsExactly("One");
        assertThat(known).noneMatch(MoonPdfHighlightEntity::isUnconfirmed);
    }

    /** It was edited here since, and came with a download: the time that Moon+ gives is still that of the highlight. */
    @Test
    void oneThatIsDeletedAfterSuchAFileIsDeletedAlthoughItWasEditedHere() {
        MoonPdfNote one = note("One", 0, BLUE, "", MORNING);
        MoonPdfNote another = note("another", 21, BLUE, "", MORNING);
        MoonPdfNote text = note("text", 12, BLUE, "", MORNING);
        sync(ON, another, one, text);
        changeHere("Edited here", "#00AAFF", NOON);
        MoonPdfHighlightEntity row = known.stream().filter(each -> each.getAnnotationId().equals(here.getFirst().id())).findFirst().orElseThrow();
        row.setOnPhone(here.getFirst().content().lookHash(), here.getFirst().content().noteHash());

        syncText(ON, deletion(0, 12, 15));
        assertThat(here).hasSize(2);

        syncText(ON, MoonPdfAnnotationFile.of(9, List.of(one)).toText() + deletion(0, 21, 27));
        assertThat(here).extracting(PdfReaderHighlight::text).containsExactly("One");
    }

    @Test
    void anOldDeletionIsNotOfOneThatIsMadeAnewHere() {
        MoonPdfNote one = note("One", 0, BLUE, "", MORNING);
        sync(ON, note("another", 21, BLUE, "", MORNING), one);
        here.removeIf(each -> each.text().equals("another"));
        makeHere("second", "#FF0000");

        String deletedThere = MoonPdfAnnotationFile.of(9, List.of(one)).toText() + deletion(0, 21, 27);
        syncText(ON, deletedThere);
        send(MoonPdfAnnotationFile.parseText(deletedThere));
        syncText(ON, deletedThere);

        assertThat(here).extracting(PdfReaderHighlight::id).contains("second");
    }

    /** The phone hadn't read the first one. */
    @Test
    void oneThatIsMadeAnewHereBeforeThePhoneReadItCountsAsSentForTheFirstTime() {
        makeHere("first", "#00AAFF");
        send(MoonPdfAnnotationFile.of(9, List.of()));
        here.clear();
        makeHere("second", "#FF0000");

        sync(new Source(true, true, false, 5, 3, 9, 0, Writer.GRIMMORY), MoonPdfAnnotationFile.of(9, List.of()));
        send(MoonPdfAnnotationFile.of(9, List.of()));
        sync(ON, note("another", 21, RED, "", NOON + 1));
        assertThat(outdated()).isZero();

        syncText(ON, deletion(0, 21, 27, NOON + 1));
        assertThat(here).isEmpty();
    }

    /** 0 is no time of Moon+'s. */
    @Test
    void anOldDeletionIsNotOfOneThatCameWithADownload() {
        makeHere("mine", "#00AAFF");
        send(MoonPdfAnnotationFile.of(9, List.of()));
        known.getFirst().setMoonTime(0L);

        syncText(ON, deletion(0, 21, 27));

        assertThat(here).hasSize(1);
    }

    /** Grimmory's own begin and end with a letter. */
    @ParameterizedTest
    @CsvSource({"'line ', 4", "' line', 3", "'line', 4"})
    void oneThatIsSentAgainKeepsThePlaceThatMoonGaveIt(String text, int start) {
        MoonPdfNote one = note("One", 0, BLUE, "", MORNING);
        MoonPdfNote withBlank = note(text, start, BLUE, "", MORNING);
        sync(ON, withBlank, one, note("another", 21, BLUE, "", MORNING));
        syncText(ON, deletion(0, 21, 27));
        MoonPdfHighlightSending sending = send(MoonPdfAnnotationFile.parseText(deletion(0, 21, 27)));
        assertThat(sending.sent()).hasSize(2);
        sync(new Source(true, true, false, 5, 3, 9, 0, Writer.GRIMMORY), MoonPdfAnnotationFile.of(9, sending.notes()));

        assertThat(sync(ON, withBlank, one).changesGrimmory()).isFalse();
        assertThat(here).hasSize(2);

        syncText(ON, deletion(0, 0, 2));
        send(MoonPdfAnnotationFile.parseText(deletion(0, 0, 2)));
        syncText(ON, deletion(0, start, start + text.length() - 1));
        assertThat(here).isEmpty();
    }

    /** Grimmory puts the others back into the file, as the phone still has them. So nothing about them is uncertain. */
    @Test
    void afterAFileOfDeletionsAloneWasCompletedItIsAsBefore() {
        MoonPdfNote one = note("One", 0, BLUE, "", MORNING);
        MoonPdfNote inside = note("text and", 12, BLUE, "", MORNING);
        MoonPdfNote around = note("line of text and", 4, BLUE, "", MORNING);
        MoonPdfNote another = note("another", 21, BLUE, "", MORNING);
        sync(ON_BOTH_WAYS, one, inside, around, another);

        syncText(ON_BOTH_WAYS, deletion(0, 21, 27));
        MoonPdfHighlightSending sending = send(MoonPdfAnnotationFile.parseText(deletion(0, 21, 27)));

        assertThat(sending.notes()).extracting(MoonPdfNote::text).containsExactlyInAnyOrder("One", "text and", "line of text and");
        assertThat(sending.notes()).extracting(MoonPdfNote::time).containsOnly(MORNING);
        assertThat(sending.changes().added()).as("the phone has them").isZero();
        assertThat(known).hasSize(3).noneMatch(MoonPdfHighlightEntity::isUnconfirmed);

        // One of them is just missing in the phone's next file.
        sync(ON_BOTH_WAYS, one, around);
        assertThat(here).extracting(PdfReaderHighlight::text).containsExactlyInAnyOrder("One", "line of text and");
    }

    @Test
    void withoutThatSwitchTheOneThatIsNamedIsNotPutBack() {
        Source keeps = new Source(true, false, true, 5, 3, 9, 0, Writer.MOON);
        sync(keeps, note("One", 0, BLUE, "", MORNING), note("another", 21, BLUE, "", MORNING));

        syncText(keeps, deletion(0, 21, 27));

        assertThat(send(MoonPdfAnnotationFile.parseText(deletion(0, 21, 27))).notes()).extracting(MoonPdfNote::text).containsExactly("One");
    }

    @Test
    void oneThatIsMadeAgainWithABlankIsDeletedByItsNewEnd() {
        sync(ON, note("another", 21, BLUE, "", MORNING));
        sync(ON, note("another ", 21, BLUE, "", NOON));

        syncText(ON, deletion(0, 21, 28, NOON));

        assertThat(here).isEmpty();
    }

    /** Which the phone had read, without having said so. */
    @Test
    void oneThatWasDeletedHereStaysKnownAfterAFileOfDeletionsAlone() {
        sync(ON, note("One", 0, BLUE, "", MORNING));
        makeHere("mine", "#00AAFF");
        send(MoonPdfAnnotationFile.of(9, List.of(note("One", 0, BLUE, "", MORNING))));
        here.removeIf(each -> each.id().equals("mine"));

        syncText(ON, deletion(0, 0, 2));
        assertThat(outdated()).isEqualTo(1);
        sync(ON, note("another", 21, BLUE, "", NOON + 1));

        assertThat(here).isEmpty();
    }

    /** The one that it names was never here. */
    @Test
    void aFileOfAnotherDeletionDoesNotDeleteTheOnlyOne() {
        sync(ON, note("another", 21, BLUE, "", MORNING));

        syncText(ON, deletion(0, 12, 15));

        assertThat(here).hasSize(1);
    }

    /** Its list still has the one from before the download. */
    @Test
    void ofTwoOnTheSameWordsTheLaterOneCounts() {
        MoonPdfNote other = note("One", 0, BLUE, "", MORNING);
        MoonPdfNote old = note("another", 21, BLUE, "", MORNING);
        sync(ON, old, other);
        here.removeIf(each -> each.text().equals("another"));

        sync(ON, old, other, note("another", 21, RED, "", NOON));

        assertThat(here).hasSize(2);
        assertThat(here.getLast().content().color()).isEqualTo("#FF0000");
        assertThat(outdated()).isZero();
    }

    /** Grimmory reads two or three letters there. */
    @Test
    void aLigatureIsTheSameAsItsLetters() {
        assertThat(MoonPdfHighlightPlan.textHash("The \uFB01rst o\uFB03ce")).isEqualTo(MoonPdfHighlightPlan.textHash("The first of-\r\nfice"));
        assertThat(MoonPdfHighlightPlan.textHash("caf\u00E9")).isEqualTo(MoonPdfHighlightPlan.textHash("cafe\u0301")).isNotEqualTo(MoonPdfHighlightPlan.textHash("cafe"));
    }

    private void changeHere(String note, String color, long at) {
        PdfReaderHighlight one = here.getFirst();
        here.set(0, PdfReaderHighlight.of(one.with(new MoonHighlightContent(color, one.content().style(), note), Instant.ofEpochMilli(at))).orElseThrow());
    }

    private long outdated() {
        return MoonPdfHighlightPlan.countOutdatedOnPhone(known, here, true);
    }

    private static MoonPdfNote note(String text, int start, int color, String note, long time) {
        return new MoonPdfNote(0, time, start, start + text.length() - 1, color, MoonPdfNote.HIGHLIGHT, note, text, "");
    }

    private static String deletion(int page, int start, int end) {
        return deletion(page, start, end, MORNING);
    }

    private static String deletion(int page, int start, int end, long time) {
        return "#\n0\n0\n0\n0\n" + start + "\n" + end + "\n" + page + "\n0\n0\n" + time + "\n\n\n0\n0\n0\n*DELETED*\n";
    }

    private MoonPdfHighlightSending send(MoonPdfAnnotationFile file) {
        MoonPdfHighlightSending sending = MoonPdfHighlightSending.of(file, List.copyOf(known), here, page -> page == 0 ? Optional.of(countedPage()) : Optional.empty(), 5, 3, NOON);
        sending.sent().stream().filter(each -> !known.contains(each)).forEach(known::add);
        return sending;
    }

    private void makeHere(String id, String color) {
        here.add(PdfReaderHighlight.of(PdfReaderHighlight.make(MAPPER, id, 0, page().boxes(page().text().find("another", 21).orElseThrow()),
                new MoonHighlightContent(color, "highlight", ""), "another", Instant.ofEpochMilli(NOON))).orElseThrow());
    }

    /** With the letters of its content, so that Moon+'s numbers are certain. */
    private static PdfPage countedPage() {
        return new PdfPage(PdfPageText.of(page().text().characters(),
                IntStream.range(0, PAGE.length()).mapToObj(i -> new PdfLetter(String.valueOf(PAGE.charAt(i)), i * 10, 10, 100, 10)).toList()), 0, 200);
    }

    /** One line, each character 10 wide. */
    private static PdfPage page() {
        return new PdfPage(PdfPageText.of(IntStream.range(0, PAGE.length()).mapToObj(i -> new PdfCharacter(PAGE.charAt(i), i * 10, 100, i * 10 + 10, 110)).toList(), List.of()), 0, 200);
    }
}
