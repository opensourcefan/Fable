# Quick Win + Pure Win Filter — Chunk 03: Ingestion Pipeline, Watchers, Bookdrop & Staging

* **Cycle ID:** `2026-12-26-v4.17.4` (`v4.17.4 / 61408234c`)
* **Source Report:** [chunk-03-ingestion-staging.md](../chunk-03-ingestion-staging.md)
* **Included:** `12` findings (`P0: 3 | P1: 4 | P2: 5 | P3: 0`)
* **Filter Criteria:** `Quick Win = Yes (Effort S, Risk Low, Payoff High)` **AND** `Tradeoff Verdict = Pure Win` (zero speed, access, or UX sacrifice; deduplicated).

## Quick Index

| ID | Severity | Title |
| :--- | :---: | :--- |
| `C03-01` | `P0` | Live File Watcher Throws `LazyInitializationException` on Every Event (Detached `LibraryEntity.libraryPaths`) |
| `C03-02` | `P0` | Missing Library Visibility Check in `FileUploadService.uploadFile()` Allows Cross-Library / Cross-User Uploads |
| `C03-03` | `P0` | Subprocess Pipe Deadlock, Unreachable Timeouts, Missing `-p-`, and Zombie Process Leaks in `UnrarHelper` |
| `C03-06` | `P1` | Five Watch-Lifecycle Bugs Silently Kill or Corrupt `LibraryWatchService` Monitoring State |
| `C03-07` | `P1` | Staged Book WebSocket Visibility Leaks & Broken `KoboAutoShelfService` Transaction/Staging Semantics |
| `C03-08` | `P1` | `LibraryProcessingService.rescanLibrary()` Uses Wrong Walker for `BOOK_PER_FOLDER` / `BOOK_PER_FILE` Libraries, Destroying Folder Audiobooks |
| `C03-10` | `P1` | Cross-Book IDOR on Additional File Download/Delete & Unbounded Heap ZIP OOM in `AdditionalFileService` |
| `C03-12` | `P2` | `FileUploadService.uploadFile()` Silently Fails to Ingest Books into Unwatched Libraries |
| `C03-13` | `P2` | `PendingDeletionPool` & `LibraryFileEventProcessor` Edge-Case Bugs (Wrong WS Payload, Null-Hash NPE, Supplementary Count, Drain Gap, Unstopped Thread) |
| `C03-14` | `P2` | Unbounded 7z/RAR Cover Memory Allocation & Early-Return Loop Bug in `CbxProcessor` |
| `C03-15` | `P2` | Unclosed `Files.list()` Directory Streams Leak Native File Descriptors |
| `C03-17` | `P2` | `DuplicateDetectionService` Strips Non-ASCII Filenames (False Positives) & Skips Hyphen Normalization on ISBNs (False Negatives) |

---

### `[C03-01]` Live File Watcher Throws `LazyInitializationException` on Every Event (Detached `LibraryEntity.libraryPaths`)
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW1)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/model/entity/LibraryEntity.java#L38-L39`, `fable-api/src/main/java/org/fable/repository/LibraryRepository.java#L12-L26`, `fable-api/src/main/java/org/fable/service/watcher/LibraryFileEventProcessor.java#L55-L68`, `fable-api/src/main/java/org/fable/service/watcher/LibraryFileEventProcessor.java#L144-L156`
* **Evidence & Failure Mechanism:**
  1. `LibraryEntity.libraryPaths` is declared as `@OneToMany(mappedBy = "library", cascade = CascadeType.ALL, orphanRemoval = true)` without `fetch = FetchType.EAGER`. Under Jakarta Persistence, `@OneToMany` defaults to `FetchType.LAZY` (commit `372130a24` removed explicit `fetch = FetchType.LAZY`, leaving it lazy).
  2. `LibraryRepository` defines `@EntityGraph(attributePaths = {"libraryPaths"})` on `findByIdIn` and `findAdminCatalogVisible`, but does **not** override `findById(Long id)`.
  3. `LibraryFileEventProcessor.init()` (lines 56-68) launches a background virtual thread (`Thread.ofVirtual().start(...)`) that loops on `handleEvent(eventQueue.take())`. Neither the class nor `handleEvent()` is `@Transactional`, and because this is a background thread (not an HTTP request), Spring Boot's default `open-in-view` filter does not apply.
  4. In `handleEvent()` (line 150), `libraryRepository.findById(event.libraryId())` executes in `SimpleJpaRepository`'s short read-only transaction and closes the Hibernate Session on return. Line 153 immediately evaluates `library.getLibraryPaths().stream()`, triggering `org.hibernate.LazyInitializationException: failed to lazily initialize a collection of role: org.fable.model.entity.LibraryEntity.libraryPaths: could not initialize proxy - no Session`.
  5. The exception is caught and logged by `catch (Exception e)` at line 65, aborting event processing before `handleFileCreate`, `handleFileDelete`, `handleFolderCreate`, or `handleFolderDelete` ever runs. Unit tests in `LibraryFileEventProcessorTest` missed this because `libraryRepository.findById(1L)` is mocked with an in-memory `List.of(libraryPath)`.
