package org.fable.repository;

import jakarta.persistence.EntityManager;
import org.fable.FableApplication;
import org.fable.config.BookmarkProperties;
import org.fable.app.specification.AppBookSpecification;
import org.fable.model.dto.GroupRule;
import org.fable.model.dto.JoinType;
import org.fable.model.entity.AuthorEntity;
import org.fable.model.entity.BookEntity;
import org.fable.model.entity.BookFileEntity;
import org.fable.model.entity.BookMetadataEntity;
import org.fable.model.entity.ComicCharacterEntity;
import org.fable.model.entity.ComicMetadataEntity;
import org.fable.model.entity.FableUserEntity;
import org.fable.model.entity.LibraryEntity;
import org.fable.model.entity.LibraryPathEntity;
import org.fable.model.entity.MagicShelfEntity;
import org.fable.model.entity.StoryArcBookMappingEntity;
import org.fable.model.entity.StoryArcEntity;
import org.fable.model.entity.TaskHistoryEntity;
import org.fable.model.entity.UserBookProgressEntity;
import org.fable.model.enums.BookFileType;
import org.fable.model.enums.FetchedMetadataProposalStatus;
import org.fable.model.enums.ProvisioningMethod;
import org.fable.model.enums.ReadStatus;
import org.fable.model.enums.TaskType;
import org.fable.task.TaskStatus;
import org.fable.service.BookRuleEvaluatorService;
import org.fable.service.opds.MagicShelfBookService;
import org.hibernate.Hibernate;
import org.fable.service.task.TaskCronService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@SpringBootTest(classes = {
                FableApplication.class,
                BookRepositorySummaryMetadataDataJpaTest.TestConfig.class,
})
@Transactional
@TestPropertySource(properties = {
                "spring.flyway.enabled=false",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
                "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
                "spring.datasource.url=jdbc:h2:mem:summary_graph_test;DB_CLOSE_DELAY=-1",
                "spring.datasource.driver-class-name=org.h2.Driver",
                "spring.datasource.username=sa",
                                "spring.datasource.password=",
                "app.path-config=build/tmp/test-config-summary",
                "app.bookdrop-folder=build/tmp/test-bookdrop-summary",
                "spring.main.allow-bean-definition-overriding=true",
                "spring.task.scheduling.enabled=false",
                "app.task.scan-library-cron=*/1 * * * * *",
                "app.task.process-bookdrop-cron=*/1 * * * * *",
                "app.features.oidc-enabled=false"
})
@Import(BookRepositorySummaryMetadataDataJpaTest.TestConfig.class)
class BookRepositorySummaryMetadataDataJpaTest {

        @TestConfiguration
        static class TestConfig {

                @Bean
                @Primary
                RestTemplate testRestTemplate() {
                        return new RestTemplate();
                }

                @Bean
                @Primary
                BookmarkProperties bookmarkProperties() {
                        return new BookmarkProperties();
                }

                @Bean("flyway")
                @Primary
                org.flywaydb.core.Flyway flyway() {
                        return mock(org.flywaydb.core.Flyway.class);
                }

                @Bean
                @Primary
                TaskCronService taskCronService() {
                        return mock(TaskCronService.class);
                }
        }

    @Autowired
        private EntityManager entityManager;

    @Autowired
    private BookRepository bookRepository;

    @Autowired
    private MetadataFetchProposalRepository proposalRepository;

    @Autowired
    private ComicCharacterRepository comicCharacterRepository;

    @Autowired
    private LibraryRepository libraryRepository;

    @Autowired
    private BookRuleEvaluatorService bookRuleEvaluatorService;

    @Autowired
    private UserBookProgressRepository userBookProgressRepository;

    @Autowired
    private StoryArcRepository storyArcRepository;

    @Autowired
    private AuthorRepository authorRepository;

    @Autowired
    private MagicShelfBookService magicShelfBookService;

    @Autowired
    private TaskHistoryRepository taskHistoryRepository;

