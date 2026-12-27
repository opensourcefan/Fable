# Audit Report — Chunk 02: Database Schema, JPA/Hibernate & Query Performance

* **Cycle ID:** `2026-12-26-v4.17.4`
* **Date:** `2026-12-26`
* **App Version / Commit:** `v4.17.4 / 61408234c`
* **Auditor Model:** `Gemini (Audit Subagent)`
* **Scope Inspected:**
  * Config & Build: `fable-api/build.gradle`, `fable-api/src/main/resources/application.yaml`
  * Flyway Migrations: `fable-api/src/main/resources/db/migration/` (`V1`, `V35`, `V37`, `V49`, `V69`, `V78`, `V83`, `V91`, `V100`, `V114`, `V119`, `V129`, `V134`, `V140`, `V142`–`V145`, `V147`, `V153`–`V165`, plus full cross-migration index & FK cascade audit)
  * Entities: `BookEntity`, `BookMetadataEntity`, `BookFileEntity`, `ComicMetadataEntity`, `ComicPanelFlowEntity`, `UserBookProgressEntity`, `UserBookFileProgressEntity`, `FableUserEntity`, `LibraryEntity`, `AuthorEntity`, `StoryArcEntity`, `StoryArcBookMappingEntity`, `MetadataFetchProposalEntity`
  * Repositories: `BookRepository`, `BookOpdsRepository`, `BookMetadataRepository`, `BookFileRepository`, `BookAdditionalFileRepository`, `BookReviewRepository`, `BookShelfMappingRepository`, `UserBookProgressRepository`, `UserBookFileProgressRepository`, `ComicPanelFlowRepository`, `ComicCharacterRepository`, `ComicTeamRepository`, `ComicLocationRepository`, `ComicCreatorRepository`, `MetadataFetchProposalRepository`, `AuthorRepository`, `StoryArcRepository`, `StoryArcBookMappingRepository`, `ReadingSessionRepository`, `KoboSnapshotBookRepository`, `KoboDeletedBookProgressRepository`, `EmailRecipientV2Repository`
  * Mappers & Services: `BookMapper`, `BookMetadataMapper`, `ComicMetadataMapper`, `BookMapperV2`, `AppBookMapper`, `BookQueryService`, `BookUpdateService`, `BookService`, `BookReviewService`, `BookReviewUpdateService`, `BookMetadataService`, `BookMetadataUpdater`, `BookCoverService`, `MetadataFlushService`, `MetadataRefreshService`, `MagicShelfService`, `MagicShelfBookService`, `BookRuleEvaluatorService`, `AuthorService`, `StoryArcService`, `ReadingProgressService`, `AppBookService`, `AppBookSpecification`, `FileMoveService`, `LibraryRescanHelper`, `LibraryProcessingService`, `EmailRecipientV2Service`, `BookUtils`

---

## 1. Executive Summary

* **Overall Health Rating:** `Needs Attention`
* **Findings Breakdown:** `P0: 0 | P1: 6 | P2: 7 | P3: 2`
* **High-Leverage Quick Wins (`⚡ QUICK WIN`):** `10`
* **Top 3 Takeaways:**
  1. **Active Hibernate 7 Detachment & Query-Failure Crashes:** The same `@Modifying(clearAutomatically = true)` detachment class fixed in `v4.17.2` is still live and actively breaking **all comic metadata updates / library rescans** (`Comic*Repository.deleteOrphaned()` mid-`BookMetadataUpdater.setBookMetadata()`) and **review refresh** (`BookReviewService.refreshReviews()`). Simultaneously, `GET /komga/api/v1/books` calls paginated `@EntityGraph` collection-fetch queries that crash under `hibernate.query.fail_on_pagination_over_collection_fetch: true`.
  2. **Severe Per-Page N+1 & Missing-Index Overhead on Hot Paths:** Every paged grid load triggers up to 100 individual `SELECT`s for `comic_metadata` (`findAllGridSummaryByIds` omits `metadata.comicMetadata`), eager `@ManyToOne` cascades on `UserBookProgressEntity`/`UserBookFileProgressEntity`, unindexed `book_embeddings` table lookups (no covering index on `(user_id, book_id, embedding_model)`), and synchronous unclosed `Files.list()` NAS directory scans inside `@Transactional(readOnly = true)` for folder-based audiobooks. `book_file` and `book_metadata` also lack core indexes (`current_hash`, `book_type`, `series_name`, `isbn_13`/`isbn_10`).
  3. **Long-Running Transactions & HikariCP Pool-Deadlock Traps:** Multiple batch services (`MetadataFlushService`, `LibraryRescanHelper`, `LibraryProcessingService`, `BookService.deleteBooks`, `BookMetadataUpdater`, `BookCoverService`) hold MariaDB transactions and InnoDB row locks across multi-minute disk rewrites, NAS scans, and outbound HTTP retries—while `BookMetadataService.bulkUpdateMetadata`, `wipeBookMetadata`, and `LibraryProcessingService.rescanLibrary` nest `PROPAGATION_REQUIRES_NEW` inside an outer `@Transactional`, risking HikariCP pool exhaustion deadlock (`maximum-pool-size: 20`).

---

## 2. Top "Little Changes → Huge Wins" (`⚡ QUICK WIN`)

| ID | Title | Location (`file:line`) | Effort | Risk | Expected Payoff |
| :--- | :--- | :--- | :---: | :---: | :--- |
| `C02-QW1` | Remove `clearAutomatically = true` from `Comic*Repository.deleteOrphaned()` (and decouple orphan cleanup from per-book updates) | `ComicCharacterRepository.java:14` (+3 sibling repos) & `BookMetadataUpdater.java:518-521` | S | Low | Eliminates `LazyInitializationException` across library rescans, stops silent loss of `metadataMatchScore`/`stagingCompletedAt` on comic edits, and removes 4 full-table `DELETE ... NOT IN` scans per comic save |
| `C02-QW2` | Fix `BookReviewService.refreshReviews()` detachment crash & move HTTP scraping outside `@Transactional` | `BookReviewRepository.java:14` & `BookReviewService.java:107-125` | S | Low | Restores broken review refresh workflow and stops holding MariaDB row locks/connections across external Goodreads/Amazon HTTP scrapes |
| `C02-QW3` | Fix `KomgaService.getAllBooks()` / `BookRepository` paginated collection-fetch crash (2-step ID-then-fetch pattern) | `BookRepository.java:574-599` & `KomgaService.java:202-204` | S | Low | Fixes runtime `IllegalSelectQueryException` crash on `GET /komga/api/v1/books` under Hibernate 7 `fail_on_pagination_over_collection_fetch: true` |
| `C02-QW4` | Move `user_id` predicate into `LEFT JOIN ... ON` in `BookRuleEvaluatorService.toSpecification()` | `BookRuleEvaluatorService.java:43-48` | S | Low | Fixes multi-user bug where books read by User B silently vanish from all Magic Shelves for User A |
| `C02-QW5` | Add `"metadata.comicMetadata"` to `BookRepository.findAllGridSummaryByIds` `@EntityGraph` | `BookRepository.java:145` | S | Low | Eliminates up to 100 individual `SELECT ... FROM comic_metadata` N+1 queries on EVERY paged library grid load with zero Cartesian row multiplication (1-to-1 PK join) |
| `C02-QW6` | Add new additive Flyway index migration (`V166`) for `book_file`, `book_embeddings`, `book_metadata`, `book`, and `metadata_fetch_proposals` | `db/migration/V166__*.sql` (new additive file) | S | Low | Converts full-table scans on file hash ingestion, series browser, book-type filtering, staging triage, and per-page AI Search badge queries into index-only / B-tree lookups |
| `C02-QW7` | Close `Files.list()` stream with `try-with-resources` in `BookFileEntity.getFirstAudioFile()` & avoid disk listing during grid mapping | `BookFileEntity.java:125` & `BookMapperV2.java:206` | S | Low | Stops native OS file-descriptor leaks (`Too many open files`) and eliminates synchronous NAS directory listing inside `@Transactional(readOnly = true)` grid queries |
| `C02-QW8` | Remove outer `@Transactional` from `BookMetadataService.bulkUpdateMetadata` and `wipeBookMetadata` (matching `restoreTitlesFromFilename`) | `BookMetadataService.java:261,302` | S | Low | Immediately eliminates 2-connection-per-request HikariCP pool-deadlock trap from `REQUIRES_NEW` nested inside an idle outer transaction |
| `C02-QW9` | Replace entity over-fetching with ID-only queries in `AppBookService.resolveMagicShelfBookIds`, `StoryArcService.retainAccessibleBookIds`, `LibraryProcessingService.rescanLibrary`, and `BookQueryService.compareAndSaveEmbeddings` | `AppBookService.java:447`, `StoryArcService.java:579`, `LibraryProcessingService.java:149`, `BookQueryService.java:525` | S | Low | Eliminates 10,000-book DTO N+1 storms on magic shelf filters, full-library heap loads on rescan, and 10-way Cartesian loads for ID checks/embedding updates |
| `C02-QW10` | Switch `UserBookProgressEntity` & `UserBookFileProgressEntity` `@ManyToOne` associations to `FetchType.LAZY` (or scalar projections) + guard empty `bookIds` in `fetchUserProgress` | `UserBookProgressEntity.java:22-27`, `UserBookFileProgressEntity.java:22-27`, `ReadingProgressService.java:52` | S | Low | Eliminates cascading EAGER N+1 secondary `SELECT`s for `book`, `book_file`, `library`, `library_path`, `users`, `user_permissions`, and `koreader_user` |