* **User / Live-App Impact:**
  All live filesystem watcher events (`ENTRY_CREATE` / `ENTRY_DELETE` for both files and folders) fail silently in production with `LazyInitializationException` errors in logs; newly dropped/uploaded files in watched libraries are not auto-ingested until a manual rescan.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add `@EntityGraph(attributePaths = {"libraryPaths"}) Optional<LibraryEntity> findWithPathsById(Long id)` (or override `findById(Long id)` with `@EntityGraph(attributePaths = {"libraryPaths"})`) in `LibraryRepository`, and use it in `LibraryFileEventProcessor.handleEvent()` (and other non-transactional callers such as `BookDropService` and `FileMoveService`).
* **Regression & Side-Effect Check:**
  Adding `@EntityGraph(attributePaths = {"libraryPaths"})` joins a very small 1-to-few table (`library_path`), so there is no Cartesian explosion or schema change. Verify all callers of `LibraryRepository.findById` do not rely on pagination (single-ID lookup is unaffected by `fail_on_pagination_over_collection_fetch: true`).
* **Suggested Verification:**
  Add a `@DataJpaTest` / `@SpringBootTest` integration test (without mocking `LibraryRepository`) invoking `LibraryFileEventProcessor` on a real persisted `LibraryEntity` from a non-transactional virtual thread and asserting `library.getLibraryPaths()` resolves and `bookFileTransactionalHandler` is invoked.

---

### `[C03-02]` Missing Library Visibility Check in `FileUploadService.uploadFile()` Allows Cross-Library / Cross-User Uploads
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW2)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/controller/FileUploadController.java#L31-L42`, `fable-api/src/main/java/org/fable/service/upload/FileUploadService.java#L69-L101`
* **Evidence & Failure Mechanism:**
  1. `FileUploadController.uploadFile()` (line 31) authorizes via `@PreAuthorize("@securityUtil.isAdmin() or @securityUtil.canUpload()")` and passes client-supplied `libraryId` and `pathId` straight to `fileUploadService.uploadFile(file, libraryId, pathId)`.
  2. `FileUploadService.uploadFile()` (lines 69-101) loads `libraryRepository.findById(libraryId)` and `findLibraryPathById(libraryEntity, pathId)` and writes the uploaded file into `libraryPathEntity.getPath()` without ever checking `libraryVisibilityService.isLibraryAccessible(authenticationService.getAuthenticatedUser(), libraryId)` (unlike `BookDropService.moveFile()` at lines 364-367 which explicitly enforces it).
* **User / Live-App Impact:**
  Multi-user sandbox isolation breach: any non-admin user with `canUpload` permission can write arbitrary supported book files into another user's private `/books/_users/{otherId}` library or an admin-only library simply by changing the `libraryId`/`pathId` form parameters.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Inject `LibraryVisibilityService` into `FileUploadService` and enforce `if (!libraryVisibilityService.isLibraryAccessible(authenticationService.getAuthenticatedUser(), libraryId)) { throw ApiError.FORBIDDEN.createException(...); }` at the start of `uploadFile()`.
* **Regression & Side-Effect Check:**
  Verify admin uploads, personal-library uploads, and assigned shared-library uploads continue to pass `isLibraryAccessible()`. No DB or UI changes required.
* **Suggested Verification:**
  Unit test `FileUploadService.uploadFile()` with a non-admin user attempting to upload to an unassigned library / another user's personal library and assert `403 FORBIDDEN` is thrown and no file is written.

---

