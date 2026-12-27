# Quick Win + Pure Win Filter — Chunk 02: Database Schema, JPA/Hibernate & Query Performance

* **Cycle ID:** `2026-12-26-v4.17.4` (`v4.17.4 / 61408234c`)
* **Source Report:** [chunk-02-db-jpa-migrations.md](../chunk-02-db-jpa-migrations.md)
* **Included:** `10` findings (`P0: 0 | P1: 5 | P2: 4 | P3: 1`)
* **Filter Criteria:** `Quick Win = Yes (Effort S, Risk Low, Payoff High)` **AND** `Tradeoff Verdict = Pure Win` (zero speed, access, or UX sacrifice; deduplicated).

## Quick Index

| ID | Severity | Title |
| :--- | :---: | :--- |
| `C02-01` | `P1` | `Comic*Repository.deleteOrphaned()` (`clearAutomatically = true`) detaches `BookEntity` mid-`BookMetadataUpdater.setBookMetadata()`, breaking Library Rescan and silently losing `metadataMatchScore` & `stagingCompletedAt` |
| `C02-02` | `P1` | `BookReviewService.refreshReviews()` crashes with `LazyInitializationException` due to `clearAutomatically = true` AND holds `@Transactional` across external HTTP scraping |
| `C02-03` | `P1` | `GET /komga/api/v1/books` (`KomgaService.getAllBooks`) and `BookRepository` paginated `@EntityGraph` queries fail at runtime under `fail_on_pagination_over_collection_fetch: true` |
| `C02-04` | `P1` | Multi-user Magic Shelf bug: `BookRuleEvaluatorService.toSpecification()` filters `LEFT JOIN userBookProgress` in `WHERE`, silently hiding books read by other users |
| `C02-06` | `P1` | `BookFileEntity.getFirstAudioFile()` leaks unclosed `Files.list()` OS directory streams and performs synchronous NAS I/O inside `@Transactional(readOnly = true)` during every paged grid & DTO map |
| `C02-07` | `P2` | 100-query N+1 storm on every paged library grid load (`findAllGridSummaryByIds` omits `metadata.comicMetadata`) |
| `C02-08` | `P2` | Missing composite & lookup indexes on `book_file`, `book_embeddings`, `book_metadata`, `book`, and `metadata_fetch_proposals` |
| `C02-09` | `P2` | Eager `@ManyToOne` / `@OneToOne` association cascade on `UserBookProgressEntity`, `UserBookFileProgressEntity`, `BookFileEntity`, and `FableUserEntity` causes hidden secondary `SELECT`s |
| `C02-10` | `P2` | Severe over-fetching & N+1 storms in Magic Shelf, Story Arc, Library Rescan, and Embedding updates |
| `C02-15` | `P3` | Query correctness & JPA hygiene defects (soft-deleted book counts, `LIKE` on `LocalDate`, Lombok `@Data` on entity, duplicate stream build, legacy HikariCP test query) |

---

### `[C02-01]` `Comic*Repository.deleteOrphaned()` (`clearAutomatically = true`) detaches `BookEntity` mid-`BookMetadataUpdater.setBookMetadata()`, breaking Library Rescan and silently losing `metadataMatchScore` & `stagingCompletedAt`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C02-QW1`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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

### `[C02-06]` `BookFileEntity.getFirstAudioFile()` leaks unclosed `Files.list()` OS directory streams and performs synchronous NAS I/O inside `@Transactional(readOnly = true)` during every paged grid & DTO map
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C02-QW7`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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

### `[C02-15]` Query correctness & JPA hygiene defects (soft-deleted book counts, `LIKE` on `LocalDate`, Lombok `@Data` on entity, duplicate stream build, legacy HikariCP test query)
* **Severity:** `P3`
* **Quick Win:** `Yes (⚡ QUICK WIN)` *(bundle of low-risk 1-line cleanups)*
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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