---

## 3. Detailed Findings

### `[C02-01]` `Comic*Repository.deleteOrphaned()` (`clearAutomatically = true`) detaches `BookEntity` mid-`BookMetadataUpdater.setBookMetadata()`, breaking Library Rescan and silently losing `metadataMatchScore` & `stagingCompletedAt`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C02-QW1`)
* **Location:**
  * `fable-api/src/main/java/org/fable/repository/ComicCharacterRepository.java#L14-L16`
  * `fable-api/src/main/java/org/fable/repository/ComicTeamRepository.java#L14-L16`
  * `fable-api/src/main/java/org/fable/repository/ComicLocationRepository.java#L14-L16`
  * `fable-api/src/main/java/org/fable/repository/ComicCreatorRepository.java#L14-L16`
  * `fable-api/src/main/java/org/fable/service/metadata/BookMetadataUpdater.java#L141-L152`, `#L198-L202`, `#L516-L521`
  * `fable-api/src/main/java/org/fable/service/metadata/BookMetadataService.java#L253-L257`, `#L354-L358`
  * `fable-api/src/main/java/org/fable/service/library/LibraryRescanHelper.java#L51-L115`
* **Evidence & Failure Mechanism:**
  All four `deleteOrphaned()` methods are annotated `@Modifying(flushAutomatically = true, clearAutomatically = true)`. During `BookMetadataUpdater.setBookMetadata()` (`@Transactional`, line 68), line 141 calls `updateComicMetadataIfNeeded()`, which executes all four `deleteOrphaned()` calls at lines 518–521. Each call invokes `EntityManager.clear()`, immediately detaching `bookEntity`, `metadata`, and **every other entity currently managed in the persistence context**:
  1. **Silent data loss on every comic metadata update:** Immediately after line 141 returns, line 142 mutates locks on the detached `metadata`, line 144 sets `metadataUpdatedAt`, line 145 calls `bookRepository.save(bookEntity)` (merging a copy and discarding the managed return value so `bookEntity` remains detached), and **line 148 sets `bookEntity.setMetadataMatchScore(score)` on the detached instance — never flushed to DB** unless file write-back also happens to trigger line 174.
  2. **Silent loss of `stagingCompletedAt` on bulk updates:** In `BookMetadataService.processSingleBookUpdate()` (lines 354–357), after `bookMetadataUpdater.setBookMetadata(context)` returns, it sets `book.setStagingCompletedAt(Instant.now())` relying on dirty checking without `save()`. Because `book` is now detached, `staging_completed_at` is silently dropped and staged comics stay stuck in the wrong triage tab.
  3. **`LazyInitializationException` in `moveFilesToLibraryPattern`:** Line 200 accesses `metadata.getBook()`, which is `@OneToOne(fetch = FetchType.LAZY)` (`BookMetadataEntity.java:372`) on a detached entity.
  4. **Library Rescan cascade failure:** `LibraryRescanHelper.handleRescanOptions()` (line 51, `@Transactional`) loads all library books once at line 55 (`findAllWithMetadataByLibraryId`), then loops calling `bookMetadataUpdater.setBookMetadata(...)`. As soon as Book #1 has comic metadata, `deleteOrphaned()` clears the session and detaches all remaining books in `bookEntities`. On Book #2, `BookMetadataUpdater.java:89` executes `Hibernate.initialize(metadata.getDescription())` on a detached bytecode-enhanced attribute → `LazyInitializationException` (caught and logged as a failure for every remaining book in the library).
  5. **Extra lock contention:** Every single comic save executes 4 native `DELETE ... WHERE id NOT IN (SELECT DISTINCT ...)` table scans, locking `comic_character`, `comic_team`, `comic_location`, and `comic_creator`.
* **User / Live-App Impact:** Comic library rescans fail after the first comic book; comic metadata match scores and staging triage transitions (`staging_completed_at`) silently fail to persist; concurrent comic metadata updates contend on 4 full-table orphan deletes.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Remove `clearAutomatically = true` from `ComicCharacterRepository`, `ComicTeamRepository`, `ComicLocationRepository`, and `ComicCreatorRepository` (keep `@Modifying(flushAutomatically = true)` — exact same fix applied to `MetadataFetchProposalRepository` in `v4.17.2`, commit `1941cc147`).
  2. Better yet, move `deleteOrphaned()` out of the per-book hot path into a scheduled maintenance task (or run only when associations were actually removed and rewrite `NOT IN` as `NOT EXISTS` to avoid NULL hazards and allow semi-join optimization).
* **Regression & Side-Effect Check:** No callers of `deleteOrphaned()` read deleted orphan entities afterward; removing `clearAutomatically = true` only preserves already-managed `BookEntity` / `BookMetadataEntity` instances in the session. Verify `BookMetadataUpdater` callers (`BookMetadataService`, `LibraryRescanHelper`, `MetadataRefreshService`).
* **Suggested Verification:** Add a `@DataJpaTest` (modeled on `BookRepositorySummaryMetadataDataJpaTest.updateStatusByBookIdsAndStatus_doesNotDetachLoadedBookMetadataDescription`) confirming `entityManager.contains(book)` remains `true`, `book.getMetadata().getDescription()` remains readable, and `metadataMatchScore` / `stagingCompletedAt` persist after updating comic metadata.

---

### `[C02-02]` `BookReviewService.refreshReviews()` crashes with `LazyInitializationException` due to `clearAutomatically = true` AND holds `@Transactional` across external HTTP scraping
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C02-QW2`)
* **Location:**
  * `fable-api/src/main/java/org/fable/repository/BookReviewRepository.java#L14-L16`
  * `fable-api/src/main/java/org/fable/service/book/BookReviewService.java#L107-L125`
  * `fable-api/src/main/java/org/fable/service/metadata/MetadataRefreshService.java#L574-L576`
* **Evidence & Failure Mechanism:**
  Trace of `BookReviewService.refreshReviews(Long bookId)`:
  1. Line 107 enters `@Transactional` (acquires HikariCP connection).
  2. Line 109 loads `bookEntity = bookRepository.findById(bookId)` — `bookFiles`, `shelves`, `metadata.authors`, `categories`, `moods`, `tags`, `description`, and `comicMetadata` are all lazy/uninitialized.
  3. Line 112 initializes only `metadata` and `reviews` (`bookEntity.getMetadata().getReviews().clear()`).
  4. Line 115 calls `bookReviewRepository.deleteByBookMetadataBookId(bookId)`, annotated `@Modifying(flushAutomatically = true, clearAutomatically = true)` (`BookReviewRepository.java:14`) → **clears the Hibernate session and detaches `bookEntity` and `bookEntity.getMetadata()`**.
  5. Line 117 calls `fetchBookReviews(bookEntity)` → `metadataRefreshService.fetchMetadataForBook(providers, bookEntity)` (`MetadataRefreshService.java:574-575`) → `bookMapper.toBook(bookEntity)`. `BookMapper` reads `bookFiles`, `shelves`, `metadata.authors`, `categories`, `moods`, `tags`, `description`, and `comicMetadata` on the **detached** `bookEntity` → **immediate `LazyInitializationException`**.
  6. Even if `clearAutomatically` were removed, line 117 runs outbound HTTP review scraping (Goodreads/Amazon/etc.) **inside `@Transactional`** while holding a DB connection and the InnoDB row locks from line 115's `DELETE`.
* **User / Live-App Impact:** Clicking "Refresh Reviews" fails with a 500 `LazyInitializationException`; if partially patched without splitting the transaction, slow/hung upstream review providers pin MariaDB connections and lock rows for the duration of HTTP timeouts.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Remove `@Transactional` from `refreshReviews` and load the `Book` DTO (via `findByIdWithBookFiles` + `bookMapper.toBook`) in a short read-only transaction before scraping.
  2. Call `metadataRefreshService.fetchMetadataForBook(providers, bookDto)` **outside any database transaction**.
  3. Open a short `TransactionTemplate` write transaction strictly to delete old reviews and insert the freshly fetched ones (and remove `clearAutomatically = true` from `BookReviewRepository.deleteByBookMetadataBookId`, or remove the redundant `reviews.clear()` + `save()` before the bulk delete).
* **Regression & Side-Effect Check:** Verify `BookReviewService.deleteAllByBookId` (line 127) and `BookReviewController` still work identically. Also add `@Transactional` around the DB persistence step in `getByBookId()` (lines 64–70) so it does not rely on `open-in-view=true`.
* **Suggested Verification:** Integration test calling `BookReviewService.refreshReviews(bookId)` against a real Hibernate 7 persistence context (with mocked HTTP provider) verifying old reviews are replaced and no `LazyInitializationException` occurs.

