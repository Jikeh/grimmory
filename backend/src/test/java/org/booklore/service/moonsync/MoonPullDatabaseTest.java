package org.booklore.service.moonsync;

import org.booklore.exception.APIException;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncHistoryPage;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.UserBookFileProgressEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncNote;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.ReadStatus;
import org.booklore.service.event.BookFileReplacedEvent;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Pulling Moon+'s position. */
@DatabaseTest
class MoonPullDatabaseTest extends MoonSyncDatabaseTest {

    // ---- What changed ----

    @Test
    void takesOverMoonsPositionToTheCharacterAndTellsTheOtherReaders() {
        moonIsAt(PLACE, 33.8, NOW);
        link();

        MoonSyncHistoryEntry entry = pullOne();

        assertThat(entry).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note, MoonSyncHistoryEntry::kind,
                        MoonSyncHistoryEntry::moonPlace, MoonSyncHistoryEntry::bookTitle, MoonSyncHistoryEntry::grimmoryPercent, MoonSyncHistoryEntry::dryRun)
                .containsExactly(MoonSyncResult.APPLIED, null, MoonSyncKind.PROGRESS, PLACE, "Ulysses", null, false);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(progress().getPositionHref()).isEqualTo(converter.toCfi(15, 0, 24956).orElseThrow().href());
        assertThat(progress().getProgressPercent()).isCloseTo(percent(PLACE), within(0.06f)).isEqualTo(entry.incomingPercent());
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READING);
        assertThat(bookProgress().getEpubProgress()).isEqualTo(cfi(PLACE));
        assertThat(bookProgress().getKoreaderProgressPercent()).isCloseTo(percent(PLACE) / 100, within(0.001f));
        verify(hardcover).syncProgressToHardcover(eq(bookId), eq(entry.incomingPercent()), eq(userId));
    }

    @Test
    void doesNothingWhenNeitherSideChanged() {
        synced(PLACE);
        UserBookFileProgressEntity before = progress();

        assertThat(pull()).isEmpty();
        // Moon+ writes the file again without anyone having read, and its percentage can differ for one place.
        moonIsAt(PLACE, 34.1, TOMORROW);
        assertThat(pull()).isEmpty();

        assertThat(progress().getLastReadTime()).isEqualTo(before.getLastReadTime());
        assertThat(state().getMoonModifiedAt()).isEqualTo(TOMORROW.truncatedTo(ChronoUnit.MILLIS));
        assertThat(moonSync.historyOf(bookId, null).entries()).hasSize(1);
    }

    @Test
    void keepsGrimmorysPositionWhenOnlyThatChanged() {
        synced(PLACE);
        grimmoryIsAt(page(LATER, EVEN_LATER), percent(EVEN_LATER), TOMORROW);

        assertThat(pull()).isEmpty();
        moonIsAt(PLACE, 33.8, TOMORROW.plusSeconds(60));
        assertThat(pull()).isEmpty();

        assertThat(progress().getPositionData()).isEqualTo(page(LATER, EVEN_LATER));
    }

    @Test
    void openingTheBookInGrimmoryIsNotReadingOn() {
        synced(PLACE);
        // The reader saves the page it shows, long after Moon+ was read.
        grimmoryIsAt(page(CHAPTER_START, LATER), percent(LATER), TOMORROW);
        moonIsAt(EVEN_LATER, 35.7, NOW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    @Test
    void openingTheBookAtAPercentageIsNotReadingOnEither() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        assertThat(progress().getPositionData()).isNull();
        grimmoryIsAt(page(CHAPTER_START, LATER), percent(LATER), TOMORROW);
        moonIsAt(EVEN_LATER, 35.7, NOW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void whenBothChangedTheNewerWins() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), TOMORROW);
        moonIsAt(EVEN_LATER, 35.7, TOMORROW.minusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);
        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(pull()).as("decided already").isEmpty();

        moonIsAt("15@1#0", 37.2, TOMORROW.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi("15@1#0"));
    }

    @Test
    void openingTheBookAfterGrimmoryWonIsNotReadingOn() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);
        moonIsAt(CHAPTER_START, 32.6, YESTERDAY);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);

        moonIsAt(EVEN_LATER, 35.7, NOW.plusSeconds(60));
        grimmoryIsAt(page(CHAPTER_START, LATER), percent(LATER), TOMORROW);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    /** The reader rounds to a page, so it can show the one after the percentage (foliate's {@code paginator.js}). */
    @Test
    void openingTheBookAtAPercentageCanShowTheNextPage() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        String nextPage = page("15@0#30000", LATER);
        assertThat(percent("15@0#30000")).isGreaterThan(percent(PLACE) + 0.11f);
        grimmoryIsAt(nextPage, percent(LATER), TOMORROW);
        moonIsAt("15@1#0", 37.2, NOW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void readingOnByLessThanAPageAfterAPercentageIsNotLostToOlderReading() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        grimmoryIsAt(page("15@0#30000", LATER), percent(LATER), TOMORROW);
        moonIsAt("15@0#27000", 33.8, NOW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);
    }

    /** Moon+'s own percentage can lag behind its place. */
    @Test
    void readingOnInMoonCountsAlthoughItsPercentageStaysTheSame() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        moonIsAt(EVEN_LATER, progress().getProgressPercent(), NOW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getProgressPercent()).isCloseTo(percent(EVEN_LATER), within(0.1f));
    }

    // ---- The first sync ----

    @Test
    void theFirstSyncGoesByTheTimesAlone() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);
        moonIsAt(FAR_BACK, 6, YESTERDAY);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);

        forgetState();
        moonIsAt(FAR_BACK, 6, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(FAR_BACK));
    }

    @Test
    void grimmoryWinsATie() {
        moonIsAt(PLACE, 33.8, NOW);
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), store.find("Ulysses.epub.po").orElseThrow().modifiedAt());
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);
    }

    @Test
    void theFirstSyncOfTwoSidesAtOnePlaceOnlyRemembersThem() {
        String page = page(CHAPTER_START, LATER);
        grimmoryIsAt(page, percent(LATER), YESTERDAY);
        moonIsAt(PLACE, 33.8, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.ALREADY_THERE);

        assertThat(progress().getPositionData()).isEqualTo(page);
        assertThat(state().getGrimmoryPosition()).isEqualTo(page);
        verify(hardcover, never()).syncProgressToHardcover(anyLong(), anyFloat(), eq(userId));
    }

    // ---- Going back ----

    @Test
    void theNewerPlaceWinsHoweverFarBackItIs() {
        synced(PLACE);
        moonIsAt(FAR_BACK, 6, TOMORROW);
        assertThat(percent(PLACE) - percent(FAR_BACK)).isGreaterThan(20);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(FAR_BACK));
    }

    @Test
    void neverGoesBackToTheStartOfTheBookOnItsOwn() {
        synced(PLACE);
        moonIsAt(START, 33.7, TOMORROW);

        MoonSyncHistoryEntry entry = pullOne();

        assertThat(entry.result()).as("by the place, not by Moon+'s percentage").isEqualTo(MoonSyncResult.BACKWARDS);
        assertThat(entry.incomingPercent()).isLessThanOrEqualTo(1);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(pull()).isEmpty();

        moonIsAt(FAR_BACK, 6, TOMORROW.plusSeconds(60));
        assertThat(pullOne().result()).as("someone reads the book again").isEqualTo(MoonSyncResult.APPLIED);
        assertThat(state().getSkippedPlace()).isNull();
    }

    @Test
    void neverGoesBackToTheStartOnTheFirstSyncEither() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        moonIsAt(START, 0, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    @Test
    void goesBackToTheStartFromNearIt() {
        grimmoryIsAt(cfi(FAR_BACK), 4, YESTERDAY);
        moonIsAt(NOWHERE, 0, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    /** Reviewed: the exact place was added for the position that had just been skipped. */
    @Test
    void aSkippedStepBackIsNotTakenOverLaterToAddTheExactPlace() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        moonIsAt(START, 0, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);

        settings.getProgress().getExactToGrimmory().setEpub(true);
        saveSettings();

        assertThat(pull()).isEmpty();
        assertThat(progress().getProgressPercent()).isCloseTo(percent(PLACE), within(0.06f));
    }

    @Test
    void skipsAnOldPositionThatMoonUploadedAgain() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, NOW.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        moonIsAt(PLACE, 33.8, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.STALE);
        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(pull()).isEmpty();

        moonIsAt(LATER, 34.3, TOMORROW.plusSeconds(60));
        assertThat(pull()).as("where Moon+ really is").isEmpty();
        moonIsAt(EVEN_LATER, 35.7, TOMORROW.plusSeconds(120));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    // ---- Exact or not ----

    @Test
    void fallsBackToThePercentageForAPlaceThatIsNotInTheBook() {
        synced(PLACE);
        moonIsAt(NOWHERE, 40.5, TOMORROW);

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(MoonSyncResult.APPLIED, MoonSyncNote.PERCENT_ONLY);

        assertThat(progress().getPositionData()).as("the reader would open there").isNull();
        assertThat(progress().getPositionHref()).isNull();
        assertThat(progress().getProgressPercent()).isEqualTo(40.5f);
        assertThat(state().isPositionUnresolvable()).isTrue();
        assertThat(pull()).isEmpty();
    }

    @Test
    void addsTheExactPlaceOnceTheBookCanBeRead() throws IOException {
        Files.writeString(file, "not a book");
        moonIsAt(PLACE, 33.8, NOW);
        link();
        assertThat(pullOne().note()).isEqualTo(MoonSyncNote.PERCENT_ONLY);
        assertThat(pull()).isEmpty();

        restoreBook();

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note).containsExactly(MoonSyncResult.APPLIED, null);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    @Test
    void withTheSwitchForExactPositionsOffOnlyThePercentageIsTakenOver() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        moonIsAt(PLACE, 40, NOW);
        link();

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note).containsExactly(MoonSyncResult.APPLIED, null);
        assertThat(progress().getPositionData()).isNull();
        assertThat(progress().getProgressPercent()).as("of the place, not Moon+'s own").isCloseTo(percent(PLACE), within(0.06f));
        assertThat(pull()).isEmpty();

        settings.getProgress().getExactToGrimmory().setEpub(true);
        saveSettings();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(pull()).isEmpty();
    }

    /** readsync: {@code test_diff.py}, a missing CFI forces the update although the percentage matches. */
    @Test
    void aMissingCfiIsAddedAlthoughThePercentageIsTheSame() {
        // An early readsync stored Moon+'s position as it is.
        grimmoryIsAt("1738611943423*15@0#24956:33.8%", Math.round(percent(PLACE) * 10) / 10f, TOMORROW);
        moonIsAt(PLACE, 33.8, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    /** What readsync wrote: Moon+'s own percentage, which differs from the place's. */
    @Test
    void aMissingCfiIsAddedToThePercentageMoonItselfGives() {
        assertThat(percent(EVEN_LATER)).isGreaterThan(35.7f + 0.2f);
        grimmoryIsAt(null, 35.7f, TOMORROW);
        moonIsAt(EVEN_LATER, 35.7, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    @Test
    void theEndOfTheBookMakesItReadAlsoWhenGrimmoryShowsThatPlace() {
        grimmoryIsAt(cfi("24@0#1914"), 97, YESTERDAY);
        moonIsAt("24@0#1914", 100, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
    }

    @Test
    void theEndOfTheBookMakesItRead() {
        moonIsAt("24@0#1914", 100, YESTERDAY);
        link();

        assertThat(pullOne().incomingPercent()).isEqualTo(100);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
        assertThat(bookProgress().getDateFinished()).isCloseTo(YESTERDAY, within(1, ChronoUnit.SECONDS));
    }

    /** Moon+ can give one place several percentages. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theEndOfTheBookMakesItReadAlsoWhenMoonOnlyChangesThePercentage(boolean exact) {
        settings.getProgress().getExactToGrimmory().setEpub(exact);
        saveSettings();
        synced(EVEN_LATER);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READING);
        moonIsAt(EVEN_LATER, 100, NOW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
        moonIsAt(EVEN_LATER, 100, NOW.plusSeconds(120));
        assertThat(pull()).isEmpty();
    }

    /** Finished on the phone, where the last page isn't 100%, and marked as read here. */
    @Test
    void aStatusSetByHandAfterThatReadingStays() {
        moonIsAt(PLACE, 33.8, YESTERDAY);
        setStatus(ReadStatus.READ, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);

        moonIsAt(LATER, 34, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(bookProgress().getReadStatus()).as("read again").isEqualTo(ReadStatus.READING);
    }

    /** Moon+ writes its position again when a book is only opened. */
    @Test
    void addingTheExactPlaceIsNotReadingOn() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        moonIsAt(PLACE, 33.8, YESTERDAY);
        link();
        pullOne();
        setStatus(ReadStatus.READ, NOW);
        moonIsAt(PLACE, 33.8, TOMORROW);
        settings.getProgress().getExactToGrimmory().setEpub(true);
        saveSettings();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(progress().getLastReadTime()).isCloseTo(YESTERDAY, within(1, ChronoUnit.SECONDS));
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
    }

    /** Resetting the progress leaves no status, but the time of the reset. */
    @Test
    void aResetIsNoStatusSetByHand() {
        moonIsAt(PLACE, 33.8, YESTERDAY);
        setStatus(null, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READING);
    }

    @Test
    void theEndOfTheBookIsNotAnOldPositionWhenGrimmoryIsNearIt() {
        synced(EVEN_LATER);
        moonIsAt(LATER, 98, NOW.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        moonIsAt(EVEN_LATER, 100, NOW.plusSeconds(120));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
    }

    @Test
    void theEndOfTheBookIsAnOldPositionForWhoReadsItAgain() {
        moonIsAt(EVEN_LATER, 100, YESTERDAY);
        link();
        pullOne();
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), NOW);
        moonIsAt(CHAPTER_START, 6, NOW.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), NOW.plusSeconds(120));
        moonIsAt(EVEN_LATER, 100, NOW.plusSeconds(180));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.STALE);
        assertThat(progress().getPositionData()).isEqualTo(cfi(FAR_BACK));
    }

    /** Kobo sync keeps the percentage and the file in the book, but no CFI. */
    @Test
    void readingOnTheKoboIsNotAMissingExactPlace() {
        synced(PLACE);
        transactionTemplate.executeWithoutResult(_ -> {
            UserBookFileProgressEntity onKobo = progress();
            onKobo.setPositionData(null);
            onKobo.setPositionHref("OEBPS/chapter-12.xhtml");
        });

        assertThat(pull()).isEmpty();
        assertThat(progress().getPositionHref()).isEqualTo("OEBPS/chapter-12.xhtml");
    }

    // ---- Several files of a book ----

    @Test
    void theBookStaysWithTheFileThatWasReadLast() {
        long otherFileId = addAnotherFile(BookFileType.EPUB);
        grimmoryIsAt(otherFileId, null, 80, NOW);
        moonIsAt(FAR_BACK, 6, YESTERDAY);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(progress().getPositionData()).isEqualTo(cfi(FAR_BACK));
        assertThat(progress().getLastReadTime()).isCloseTo(YESTERDAY, within(1, ChronoUnit.SECONDS));
        assertThat(bookProgress().getEpubProgressPercent()).isEqualTo(80);
        assertThat(readingProgressService.fetchUserFileProgress(userId, Set.of(bookId)).get(bookId).getBookFile().getId()).isEqualTo(otherFileId);
        verify(hardcover, never()).syncProgressToHardcover(anyLong(), anyFloat(), eq(userId));
    }

    /** The reader opens an EPUB where the book says, also when the book was heard last. */
    @Test
    void theReaderOpensMoonsPositionAlsoWhenAnotherFormatWasReadLast() {
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), NOW.minus(Duration.ofDays(2)));
        grimmoryIsAt(addAnotherFile(BookFileType.AUDIOBOOK), "1000", 80, NOW);
        moonIsAt(PLACE, 33.8, YESTERDAY);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        Book book = bookService.getBook(bookId, false);
        assertThat(book.getEpubProgress().getCfi()).isEqualTo(cfi(PLACE));
        assertThat(book.getEpubProgress().getPercentage()).isCloseTo(percent(PLACE), within(0.1f));
        assertThat(book.getAudiobookProgress().getPercentage()).isEqualTo(80);
        verify(hardcover, never()).syncProgressToHardcover(anyLong(), anyFloat(), eq(userId));
    }

    @Test
    void theBookFollowsMoonWhenItsFileWasReadLast() {
        grimmoryIsAt(addAnotherFile(BookFileType.EPUB), null, 80, YESTERDAY);
        moonIsAt(PLACE, 33.8, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(bookProgress().getEpubProgress()).isEqualTo(cfi(PLACE));
        assertThat(readingProgressService.fetchUserFileProgress(userId, Set.of(bookId)).get(bookId).getBookFile().getId()).isEqualTo(bookFileId);
    }

    // ---- Dry run ----

    @Test
    void aDryRunOnlySaysWhatItWouldDoAndTheRealRunDoesIt() {
        settings.getRunning().setDryRun(true);
        saveSettings();
        moonIsAt(PLACE, 33.8, NOW);
        link();

        for (int i = 0; i < 2; i++) {
            assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::dryRun).containsExactly(MoonSyncResult.APPLIED, true);
        }
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();
        assertThat(bookProgressRepository.findByUserIdAndBookId(userId, bookId)).as("nothing for KOReader either").isEmpty();
        assertThat(stateRepository.findAll()).isEmpty();
        assertThat(moonSync.historyOf(bookId, null).entries()).as("the same result, once").hasSize(1);
        verify(hardcover, never()).syncProgressToHardcover(anyLong(), anyFloat(), eq(userId));

        settings.getRunning().setDryRun(false);
        saveSettings();
        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::dryRun).containsExactly(MoonSyncResult.APPLIED, false);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    @Test
    void whatADryRunSawIsNotAnOldPosition() {
        synced(PLACE);
        settings.getRunning().setDryRun(true);
        saveSettings();
        moonIsAt(LATER, 34.3, NOW.plusSeconds(60));
        pullOne();
        moonIsAt(EVEN_LATER, 35.7, NOW.plusSeconds(120));
        pullOne();
        settings.getRunning().setDryRun(false);
        saveSettings();
        moonIsAt(LATER, 34.3, NOW.plusSeconds(180));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    // ---- Who and what ----

    @Test
    void onlyTheLinkedUserAndAdminsStartASync() {
        moonIsAt(PLACE, 33.8, NOW);
        link();

        signIn(otherUserId, false);
        assertThat(pull()).isEmpty();
        assertThat(moonSync.historyOf(bookId, null).entries()).isEmpty();
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();

        signIn(otherUserId, true);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).as("the linked user's").isEqualTo(cfi(PLACE));
        assertThat(moonSync.historyOf(bookId, null).entries()).hasSize(1);
    }

    @Test
    void neverPullsABookTheLinkedUserCannotOpen() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
        transactionTemplate.executeWithoutResult(_ -> em.find(BookLoreUserEntity.class, userId).getLibraries().clear());

        signIn(otherUserId, true);
        assertThat(pull()).isEmpty();
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();

        signIn(userId, false);
        assertThatThrownBy(() -> controller.pullBook(bookId)).isInstanceOf(APIException.class);
        assertThatThrownBy(() -> controller.getBookHistory(bookId, null)).isInstanceOf(APIException.class);
        assertThatThrownBy(() -> controller.getHistory(null)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void doesNothingWithASwitchOff() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
        assertThat(moonSync.linksOf(bookId)).extracting(MoonBookLink::synced).containsExactly(true);

        settings.getProgress().setEnabled(false);
        saveSettings();
        assertThat(pull()).isEmpty();
        assertThat(moonSync.linksOf(bookId)).extracting(MoonBookLink::synced).containsExactly(false);

        settings.getProgress().setEnabled(true);
        settings.getConnection().setEnabled(false);
        saveSettings();
        int opened = factory().opened;
        assertThat(pull()).isEmpty();
        assertThat(factory().opened).isEqualTo(opened);
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();
    }

    @Test
    void twoPullsAtOnceDoItOnce() {
        moonIsAt(PLACE, 33.8, NOW);
        link();

        List<CompletableFuture<List<MoonSyncHistoryEntry>>> pulls = Stream.generate(() -> CompletableFuture.supplyAsync(() -> {
            signIn(userId, false);
            try {
                return pull();
            } finally {
                SecurityContextHolder.clearContext();
            }
        })).limit(4).toList();

        assertThat(pulls.stream().map(CompletableFuture::join).flatMap(List::stream)).extracting(MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncResult.APPLIED);
    }

    // ---- What goes wrong ----

    @Test
    void saysWhyMoonsFolderCouldNotBeReadAndTriesAgain() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
        factory().failure = Problem.UNREACHABLE;

        for (int i = 0; i < 2; i++) {
            assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::problem)
                    .containsExactly(MoonSyncResult.FAILED, Problem.UNREACHABLE);
        }
        assertThat(moonSync.historyOf(bookId, null).entries()).hasSize(1);

        factory().failure = null;
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void aFileWithoutAPositionInAnEpubChangesNothing() {
        synced(PLACE);
        for (String content : List.of("1738611943423*12:33.8%", "", "half a pos")) {
            drive.advance(Duration.ofMinutes(1));
            store.write("Ulysses.epub.po", content.getBytes(UTF_8));
            assertThat(pullOne().result()).isEqualTo(MoonSyncResult.UNREADABLE);
        }
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));

        moonIsAt(LATER, 34.3, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void aBookWithNotesButNoPositionIsLeftAlone() {
        store.write("Ulysses.epub.an", "not a notes file".getBytes(UTF_8));
        link();
        assertThat(pull()).isEmpty();

        moonIsAt(PLACE, 33.8, NOW);
        assertThat(pullOne().result()).as("notes that can't be read don't matter").isEqualTo(MoonSyncResult.APPLIED);
    }

    // ---- What was synced goes with the link ----

    @Test
    void aReplacedBookFileStartsOver() {
        synced(PLACE);

        eventPublisher.publishEvent(new BookFileReplacedEvent(bookFileId, "another book"));

        assertThat(stateRepository.findAll()).isEmpty();
        assertThat(linkService.filesToSync(bookId, settings)).as("not linked").isEmpty();

        moonIsAt(FAR_BACK, 6, TOMORROW);
        assertThat(pullOne().result()).as("a first sync again, without the guard against going back").isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void anotherCopyInMoonStartsOverAndTheOldOneIsMentionedOnce() {
        moonIsAt("Ulysses_12.epub", PLACE, 33.8, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        moonIsAt("Ulysses_12.epub", LATER, 34.3, NOW.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        moonIsAt("Ulysses.epub", PLACE, 33.8, TOMORROW);
        link();
        link();

        assertThat(stateRepository.findAll()).isEmpty();
        assertThat(moonSync.historyOf(bookId, null).entries())
                .extracting(MoonSyncHistoryEntry::kind, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::moonFileName)
                .containsExactly(tuple(MoonSyncKind.LINK, MoonSyncResult.OTHER_COPY, "Ulysses_12.epub"),
                        tuple(MoonSyncKind.PROGRESS, MoonSyncResult.APPLIED, "Ulysses_12.epub"),
                        tuple(MoonSyncKind.PROGRESS, MoonSyncResult.APPLIED, "Ulysses_12.epub"));
        assertThat(pullOne().result()).as("seen in the other copy only").isEqualTo(MoonSyncResult.APPLIED);
    }

    // ---- History ----

    @Test
    void theHistoryComesInPagesNewestFirstAndIsKeptFor90Days() {
        synced(PLACE);
        for (int i = 1; i <= 60; i++) {
            history.addOtherCopy(userId, bookFileId, "Ulysses_" + i + ".epub");
        }

        MoonSyncHistoryPage first = moonSync.historyOf(bookId, null);
        MoonSyncHistoryPage second = moonSync.historyOf(bookId, first.next());
        assertThat(first.entries()).hasSize(50).first().extracting(MoonSyncHistoryEntry::moonFileName).isEqualTo("Ulysses_60.epub");
        assertThat(second.entries()).hasSize(11).last().extracting(MoonSyncHistoryEntry::kind).isEqualTo(MoonSyncKind.PROGRESS);
        assertThat(second.next()).isNull();
        assertThat(moonSync.history(null)).isEqualTo(first);

        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE MoonSyncHistoryEntity h SET h.createdAt = :old WHERE h.id = :id")
                .setParameter("old", Instant.now().minus(Duration.ofDays(91))).setParameter("id", second.entries().getLast().id()).executeUpdate());
        history.prune();
        assertThat(historyRepository.count()).isEqualTo(60);
    }
}