    @Test
    void findAllWithSummaryMetadataByIds_keepsDescriptionAndComicMetadataLazy() {
        long bookId = persistBookWithDescriptionAndComicMetadata();

        entityManager.flush();
        entityManager.clear();

        BookEntity book = bookRepository.findAllWithSummaryMetadataByIds(Set.of(bookId)).getFirst();

        assertThat(book.getMetadata().getTitle()).isEqualTo("Summary Title");
        assertThat(Hibernate.isPropertyInitialized(book.getMetadata(), "description")).isFalse();
        assertThat(Hibernate.isPropertyInitialized(book.getMetadata(), "comicMetadata")).isFalse();

        assertThat(book.getMetadata().getDescription()).isEqualTo("A very long description that should stay lazy in summary queries.");
        assertThat(Hibernate.isPropertyInitialized(book.getMetadata(), "description")).isTrue();
    }

    @Test
    void updateStatusByBookIdsAndStatus_doesNotDetachLoadedBookMetadataDescription() {
        long bookId = persistBookWithDescriptionAndComicMetadata();

        entityManager.flush();
        entityManager.clear();

        BookEntity book = bookRepository.findAllWithMetadataByIds(Set.of(bookId)).getFirst();
        book.setStaged(false);
        book.setStagingCompletedAt(null);
        bookRepository.saveAll(List.of(book));

        proposalRepository.updateStatusByBookIdsAndStatus(
                Set.of(bookId),
                FetchedMetadataProposalStatus.FETCHED,
                FetchedMetadataProposalStatus.REJECTED,
                Instant.now(),
                1L
        );

        assertThat(entityManager.contains(book)).isTrue();
        assertThat(book.getMetadata().getDescription())
                .isEqualTo("A very long description that should stay lazy in summary queries.");
    }

    @Test
    void comicDeleteOrphaned_doesNotDetachLoadedBookMetadataDescription() {
        long bookId = persistBookWithDescriptionAndComicMetadata();
        entityManager.persist(ComicCharacterEntity.builder().name("Orphan Hero").build());

        entityManager.flush();
        entityManager.clear();

        BookEntity book = bookRepository.findAllWithMetadataByIds(Set.of(bookId)).getFirst();
        book.setMetadataMatchScore(92.5f);

        comicCharacterRepository.deleteOrphaned();

        assertThat(entityManager.contains(book)).isTrue();
        assertThat(book.getMetadata().getDescription())
                .isEqualTo("A very long description that should stay lazy in summary queries.");
    }

    @Test
    void twoStepIdPagination_worksUnderFailOnPaginationOverCollectionFetch() {
        long bookId = persistBookWithDescriptionAndComicMetadata();

        entityManager.flush();
        entityManager.clear();

        Page<Long> idPage = bookRepository.findAllIdsPage(PageRequest.of(0, 10));
        assertThat(idPage.getContent()).contains(bookId);

        List<BookEntity> fetched = bookRepository.findAllWithSummaryMetadataByIds(Set.copyOf(idPage.getContent()));
        assertThat(fetched).extracting(BookEntity::getId).contains(bookId);
    }

    @Test
    void libraryRepositoryFindById_initializesLibraryPathsEagerly() {
        long bookId = persistBookWithDescriptionAndComicMetadata();
        Long libraryId = bookRepository.findById(bookId).orElseThrow().getLibrary().getId();

        entityManager.flush();
        entityManager.clear();

        LibraryEntity library = libraryRepository.findById(libraryId).orElseThrow();
        assertThat(Hibernate.isInitialized(library.getLibraryPaths())).isTrue();
        assertThat(library.getLibraryPaths()).hasSize(1);
    }

    @Test
    void bookRuleEvaluator_doesNotHideBooksReadByOtherUsers() {
        long bookId = persistBookWithDescriptionAndComicMetadata();
        BookEntity book = entityManager.find(BookEntity.class, bookId);

        FableUserEntity userA = FableUserEntity.builder()
                .username("magic_user_a")
                .passwordHash("hash")
                .name("User A")
                .email("a@example.com")
                .provisioningMethod(ProvisioningMethod.LOCAL)
                .build();
        FableUserEntity userB = FableUserEntity.builder()
                .username("magic_user_b")
                .passwordHash("hash")
                .name("User B")
                .email("b@example.com")
                .provisioningMethod(ProvisioningMethod.LOCAL)
                .build();
        entityManager.persist(userA);
        entityManager.persist(userB);

        // Only User B has a progress row for this book
        UserBookProgressEntity progressB = UserBookProgressEntity.builder()
                .user(userB)
                .book(book)
                .readStatus(ReadStatus.READ)
                .build();
        entityManager.persist(progressB);

        entityManager.flush();
        entityManager.clear();

        GroupRule emptyAndGroup = GroupRule.builder()
                .type("group")
                .join(JoinType.AND)
                .rules(List.of())
                .build();
        Specification<BookEntity> specForUserA = bookRuleEvaluatorService.toSpecification(emptyAndGroup, userA.getId());

        List<BookEntity> resultsForA = bookRepository.findAll(specForUserA);
        assertThat(resultsForA).extracting(BookEntity::getId).contains(bookId);
    }