---

### `[C02-03]` `GET /komga/api/v1/books` (`KomgaService.getAllBooks`) and `BookRepository` paginated `@EntityGraph` queries fail at runtime under `fail_on_pagination_over_collection_fetch: true`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C02-QW3`)
* **Location:**
  * `fable-api/src/main/resources/application.yaml#L88-L89`
  * `fable-api/src/main/java/org/fable/repository/BookRepository.java#L153-L155`, `#L574-L576`, `#L593-L599`
  * `fable-api/src/main/java/org/fable/service/komga/KomgaService.java#L201-L205`
  * `fable-api/src/main/java/org/fable/controller/KomgaController.java#L125-L133`
  * `fable-api/src/main/java/org/fable/service/book/BookQueryService.java#L94-L97`, `#L470-L476`
* **Evidence & Failure Mechanism:**
  `application.yaml:89` explicitly enables Hibernate 7's strict guard:
  ```yaml
  hibernate:
    query:
      fail_on_pagination_over_collection_fetch: true
  ```
  Yet four paginated queries in `BookRepository` combine `Pageable` with `@EntityGraph` fetching 4–6 collection associations (`metadata.authors`, `metadata.categories`, `metadata.moods`, `metadata.tags`, `shelves`, `bookFiles`):
  * `findAllWithSummaryMetadataPage(Pageable)` (`BookRepository.java:574-576`)
  * `findAllWithSummaryMetadataByLibraryIdsPage(Collection<Long>, Pageable)` (`BookRepository.java:593-595`)
  * `findAllWithMetadataByLibraryIdsPage(Collection<Long>, Pageable)` (`BookRepository.java:597-599`)
  * `findWithMetadataByIdsWithPagination(Set<Long>, Pageable)` (`BookRepository.java:153-155`)

  Live endpoint `GET /komga/api/v1/books` (`KomgaController.java:125-133`) directly invokes `KomgaService.getAllBooks()`, which calls `findAllWithSummaryMetadataByLibraryIdsPage` or `findAllWithSummaryMetadataPage` (lines 202–204). Hibernate 7.4 rejects any query specifying `firstResult`/`maxResults` alongside collection fetches when `fail_on_pagination_over_collection_fetch=true`, throwing `org.hibernate.query.IllegalSelectQueryException` / `HibernateException`. (By contrast, `BookOpdsRepository` already avoids this via the 2-step `Page<Long>` ID query + `findAllWithMetadataByIds` pattern.)
* **User / Live-App Impact:** Komga-compatible comic reader apps (Panels, Mihon/Tachiyomi, Chunky, Paperback) hitting `/komga/api/v1/books` receive HTTP 500 errors. Any caller of `BookQueryService.getAllBooksPaged` or `getAllBooksByLibraryIdsPaged` hits the same crash.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Replace the single paginated collection-fetch queries with the proven 2-query pattern already used in `BookQueryService.findAllPagedCustom` and `BookOpdsRepository`:
  1. Query `Page<Long>` of matching `b.id` with `Pageable` (no collection joins).
  2. Fetch full entities for that page's IDs via `findAllWithSummaryMetadataByIds` and re-order to match the ID page order.
  3. Remove or deprecate the unused `findWithMetadataByIdsWithPagination` / `findAllWithMetadataByLibraryIdsPage` methods.
* **Regression & Side-Effect Check:** Preserve exact `PageImpl` total elements and ordering in `KomgaService.getAllBooks` and `BookQueryService`. Also note `KomgaService.getAllBooks` currently does not filter `staged` books (hand off to Chunk 05).
* **Suggested Verification:** Add a `@DataJpaTest` with `hibernate.query.fail_on_pagination_over_collection_fetch=true` invoking `KomgaService.getAllBooks` (both with and without `libraryId`) and asserting HTTP 200 / valid paginated DTOs.

---

### `[C02-04]` Multi-user Magic Shelf bug: `BookRuleEvaluatorService.toSpecification()` filters `LEFT JOIN userBookProgress` in `WHERE`, silently hiding books read by other users
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C02-QW4`)
* **Location:** `fable-api/src/main/java/org/fable/service/BookRuleEvaluatorService.java#L43-L48`
* **Evidence & Failure Mechanism:**
  ```java
  Join<BookEntity, UserBookProgressEntity> progressJoin = root.join("userBookProgress", JoinType.LEFT);

  Predicate userPredicate = cb.or(
          cb.isNull(progressJoin.get("user").get("id")),
          cb.equal(progressJoin.get("user").get("id"), userId)
  );
  ```
  Consider a shared library with User A and User B:
  1. Book #42 has a `user_book_progress` row for User B (`user_id = B`), and **no** row for User A.
  2. When User A evaluates **any** Magic Shelf (even a shelf with no progress rules, e.g., `author == "Brandon Sanderson"`), `LEFT JOIN user_book_progress ubp ON ubp.book_id = b.id` matches User B's row (`ubp.user_id = B`, which is **non-null**).
  3. The `WHERE` clause then evaluates `(ubp.user_id IS NULL OR ubp.user_id = A)` → `(FALSE OR FALSE)` → **`FALSE`**.
  4. **Book #42 is silently dropped from User A's Magic Shelf results** simply because User B has a progress record for it!
  (Note: `BookQueryService.java:118-119` does this correctly using `progressJoin.on(cb.equal(progressJoin.get("user").get("id"), userId))`.)
* **User / Live-App Impact:** On any multi-user Fable instance, whenever one user reads, rates, or starts a book in a shared library, that book disappears from every other user's Magic Shelves (and OPDS Magic Shelf feeds) until they also create a `user_book_progress` row for it.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Move the `userId` filter from `WHERE` into the `LEFT JOIN ... ON` clause:
  ```java
  Join<BookEntity, UserBookProgressEntity> progressJoin = root.join("userBookProgress", JoinType.LEFT);
  progressJoin.on(cb.equal(progressJoin.get("user").get("id"), userId));
  ```
  and remove `userPredicate` from `cb.and(notDeleted, rulePredicate)`. (Also guard `userId == null` cleanly if anonymous public OPDS access is invoked.)
* **Regression & Side-Effect Check:** Verify `IS_EMPTY` / `IS_NOT_EMPTY` / `READ_STATUS` rules inside `BookRuleEvaluatorService` when `user_book_progress` has rows for User B only, User A only, both, and neither.
* **Suggested Verification:** Add a `@DataJpaTest` with two users sharing a book where only User B has a `UserBookProgressEntity` row; verify User A's Magic Shelf (e.g., filtering by library/author or `readStatus != READ`) still returns the book.

---

### `[C02-05]` Monolithic `@Transactional` scopes hold MariaDB connections & InnoDB row locks across multi-minute disk I/O, NAS scans, and HTTP calls — plus nested `REQUIRES_NEW` HikariCP pool-deadlock traps
* **Severity:** `P1`
* **Quick Win:** `No` *(Note: removing outer `@Transactional` on `BookMetadataService.bulkUpdateMetadata` and `wipeBookMetadata` IS a standalone `⚡ QUICK WIN` — `C02-QW8`)*
* **Location:**
  * `fable-api/src/main/java/org/fable/service/metadata/MetadataFlushService.java#L48-L174`
  * `fable-api/src/main/java/org/fable/service/library/LibraryRescanHelper.java#L51-L125`
  * `fable-api/src/main/java/org/fable/service/library/LibraryProcessingService.java#L62-L169`
  * `fable-api/src/main/java/org/fable/service/book/BookService.java#L615-L711`
  * `fable-api/src/main/java/org/fable/service/metadata/BookMetadataService.java#L261-L315`
  * `fable-api/src/main/java/org/fable/service/metadata/BookMetadataUpdater.java#L68-L215`, `#L699-L725`
  * `fable-api/src/main/java/org/fable/service/metadata/BookCoverService.java#L92-L165`
