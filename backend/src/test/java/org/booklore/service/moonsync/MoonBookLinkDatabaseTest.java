package org.booklore.service.moonsync;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.controller.MoonSyncController;
import org.booklore.exception.APIException;
import org.booklore.mapper.custom.BookLoreUserTransformer;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonLinkOverview;
import org.booklore.model.dto.moonsync.MoonLinkOverview.UnlinkedMoonBook;
import org.booklore.model.dto.moonsync.MoonLinkState;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.AuthorEntity;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.entity.TagEntity;
import org.booklore.model.entity.UserContentRestrictionEntity;
import org.booklore.model.entity.UserPermissionsEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonNameMatch;
import org.booklore.model.enums.ContentRestrictionMode;
import org.booklore.model.enums.ContentRestrictionType;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.service.moonsync.matching.MoonMatches.Reason;
import org.booklore.service.moonsync.store.FakeMoonStoreFactory;
import org.booklore.service.moonsync.store.InMemoryMoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.booklore.service.task.TaskCronService;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;

/** Linking against the real schema, repositories and access rules, with Moon+'s folder in memory. */
@DatabaseTest
@SpringBootTest(classes = BookloreApplication.class)
@Transactional
@TestPropertySource(properties = {
        "app.path-config=build/tmp/test-config",
        "app.bookdrop-folder=build/tmp/test-bookdrop",
        "spring.main.allow-bean-definition-overriding=true",
        "spring.task.scheduling.enabled=false",
        "app.task.scan-library-cron=*/1 * * * * *",
        "app.task.process-bookdrop-cron=*/1 * * * * *",
        "app.features.oidc-enabled=false",
        "spring.jpa.properties.hibernate.connection.provider_disables_autocommit=false"
})
@Import(MoonBookLinkDatabaseTest.TestConfig.class)
class MoonBookLinkDatabaseTest {

    @TestConfiguration
    static class TestConfig {
        @Bean
        @Primary
        public TaskCronService taskCronService() {
            return mock(TaskCronService.class);
        }

        @Bean
        @Primary
        public MoonStoreFactory moonStoreFactory() {
            return new FakeMoonStoreFactory(null);
        }
    }

    @Autowired
    private MoonBookLinkService linkService;
    @Autowired
    private MoonStoreFactory storeFactory;
    @Autowired
    private MoonBookMatchRepository matchRepository;
    @Autowired
    private MoonSyncController controller;
    @Autowired
    private BookLoreUserTransformer userTransformer;
    @PersistenceContext
    private EntityManager em;

    private final InMemoryMoonStore store = new InMemoryMoonStore(Clock.systemUTC());
    private LibraryEntity library;
    private LibraryEntity otherLibrary;
    private Long userId;
    private MoonSyncSettings settings;

    @BeforeEach
    void setUp() {
        factory().store = store;
        factory().failure = null;
        library = persistLibrary("Books");
        otherLibrary = persistLibrary("Not for everyone");
        userId = persistUser("reader", Set.of(library));
        settings = new MoonSyncSettings();
        settings.getConnection().setEnabled(true);
        settings.getConnection().setLinkedUserId(userId);
        // The folder's listing is remembered per connection, and the tests share the service.
        settings.getConnection().setDriveFolderId("folder-" + System.nanoTime());
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void linksAMoonBookToTheFileOfItsFormat() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "Dune.pdf", "Dune.epub");
        moonHas("Dune_12.epub.po");

        link();