### `[C03-03]` Subprocess Pipe Deadlock, Unreachable Timeouts, Missing `-p-`, and Zombie Process Leaks in `UnrarHelper`
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW3)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/util/UnrarHelper.java#L55-L131`, `fable-api/src/main/java/org/fable/service/fileprocessor/CbxProcessor.java#L220-L249`
* **Evidence & Failure Mechanism:**
  1. **Timeout never enforced during I/O:** In `listEntries()` (lines 60-66), `extractEntry()` (lines 86-93), and `extractAll()` (lines 116-122), Java calls `is.readAllBytes()` / `is.transferTo(out)` **synchronously before** `process.waitFor(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)`. Because `unrar` is invoked **without `-p-`** (disable password prompt), any password-protected RAR5/CBR archive blocks waiting for stdin input indefinitely — stdout never hits EOF, so `waitFor(120, SECONDS)` is never reached.
  2. **Stderr pipe deadlock in `extractEntry()`:** Line 85 sets `pb.redirectErrorStream(false)` and never reads `process.getErrorStream()`. If `unrar` writes >64 KB (OS pipe buffer) of CRC/corruption warnings to stderr, `unrar` blocks writing stderr while Java blocks reading stdout — permanent deadlock.
  3. **Zombie process leak:** On `InterruptedException` (lines 68-71, 95-98, 124-127) or `IOException` during stream reading, `process.destroyForcibly()` is never called in a `finally` block.
  4. **CLI flag injection & symlink safety:** `extractEntry()` (lines 82-84) passes archive-controlled `entryName` without a `--` terminator (an entry named `-p...` or `-o+` is interpreted as a flag). `extractAll()` (lines 111-113) omits `-p-` and `-ol-` (disable symlink extraction).
* **User / Live-App Impact:**
  A single password-protected or corrupted RAR5 `.cbr` file permanently hangs the scan/watcher/Bookdrop worker thread. Because `LibraryService.scanningLibraries` holds the library lock in a `try/finally`, that library can never be scanned again until container restart, and orphaned `unrar` processes accumulate.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Always pass `"-p-"` (and `"-y"` / `"-ol-"` on `extractAll`, plus `"--"` before file/entry arguments) and redirect stdin from `/dev/null` (`ProcessBuilder.Redirect.from(new File("/dev/null"))` or close `process.getOutputStream()` immediately).
  2. Drain stdout and stderr concurrently (e.g., virtual thread or bounded async drain for stderr in `extractEntry`) while enforcing the `PROCESS_TIMEOUT_SECONDS` deadline via a watchdog or `Future.get(timeout)` that calls `process.destroyForcibly()`.
  3. Wrap every process invocation in `try { ... } finally { if (process.isAlive()) process.destroyForcibly(); }`.
* **Regression & Side-Effect Check:**
  Check all callers of `UnrarHelper` (`CbxProcessor`, `CbxReaderService`, `CbxConversionService`, `CbxMetadataExtractor`). Verify `unrar` version installed in the Docker image supports `-p-`, `-ol-`, and `--`.
* **Suggested Verification:**
  Unit test `UnrarHelper` using a mock script (`FABLE_UNRAR_BIN`) that sleeps indefinitely, writes 256 KB to stderr, or prompts on stdin; assert calls abort within timeout and child PIDs are terminated.

---

### `[C03-06]` Five Watch-Lifecycle Bugs Silently Kill or Corrupt `LibraryWatchService` Monitoring State
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW6)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/file/AdditionalFileService.java#L71-L86`, `fable-api/src/main/java/org/fable/service/library/LibraryService.java#L125-L150`, `#L176-L181`, `fable-api/src/main/java/org/fable/service/bookdrop/BookDropService.java#L283-L306`, `fable-api/src/main/java/org/fable/service/upload/FileUploadService.java#L156-L185`, `fable-api/src/main/java/org/fable/service/monitoring/LibraryWatchService.java#L133-L199`, `#L206-L208`
* **Evidence & Failure Mechanism:**
  1. **`AdditionalFileService.deleteAdditionalFile()` (line 71):** Calls `monitoringRegistrationService.unregisterSpecificPath(filePath.getParent())` before deleting the file, and **never re-registers the path** in a `finally` block. Deleting an additional file permanently kills watching on its parent directory (potentially the library root).
  2. **`LibraryService.createLibrary()` (lines 176-181):** Calls `libraryWatchService.registerPath(path, libraryId)` on the root folder only — **never walks existing subdirectories** and **never populates `libraryWatchStatus`**. Dropping files into any pre-existing subfolder of a newly created library is ignored until restart. (Same in `PersonalLibraryService.createPersonalLibrary()` line 109, though personal dirs start empty.)
  3. **`LibraryService.updateLibrary()` (lines 125-150):** When `deletedPaths` are removed from a watched library, line 147 calls `libraryWatchService.registerLibraries(...)`, which registers new paths but **never unregisters `deletedPaths`** from `watches`.
  4. **`BookDropService.reregisterAffectedLibraries()` (lines 291-306) & `FileUploadService.uploadAdditionalFile()` (lines 156-185):** Both call `unregisterLibrary(libraryId)` (which sets `libraryWatchStatus.put(libraryId, false)` at `LibraryWatchService.java:140`) and then call `registerLibraryPaths(libraryId, libraryRoot)` — which (a) **never sets `libraryWatchStatus` back to `true`** (`isLibraryMonitored()` remains `false` forever), and (b) **unconditionally registers watches even when `library.isWatch() == false`**.
  5. **Path normalization mismatch (`LibraryWatchService.java:144-164` vs `:206`):** `registerPath()` stores un-normalized `path` keys in `watches`, whereas `isPathMonitored()` checks `watches.containsKey(path.toAbsolutePath().normalize())`.