    @Test
    void findAllGridSummaryByIds_fetchesComicMetadataEagerlyWhileKeepingDescriptionLazy() {
        long bookId = persistBookWithDescriptionAndComicMetadata();

        entityManager.flush();
        entityManager.clear();

        BookEntity book = bookRepository.findAllGridSummaryByIds(Set.of(bookId)).getFirst();

        assertThat(Hibernate.isPropertyInitialized(book.getMetadata(), "comicMetadata")).isTrue();
        assertThat(book.getMetadata().getComicMetadata()).isNotNull();
        assertThat(book.getMetadata().getComicMetadata().getIssueNumber()).isEqualTo("12");
        assertThat(Hibernate.isPropertyInitialized(book.getMetadata(), "description")).isFalse();
    }

    @Test
    void findByUserIdAndBookIdIn_keepsUserAndBookLazyWhileBookIdRemainsAccessibleDetached() {
        long bookId = persistBookWithDescriptionAndComicMetadata();
        BookEntity book = entityManager.find(BookEntity.class, bookId);

        FableUserEntity user = FableUserEntity.builder()
                .username("lazy-progress-user")
                .email("lazy-progress@example.com")
                .passwordHash("hash")
                .name("Lazy Progress User")
                .isDefaultPassword(false)
                .provisioningMethod(ProvisioningMethod.LOCAL)
                .build();
        entityManager.persist(user);

        UserBookProgressEntity progress = UserBookProgressEntity.builder()
                .user(user)
                .book(book)
                .readStatus(ReadStatus.READING)
                .epubProgressPercent(42.5f)
                .build();
        entityManager.persist(progress);

        entityManager.flush();
        entityManager.clear();

        List<UserBookProgressEntity> loaded = userBookProgressRepository.findByUserIdAndBookIdIn(user.getId(), Set.of(bookId));
        assertThat(loaded).hasSize(1);
        UserBookProgressEntity row = loaded.getFirst();
        assertThat(Hibernate.isInitialized(row.getUser())).isFalse();
        assertThat(Hibernate.isInitialized(row.getBook())).isFalse();

        entityManager.clear();
        assertThat(row.getBook().getId()).isEqualTo(bookId);
        assertThat(row.getReadStatus()).isEqualTo(ReadStatus.READING);
    }