* **Evidence & Failure Mechanism:**
  1. **HikariCP `REQUIRES_NEW` pool-exhaustion deadlock (`BookMetadataService` & `LibraryProcessingService`):**
     * `BookMetadataService.bulkUpdateMetadata` (line 261) and `wipeBookMetadata(Set<Long>)` (line 302) are annotated `@Transactional` (acquiring HikariCP Connection #1 and holding it idle for the entire loop), yet every loop iteration calls `processSingleBookUpdate` / `processSingleBookWipe` which opens a `TransactionTemplate` with `PROPAGATION_REQUIRES_NEW` (lines 331, 364), requiring a **second** connection while Connection #1 stays suspended. (Contrast `restoreTitlesFromFilename` at line 318 right below them, which intentionally has no outer `@Transactional`.)
     * Similarly, `LibraryProcessingService.rescanLibrary` (line 140, `@Transactional`) invokes `bookDeletionService.deleteRemovedAdditionalFiles` and `processDeletedLibraryFiles` (lines 162, 167), both annotated `@Transactional(propagation = Propagation.REQUIRES_NEW)` (`BookDeletionService.java:61,84`). With `hikari.maximum-pool-size: 20` and virtual threads enabled (`spring.threads.virtual.enabled: true`), concurrent requests can pin all 20 connections in outer transactions waiting for inner `REQUIRES_NEW` connections → `Connection is not available, request timed out after 10000ms` deadlock.
  2. **Multi-minute/hour single transactions over full-library disk rewrites:**
     * `MetadataFlushService.flushMetadataToFiles` (`@Transactional`, line 48) loops over **every book in a library or all libraries**, rewrites EPUB/PDF/CBZ/Audiobook archives on disk/NAS, converts CBR/CB7→CBZ, recomputes file hashes, writes sidecars, and calls `bookRepository.saveAndFlush(book)` — all in **one transaction**. This accumulates InnoDB row locks across every touched `book`/`book_file` row for tens of minutes (exceeding `hikari.max-lifetime: 580000` ms / 9.6 min), blocks concurrent UI edits/progress saves with `Lock wait timeout exceeded`, and if a DB error marks the transaction rollback-only on book N, **rolls back all N−1 DB `current_hash` updates while the N−1 rewritten files remain mutated on disk** (causing massive duplicate/re-import churn on the next scan).
     * `LibraryRescanHelper.handleRescanOptions` (`@Transactional`, line 51) similarly wraps full-library archive metadata extraction and updates in one transaction.
     * `LibraryProcessingService` (`processLibrary`, `processLibraryPaths`, `scanLibraryDirectoriesForNewFiles`, `scanLibraryForNewFiles`, `rescanLibrary`, lines 62–169) wraps entire recursive NAS filesystem walks and file hashing inside `@Transactional`.
     * `BookService.deleteBooks` (`@Transactional`, line 616) holds a DB transaction across recursive directory deletion (`deleteDirectoryRecursively`), NAS file deletion, empty-dir cleanup, and file watcher unregister/register.
  3. **DB transactions held across outbound HTTP downloads + retries:**
     * `BookMetadataUpdater.setBookMetadata` (`@Transactional`, line 68) calls `updateThumbnailIfNeeded` (lines 699–725), which performs up to **3 outbound HTTP cover download attempts with retry backoff**, followed by full archive metadata write-back and `fileMoveService.moveSingleFile(book)` — all while holding row locks on `book` and `book_metadata`.
     * `BookCoverService.updateCoverFromUrl` (line 110) and `updateAudiobookCoverFromUrl` (line 150) are `@Transactional` and download the remote image URL **twice** (`createThumbnailFromUrl` + `writer.replaceCoverImageFromUrl`) and rewrite the archive inside the DB transaction.
* **User / Live-App Impact:** HikariCP pool exhaustion (`500` errors across all users) under concurrent bulk edits/rescans; MariaDB lock-wait timeouts and deadlocks during library flush/rescan; DB-vs-disk hash corruption if a monolithic flush rolls back after writing files.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  * **Immediate Quick Win (`C02-QW8`):** Remove `@Transactional` from `BookMetadataService.bulkUpdateMetadata` and `wipeBookMetadata(Set<Long>)` so only the per-book `TransactionTemplate` runs a transaction (matching `restoreTitlesFromFilename`).
  * **Medium Refactor:** Move filesystem walks, archive extraction/rewrites, and HTTP cover downloads **outside** `@Transactional`. In `MetadataFlushService`, `LibraryRescanHelper`, and `LibraryProcessingService`, fetch book IDs in a short read-only transaction, perform disk I/O without a DB connection, and commit DB updates per book (or per small batch of 25–50) via `TransactionTemplate`. In `BookService.deleteBooks`, perform disk deletion after/around a narrow DB transaction or record failure status without holding locks during NAS I/O.
* **Regression & Side-Effect Check:** Ensure any lazy associations needed during disk writes (e.g., `libraryPath`, `bookFiles`, `metadata`) are materialized into a value record/DTO before closing the read transaction so removing outer `@Transactional` never introduces `LazyInitializationException`.
* **Suggested Verification:** Unit/integration tests verifying `TransactionSynchronizationManager.isActualTransactionActive()` is `false` during HTTP cover fetches and file writes, and concurrent HikariCP stress test with pool size 4 executing 6 simultaneous `bulkUpdateMetadata` calls without timing out.

---

### `[C02-06]` `BookFileEntity.getFirstAudioFile()` leaks unclosed `Files.list()` OS directory streams and performs synchronous NAS I/O inside `@Transactional(readOnly = true)` during every paged grid & DTO map
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C02-QW7`)
* **Location:**
  * `fable-api/src/main/java/org/fable/model/entity/BookFileEntity.java#L118-L137`
  * `fable-api/src/main/java/org/fable/mapper/v2/BookMapperV2.java#L202-L214`
  * `fable-api/src/main/java/org/fable/mapper/BookMapper.java#L151-L163`
  * `fable-api/src/main/java/org/fable/service/book/BookQueryService.java#L103-L167`, `#L564-L565`
* **Evidence & Failure Mechanism:**
  In `BookFileEntity.java:125-135`:
  ```java
  try {
      return Files.list(folderPath)
              .filter(java.nio.file.Files::isRegularFile)
              ...
              .findFirst()
              .orElse(folderPath);
  } catch (IOException e) {
      return folderPath;
  }
  ```
  1. **File descriptor leak:** `Files.list(folderPath)` returns a `Stream<Path>` backed by an OS `DirectoryStream`. Because it is **not** wrapped in `try (Stream<Path> stream = Files.list(folderPath))`, the underlying OS directory handle leaks until garbage collection.
  2. **Synchronous NAS I/O inside `@Transactional(readOnly = true)` on every grid page:** `BookQueryService.findAllPaged()` (`@Transactional(readOnly = true)`, line 103) maps every book via `mapBookToGridSummary()` → `bookMapperV2.toBookFile(primaryFile)` → `extractExtension(entity)` (`BookMapperV2.java:206`), which invokes `entity.getFirstAudioFile()` for **every folder-based audiobook on every page render** (same in `BookMapper.extractExtension`, line 155). That performs N synchronous `readdir()` syscalls against the NAS mount while holding a MariaDB HikariCP connection open!
* **User / Live-App Impact:** Audiobook libraries using folder-based books suffer severe grid pagination latency (especially on SMB/NFS mounts), hold DB connections during NAS stalls, and risk `FileSystemException: Too many open files` under repeated browsing.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Immediately wrap `Files.list(folderPath)` in `try (var stream = Files.list(folderPath))` in `BookFileEntity.getFirstAudioFile()`.
  2. In `BookMapper.extractExtension` / `BookMapperV2.extractExtension`, avoid hitting disk for folder-based audiobooks — derive the display extension from the already-persisted `entity.getCodec()` (e.g., `mp3`/`aac`/`opus`) or return a stored format/extension field instead of scanning the filesystem during DTO mapping.
* **Regression & Side-Effect Check:** Check UI consumers of `primaryFileExtension` for folder-based audiobooks (badge display / download format label) to confirm codec-derived extension (e.g., `m4b`/`mp3`) matches expectations; keep `getFirstAudioFile()` (with `try-with-resources`) for actual audio metadata extraction where disk access is intended.
* **Suggested Verification:** Unit test verifying `BookMapperV2.toBookFile()` on a folder-based `BookFileEntity` pointing to a non-existent/mocked path does not touch the filesystem, plus verifying `getFirstAudioFile()` closes its directory stream.

---

### `[C02-07]` 100-query N+1 storm on every paged library grid load (`findAllGridSummaryByIds` omits `metadata.comicMetadata`)
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C02-QW5`)
* **Location:**
  * `fable-api/src/main/java/org/fable/repository/BookRepository.java#L145-L147`
  * `fable-api/src/main/java/org/fable/service/book/BookQueryService.java#L173`, `#L605-L607`
  * `fable-api/src/main/java/org/fable/model/entity/BookMetadataEntity.java#L378-L380`
* **Evidence & Failure Mechanism:**
  `BookRepository.findAllGridSummaryByIds` declares:
  ```java
  @EntityGraph(attributePaths = {"metadata", "metadata.authors", "metadata.categories", "libraryPath", "library", "bookFiles"})
  ```
  Notice `"metadata.comicMetadata"` is **omitted**. However, `BookQueryService.mapBookToGridSummary()` unconditionally executes lines 605–607 for **every single book on the page**:
  ```java
  if (m.getComicMetadata() != null) {
      builder.comicIssueNumber(m.getComicMetadata().getIssueNumber());
  }
  ```
  Because `BookMetadataEntity.comicMetadata` is `@OneToOne(fetch = FetchType.LAZY)` (bytecode-enhanced) and `ComicMetadataEntity` has no entity-level `@BatchSize`, Hibernate executes **1 individual `SELECT ... FROM comic_metadata WHERE book_id = ?` query per book** — even for non-comic libraries (where every query returns 0 rows!). On a 100-item page, that is **100 extra SQL round-trips on every single grid page load**.
* **User / Live-App Impact:** Noticeable extra DB latency and MariaDB QPS overhead on the single hottest endpoint in Fable (`GET /api/v1/books/paged`), scaling linearly with page size.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add `"metadata.comicMetadata"` to `findAllGridSummaryByIds`'s `@EntityGraph`. Because `book_metadata → comic_metadata` is a 1-to-1 primary-key `LEFT JOIN` (`book_id = book_id`), it adds **zero** Cartesian row multiplication while eliminating up to 100 queries per page.
* **Regression & Side-Effect Check:** Verify `BookRepositorySummaryMetadataDataJpaTest` still passes (`findAllWithSummaryMetadataByIds` keeps `comicMetadata` lazy; only `findAllGridSummaryByIds` needs it because `mapBookToGridSummary` explicitly reads `comicIssueNumber`).
* **Suggested Verification:** Enable Hibernate `Statistics` in a `@DataJpaTest` calling `BookQueryService.findAllPaged` with 20 books (mix of comics and non-comics) and assert total SQL statement count stays constant (≤ 3 queries, independent of page size).

---

### `[C02-08]` Missing composite & lookup indexes on `book_file`, `book_embeddings`, `book_metadata`, `book`, and `metadata_fetch_proposals`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C02-QW6`)
* **Location:**
  * `fable-api/src/main/resources/db/migration/V1__Create_Tables.sql`, `V37`, `V49`, `V83`, `V91`, `V145`, `V162`, `V165`
  * Hot queries in `BookRepository.java` (`#L28-L32`, `#L34`, `#L80-L110`, `#L320-L335`, `#L385-L560`, `#L615`, `#L628-L645`), `MetadataFetchProposalRepository.java#L27-L34`, `AppBookSpecification.java`
* **Evidence & Failure Mechanism:**
  Cross-referencing all 165 Flyway migrations against hot repository queries reveals major indexing gaps:
  1. **`book_file` has NO index on `current_hash` or `book_type` or `(file_sub_path, file_name)`:** V91 only kept `idx_book_additional_file_book_id (book_id)` and added `idx_book_file_current_hash_alt_format` on the *virtual column* `alt_format_current_hash`. Yet `BookRepository.findByCurrentHash` and `findByCurrentHashIncludingRecentlyDeleted` filter on `bf.current_hash = :currentHash AND bf.is_book = true` → **full table scan of `book_file` on every ingested/scanned file**. Likewise, `findAllBookIdsByLibraryPathIdInAndBookType`, `countByBookType`, `AppBookSpecification.withFileType`, and `hasAudiobookFile` filter on `bf.book_type` with **no index**.
  2. **`book_embeddings` lacks a covering index for per-page AI Search badge checks:** `V145` defines `INDEX idx_book_embeddings_book_user (book_id, user_id)` (wrong leading column for `WHERE user_id = ? AND book_id IN (...)` and missing `embedding_model`). Every single paged grid load calls `BookRepository.findBookIdsWithAiSearchEmbeddings` (`BookRepository.java:615`), forcing MariaDB to read large chunk rows (each containing `TEXT chunk_text`, `TEXT embedding_vector`, and `BLOB embedding_blob`) to retrieve `embedding_model`. A covering index `(user_id, book_id, embedding_model)` satisfies this query, `getEmbeddingStats`, and `countTotalChunksByUserId` **100% from the index (`Using index`)**.
  3. **`book_metadata` has ZERO secondary indexes on catalog filter columns** (only PK `book_id` plus V163's `isbn_verified`/`isbn_written_to_file`): `series_name` (used by Series Browser, Komga series endpoints, OPDS series feeds, `AppBookSpecification.inSeries`), `isbn_13`, `isbn_10`, `publisher`, and `language` all require full scans of `book_metadata`.
  4. **`book` staging & cover hash lookups:** `V165` added `staging_completed_at` with no composite index `(staged, library_id, staging_completed_at)` for staging triage queries; `V83` added `book_cover_hash` with no index for `BookRepository.findByBookCoverHash(String)`.
  5. **`metadata_fetch_proposals` (`V37`):** Has 3 single-column indexes `(task_id)`, `(book_id)`, `(status)` but no composite `(book_id, status)` for `updateStatusByBookIdsAndStatus`.
* **User / Live-App Impact:** Full table scans during file ingestion, library scans, series browsing, ISBN/type filtering, and unnecessary disk I/O reading large `book_embeddings` rows on every grid page.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Create a **new additive Flyway migration** (e.g., `V166__Add_hot_query_indexes.sql` — never editing existing applied migrations) with `CREATE INDEX IF NOT EXISTS`:
  * `idx_book_file_current_hash ON book_file (current_hash)`
  * `idx_book_file_type_isbook_book ON book_file (book_type, is_book, book_id)`
  * `idx_book_embeddings_user_book_model ON book_embeddings (user_id, book_id, embedding_model)`
  * `idx_book_metadata_series ON book_metadata (series_name, series_number)`
  * `idx_book_metadata_isbn13 ON book_metadata (isbn_13)` and `idx_book_metadata_isbn10 ON book_metadata (isbn_10)`
  * `idx_book_staged_library_completed ON book (staged, library_id, staging_completed_at)`
  * `idx_book_cover_hash ON book (book_cover_hash)`
  * `idx_metadata_proposal_book_status ON metadata_fetch_proposals (book_id, status)`
* **Regression & Side-Effect Check:** Purely additive `CREATE INDEX IF NOT EXISTS` statements; MariaDB 11.4 InnoDB builds secondary indexes online (`ALGORITHM=INPLACE, LOCK=NONE` by default) with minimal impact. Keep index count disciplined to avoid unnecessary write amplification (omit low-cardinality single-column indexes).
* **Suggested Verification:** Run `EXPLAIN` in MariaDB 11.4 before and after V166 on `findByCurrentHash`, `findBookIdsWithAiSearchEmbeddings` (confirm `Using index`), `findBooksBySeriesNameGroupedByLibraryId`, and `findAllBookIdsByLibraryPathIdInAndBookType`.

---

### `[C02-09]` Eager `@ManyToOne` / `@OneToOne` association cascade on `UserBookProgressEntity`, `UserBookFileProgressEntity`, `BookFileEntity`, and `FableUserEntity` causes hidden secondary `SELECT`s
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C02-QW10`)
* **Location:**
  * `fable-api/src/main/java/org/fable/model/entity/UserBookProgressEntity.java#L22-L27`
  * `fable-api/src/main/java/org/fable/model/entity/UserBookFileProgressEntity.java#L22-L27`
  * `fable-api/src/main/java/org/fable/model/entity/BookFileEntity.java#L30-L32`
  * `fable-api/src/main/java/org/fable/model/entity/FableUserEntity.java#L58`, `#L77`
  * `fable-api/src/main/java/org/fable/repository/UserBookProgressRepository.java#L24`
  * `fable-api/src/main/java/org/fable/repository/UserBookFileProgressRepository.java#L54-L61`
  * `fable-api/src/main/java/org/fable/service/progress/ReadingProgressService.java#L52-L76`
* **Evidence & Failure Mechanism:**
  JPA defaults `@ManyToOne` and `@OneToOne` to `FetchType.EAGER`. The following associations omit `fetch = FetchType.LAZY`:
  * `UserBookProgressEntity.user` & `UserBookProgressEntity.book`
  * `UserBookFileProgressEntity.user` & `UserBookFileProgressEntity.bookFile`
  * `BookFileEntity.book`
  * `BookEntity.library` & `BookEntity.libraryPath`
  * `FableUserEntity.permissions` & `FableUserEntity.koreaderUser`

  When `BookService.getBooksPaged()` (lines 818–820) finishes `bookQueryService.findAllPaged()` and calls `readingProgressService.fetchUserProgress(userId, bookIds)` and `fetchUserFileProgress(userId, bookIds)`:
  * `UserBookProgressRepository.findByUserIdAndBookIdIn` and `UserBookFileProgressRepository.findByUserIdAndBookFileBookIdIn` execute JPQL without `JOIN FETCH`.
  * Because Hibernate must eagerly satisfy `user` (→ `permissions`, `koreaderUser`), `book` (→ `library`, `libraryPath`), and `bookFile` (→ `book` → `library`, `libraryPath`), every entity not already in the 1st-level cache triggers **secondary `SELECT` queries** (worst outside OSIV / in fresh transactions, where N progress rows trigger N secondary `book`/`book_file` loads!).
  * Additionally, `ReadingProgressService.fetchUserProgress` (line 52) lacks the `if (bookIds.isEmpty()) return Collections.emptyMap();` guard present in `fetchUserFileProgress` (line 58), issuing a pointless DB query on empty pages.
* **User / Live-App Impact:** Unnecessary secondary `SELECT`s for full `BookEntity`, `LibraryEntity`, `FableUserEntity`, `UserPermissionsEntity`, and `KoreaderUserEntity` rows on every paged grid load, book list load, and Kobo/OPDS progress enrichment—when `ReadingProgressService` only needs `book_id`, `book_file.book_type`, and scalar progress columns.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add `if (bookIds == null || bookIds.isEmpty()) return Collections.emptyMap();` to `ReadingProgressService.fetchUserProgress`.
  2. Change `UserBookProgressEntity.user`, `UserBookProgressEntity.book`, `UserBookFileProgressEntity.user`, and `UserBookFileProgressEntity.bookFile` to `FetchType.LAZY` (optionally adding read-only `@Column(name = "book_id", insertable = false, updatable = false) private Long bookId;` like `ComicPanelFlowEntity` already does), and add `JOIN FETCH ubfp.bookFile` only on `findByUserIdAndBookFileBookIdIn` (or return lightweight Spring Data projections for grid enrichment).
* **Regression & Side-Effect Check:** Audit callers of `UserBookProgressEntity.getBook()` / `getUser()` and `UserBookFileProgressEntity.getBookFile()` outside transactions (e.g., `KoboReadingStateService`, `AppBookMapper.mapAudiobookProgress`) to ensure they either run in `@Transactional(readOnly = true)` or fetch `bookFile` explicitly.
* **Suggested Verification:** Hibernate `Statistics` assertion in a `@DataJpaTest` confirming `fetchUserProgress` + `fetchUserFileProgress` for 50 books executes exactly 2 SQL queries total (zero secondary `book`/`users`/`library` SELECTs).

---

### `[C02-10]` Severe over-fetching & N+1 storms in Magic Shelf, Story Arc, Library Rescan, and Embedding updates
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C02-QW9`)
* **Location:**
  * `fable-api/src/main/java/org/fable/app/service/AppBookService.java#L297-L318`, `#L447-L454`
  * `fable-api/src/main/java/org/fable/service/opds/MagicShelfBookService.java#L47-L88`, `#L128-L144`
  * `fable-api/src/main/java/org/fable/service/StoryArcService.java#L457-L462`, `#L579-L586`
  * `fable-api/src/main/java/org/fable/service/library/LibraryProcessingService.java#L149`
  * `fable-api/src/main/java/org/fable/service/book/BookQueryService.java#L523-L534`
* **Evidence & Failure Mechanism:**
  Five surgical over-fetching hotspots found across core services:
  1. **`AppBookService.resolveMagicShelfBookIds` (lines 447–454) & `getBooksByMagicShelf` (lines 297–318):**
     * `resolveMagicShelfBookIds` calls `magicShelfBookService.getBooksByMagicShelfId(userId, magicShelfId, 0, 10000)` just to extract `Book::getId`. Because `BookRepository.findAll(Specification, Pageable)` only fetches `{"metadata", "libraryPath", "library"}`, calling `bookMapper.toBook` on up to 10,000 books fires **up to 30,000+ N+1 queries** (1 each for lazy `description`, `comicMetadata`, and unbatched `shelves` per book!).
     * `getBooksByMagicShelf` maps the entire page to full `Book` DTOs, discards them, and then calls `bookRepository.findAllById(bookIds)` to re-fetch the entities a second time (also losing page sort order via `Collectors.toSet()`).
  2. **`MagicShelfBookService.createLibraryFilterSpecification` (lines 128–144):** Executes `userRepository.findById(userId)` + `fableUserTransformer.toDTO(entity)` **inside `Specification.toPredicate()`**, causing the DB query to run **twice per page** (content query + count query) during Criteria building—AND if `userId == null` (explicitly permitted for public OPDS shelves at line 100!), `userRepository.findById(null)` throws `InvalidDataAccessApiUsageException`.
  3. **`StoryArcService.retainAccessibleBookIds` (lines 579–586):** Calls `bookService.getBooksByIds(new HashSet<>(bookIds), false)` — running the 10-way Cartesian `findAllWithMetadataByIds`, progress queries, and AI panel/search queries — just to check which IDs belong to accessible libraries (`saveLayout` calls it twice at lines 457 & 462!), even though `BookRepository.findBookIdsByIdInAndLibraryIdIn(bookIds, accessibleLibraryIds)` already exists (`BookRepository.java:70`).
  4. **`LibraryProcessingService.rescanLibrary` (line 149):** `int existingBookCount = libraryEntity.getBookEntities().size();` initializes the entire `@OneToMany` collection, loading **every `BookEntity` in the library into heap** just to check `> 0`, when `bookRepository.countByLibraryId(libraryEntity.getId())` already exists (`BookRepository.java:337`).
  5. **`BookQueryService.compareAndSaveEmbeddings` (line 525):** Calls `bookRepository.findAllWithMetadataByIds(...)` (10-collection Cartesian product!) solely to read and update `BookMetadataEntity.embeddingVector` and `embeddingUpdatedAt`, when `BookMetadataRepository.getMetadataForBookIds(...)` already exists.
* **User / Live-App Impact:** Multi-second hangs or 10-second `hibernate.query.timeout` failures when opening Magic Shelf filters, saving large Story Arc layouts, rescanning large libraries, or updating recommendation embeddings; crash on anonymous public OPDS Magic Shelf requests.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `MagicShelfBookService`: resolve user library IDs *before* building the `Specification` (handle `userId == null` cleanly), and implement `getBookIdsByMagicShelfId` with a Criteria `SELECT DISTINCT b.id` query instead of `bookRepository.findAll(spec, pageable)`. Have `AppBookService.resolveMagicShelfBookIds` call `getBookIdsByMagicShelfId`.
  2. In `StoryArcService.retainAccessibleBookIds`: call `bookRepository.findBookIdsByIdInAndLibraryIdIn(bookIds, accessibleLibraryIds)`.
  3. In `LibraryProcessingService.rescanLibrary`: replace `libraryEntity.getBookEntities().size()` with `bookRepository.countByLibraryId(libraryEntity.getId())`.
  4. In `BookQueryService.compareAndSaveEmbeddings`: load `BookMetadataEntity` directly in batches (via `bookMetadataRepository.getMetadataForBookIds`) instead of `findAllWithMetadataByIds`.
* **Regression & Side-Effect Check:** In `StoryArcService`, verify whether `contentRestrictionService` also needs to be respected (currently `bookService.getBooksByIds` only filters by `userLibraryIds`, so `findBookIdsByIdInAndLibraryIdIn` is behavior-identical). In `BookQueryService.compareAndSaveEmbeddings`, note `BookMetadataEntity.@PreUpdate` (`C02-12`) runs when saving `BookMetadataEntity` — consider a targeted `@Modifying` JPQL `UPDATE` on `embeddingVector` & `embeddingUpdatedAt` so `@PreUpdate` isn't even triggered!
* **Suggested Verification:** Unit/integration tests for each of the 4 services verifying query count and anonymous public magic shelf access.

---

### `[C02-11]` Nullable `book.deleted` defeats `idx_book_library_deleted_added` index-ordering (`Using filesort`), and `addNaturalStringSort()` builds exponentially nested regex trees
* **Severity:** `P2`
* **Quick Win:** `No`
* **Location:**
  * `fable-api/src/main/resources/db/migration/V35__Add_hash_and_deleted_columns_to_book_table.sql#L4`
  * `fable-api/src/main/resources/db/migration/V144__add_paged_book_query_indexes.sql#L5-L6`
  * `fable-api/src/main/java/org/fable/app/specification/AppBookSpecification.java#L162-L167`
  * `fable-api/src/main/java/org/fable/service/book/BookQueryService.java#L155-L165`, `#L253-L286`
* **Evidence & Failure Mechanism:**
  1. **Defeated composite sort index:** `V144` created `idx_book_library_deleted_added ON book(library_id, deleted, added_on DESC)` specifically to eliminate filesort on the dominant paged query ("all non-deleted books in library X sorted by `added_on DESC`"). However, `V35` defined `deleted BOOLEAN DEFAULT FALSE` as **nullable**, so `AppBookSpecification.notDeleted()` and all 40+ `BookRepository` queries write `(b.deleted IS NULL OR b.deleted = false)`. In MariaDB's InnoDB optimizer, an `OR` / multi-range predicate on the middle column `deleted` (`NULL` and `0`) prevents index-order streaming on the trailing column `added_on DESC`, forcing `Using filesort`.
  2. **Exponentially nested regex sort expressions:** In `BookQueryService.addNaturalStringSort()` (lines 253–286, used whenever sorting by `title`, `seriesName`, `publisher`, `narrator`, or `fileName`), the loop runs `MAX_NATURAL_SORT_SEGMENTS = 4` iterations and reassigns `currentExpression = remainderAfterFirstNumber(cb, currentExpression, numberToken)` where `numberToken` itself embeds `currentExpression`. Each iteration duplicates `currentExpression` multiple times (exponential SQL expression growth of nested `REGEXP_REPLACE`/`REGEXP_SUBSTR` calls evaluated per row across the entire library, bypassing all indexes and pushing large libraries toward the 10s `hibernate.query.timeout`).
  3. **Unconditional `COUNT(DISTINCT b.id)`:** `BookQueryService.findAllPagedCustom()` (lines 155–163) always runs the second `COUNT` query even on page 0 when `orderedIds.size() < pageable.getPageSize()` (where `total` is already known to be `orderedIds.size()`).
* **User / Live-App Impact:** Slower library grid pagination and title/series/filename sorting on large libraries (10,000+ books), increasing risk of hitting `hibernate.query.timeout: 10`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add a safe additive Flyway migration backfilling `UPDATE book SET deleted = FALSE WHERE deleted IS NULL` and altering `book.deleted` to `BOOLEAN NOT NULL DEFAULT FALSE`, then simplify `AppBookSpecification.notDeleted()` and hot `BookRepository` queries to `b.deleted = false` so `idx_book_library_deleted_added` eliminates filesort.
  2. Short-circuit the `COUNT` query in `findAllPagedCustom` when `pageable.getOffset() == 0 && orderedIds.size() < pageable.getPageSize()` (matching Spring Data `PageableExecutionUtils`).
  3. For natural string sorting (architectural / Wave 3): precompute a normalized natural sort key column (e.g., `title_sort_key` / `series_sort_key` with zero-padded numbers) indexed in MariaDB instead of 4-level nested `REGEXP_REPLACE` at query time.
* **Regression & Side-Effect Check:** Verify `BookEntity.deleted` never writes `null` from any builder/DTO path (already defaults to `Boolean.FALSE` via `@Builder.Default`, add `nullable = false` once migrated).
* **Suggested Verification:** `EXPLAIN` on `SELECT b.id FROM book b WHERE b.library_id = ? AND b.deleted = false ORDER BY b.added_on DESC LIMIT 50` confirming `Using index` / no `Using filesort`.

---

### `[C02-12]` `BookMetadataEntity.updateSearchText()` (`@PrePersist @PreUpdate`) traverses lazy `authors` inside Hibernate flush
* **Severity:** `P2`
* **Quick Win:** `No`
* **Location:**
  * `fable-api/src/main/java/org/fable/model/entity/BookMetadataEntity.java#L333-L338`
  * `fable-api/src/main/java/org/fable/util/BookUtils.java#L21-L41`
* **Evidence & Failure Mechanism:**
  ```java
  @PrePersist
  @PreUpdate
  public void updateSearchText() {
      trimStringFields();
      this.searchText = BookUtils.buildSearchText(this);
  }
  ```
  `BookUtils.buildSearchText(this)` iterates `e.getAuthors()` (a `@ManyToMany(fetch = FetchType.LAZY)` collection) inside a `try { ... } catch (Exception ex) {}` block.
  1. Whenever **any** column on `BookMetadataEntity` is updated via JPA entity dirty checking (e.g., `coverUpdatedOn`, `isbnVerified`, `embeddingVector`, lock toggles) on an entity loaded without `authors` (such as `BookCoverService.updateCoverFromUrl` using `bookRepository.findById`, or `MetadataFlushService` using `findAllForMetadataFlush`), Hibernate's `@PreUpdate` callback triggers a lazy SQL `SELECT` on `authors` **during flush** (violating JPA §3.5.2 lifecycle callback restrictions).
  2. If `authors` fails to initialize during flush (or on a detached/proxy edge case), `BookUtils.java:37` silently catches the exception and **overwrites `search_text` without author names**, silently breaking author text search for that book until the next full metadata edit.
* **User / Live-App Impact:** Extra SQL queries fired during flush on unrelated updates, risk of Hibernate flush-time collection exceptions, and silent corruption of `book_metadata.search_text` (missing author names).
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Guard `e.getAuthors()` with `Hibernate.isInitialized(e.getAuthors())` — if `authors` is not initialized and `this.searchText` is already populated while title/subtitle/series did not change, do **not** overwrite `search_text` (or compute `search_text` explicitly in `BookMetadataUpdater` / `BookCreatorService` where `authors` is guaranteed initialized, and only call `trimStringFields()` in `@PrePersist`/`@PreUpdate`).
* **Regression & Side-Effect Check:** Verify every code path that creates or modifies `title`, `subtitle`, `seriesName`, or `authors` updates `searchText` consistently.
* **Suggested Verification:** `@DataJpaTest` loading a book via `findById` (without authors), updating `coverUpdatedOn`, flushing, and asserting (a) no `author` SELECT fires during flush and (b) `search_text` still contains the book's author name.

---

### `[C02-13]` `spring.jpa.open-in-view` remains enabled by default (`true`), keeping Hibernate sessions open across long media streams & 10-minute AI calls
* **Severity:** `P2`
* **Quick Win:** `No`
* **Location:**
  * `fable-api/src/main/resources/application.yaml#L83-L94`
  * `fable-api/src/main/java/org/fable/service/book/BookService.java#L562-L604`
  * `fable-api/src/main/java/org/fable/service/book/BookReviewService.java#L43-L76`
  * `fable-api/src/main/java/org/fable/service/opds/MagicShelfBookService.java#L47-L68`
* **Evidence & Failure Mechanism:**
  `spring.jpa.open-in-view` is omitted from `application.yaml`, so Spring Boot defaults it to `true`.
  1. Streaming endpoints (`BookService.streamBookContent`, `getBookContent`, `BookDownloadService`, `KomgaController.getBookPage`) query `BookEntity` and then stream multi-hundred-MB CBZ/PDF/audiobooks over HTTP while the OSIV `EntityManager` remains bound for the entire response duration (and similarly for AI endpoints configured with `read-timeout-ms: 600000` / 10 minutes).
  2. OSIV masks missing `@Transactional(readOnly = true)` annotations across services (`BookService.getBook`, `BookService.getBookDTOs`, `BookReviewService.getByBookId`, `MagicShelfBookService.getBooksByMagicShelfId`), meaning lazy loads execute in ad-hoc auto-commit statements during HTTP requests and fail with `LazyInitializationException` if ever called from background/virtual-thread tasks.
* **User / Live-App Impact:** Unnecessary Hibernate session retention during long downloads/AI requests, hidden N+1 queries escaping service boundaries, and brittle service methods that only work inside MVC HTTP threads.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  First audit and add explicit `@Transactional(readOnly = true)` (and proper fetch graphs) to controller-called read services (`BookService.getBook`/`getBookDTOs`, `BookReviewService.getByBookId`, `MagicShelfBookService`, `KomgaService`), then set `spring.jpa.open-in-view: false` in `application.yaml` and run the full integration test suite to surface any remaining lazy boundary leaks.
* **Regression & Side-Effect Check:** **High regression risk if flipped blindly without auditing controllers first** — MUST be paired with adding `@Transactional(readOnly = true)` to read services and verifying all MVC/OPDS/Komga/Kobo endpoints under integration tests.
* **Suggested Verification:** Enable `spring.jpa.open-in-view=false` in test profile and execute the full `./gradlew test` + smoke-test web UI, OPDS, Komga, and Kobo endpoints.

---

### `[C02-14]` 10-collection Cartesian `@EntityGraph` in `BookRepository.findAllWithMetadataByIds` & missing `@BatchSize` on `BookEntity.shelves` and `BookEntity.userBookProgress`
* **Severity:** `P3`
* **Quick Win:** `No`
* **Location:**
  * `fable-api/src/main/java/org/fable/repository/BookRepository.java#L129-L131`
  * `fable-api/src/main/java/org/fable/model/entity/BookEntity.java#L112-L118`, `#L131-L133`
* **Evidence & Failure Mechanism:**
  `BookRepository.findAllWithMetadataByIds` joins **10 multi-valued collections** in a single SQL query (`characters`, `teams`, `locations`, `creatorMappings`, `authors`, `categories`, `moods`, `tags`, `shelves`, `bookFiles`). Because only `bookFiles` is an unindexed `List` bag (`authors` uses `@OrderColumn` and the rest are `Set`s), Hibernate does not throw `MultipleBagFetchException` and instead silently executes a 10-way Cartesian product. A single richly-tagged comic book (e.g., 2 authors × 4 categories × 2 moods × 5 tags × 2 shelves × 2 files × 6 characters × 2 teams × 2 locations × 4 creators) expands to **30,720 SQL result rows**; a bulk operation on 50 such comics produces >1.5M intermediate rows and can easily breach `hibernate.query.timeout: 10`.
  Meanwhile, `BookEntity.shelves` (line 112) and `BookEntity.userBookProgress` (line 131) lack `@BatchSize(size = 20)` (unlike `bookFiles`, `authors`, `categories`, `moods`, `tags`, and `reviews` which already have it), turning un-fetched `shelves` access into 1-by-1 N+1 queries.
* **User / Live-App Impact:** Slow bulk operations (staging release, shelf assignment, lock toggles, deletion) on richly-tagged comic books, potential 10s query timeouts; 1-by-1 N+1 on `shelves` whenever omitted from an `@EntityGraph`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add `@BatchSize(size = 20)` to `BookEntity.shelves` (and `userBookProgress`), and split `findAllWithMetadataByIds` into 2–3 focused fetch queries (e.g., core book+metadata+files, then metadata collections / comicMetadata collections relying on Hibernate 1st-level cache deduplication and `@BatchSize`).
* **Regression & Side-Effect Check:** Verify all callers of `BookQueryService.findAllWithMetadataByIds` still receive initialized collections within `@Transactional(readOnly = true)`.
* **Suggested Verification:** Benchmark `findAllWithMetadataByIds` on 50 richly-populated comic books in a `@DataJpaTest` comparing SQL row count and execution time.

---

### `[C02-15]` Query correctness & JPA hygiene defects (soft-deleted book counts, `LIKE` on `LocalDate`, Lombok `@Data` on entity, duplicate stream build, legacy HikariCP test query)
* **Severity:** `P3`
* **Quick Win:** `Yes (⚡ QUICK WIN)` *(bundle of low-risk 1-line cleanups)*
* **Location:**
  * `fable-api/src/main/java/org/fable/repository/StoryArcRepository.java#L25-L39`
  * `fable-api/src/main/java/org/fable/repository/AuthorRepository.java#L23-L27`
  * `fable-api/src/main/java/org/fable/app/specification/AppBookSpecification.java#L392-L398`
  * `fable-api/src/main/java/org/fable/model/entity/MetadataFetchProposalEntity.java#L14`
  * `fable-api/src/main/java/org/fable/service/book/BookService.java#L277-L291`
  * `fable-api/src/main/resources/application.yaml#L78`
* **Evidence & Failure Mechanism:**
  1. `StoryArcRepository.findStoryArcSummariesWithUserProgress` (line 30) and `AuthorRepository.findAllWithBookCountByLibraryIds` (line 26) omit `(b.deleted IS NULL OR b.deleted = false)`, so soft-deleted books inflate Story Arc and Author book counts. `StoryArcRepository` also omits `a.rowTitles` from `GROUP BY` (line 34) while selecting `a` (works on MariaDB default `sql_mode`, fails if `ONLY_FULL_GROUP_BY` is enabled).
  2. `AppBookSpecification.withPublishedYear(int year)` (lines 392–398) passes `LocalDate` path `metadataJoin.get("publishedDate")` into `cb.like(dateExpr, year + "%")`, which fails Hibernate 7 strict SQM type checking if ever wired up (currently unused; should use `cb.between(publishedDate, LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))`).
  3. `MetadataFetchProposalEntity` uses `@Data` (line 14), generating `equals`/`hashCode`/`toString` over lazy `@ManyToOne job` and `@Lob metadataJson` (can trigger unintended lazy loads or break `Set` membership across persist/detach). Replace with `@Getter @Setter` + PK-based `equals`/`hashCode` (like `StoryArcEntity`).
  4. `BookService.applyAiSearchFlags` (lines 277–291) streams `statuses` into `embeddedBookModels` (unused dead variable) and immediately streams the exact same `statuses` again into `modelMap`.
  5. `application.yaml:78` sets `connection-test-query: SELECT 1` on MariaDB Connector/J 3.5.9 (a JDBC4 driver supporting `Connection.isValid()`); HikariCP recommends omitting it to avoid extra query overhead/startup warnings.
* **User / Live-App Impact:** Slightly inaccurate Author/Story Arc counts when books are soft-deleted; latent Hibernate 7 crash if `withPublishedYear` or `MetadataFetchProposalEntity` `Set`/logging is invoked; minor wasted allocations/overhead.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add `(b.deleted IS NULL OR b.deleted = false)` to `StoryArcRepository` and `AuthorRepository` queries (plus `a.rowTitles` to `GROUP BY`); change `withPublishedYear` to `cb.between(LocalDate)`; replace `@Data` with `@Getter @Setter` on `MetadataFetchProposalEntity`; remove unused `embeddedBookModels` map in `BookService`; remove `connection-test-query: SELECT 1` from `application.yaml`.
* **Regression & Side-Effect Check:** Verify `MetadataFetchProposalEntity` tests do not rely on Lombok value-based `equals` across all fields.
* **Suggested Verification:** Existing repository & service test suites (`./gradlew test`).

---

## 4. Areas Verified Clean (No Issues Found)

* `fable-api/src/main/java/org/fable/repository/MetadataFetchProposalRepository.java` — checked `updateStatusByBookIdsAndStatus` (`v4.17.2` fix); confirmed `@Modifying(flushAutomatically = true)` without `clearAutomatically`, covered by `BookRepositorySummaryMetadataDataJpaTest`.
* `fable-api/src/main/java/org/fable/service/book/BookUpdateService.java` (`updateReadStatus`, `updatePersonalRating`, `resetPersonalRating`, `releaseFromStaging`, `stageForReview`) — checked all `@Modifying(clearAutomatically = true)` interactions; confirmed `createNewProgress` / `createProgressForRating` load `FableUserEntity` *after* `bulkUpdate*`, and `releaseFromStaging` uses the fixed non-clearing proposal update.
* `fable-api/src/main/java/org/fable/service/progress/ReadingProgressService.java#L491-L505` (`performReset`) — checked `bulkReset*` / `deleteByUserIdAndBookIds`; confirmed no previously loaded entities are accessed afterward.
* `fable-api/src/main/resources/db/migration/` (Foreign Keys referencing `book(id)`) — audited all `REFERENCES book` constraints across all 165 migrations; confirmed every FK uses `ON DELETE CASCADE` or `ON DELETE SET NULL`, so `bookRepository.deleteAllInBatch(books)` does not hit FK constraint violations.
* `fable-api/src/main/resources/db/migration/V134__Create_comic_panel_flow_table.sql` & `ComicPanelFlowRepository.java` — confirmed proper composite unique key `(user_id, book_id)`, reverse index `(book_id, user_id)`, optimistic locking `@Version`, and lightweight ID/aggregate projection queries.
* `fable-api/src/main/resources/db/migration/V78__Create_reading_sessions_table.sql` & `V119__Add_notebook_composite_indexes.sql` & `V143__add_continue_reading_index.sql` — confirmed well-aligned composite indexes `(user_id, start_time DESC)`, `(user_id, book_id, start_time DESC)`, `(user_id, created_at)`, and `(user_id, read_status, last_read_time DESC)`.
* `fable-api/src/main/java/org/fable/repository/BookOpdsRepository.java` — confirmed clean 2-step `Page<Long>` ID pagination followed by `@EntityGraph` fetch by IDs, avoiding `fail_on_pagination_over_collection_fetch` errors.
* `fable-api/src/main/java/org/fable/model/entity/StoryArcEntity.java`, `StoryArcBookMappingEntity.java`, `FableUserEntity.java`, `AuthorEntity.java` — confirmed Hibernate-safe `equals`/`hashCode` using `Hibernate.getClass(this)` and nullable PK guard.

---

## 5. Deferred / Out-of-Scope Observations

* **Cross-User Data Bug (`→ Hand off to Chunk 01 / Chunk 05`):** `fable-api/src/main/java/org/fable/service/email/EmailRecipientV2Service.java#L45,L83` — `createEmailRecipient` checks global `repository.count() == 0` instead of per-user count, and `deleteEmailRecipient` calls `repository.findAll()` to pick a replacement default recipient, allowing deleting User A's default email recipient to mark **User B's** recipient as default.
* **Potential SSRF (`→ Hand off to Chunk 01 / Chunk 04`):** `fable-api/src/main/java/org/fable/service/StoryArcService.java#L494` — `fetchWebMetadata(String url)` passes user-supplied `url` directly into `Jsoup.connect(url.trim()).get()` with no private-IP/SSRF validation.
* **Unvalidated Reflection Setter (`→ Hand off to Chunk 01`):** `fable-api/src/main/java/org/fable/service/metadata/BookMetadataService.java#L185-L188` — `toggleFieldLocks` invokes `BookMetadataEntity.class.getMethod("set" + ..., Boolean.class)` from request map keys without an explicit allowlist of lock field names.
* **Missing Library Visibility / Staging Filters (`→ Hand off to Chunk 01 / Chunk 05`):**
  * `fable-api/src/main/java/org/fable/service/book/BookService.java#L207-L230` (`getBook`) does not verify `accessibleLibraryIds` inside the service method (verify controller/caller enforcement in Chunk 01).
  * `fable-api/src/main/java/org/fable/service/komga/KomgaService.java#L201-L204` (`getAllBooks`) and `fable-api/src/main/java/org/fable/repository/BookOpdsRepository.java` do not filter out `staged = true` books (hand off to Chunk 05).
* **Delete-on-Disk Partial Failure Consistency (`→ Hand off to Chunk 03`):** `fable-api/src/main/java/org/fable/service/book/BookService.java#L696-L704` — even when `failedFileDeletions` records a failed disk deletion for a book, line 704 still executes `bookRepository.deleteAllInBatch(books)` for all books, leaving orphaned files on disk that may be re-ingested on the next scan.