* **User / Live-App Impact:**
  Live monitoring silently stops working for directories after deleting additional files, fails for subfolders of newly created libraries, leaks watches on removed library paths, and misreports/corrupts watch status after Bookdrop finalize or additional file upload.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  - Re-register `filePath.getParent()` in `finally` inside `AdditionalFileService.deleteAdditionalFile()` (only if `isLibraryMonitored(libraryId)`).
  - Use `libraryWatchService.registerLibrary(mappedLibrary)` in `LibraryService.createLibrary()`, and unregister removed paths in `LibraryService.updateLibrary()`.
  - Only unregister/re-register in `BookDropService` and `FileUploadService` if `library.isWatch()` (or `isLibraryMonitored(libraryId)`), and restore via `registerLibrary(...)` (updating `libraryWatchStatus`).
  - Normalize `path = path.toAbsolutePath().normalize()` in `LibraryWatchService.registerPath()` and `unregisterPath()`.
* **Regression & Side-Effect Check:**
  Verify `BookDropService.reregisterAffectedLibraries()` uses an `@EntityGraph` query for `libraryPaths` (per `C03-01`).
* **Suggested Verification:**
  Unit tests verifying: (a) `AdditionalFileService.deleteAdditionalFile()` re-registers parent path; (b) `LibraryService.createLibrary()` watches nested subfolders and sets `isLibraryMonitored(id) == true`; (c) `BookDropService.finalizeImport()` preserves `watch=false` libraries as unwatched and `watch=true` libraries as `isLibraryMonitored == true`.

---

### `[C03-07]` Staged Book WebSocket Visibility Leaks & Broken `KoboAutoShelfService` Transaction/Staging Semantics
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW7)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/library/FileAsBookProcessor.java#L117-L147`, `fable-api/src/main/java/org/fable/service/kobo/KoboAutoShelfService.java#L31-L82`, `fable-api/src/main/java/org/fable/service/bookdrop/BookDropService.java#L459-L485`, `fable-api/src/main/java/org/fable/service/event/BookEventBroadcaster.java#L34-L60`, `fable-api/src/main/java/org/fable/service/metadata/MetadataRefreshService.java#L738-L751`
* **Evidence & Failure Mechanism:**
  1. **Unscoped WebSocket broadcasts in `BookDropService.processMovedFile()` (lines 465, 479):** Calls `notificationService.sendMessage(Topic.BOOK_ADD, fileProcessResult.getBook())` and `metadataRefreshService.updateBookMetadata(context)` -> `notificationService.sendMessage(Topic.BOOK_METADATA_UPDATE, book)` (line 750). `NotificationService.sendMessage()` broadcasts to **every connected user**, exposing newly staged books — and books imported into a user's private personal library — to non-editors and unrelated users!
  2. **Non-editor staged book leak in `BookEventBroadcaster` (lines 34-60):** `broadcastBookAddEvent()` and `broadcastBookUpdateEvent()` filter recipients by `libraryVisibilityService.isLibraryAccessible(u, libraryId)`, but **do not check** `Boolean.TRUE.equals(book.getStaged())`. Regular non-editor users receive `Topic.BOOK_ADD` / `Topic.BOOK_UPDATE` for staged books and see them injected into their live UI state.
  3. **Broken `KoboAutoShelfService` across both ingestion paths:**
     - In `FileAsBookProcessor.processGroupTransactionally()` (`@Transactional(REQUIRES_NEW)`), line 146 calls `koboAutoShelfService.autoAddBookToKoboShelves(result.getBook().getId())`, which is *also* `@Transactional(REQUIRES_NEW)`. Because `processGroupTransactionally` has **not yet committed**, MariaDB's `REPEATABLE READ` hides the new `BookEntity` row from the inner transaction — `bookRepository.findById(bookId)` returns empty on **every single scan/watcher import** (`"Book not found for Kobo auto-add"`).
     - In `BookDropService.processMovedFile()` (line 480), `processFileInLibrary` already committed, so `autoAddBookToKoboShelves()` *does* find the book — and immediately adds a **still-staged** book (and even a personal-sandbox book!) to **every** Kobo-auto-add user's shelf regardless of library visibility or staging release!
     - Meanwhile, `BookUpdateService.releaseFromStaging()` never invokes `KoboAutoShelfService`.