        assertThat(linksOf(dune)).extracting(MoonBookLink::fileName, MoonBookLink::state, MoonBookLink::moonFileName)
                .containsExactly(
                        tuple("Dune.pdf", MoonLinkState.NOT_LINKED, null),
                        tuple("Dune.epub", MoonLinkState.LINKED, "Dune_12.epub"));
    }

    @Test
    void aBookWithTheTitleOfAMoonBookButAnotherFileNameIsNotLinked() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "herbert-1.epub");
        moonHas("Frank Herbert - Dune.epub.po", "Dune.epub.po");

        link();

        assertThat(linksOf(dune)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.NOT_LINKED);
        assertThat(overview().unlinked()).extracting(UnlinkedMoonBook::reason).containsExactly(Reason.NO_CANDIDATE, Reason.NO_CANDIDATE);
    }

    /** Seen on a phone. Its name has the title and the authors, in their order, and not the year. */
    @Test
    void linksWhatMoonDownloadedFromTheCatalogByItsTitleAndAuthors() {
        BookEntity castle = persistBook(library, "The Man in the High Castle", "Philip K. Dick", "The Man in the High Castle - Philip K. Dick (1992).epub");
        BookEntity omens = persistBook(library, "Good Omens", "Terry Pratchett", "omens.pdf");
        omens.getMetadata().getAuthors().add(AuthorEntity.builder().name("Neil Gaiman").build());
        em.persist(omens.getMetadata().getAuthors().getLast());
        em.flush();
        em.clear();
        moonHas("The Man in the High Castle - Philip K. Dick.epub.po", "Good Omens - Terry PratchettNeil Gaiman.pdf.po");

        link();

        assertThat(linksOf(castle)).extracting(MoonBookLink::moonFileName).containsExactly("The Man in the High Castle - Philip K. Dick.epub");
        assertThat(linksOf(omens)).extracting(MoonBookLink::moonFileName).containsExactly("Good Omens - Terry PratchettNeil Gaiman.pdf");
    }

    @Test
    void saysWhyADownloadThatCanBeOfTwoEditionsIsNotLinked() {
        BookEntity first = persistBook(library, "Dune", "Frank Herbert", "Dune (1965).epub");
        persistBook(library, "Dune!", null, "Dune (1992).epub").getMetadata().setAuthors(new ArrayList<>(first.getMetadata().getAuthors()));
        em.flush();
        moonHas("Dune - Frank Herbert.epub.po");

        link();

        assertThat(matchRepository.findAll()).isEmpty();
        assertThat(overview().unlinked()).containsExactly(new UnlinkedMoonBook("Dune - Frank Herbert.epub", Reason.AMBIGUOUS));
    }

    @Test
    void theLinkOfADownloadStaysWhenTheTitleIsChangedAndGivesWayToTheExactName() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "Dune (1965).epub");
        moonHas("Dune - Frank Herbert.epub.po");
        link();
        em.find(BookMetadataEntity.class, dune.getId()).setTitle("Dune 1");
        link();
        assertThat(linksOf(dune)).extracting(MoonBookLink::moonFileName).containsExactly("Dune - Frank Herbert.epub");

        moonHas("Dune (1965).epub.po");
        link();
        assertThat(linksOf(dune)).extracting(MoonBookLink::moonFileName).containsExactly("Dune (1965).epub");
    }

    @Test
    void keepsAMatchAsItWasMade() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "Dune.epub");
        moonHas("Dune.epub.po");
        link();
        MoonBookLink before = linksOf(dune).getFirst();

        em.find(BookMetadataEntity.class, dune.getId()).setTitle("Something else");
        em.find(BookFileEntity.class, before.bookFileId()).setFileName("Renamed.epub");
        link();

        assertThat(linksOf(dune).getFirst()).extracting(MoonBookLink::moonFileName, MoonBookLink::state)
                .containsExactly("Dune.epub", MoonLinkState.LINKED);
        assertThat(matchRepository.findByUserIdOrderByMoonFileName(userId)).hasSize(1);
    }

    @Test
    void aVolumeAddedLaterGetsItsMoonBookFromTheOneThatHadIt() {
        BookEntity first = persistBook(library, "Naruto 1", null, "Naruto.epub");
        moonHas("Naruto_2.epub.po");
        link();
        assertThat(linksOf(first)).extracting(MoonBookLink::moonFileName).containsExactly("Naruto_2.epub");

        BookEntity second = persistBook(library, "Naruto 2", null, "Naruto_2.epub");
        link();
        assertThat(linksOf(first)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.NOT_LINKED);
        assertThat(linksOf(second)).extracting(MoonBookLink::moonFileName).containsExactly("Naruto_2.epub");

        moonHas("Naruto.epub.po");
        link();
        assertThat(linksOf(first)).extracting(MoonBookLink::moonFileName).containsExactly("Naruto.epub");
        assertThat(linksOf(second)).extracting(MoonBookLink::moonFileName).containsExactly("Naruto_2.epub");
    }

    @Test
    void remembersWhetherTheNumberWasIgnoredWhenTheFileIsRenamed() {
        BookEntity exact = persistBook(library, "Dune", null, "Dune_1.epub");
        BookEntity copy = persistBook(library, "Naruto 1", null, "Naruto.epub");
        moonHas("Dune_1.epub.po", "Naruto_2.epub.po");
        link();
        exact.getBookFiles().iterator().next().setFileName("Dune.epub");
        copy.getBookFiles().iterator().next().setFileName("Naruto 1.epub");
        persistBook(library, "Dune, another edition", null, "Dune_1.epub");
        BookEntity second = persistBook(library, "Naruto 2", null, "Naruto_2.epub");
        em.flush();
        em.clear();

        link();

        assertThat(linksOf(exact)).extracting(MoonBookLink::moonFileName).containsExactly("Dune_1.epub");
        assertThat(linksOf(copy)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.NOT_LINKED);
        assertThat(linksOf(second)).extracting(MoonBookLink::moonFileName).containsExactly("Naruto_2.epub");
    }

    @Test
    void neverLinksABookTheUserCannotOpen() {
        persistBook(otherLibrary, "Dune", "Frank Herbert", "Dune.epub");
        restrictTag("secret");
        BookEntity secret = persistBook(library, "Emma", "Jane Austen", "Emma.epub");
        addTag(secret, "secret");
        moonHas("Dune.epub.po", "Emma.epub.po");

        link();

        assertThat(matchRepository.findAll()).isEmpty();
        assertThat(overview().unlinked()).containsExactly(
                new UnlinkedMoonBook("Dune.epub", Reason.NO_ACCESS), new UnlinkedMoonBook("Emma.epub", Reason.NO_ACCESS));
    }

    @Test
    void aLinkIsInactiveWhileItsUserCannotOpenTheBook() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "Dune.epub");
        moonHas("Dune.epub.po");
        link();

        em.find(BookLoreUserEntity.class, userId).getLibraries().clear();
        link();
        assertThat(linksOf(dune)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.NO_ACCESS);
        assertThat(overview().linked()).extracting(MoonBookLink::state).containsExactly(MoonLinkState.NO_ACCESS);
        assertThat(overview().unlinked()).isEmpty();

        em.find(BookLoreUserEntity.class, userId).getLibraries().add(library);
        assertThat(linksOf(dune)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.LINKED);
    }

    @Test
    void aLinkIsInactiveWhileMoonsFileIsGoneAndAnotherFileCanTakeItsPlace() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "Dune.epub");
        moonHas("Dune.epub.po");
        link();
        Long matchId = matchRepository.findAll().getFirst().getId();

        store.remove("Dune.epub.po");
        link();
        assertThat(linksOf(dune)).extracting(MoonBookLink::state, MoonBookLink::moonFileName)
                .containsExactly(tuple(MoonLinkState.MOON_FILE_MISSING, "Dune.epub"));

        moonHas("Dune_12.epub.po");
        link();
        assertThat(linksOf(dune)).extracting(MoonBookLink::state, MoonBookLink::moonFileName)
                .containsExactly(tuple(MoonLinkState.LINKED, "Dune_12.epub"));
        assertThat(matchRepository.findAll()).extracting(MoonBookMatchEntity::getId).containsExactly(matchId);
    }

    @Test
    void theLinkGoesWithItsBookFile() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "Dune.epub");
        moonHas("Dune.epub.po");
        link();
        em.flush();
        em.clear();

        em.createQuery("DELETE FROM BookFileEntity f WHERE f.book.id = :id").setParameter("id", dune.getId()).executeUpdate();

        assertThat(matchRepository.findAll()).isEmpty();
    }

    @Test
    void aBookInTheTrashLosesItsLink() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "Dune.epub");
        moonHas("Dune.epub.po");
        link();

        em.find(BookEntity.class, dune.getId()).setDeleted(true);
        assertThat(overview().linked()).isEmpty();
        link();

        assertThat(matchRepository.findAll()).isEmpty();
        assertThat(overview().unlinked()).extracting(UnlinkedMoonBook::reason).containsExactly(Reason.NO_ACCESS);
    }

    @Test
    void aVolumeInTheTrashIsNotTakenForACopyOfAnother() {
        BookEntity first = persistBook(library, "Naruto 1", null, "Naruto.epub");
        BookEntity second = persistBook(library, "Naruto 2", null, "Naruto_2.epub");
        moonHas("Naruto_2.epub.po");
        link();
        assertThat(linksOf(second)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.LINKED);

        em.find(BookEntity.class, second.getId()).setDeleted(true);
        link();

        assertThat(linksOf(first)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.NOT_LINKED);
        assertThat(matchRepository.findAll()).isEmpty();
    }

    @Test
    void namesThatDifferOnlyInCaseAccentsOrATrailingSpaceAreDifferentFiles() {
        BookEntity one = persistBook(library, "One", null, "One.epub");
        BookEntity two = persistBook(library, "Two", null, "Two.epub");
        BookEntity three = persistBook(library, "Three", null, "Three.epub");
        saveMatch(one, "Café.epub");
        saveMatch(two, "café.epub");
        saveMatch(three, "cafe.epub ");
        em.flush();
        em.clear();

        assertThat(matchRepository.findByUserIdOrderByMoonFileName(userId)).extracting(MoonBookMatchEntity::getMoonFileName)
                .containsExactlyInAnyOrder("Café.epub", "café.epub", "cafe.epub ");
    }

    @Test
    void anotherLinkedUserHasTheirOwnLinks() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "Dune.epub");
        moonHas("Dune.epub.po");
        link();
        Long other = persistUser("other", Set.of(library));

        settings.getConnection().setLinkedUserId(other);
        assertThat(linksOf(dune)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.NOT_LINKED);
        link();

        assertThat(linksOf(dune)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.LINKED);
        assertThat(matchRepository.findAll()).hasSize(2);
    }

    @Test
    void showsLinksOnlyToTheLinkedUserAndAdmins() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "Dune.epub");
        moonHas("Dune.epub.po");
        link();

        assertThat(linkService.linksOf(dune.getId(), user(userId, false), settings)).hasSize(1);
        assertThat(linkService.linksOf(dune.getId(), user(userId + 1, true), settings)).hasSize(1);
        assertThat(linkService.linksOf(dune.getId(), user(userId + 1, false), settings)).isEmpty();
    }

    @Test
    void doesNothingWhileTurnedOff() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "Dune.epub");
        moonHas("Dune.epub.po");
        settings.getConnection().setEnabled(false);
        int opened = factory().opened;

        link();

        assertThat(linksOf(dune)).isEmpty();
        assertThat(overview()).isEqualTo(MoonLinkOverview.EMPTY);
        assertThat(factory().opened).isEqualTo(opened);
        assertThat(matchRepository.findAll()).isEmpty();
    }

    @Test
    void saysWhyTheFolderCannotBeRead() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "Dune.epub");
        moonHas("Dune.epub.po");
        link();
        factory().failure = Problem.UNREACHABLE;

        assertThatThrownBy(this::link).isInstanceOf(MoonStoreException.class);

        assertThat(overview().problem()).isEqualTo(Problem.UNREACHABLE);
        assertThat(overview().linked()).extracting(MoonBookLink::state).containsExactly(MoonLinkState.FOLDER_UNAVAILABLE);
        assertThat(linksOf(dune)).extracting(MoonBookLink::moonFileName).containsExactly("Dune.epub");
    }

    private FakeMoonStoreFactory factory() {
        return (FakeMoonStoreFactory) storeFactory;
    }

    private void moonHas(String... names) {
        for (String name : names) {
            store.write(name, "1784316601912*0@0#0:1%".getBytes(UTF_8));
        }
    }

    private void link() {
        linkService.linkNewBooks(settings);
    }

    @Test
    void onlyAdminsSeeAndChangeTheSettings() {
        signIn(user(userId, false));

        assertThatThrownBy(() -> controller.getSettings()).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.saveSettings(settings, false)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.testConnection(settings.getConnection())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.getLinks()).isInstanceOf(AccessDeniedException.class);

        signIn(user(userId, true));
        assertThat(controller.getSettings().settings().getConnection().isEnabled()).isFalse();
    }

    @Test
    void aBooksLinksAreOnlyForWhoCanOpenTheBook() {
        BookEntity dune = persistBook(library, "Dune", "Frank Herbert", "Dune.epub");
        BookEntity emma = persistBook(otherLibrary, "Emma", "Jane Austen", "Emma.epub");
        signIn(userTransformer.toDTO(em.find(BookLoreUserEntity.class, userId)));

        assertThat(controller.getBookLinks(dune.getId())).isEmpty();
        assertThatThrownBy(() -> controller.getBookLinks(emma.getId())).isInstanceOf(APIException.class);
    }

    private static void signIn(BookLoreUser user) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }

    private MoonLinkOverview overview() {
        return linkService.overview(settings);
    }

    /** As the linked user sees them. */
    private List<MoonBookLink> linksOf(BookEntity book) {
        return linkService.linksOf(book.getId(), user(settings.getConnection().getLinkedUserId(), false), settings);
    }

    private static BookLoreUser user(Long id, boolean admin) {
        BookLoreUser user = new BookLoreUser();
        user.setId(id);
        user.setPermissions(new BookLoreUser.UserPermissions());
        user.getPermissions().setAdmin(admin);
        return user;
    }

    private void saveMatch(BookEntity book, String moonFileName) {
        em.flush();
        matchRepository.save(MoonBookMatchEntity.builder().userId(userId).bookFile(book.getBookFiles().iterator().next())
                .moonFileName(moonFileName).matchedBy(MoonNameMatch.EXACT).matchedAt(Instant.now()).build());
    }

    private void restrictTag(String tag) {
        em.persist(UserContentRestrictionEntity.builder().user(em.find(BookLoreUserEntity.class, userId))
                .restrictionType(ContentRestrictionType.TAG).mode(ContentRestrictionMode.EXCLUDE).value(tag)
                .createdAt(LocalDateTime.now()).build());
    }

    private void addTag(BookEntity book, String name) {
        var tag = TagEntity.builder().name(name).build();
        em.persist(tag);
        book.getMetadata().setTags(new HashSet<>(Set.of(tag)));
    }

    private LibraryEntity persistLibrary(String name) {
        LibraryEntity saved = LibraryEntity.builder().name(name).icon("book").watch(false).build();
        em.persist(saved);
        LibraryPathEntity path = LibraryPathEntity.builder().library(saved).path("/" + name).build();
        em.persist(path);
        saved.setLibraryPaths(new ArrayList<>(List.of(path)));
        return saved;
    }

    private Long persistUser(String name, Set<LibraryEntity> libraries) {
        BookLoreUserEntity user = BookLoreUserEntity.builder().username(name).passwordHash("-").name(name)
                .createdAt(LocalDateTime.now()).libraries(new HashSet<>(libraries)).build();
        UserPermissionsEntity permissions = UserPermissionsEntity.builder().user(user).build();
        user.setPermissions(permissions);
        em.persist(user);
        em.persist(permissions);
        em.flush();
        return user.getId();
    }

    private BookEntity persistBook(LibraryEntity in, String title, String author, String... fileNames) {
        BookEntity book = BookEntity.builder().library(in).libraryPath(in.getLibraryPaths().getFirst())
                .addedOn(Instant.now()).deleted(false).bookFiles(new HashSet<>()).build();
        em.persist(book);
        em.flush();
        BookMetadataEntity metadata = BookMetadataEntity.builder().book(book).bookId(book.getId()).title(title).build();
        if (author != null) {
            metadata.setAuthors(new ArrayList<>(List.of(AuthorEntity.builder().name(author).build())));
        }
        em.persist(metadata);
        book.setMetadata(metadata);
        Instant added = Instant.now().minus(Duration.ofDays(1));
        for (String fileName : fileNames) {
            BookFileEntity file = BookFileEntity.builder().book(book).fileName(fileName).fileSubPath("").isBookFormat(true)
                    .bookType(fileName.endsWith(".pdf") ? BookFileType.PDF : BookFileType.EPUB)
                    .initialHash("hash").currentHash("hash").addedOn(added).build();
            em.persist(file);
            book.getBookFiles().add(file);
        }
        em.flush();
        return book;
    }
}