    @Test
    void storyArcAndAuthorSummaries_excludeSoftDeletedBooks() {
        long activeBookId = persistBookWithDescriptionAndComicMetadata();
        BookEntity activeBook = entityManager.find(BookEntity.class, activeBookId);
        LibraryEntity library = activeBook.getLibrary();
        LibraryPathEntity libraryPath = activeBook.getLibraryPath();

        BookEntity deletedBook = BookEntity.builder()
                .library(library)
                .libraryPath(libraryPath)
                .addedOn(Instant.parse("2026-01-02T00:00:00Z"))
                .deleted(true)
                .build();
        entityManager.persist(deletedBook);

        BookMetadataEntity deletedMeta = BookMetadataEntity.builder()
                .bookId(deletedBook.getId())
                .book(deletedBook)
                .title("Deleted Book")
                .build();
        entityManager.persist(deletedMeta);
        deletedBook.setMetadata(deletedMeta);

        AuthorEntity author = AuthorEntity.builder().name("Soft Delete Test Author").build();
        entityManager.persist(author);
        activeBook.getMetadata().setAuthors(new java.util.ArrayList<>(List.of(author)));
        deletedMeta.setAuthors(new java.util.ArrayList<>(List.of(author)));

        StoryArcEntity arc = StoryArcEntity.builder()
                .name("Soft Delete Test Arc")
                .rowTitles("Chapter 1")
                .coverBookId(deletedBook.getId())
                .build();
        entityManager.persist(arc);
        entityManager.persist(StoryArcBookMappingEntity.builder()
                .storyArcId(arc.getId())
                .storyArcName(arc.getName())
                .bookId(activeBookId)
                .rowIndex(0)
                .colIndex(0)
                .build());
        entityManager.persist(StoryArcBookMappingEntity.builder()
                .storyArcId(arc.getId())
                .storyArcName(arc.getName())
                .bookId(deletedBook.getId())
                .rowIndex(0)
                .colIndex(1)
                .build());

        entityManager.flush();
        entityManager.clear();

        List<Object[]> arcRows = storyArcRepository.findStoryArcSummariesWithUserProgress(999L, Set.of(library.getId()));
        Object[] arcRow = arcRows.stream()
                .filter(r -> "Soft Delete Test Arc".equals(((StoryArcEntity) r[0]).getName()))
                .findFirst()
                .orElseThrow();
        assertThat(((Number) arcRow[1]).longValue()).isEqualTo(1L);
        assertThat(((Number) arcRow[3]).longValue()).isEqualTo(activeBookId);

        List<Object[]> authorRows = authorRepository.findAllWithBookCountByLibraryIds(Set.of(library.getId()));
        Object[] authorRow = authorRows.stream()
                .filter(r -> "Soft Delete Test Author".equals(((AuthorEntity) r[0]).getName()))
                .findFirst()
                .orElseThrow();
        assertThat(((Number) authorRow[1]).longValue()).isEqualTo(1L);
    }

    @Test
    void withPublishedYear_filtersByLocalDateRange() {
        long bookId = persistBookWithDescriptionAndComicMetadata();
        BookEntity book = entityManager.find(BookEntity.class, bookId);
        book.getMetadata().setPublishedDate(LocalDate.of(2024, 6, 15));

        entityManager.flush();
        entityManager.clear();

        List<BookEntity> matched = bookRepository.findAll(AppBookSpecification.withPublishedYear(2024));
        List<BookEntity> unmatched = bookRepository.findAll(AppBookSpecification.withPublishedYear(2023));

        assertThat(matched).extracting(BookEntity::getId).contains(bookId);
        assertThat(unmatched).extracting(BookEntity::getId).doesNotContain(bookId);
    }

    @Test
    void magicShelfBookService_publicShelfAllowsAnonymousUserWithoutCrashing() {
        long bookId = persistBookWithDescriptionAndComicMetadata();

        MagicShelfEntity publicShelf = MagicShelfEntity.builder()
                .userId(1L)
                .name("Public Anonymous Test Shelf")
                .icon("book")
                .isPublic(true)
                .filterJson("{\"type\":\"group\",\"join\":\"and\",\"rules\":[]}")
                .build();
        entityManager.persist(publicShelf);
        entityManager.flush();
        // H2 JSON columns wrap plain VARCHAR bindings as JSON strings; store as a raw JSON object
        // to match MariaDB's JSON (= LONGTEXT) column behavior.
        entityManager.createNativeQuery("UPDATE magic_shelf SET filter_json = '{\"type\":\"group\",\"join\":\"and\",\"rules\":[]}' FORMAT JSON WHERE id = :id")
                .setParameter("id", publicShelf.getId())
                .executeUpdate();
        entityManager.clear();

        List<Long> ids = magicShelfBookService.getBookIdsByMagicShelfId(null, publicShelf.getId(), 100);
        assertThat(ids).contains(bookId);

        Page<Long> idPage = magicShelfBookService.getBookIdsPageByMagicShelfId(null, publicShelf.getId(), 0, 20);
        assertThat(idPage.getContent()).contains(bookId);
    }