* **User / Live-App Impact:**
  Non-editors and cross-library users see staged/private books pushed via WebSockets; Kobo auto-shelf silently fails for all scanned/watched books while prematurely syncing staged/private Bookdrop books to all Kobo users.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `BookEventBroadcaster`, when `Boolean.TRUE.equals(book.getStaged())`, restrict `BOOK_ADD`/`BOOK_UPDATE`/`BOOK_METADATA_BATCH_UPDATE` delivery to users with `isAdmin() || canEditMetadata()`.
  2. Replace raw `notificationService.sendMessage(Topic.BOOK_ADD / BOOK_METADATA_UPDATE, ...)` in `BookDropService` and `MetadataRefreshService` with `BookEventBroadcaster`.
  3. Move `koboAutoShelfService.autoAddBookToKoboShelves(...)` out of `FileAsBookProcessor` and `BookDropService` (do not add staged books to Kobo shelves), invoke it on `BookUpdateService.releaseFromStaging()` **after commit**, and filter eligible Kobo users by `libraryVisibilityService.isLibraryAccessible(user, book.getLibrary().getId())`.
* **Regression & Side-Effect Check:**
  Verify `BookStateService` on the frontend removes a book or refreshes cleanly when `staged` transitions from `true` to `false` (on `releaseFromStaging()`, `book.getStaged()` is `false`, so `BookEventBroadcaster` will broadcast it to all users with library access!).
* **Suggested Verification:**
  Unit tests for `BookEventBroadcaster` (verifying non-editors do not receive staged book events) and `KoboAutoShelfService` (verifying staged books and inaccessible personal-library books are excluded, and released books are added post-commit).

---

### `[C03-08]` `LibraryProcessingService.rescanLibrary()` Uses Wrong Walker for `BOOK_PER_FOLDER` / `BOOK_PER_FILE` Libraries, Destroying Folder Audiobooks
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW5)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/library/LibraryProcessingService.java#L146-L168`, `fable-api/src/main/java/org/fable/service/library/LibraryFileHelper.java#L58-L67`, `#L198-L280`
* **Evidence & Failure Mechanism:**
  1. `processLibrary()` and `scanLibraryForNewFiles()` call `libraryFileHelper.getLibraryFiles(libraryEntity)`, which routes `BOOK_PER_FILE` and `BOOK_PER_FOLDER` libraries to `getAllLibraryFilesFlat()` (collapsing 2+ audio files in any subfolder into a single `folderBased=true` audiobook even if an EPUB/PDF sits in the same folder).
  2. `rescanLibrary()` (line 146) instead calls `libraryFileHelper.getAllLibraryFiles(libraryEntity)` directly — the `AUTO_DETECT` walker (`findLibraryFiles()`), which refuses to collapse audio files into a folder audiobook whenever `hasNonAudioBooks == true` or `FileUtils.isSeriesFolder(audioFiles) == true`.
  3. Consequently, when a `BOOK_PER_FOLDER` library has a book folder containing both `Book.epub` and `01.mp3`, `02.mp3`: initial scan attaches one `folderBased=true` audiobook `BookFileEntity`; the very next Rescan/Reconcile sees individual `01.mp3`/`02.mp3` instead of the folder entry, causing `detectDeletedAdditionalFiles()` to **delete** the folder-based `BookFileEntity` (losing audiobook chapters/duration/progress) and re-attach each MP3 separately.
* **User / Live-App Impact:**
  Running "Rescan / Reconcile" on a `BOOK_PER_FOLDER` library with mixed ebook+audiobook folders corrupts folder-based audiobooks into individual MP3 tracks and loses audiobook listening progress.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add a `getAllLibraryFilesForMode(LibraryEntity)` helper on `LibraryFileHelper` (dispatching `BOOK_PER_FILE`/`BOOK_PER_FOLDER` to `getAllLibraryFilesFlat` and `AUTO_DETECT` to `getAllLibraryFiles`, before `filterByAllowedFormats`) and call it at `LibraryProcessingService.java:146`.
* **Regression & Side-Effect Check:**
  Verify `detectDeletedBookIds`, `detectDeletedAdditionalFiles`, and `purgeDisallowedFormats` still receive the unfiltered-by-format list (so `filterByAllowedFormats` remains separate right after, exactly as on line 147).
* **Suggested Verification:**
  Unit test `LibraryProcessingService.rescanLibrary()` on a `BOOK_PER_FOLDER` library with an existing book containing `book.epub` + a `folderBased=true` audiobook; assert the folder audiobook is preserved and not deleted/split.

---

### `[C03-10]` Cross-Book IDOR on Additional File Download/Delete & Unbounded Heap ZIP OOM in `AdditionalFileService`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW4)` *(for the IDOR; streaming ZIP is also S/Low)*
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/controller/AdditionalFileController.java#L55-L68`, `fable-api/src/main/java/org/fable/service/file/AdditionalFileService.java#L57-L176`
* **Evidence & Failure Mechanism:**
  1. **Cross-book IDOR:** `AdditionalFileController.downloadAdditionalFile(@PathVariable Long bookId, @PathVariable Long fileId)` and `deleteAdditionalFile(@PathVariable Long bookId, @PathVariable Long fileId)` apply `@CheckBookAccess(bookIdParam = "bookId")`, then call `additionalFileService.downloadAdditionalFile(fileId)` / `deleteAdditionalFile(fileId)` **without passing `bookId` or verifying `file.getBook().getId().equals(bookId)`**. Any authenticated user with access to one book can download (or, with `canDeleteBook`, physically delete from disk!) any other book's file — including files in another user's private sandbox library — by supplying their own `bookId` with a target `fileId`.
  2. **Heap OOM on folder audiobook download (`AdditionalFileService.downloadFolderAsZip`, lines 142-176):** Zips every audio file in a folder-based audiobook into an in-memory `ByteArrayOutputStream` (`baos.toByteArray()`). Downloading a 1–2 GB folder audiobook allocates multiple gigabytes of contiguous heap and crashes the JVM with `OutOfMemoryError`.
* **User / Live-App Impact:**
  Unauthorized cross-user file exfiltration/deletion (IDOR) and trivial container OOM when downloading multi-file audiobooks.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Pass `bookId` into `downloadAdditionalFile(bookId, fileId)` and `deleteAdditionalFile(bookId, fileId)` and assert `file.getBook() != null && bookId.equals(file.getBook().getId())` (otherwise throw `BOOK_NOT_FOUND` / `FORBIDDEN`).
  2. Stream the ZIP directly to a `StreamingResponseBody` (using `ZipOutputStream` on the HTTP response `OutputStream` with `try-with-resources` on `Files.list`) instead of buffering in a `ByteArrayOutputStream`.
* **Regression & Side-Effect Check:**
  Check all callers of `AdditionalFileService.downloadAdditionalFile` and `deleteAdditionalFile` (only `AdditionalFileController`). Note: `StreamingResponseBody` drops `Content-Length`, which browsers handle cleanly with chunked encoding.
* **Suggested Verification:**
  MockMvc / unit test calling `GET /api/v1/books/{userBookId}/files/{otherUserFileId}/download` and `DELETE` and asserting 404/403.

---

### `[C03-12]` `FileUploadService.uploadFile()` Silently Fails to Ingest Books into Unwatched Libraries
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW8)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/upload/FileUploadService.java#L69-L101`
* **Evidence & Failure Mechanism:**
  `FileUploadService.uploadFile()` extracts metadata to compute the destination filename, moves the file into `libraryPathEntity.getPath()`, logs an audit event, and returns. It relies completely on `LibraryWatchService` to notice the new file and create the `BookEntity`. When `libraryEntity.isWatch()` is `false` (unwatched library), the file sits on disk and is **never created in Fable or added to Staging** until a user manually runs a library scan.
* **User / Live-App Impact:**
  Uploading a book via the UI to an unwatched library returns `204 No Content` ("success"), yet the book never appears in Staging or the library.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  After `moveFileToFinalLocation(tempPath, finalPath)`, if `!libraryEntity.isWatch() || !monitoringRegistrationService.isLibraryMonitored(libraryId)`, construct a `LibraryFile` and invoke `libraryProcessingService.processLibraryFiles(List.of(libraryFile), libraryEntity)` directly (just as `BookDropService` does).
* **Regression & Side-Effect Check:**
  Guard against double-processing by only calling `processLibraryFiles` when the library is not monitored (and `BookCreatorService.createShellBook` is already idempotent on `(libraryId, libraryPathId, fileSubPath, fileName)`).
* **Suggested Verification:**
  Unit test `FileUploadService.uploadFile()` targeting a library with `watch = false` and assert `libraryProcessingService.processLibraryFiles()` is invoked.

---