    @Test
    void deleteOldCompletedTasks_prunesOnlyOldRowsBeyondKeepLimitAndPreservesActiveTasks() {
        LocalDateTime now = LocalDateTime.of(2026, 6, 1, 12, 0);
        LocalDateTime cutoff = now.minusDays(90);

        TaskHistoryEntity recentCompleted = TaskHistoryEntity.builder()
                .id("recent-completed")
                .type(TaskType.SYNC_LIBRARY_FILES)
                .status(TaskStatus.COMPLETED)
                .userId(1L)
                .createdAt(now.minusDays(10))
                .build();
        TaskHistoryEntity oldKeptWithinLimit = TaskHistoryEntity.builder()
                .id("old-kept-within-limit")
                .type(TaskType.SYNC_LIBRARY_FILES)
                .status(TaskStatus.COMPLETED)
                .userId(1L)
                .createdAt(now.minusDays(100))
                .build();
        TaskHistoryEntity oldPrunedCompleted = TaskHistoryEntity.builder()
                .id("old-pruned-completed")
                .type(TaskType.SYNC_LIBRARY_FILES)
                .status(TaskStatus.COMPLETED)
                .userId(1L)
                .createdAt(now.minusDays(120))
                .build();
        TaskHistoryEntity oldActiveInProgress = TaskHistoryEntity.builder()
                .id("old-active-in-progress")
                .type(TaskType.SYNC_LIBRARY_FILES)
                .status(TaskStatus.IN_PROGRESS)
                .userId(1L)
                .createdAt(now.minusDays(150))
                .build();
        TaskHistoryEntity oldOtherTypeKept = TaskHistoryEntity.builder()
                .id("old-other-type-kept")
                .type(TaskType.CLEANUP_DELETED_BOOKS)
                .status(TaskStatus.FAILED)
                .userId(1L)
                .createdAt(now.minusDays(140))
                .build();

        taskHistoryRepository.saveAll(List.of(
                recentCompleted,
                oldKeptWithinLimit,
                oldPrunedCompleted,
                oldActiveInProgress,
                oldOtherTypeKept
        ));
        entityManager.flush();

        int deleted = taskHistoryRepository.deleteOldCompletedTasks(cutoff, 2);
        entityManager.clear();

        assertThat(deleted).isEqualTo(1);
        assertThat(taskHistoryRepository.findById("old-pruned-completed")).isEmpty();
        assertThat(taskHistoryRepository.findById("recent-completed")).isPresent();
        assertThat(taskHistoryRepository.findById("old-kept-within-limit")).isPresent();
        assertThat(taskHistoryRepository.findById("old-active-in-progress")).isPresent();
        assertThat(taskHistoryRepository.findById("old-other-type-kept")).isPresent();
    }

    private long persistBookWithDescriptionAndComicMetadata() {
        LibraryEntity library = LibraryEntity.builder()
                .name("Summary Graph Library")
                .watch(false)
                .formatPriority(List.of(BookFileType.CBX, BookFileType.EPUB))
                .build();
        entityManager.persist(library);

        LibraryPathEntity libraryPath = LibraryPathEntity.builder()
                .library(library)
                .path("/tmp/summary-graph")
                .build();
        entityManager.persist(libraryPath);

        BookEntity book = BookEntity.builder()
                .library(library)
                .libraryPath(libraryPath)
                .addedOn(Instant.parse("2026-01-01T00:00:00Z"))
                .build();
        entityManager.persist(book);

        BookMetadataEntity metadata = BookMetadataEntity.builder()
                .bookId(book.getId())
                .book(book)
                .title("Summary Title")
                .description("A very long description that should stay lazy in summary queries.")
                .build();
        entityManager.persist(metadata);
        book.setMetadata(metadata);

        ComicMetadataEntity comicMetadata = ComicMetadataEntity.builder()
                .bookId(book.getId())
                .bookMetadata(metadata)
                .issueNumber("12")
                .build();
        entityManager.persist(comicMetadata);
        metadata.setComicMetadata(comicMetadata);

        BookFileEntity primaryFile = BookFileEntity.builder()
                .book(book)
                .fileName("summary-title.cbz")
                .fileSubPath("")
                .isBookFormat(true)
                .bookType(BookFileType.CBX)
                .addedOn(Instant.parse("2026-01-01T00:00:00Z"))
                .build();
        entityManager.persist(primaryFile);
        book.setBookFiles(List.of(primaryFile));

        library.setLibraryPaths(List.of(libraryPath));
        return book.getId();
    }
}