### `[C03-13]` `PendingDeletionPool` & `LibraryFileEventProcessor` Edge-Case Bugs (Wrong WS Payload, Null-Hash NPE, Supplementary Count, Drain Gap, Unstopped Thread)
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW10)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/watcher/PendingDeletionPool.java#L200-L220`, `#L294-L295`; `fable-api/src/main/java/org/fable/service/watcher/BookFileTransactionalHandler.java#L80`, `#L183-L216`; `fable-api/src/main/java/org/fable/service/watcher/LibraryFileEventProcessor.java#L56-L69`, `#L527-L573`
* **Evidence & Failure Mechanism:**
  1. **Wrong `Topic.BOOK_UPDATE` payload (`PendingDeletionPool.java:211`):** Sends `Set.of(book.getId())` on `Topic.BOOK_UPDATE`, whereas `BookEventBroadcaster` (`BookEventBroadcaster.java:55`) and frontend subscribers expect a `Book` DTO (causing UI update failure / malformed message).
  2. **Book left with zero readable formats (`PendingDeletionPool.java:200`):** `bookFileRepository.countByBookId(book.getId())` counts all `BookFileEntity` rows including supplementary files (`isBookFormat = false`). If a book has 1 EPUB + 1 supplementary file and the EPUB is deleted on disk, `remainingFiles == 2 (> 1)`, so it deletes the EPUB row and leaves a non-physical book alive with no readable book file.
  3. **Null-hash `NullPointerException` (`BookFileTransactionalHandler.java:80`, `PendingDeletionPool.java:294-295`):** Calls `pendingDeletionPool.matchByHash(existingHash)` and `hashIndex.remove(fileSnap.currentHash())` without null checks; `ConcurrentHashMap.remove(null)` throws `NullPointerException` if any legacy `BookFileEntity` has `currentHash == null`.
  4. **Stability checks untracked by `hasPendingEventsForPaths()` (`LibraryFileEventProcessor.java:527-573`):** `scheduleWithStabilityCheck()` schedules tasks on `scheduler` without recording the path in any map, so `hasPendingEventsForPaths()` (used by `FileMoveService` via `waitForEventsDrainedByPaths()`) returns `false` while files are still waiting in stability timers.
  5. **Consumer virtual thread not interrupted on `@PreDestroy` (`LibraryFileEventProcessor.java:57`, `#L559-L563`):** `init()` discards the virtual thread reference; `shutdown()` only stops `scheduler`, leaving the `eventQueue.take()` consumer thread alive during Spring context teardown.
  6. **Missing `existingAtPath` check in `handleNewFolderAudiobook()` (`BookFileTransactionalHandler.java:183-216`):** Unlike `handleNewBookFile()`, it never checks whether the folder audiobook already exists before re-running `processLibraryFiles()` (e.g., on `OVERFLOW`).
* **User / Live-App Impact:**
  Malformed WebSocket events, orphaned fileless books, NPEs on null-hash rows, premature event-drain return during `FileMoveService`, and messy shutdown errors.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  - Count only book-format files (`countByBookIdAndIsBookFormatTrue`) in `PendingDeletionPool.expireFileDeletion()`, and broadcast the mapped `Book` DTO via `BookEventBroadcaster.broadcastBookUpdateEvent()`.
  - Guard `hash != null` in `PendingDeletionPool.matchByHash()` and `cancelByPath()`.
  - Track pending stability checks in a `ConcurrentMap<Path, ScheduledFuture<?>> pendingStabilityChecks` included in `hasPendingEventsForPaths()` (and cancel/dedupe duplicate checks for the same path).
  - Store the `Thread` handle in `LibraryFileEventProcessor.init()` and interrupt it in `shutdown()`.
* **Regression & Side-Effect Check:**
  Low risk; all changes are local to `service/watcher/`.
* **Suggested Verification:**
  Unit tests in `PendingDeletionPoolTest` and `LibraryFileEventProcessorTest` covering null hashes, supplementary files, `hasPendingEventsForPaths()` during stability checks, and clean thread termination on `shutdown()`.

---

### `[C03-14]` Unbounded 7z/RAR Cover Memory Allocation & Early-Return Loop Bug in `CbxProcessor`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW11)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/fileprocessor/CbxProcessor.java#L171-L228`
* **Evidence & Failure Mechanism:**
  1. `extractFirstImageFrom7z()` (line 188) allocates `new byte[(int) current.getSize()]` with no size cap. A corrupted or malicious CB7 entry >2 GB overflows `(int)` to a negative value (`NegativeArraySizeException`), and a large entry (e.g. 500 MB–1.5 GB decompression bomb) allocates directly on the JVM heap, risking `OutOfMemoryError` (unlike `PdfProcessor`, `CbxProcessor` has no OOM guard). Similarly, `extractFirstImageFromRar()` (line 213) extracts into an unbounded `ByteArrayOutputStream`.
  2. In `extractFirstImageFrom7z()` (line 195), `return Optional.ofNullable(FileService.readImage(...))` returns immediately on the *first* matched entry even if `readImage()` returns `null` (corrupt/unreadable first image), never continuing to subsequent entries in `imageEntries`.
* **User / Live-App Impact:**
  Malformed/huge CB7 or CBR entries can crash the JVM with OOM during library scans, and CB7 comics with a corrupt/hidden first image (e.g., macOS `._001.jpg`) fail cover generation instead of falling back to page 2.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Enforce a max cover entry size cap (e.g., 50 MB) for 7z/RAR/ZIP extraction, filter out `__MACOSX/` and `._*` entries, and only `return Optional.of(img)` inside `extractFirstImageFrom7z()` when `img != null`.
* **Regression & Side-Effect Check:**
  No realistic comic cover image exceeds 50 MB; skipping oversized entries cleanly falls back to folder cover or no cover.
* **Suggested Verification:**
  Unit test `CbxProcessor` with a 7z archive whose first sorted image is a corrupt 0-byte/invalid JPEG followed by a valid second image, asserting the second image is extracted.

---

### `[C03-15]` Unclosed `Files.list()` Directory Streams Leak Native File Descriptors
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW9)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/file/FileFingerprint.java#L55`, `fable-api/src/main/java/org/fable/model/entity/BookFileEntity.java#L127`, `fable-api/src/main/java/org/fable/service/file/AdditionalFileService.java#L147`
* **Evidence & Failure Mechanism:**
  `Files.list(folderPath)` opens an OS `DirectoryStream` that must be closed explicitly. All three locations consume the stream without `try-with-resources`, leaking an open directory file descriptor on every invocation until garbage collection finalizes the underlying stream.
* **User / Live-App Impact:**
  Scanning large audiobook libraries with hundreds/thousands of folder-based audiobooks can accumulate open directory FDs and hit `ulimit -n` (`Too many open files` / `EMFILE`), breaking file I/O, DB sockets, and WatchService.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Wrap each `Files.list(folderPath)` call in `try (Stream<Path> stream = Files.list(folderPath)) { ... }`.
* **Regression & Side-Effect Check:**
  Zero behavioral change; purely resource cleanup.
* **Suggested Verification:**
  Static check (`grep -rn "Files.list("`) verifying every call site uses `try-with-resources`, plus existing unit tests for `FileFingerprint` and `AdditionalFileService`.

---

### `[C03-17]` `DuplicateDetectionService` Strips Non-ASCII Filenames (False Positives) & Skips Hyphen Normalization on ISBNs (False Negatives)
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW11)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/book/DuplicateDetectionService.java#L102-L116`, `#L308-L320`
* **Evidence & Failure Mechanism:**
  1. `findByFilename()` (line 313) normalizes filenames via `.replaceAll("[^a-z0-9\\s]", "")`, stripping all non-ASCII Unicode letters (Japanese, Korean, Chinese, Cyrillic, accented European characters). Unrelated books such as `ワンピース 01.cbz` and `ナルト 01.cbz` both reduce to `"01"` and are falsely grouped as duplicates! (By contrast, `PhysicalBookService.normalizeText()` at line 374 uses Unicode-aware `[^\\p{L}\\p{Nd}]+`.)
  2. `findByIsbn()` (lines 108-113) groups by `isbn13.trim()` without stripping hyphens/spaces (`replaceAll("[^0-9Xx]", "")`), missing duplicates when one book has `978-0-14-044913-6` and another has `9780140449136`.
* **User / Live-App Impact:**
  False-positive duplicate groups for non-English/manga libraries (risking accidental deletion during dedup cleanup) and missed ISBN duplicates.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Replace `[^a-z0-9\\s]` with `[^\\p{L}\\p{Nd}\\s]` in `findByFilename()` (using `Locale.ROOT`), and normalize ISBNs by stripping non-alphanumeric characters (`replaceAll("[^0-9Xx]", "").toUpperCase(Locale.ROOT)`) before converting ISBN-10 to ISBN-13 and grouping.
* **Regression & Side-Effect Check:**
  Purely read-only query/grouping logic; zero schema or migration impact.
* **Suggested Verification:**
  Unit tests in `DuplicateDetectionServiceTest` verifying distinct CJK/accented filenames with identical volume numbers are NOT grouped, and hyphenated vs unhyphenated ISBNs ARE grouped.

---
