# Audit Report — Chunk 03: Ingestion Pipeline, File Watchers, Bookdrop & Staging

* **Cycle ID:** `2026-12-26-v4.17.4`
* **Date:** `2026-12-26`
* **App Version / Commit:** `v4.17.4 / 61408234c`
* **Auditor Model:** `Research Subagent (Chunk 03)`
* **Scope Inspected:**
  * `fable-api/src/main/java/org/fable/service/monitoring/` (`LibraryWatchService`, `MonitoringRegistrationService`)
  * `fable-api/src/main/java/org/fable/service/watcher/` (`LibraryFileEventProcessor`, `BookFilePersistenceService`, `BookFileTransactionalHandler`, `PendingDeletionPool`)
  * `fable-api/src/main/java/org/fable/service/bookdrop/` (`BookdropMonitoringService`, `BookdropEventHandlerService`, `BookDropService`, `BookdropInboxService`, `BookdropMetadataService`, `BookdropMetadataHelper`, `BookdropBulkEditService`, `BookdropNotificationService`, `FilenamePatternExtractor`)
  * `fable-api/src/main/java/org/fable/service/upload/` (`FileUploadService`) & `controller/FileUploadController`, `controller/BookdropFileController`, `controller/AdditionalFileController`
  * `fable-api/src/main/java/org/fable/service/fileprocessor/` (`AbstractFileProcessor`, `CbxProcessor`, `EpubProcessor`, `PdfProcessor`, `AudiobookProcessor`, `Azw3Processor`, `MobiProcessor`, `Fb2Processor`, `BookFileProcessorRegistry`) & `util/UnrarHelper`, `util/ArchiveUtils`, `util/PathPatternResolver`
  * `fable-api/src/main/java/org/fable/service/file/` (`AdditionalFileService`, `FileFingerprint`, `FileMoveHelper`, `FileMoveService`, `FileMovingHelper`, `PathService`)
  * `fable-api/src/main/java/org/fable/service/book/` (`BookCreatorService`, `DuplicateDetectionService`, `BookFileAttachmentService`, `BookFileDetachmentService`, `PhysicalBookService`, `BookUpdateService`, `BookService` deletion/monitoring hooks)
  * `fable-api/src/main/java/org/fable/service/library/` (`LibraryProcessingService`, `LibraryHealthService`, `LibraryService`, `LibraryRescanHelper`, `FileAsBookProcessor`, `LibraryFileHelper`, `BookGroupingService`, `BookDeletionService`, `BookRestorationService`, `PersonalLibraryService`, `DirectoryTagService`, `DirectoryTagQueueService`, `DirectoryTagTaskStarter`, `DirectoryTreeService`)
  * End-to-end Staging lifecycle (`BookEntity`, `LibraryEntity`, `BookFileEntity`, `BookEventBroadcaster`, `BookUpdateAspect`, `KoboAutoShelfService`, `BookMetadataService`, `MetadataRefreshService`, `MetadataTaskService`, `LibraryRepository`, `BookRepository`, `BookFileRepository`, `BookAdditionalFileRepository`, `BookdropFileRepository`)

---

## 1. Executive Summary

* **Overall Health Rating:** `High Risk`
* **Findings Breakdown:** `P0: 3 | P1: 7 | P2: 7 | P3: 1`
* **High-Leverage Quick Wins (`⚡ QUICK WIN`):** `11`
* **Top 3 Takeaways:**
  1. **Live Library File Watching Is Broken by a Hibernate `LazyInitializationException` (`C03-01`), and Multiple Operations Permanently Kill or Corrupt Watch State (`C03-05`, `C03-06`):** `LibraryEntity.libraryPaths` is `@OneToMany` (default `FetchType.LAZY`), `LibraryRepository.findById()` has no `@EntityGraph`, and `LibraryFileEventProcessor.handleEvent()` executes on a background virtual thread without `@Transactional` — throwing `LazyInitializationException` on every watch event. Compounding this, NAS disconnect/reconnect never re-registers watches, deleting an additional file permanently unregisters its parent directory, and Bookdrop finalization / `LibraryService.createLibrary()` leave `libraryWatchStatus` and subfolder watches corrupted.
  2. **Security Isolation & Subprocess Stability Hazards (`C03-02`, `C03-03`, `C03-10`):** `FileUploadService.uploadFile()` lacks a `LibraryVisibilityService` check (allowing any `canUpload` user to upload into any library, including other users' personal sandboxes), `AdditionalFileController` allows cross-book file download/delete via mismatched `fileId`, and `UnrarHelper` drains stdout before `waitFor(timeout)` without `-p-` or stderr draining — allowing a single password-protected or corrupt RAR5/CBR archive to deadlock and hang library scanning indefinitely.
  3. **Staging Creation Is Consistently Enforced, but Staging Broadcasts, Kobo Auto-Shelf, and Crash/Partial-Copy Recovery Have Concrete Gaps (`C03-04`, `C03-07`, `C03-08`, `C03-11`):** Every book creation path (`BookCreatorService`, `PhysicalBookService`, `BookFileDetachmentService`) properly sets `staged = true`. However, newly staged books leak over WebSocket to non-editors and cross-library users (`BookDropService`, `MetadataRefreshService`, `BookEventBroadcaster`), `KoboAutoShelfService` fails on uncommitted `REQUIRES_NEW` rows in `FileAsBookProcessor` while adding still-staged/personal books to all Kobo users in `BookDropService`, and both watchers have partial-copy races (preserved `mtime`, unwatched Bookdrop subdirectories, 5s folder debounce without stability checks).

---

## 2. Top "Little Changes → Huge Wins" (`⚡ QUICK WIN`)

| ID | Title | Location (`file:line`) | Effort | Risk | Expected Payoff |
| :--- | :--- | :--- | :---: | :---: | :--- |
| `C03-QW1` | Fix `LazyInitializationException` killing live `LibraryFileEventProcessor` | `LibraryRepository.java:12` / `LibraryFileEventProcessor.java:150` | S | Low | Restores live file-watcher ingestion across all watched libraries |
| `C03-QW2` | Enforce `LibraryVisibilityService.isLibraryAccessible` in `FileUploadService.uploadFile()` | `FileUploadService.java:69` | S | Low | Closes cross-user / personal-sandbox upload isolation breach |
| `C03-QW3` | Fix `UnrarHelper` subprocess deadlock, unreachable timeouts, `-p-`, and zombie cleanup | `UnrarHelper.java:55-131` | S | Low | Eliminates permanent scan hangs on password-protected/corrupt RAR5/CBR files |
| `C03-QW4` | Fix `AdditionalFileController` / `AdditionalFileService` cross-book `fileId` IDOR | `AdditionalFileController.java:55-68` / `AdditionalFileService.java:57-140` | S | Low | Closes cross-book/cross-library file download & deletion IDOR |
| `C03-QW5` | Fix `LibraryProcessingService.rescanLibrary()` using wrong walker for `BOOK_PER_FOLDER` | `LibraryProcessingService.java:146` | S | Low | Prevents Rescan/Reconcile from destroying folder-based audiobooks in mixed folders |
| `C03-QW6` | Fix watch registration bugs in `AdditionalFileService`, `LibraryService`, `BookDropService`, `FileUploadService`, `LibraryWatchService` | `AdditionalFileService.java:71`, `LibraryService.java:176`, `BookDropService.java:291` | S | Low | Stops live file watching from silently dying after file deletes, new library creation, or Bookdrop finalize |
| `C03-QW7` | Stop staged/cross-library WebSocket leaks & fix `KoboAutoShelfService` transaction/staging timing | `BookDropService.java:465`, `BookEventBroadcaster.java:34`, `FileAsBookProcessor.java:146` | S | Low | Eliminates staged book leaks to non-editors and fixes broken Kobo auto-shelf |
| `C03-QW8` | Ingest directly in `FileUploadService.uploadFile()` when target library is unwatched | `FileUploadService.java:91` | S | Low | Uploaded books into unwatched libraries appear in Staging immediately instead of silently sitting on disk |
| `C03-QW9` | Close leaked `Files.list()` streams (`try-with-resources`) in 3 hot paths | `FileFingerprint.java:55`, `BookFileEntity.java:127`, `AdditionalFileService.java:147` | S | Low | Eliminates directory file-descriptor leaks during audiobook scans/downloads |
| `C03-QW10` | Fix `PendingDeletionPool` payload mismatch, null-hash NPE, supplementary file count, & consumer thread shutdown | `PendingDeletionPool.java:200-217`, `BookFileTransactionalHandler.java:80`, `LibraryFileEventProcessor.java:57` | S | Low | Prevents NPEs, orphaned fileless books, bad WS payloads, and unclean shutdowns |
| `C03-QW11` | Cap 7z/RAR cover extraction memory & fix `DuplicateDetectionService` Unicode/ISBN normalization | `CbxProcessor.java:188`, `DuplicateDetectionService.java:108,313` | S | Low | Prevents OOM on malformed CB7/CBR archives and fixes false-positive/false-negative duplicate detection |

---

## 3. Detailed Findings

### `[C03-01]` Live File Watcher Throws `LazyInitializationException` on Every Event (Detached `LibraryEntity.libraryPaths`)
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW1)`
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

### `[C03-04]` Partial File Write / In-Flight Copy Race Conditions Across Library Watcher, Bookdrop Watcher, and Uploads
* **Severity:** `P1`
* **Quick Win:** `No` *(requires coordinated debounce/stability refactor across 4 files)*
* **Location:** `fable-api/src/main/java/org/fable/service/watcher/LibraryFileEventProcessor.java#L85-L129`, `#L198-L247`, `#L527-L557`; `fable-api/src/main/java/org/fable/service/bookdrop/BookdropMonitoringService.java#L216-L234`; `fable-api/src/main/java/org/fable/service/bookdrop/BookdropEventHandlerService.java#L133-L137`, `#L191-L225`; `fable-api/src/main/java/org/fable/service/bookdrop/BookDropService.java#L408-L420`; `fable-api/src/main/java/org/fable/service/upload/FileUploadService.java#L80-L91`, `#L226-L233`
* **Evidence & Failure Mechanism:**
  1. **Preserved-`mtime` bypass in `LibraryFileEventProcessor.checkStability()` (lines 527-557):** Schedules at delay `0ms` and checks *only* `System.currentTimeMillis() - Files.getLastModifiedTime(path).toMillis() < 3000`. Copies preserving source timestamps (`cp -p`, `rsync -a`, SMB/NAS clients, archive extractors) report an old `mtime`, so `msSinceMod >> 3000ms` immediately on `ENTRY_CREATE`, causing Fable to ingest a 0-byte or half-written file.
  2. **Zero stability check on files inside newly created folders (`LibraryFileEventProcessor.handleFolderCreate()`, lines 85-123, 198-247):** `LibraryWatchService` watches only `ENTRY_CREATE` and `ENTRY_DELETE` (not `ENTRY_MODIFY`). When a large CBZ/audiobook is created inside a newly created folder, no more watch events fire while bytes stream in. After `FOLDER_CREATE_DEBOUNCE_MS` (5 seconds), `handleFolderCreate` immediately walks and ingests all files with no stability check — reading half-written files.
  3. **Nested Bookdrop folder race (`BookdropMonitoringService.processEvents()`, lines 216-225):** `BookdropMonitoringService` only registers `WatchService` on the root inbox, never subdirectories. When a folder is copied into `/bookdrop`, `ENTRY_CREATE` runs a single immediate `Files.walk(fullPath)` while the folder is still empty/copying; files written into that folder moments later are never detected.
  4. **Bookdrop 30s stability timeout permanently drops large files (`BookdropEventHandlerService`, lines 133-137, 191-225):** `waitForFileStability()` blocks the single `BookdropFileProcessor` thread for up to 30s (`STABILITY_MAX_WAIT_MS`). If a large audiobook/comic takes >30s to copy over LAN/NAS, `processFile()` returns early and **never re-enqueues** the file (and `ENTRY_MODIFY` isn't watched), stranding it in `/bookdrop` until manual rescan/restart.
  5. **Non-atomic cross-filesystem moves (`BookDropService.performFileMove` lines 415-420; `FileUploadService` lines 80-91, 226-233):** Temp files are created via `Files.createTempFile()` in container `/tmp` and moved to `/books` or `/bookdrop` (separate mount), forcing non-atomic copy+delete (and double-copying in `BookDropService`: `source -> /tmp -> target`) which triggers `ENTRY_CREATE` mid-copy.
* **User / Live-App Impact:**
  Corrupt/truncated archive parsing, missing covers, wrong partial-MD5 hashes (breaking move detection), missed books in nested Bookdrop folders, and permanently skipped large Bookdrop transfers.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Unify file stability checking on **consecutive unchanged `(size > 0, mtime)` polls** across both watchers (including before `handleFolderCreate` processes files), using non-blocking re-scheduling rather than blocking a single worker thread for 30s (and re-enqueuing with backoff instead of permanently dropping on slow copies).
  2. Register newly created subdirectories recursively in `BookdropMonitoringService` (or debounce folder scans as `LibraryFileEventProcessor` does, plus stability checks).
  3. Stage temp files in the target filesystem directory (e.g., `.fable-upload-*.tmp` ignored by `FileUtils.shouldIgnore`) so `Files.move(..., ATOMIC_MOVE)` is truly atomic on the same mount, and avoid the redundant `source -> /tmp -> target` copy in `BookDropService.performFileMove()`.
* **Regression & Side-Effect Check:**
  Ensure `FileUtils.shouldIgnore()` skips `.tmp` / hidden staging files so watchers ignore temp writes until the atomic rename completes.
* **Suggested Verification:**
  Integration test simulating a slow streaming write (including preserved old `mtime`) into both a watched library folder and Bookdrop subfolder; assert ingestion waits until size stabilizes and completes with exact final hash.

---

### `[C03-05]` NAS / Mount Disconnect Recovery Gaps & Multi-Path Partial-Unmount Book Deletion Hazard
* **Severity:** `P1`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/library/LibraryHealthService.java#L75-L157`, `fable-api/src/main/java/org/fable/service/monitoring/LibraryWatchService.java#L92-L96`, `#L112-L130`, `fable-api/src/main/java/org/fable/service/library/LibraryProcessingService.java#L146-L162`
* **Evidence & Failure Mechanism:**
  1. **No watch recovery after mount outage or slow boot:** At startup, `LibraryWatchService.registerLibrary()` (line 117) skips any path where `Files.isDirectory(rootPath)` is `false`. During runtime, if a NAS/NFS/SMB mount drops and invalidates a `WatchKey`, `LibraryWatchService.pollLoop()` (lines 92-96) calls `unregisterRecursive(directory)`. Later, when `LibraryHealthService.evaluateHealth()` detects the mount has recovered (`accessible` transitions from `false` to `true`), it only clears `reportedInaccessiblePathKeys` and sends a WebSocket health update — it **never re-registers `LibraryWatchService` watches** for that library or schedules a catch-up scan.
  2. **Multi-path partial-unmount data loss in `LibraryProcessingService.rescanLibrary()` (lines 146-160):** The empty-directory safety check evaluates `if (existingBookCount > 0 && allLibraryFiles.isEmpty())` across the **combined** `allLibraryFiles` list of *all* `LibraryPathEntity` roots in a library. If a library has two mounted paths (e.g., `/books/nas1` and `/books/nas2`) and `/books/nas2` unmounts to an empty stub directory, `allLibraryFiles` still contains files from `/books/nas1`, so the guard passes and `detectDeletedBookIds()` + `bookDeletionService.processDeletedLibraryFiles()` **permanently deletes all DB book records and cover directories for `/books/nas2`**.
  3. **Empty stub mount undetected in `LibraryHealthService.isPathAccessibleOnDisk()` (lines 95-103):** Checks only `Files.exists && Files.isDirectory && Files.isReadable`, which returns `true` when Docker leaves an empty mount-point directory behind after an unmounted NAS share.
* **User / Live-App Impact:**
  After any NAS reboot or slow container-boot mount, live file watching stays permanently dead until Fable is restarted. Worse, triggering a Rescan/Reconcile while one of multiple library mount paths has dropped to an empty directory permanently wipes all book records, reading progress, and covers for that mount.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `LibraryHealthService.refreshAndBroadcast()`, track per-path health transitions; when a path on a `watch = true` library transitions `false -> true` (or when `LibraryWatchService` has no active root watch for an accessible `watch = true` path), re-register `LibraryWatchService.registerLibraryPaths(libraryId, path)` (and restore `libraryWatchStatus`) plus optionally trigger `scanLibraryDirectoriesForNewFiles`.
  2. In `LibraryProcessingService.rescanLibrary()`, perform the `existingBookCount > 0 && pathFiles.isEmpty()` offline-mount guard **per `LibraryPathEntity`** rather than across the library-wide union.
* **Regression & Side-Effect Check:**
  Ensure intentionally emptying the very last book from a library path still works via normal UI deletion (which removes the DB row directly), whereas `rescanLibrary()` refuses bulk-wiping an entire non-empty path that suddenly contains 0 files.
* **Suggested Verification:**
  Unit test `rescanLibrary()` with a 2-path library where Path 1 has books and Path 2 returns 0 files while DB has active books under Path 2; assert `LIBRARY_PATH_NOT_ACCESSIBLE` is thrown and 0 books are deleted. Test `LibraryHealthService` transitioning a path `false -> true` and asserting watch re-registration.

---

### `[C03-06]` Five Watch-Lifecycle Bugs Silently Kill or Corrupt `LibraryWatchService` Monitoring State
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW6)`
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

### `[C03-09]` Outer `@Transactional` Holding Connections Across Entire Library Scans & Wrapping Inner `REQUIRES_NEW` Risks Self-Deadlock / Pool Starvation
* **Severity:** `P1`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/library/LibraryProcessingService.java#L60`, `#L76`, `#L97`, `#L118`, `#L139`; `fable-api/src/main/java/org/fable/service/library/FileAsBookProcessor.java#L117`; `fable-api/src/main/java/org/fable/service/library/BookDeletionService.java#L48`, `#L61`, `#L83`, `#L104`; `fable-api/src/main/java/org/fable/service/library/BookRestorationService.java#L31`; `fable-api/src/main/java/org/fable/service/watcher/BookFileTransactionalHandler.java#L47`
* **Evidence & Failure Mechanism:**
  1. `LibraryProcessingService.processLibrary()`, `processLibraryPaths()`, `scanLibraryDirectoriesForNewFiles()`, `scanLibraryForNewFiles()`, and `rescanLibrary()` are all `@Transactional` at the method level.
  2. Each holds a HikariCP DB connection open across the entire filesystem walk (`Files.walkFileTree`), physical sidecar parsing, cover extraction/PDF rendering, and per-book import loop (which can run for many minutes).
  3. Inside that outer transaction, they invoke `@Transactional(propagation = REQUIRES_NEW)` methods on `BookDeletionService`, `BookRestorationService`, and `FileAsBookProcessor.processGroupTransactionally()` (and from there `KoboAutoShelfService` — up to **3 simultaneous connections per single scan thread**, out of `maximum-pool-size: 20` with `connection-timeout: 10000ms`!).
  4. In `rescanLibrary()`, the outer transaction can hold uncommitted locks/snapshots while `REQUIRES_NEW` transactions mutate the same `book` / `book_file` tables on separate DB connections on the same thread — a classic MariaDB self-deadlock / `Lock wait timeout exceeded` pattern.
  5. Similarly, `BookFileTransactionalHandler.handleNewBookFile()` (`@Transactional`) calls `libraryProcessingService.processLibraryFiles()` -> `REQUIRES_NEW` while holding an outer transaction open across hashing and file processing.
* **User / Live-App Impact:**
  Under large library rescans or concurrent scans + user browsing, HikariCP connections can be starved (`SQLTransientConnectionException: Connection is not available, request timed out after 10000ms`) or hit MariaDB lock wait timeouts, failing library imports mid-run.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Remove class/method-level `@Transactional` from the long-running orchestration methods in `LibraryProcessingService` (`processLibrary`, `scanLibraryForNewFiles`, `rescanLibrary`, etc.). Instead, use short `TransactionTemplate` units strictly for DB reads/writes (keeping filesystem walking, archive extraction, and cover rendering completely outside DB transactions).
* **Regression & Side-Effect Check:**
  Because `rescanLibrary()` currently accesses `libraryEntity.getBookEntities()` and `libraryEntity.getLibraryPaths()` lazily, replace those accesses with explicit repository queries (`findWithPathsById`, `findAllByLibraryIdWithFiles`) before removing the outer `@Transactional`.
* **Suggested Verification:**
  Integration test with `hikari.maximum-pool-size=2` running `rescanLibrary()` with deletions + restorations + new book imports simultaneously; assert zero connection timeouts or lock wait errors.

---

### `[C03-10]` Cross-Book IDOR on Additional File Download/Delete & Unbounded Heap ZIP OOM in `AdditionalFileService`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW4)` *(for the IDOR; streaming ZIP is also S/Low)*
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

### `[C03-11]` Bookdrop Crash/Restart & Operational Gaps: Half-Created Rows, Prefix-Collision DB Wipe, Ignored `OVERFLOW`, & Pause-Counter Race
* **Severity:** `P2`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/bookdrop/BookdropEventHandlerService.java#L45`, `#L140-L189`, `#L227-L288`; `fable-api/src/main/java/org/fable/repository/BookdropFileRepository.java#L48-L50`; `fable-api/src/main/java/org/fable/service/bookdrop/BookdropMonitoringService.java#L118-L147`, `#L206-L209`, `#L283-L315`; `fable-api/src/main/java/org/fable/service/bookdrop/BookDropService.java#L135-L176`, `#L352-L355`
* **Evidence & Failure Mechanism:**
  1. **Crash mid-processing leaves permanently broken Bookdrop row:** `BookdropEventHandlerService.processFile()` saves `BookdropFileEntity` with `originalMetadata = null` (line 152) *before* extracting metadata in `attachInitialMetadata()` (line 155). If the app crashes/restarts between lines 152 and 155, `BookdropMonitoringService.scanRoot()` (lines 304-311) sees `filePath` already exists in DB and skips it forever. Later, `BookDropService.prepareFileProcessingContext()` (line 354) calls `objectMapper.readValue(fileEntity.getOriginalMetadata(), BookMetadata.class)` on `null`, permanently failing finalization. Additionally, in-memory `scheduledRetries` (line 45) are lost on restart with no startup sweep for `PENDING_REVIEW` rows missing `originalMetadata` or `fetchedMetadata`.
  2. **Prefix-collision DB deletion (`BookdropEventHandlerService.java:183` & `BookdropFileRepository.java:49`):** `deleteAllByFilePathStartingWith(deletedPath)` executes `DELETE FROM BookdropFileEntity f WHERE f.filePath LIKE CONCAT(:prefix, '%')` without matching either exact path (`= :prefix`) or directory child (`LIKE CONCAT(:prefix, '/%')`). Deleting `/bookdrop/Dune` or `/bookdrop/Book` wipes DB records for `/bookdrop/Dune 2.epub` or `/bookdrop/Book_v2.epub` even though those files remain on disk.
  3. **Ignored `OVERFLOW` event (`BookdropMonitoringService.java:206-209`):** Logs a warning and `continue`s without rescanning `root`, silently losing files dropped during burst copies.
  4. **Concurrent pause/resume race (`BookdropMonitoringService.java:118-147`):** `paused` is a single boolean rather than a reference count (`AtomicInteger`). When User A and User B concurrently run `finalizeImport()` or `discardSelectedFiles()`, whichever finishes first calls `resumeMonitoring()` while the other is still moving/deleting files.
* **User / Live-App Impact:**
  Unfinalizable Bookdrop rows after container restarts, accidental disappearance of similarly-named Bookdrop items on delete, missed files during bulk Bookdrop drops, and duplicate watcher events during concurrent user finalization.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. On startup (`scanExistingBookdropFiles`), also query `BookdropFileEntity` rows with `originalMetadata IS NULL` (re-run `attachInitialMetadata`) and `status = PENDING_REVIEW AND fetchedMetadata IS NULL` (when `metadataDownloadOnBookdrop` is enabled, schedule retry).
  2. Change `BookdropFileRepository.deleteAllByFilePathStartingWith` to `WHERE f.filePath = :path OR f.filePath LIKE CONCAT(:path, '/%')`.
  3. On `OVERFLOW` in `BookdropMonitoringService`, call `scanRoot(root)`.
  4. Replace `boolean paused` with an `AtomicInteger pauseDepth` (increment on pause, resume only when decremented to 0).
* **Regression & Side-Effect Check:**
  Ensure `deleteAllByFilePathStartingWith` escapes `%`/`_` wildcards or uses `LOCATE` / `SUBSTRING` so filenames containing `_` or `%` don't cause false wildcard matches.
* **Suggested Verification:**
  Unit tests for prefix-collision delete (`/bookdrop/foo` vs `/bookdrop/foo2.epub`), nested pause/resume depth, and startup recovery of rows with `originalMetadata == null`.

---

### `[C03-12]` `FileUploadService.uploadFile()` Silently Fails to Ingest Books into Unwatched Libraries
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW8)`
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

### `[C03-16]` `BookFileAttachmentService` & `BookFileDetachmentService` Data-Integrity Edge Cases
* **Severity:** `P2`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/book/BookFileAttachmentService.java#L127-L137`, `#L253-L347`; `fable-api/src/main/java/org/fable/service/book/BookFileDetachmentService.java#L63-L106`
* **Evidence & Failure Mechanism:**
  1. **No filesystem rollback on partial move failure (`BookFileAttachmentService.attachWithFileMove()`, lines 253-325):** Calls `Files.move(sourceFilePath, destinationPath)` directly inside `@Transactional` without tracking moved files for rollback. If attaching 3 source books fails on book #2 (e.g., I/O error), Spring rolls back the DB transaction while book #1's file stays moved on disk — leaving DB paths out of sync with disk. Also unconditionally calls `registerSpecificPath()` in `finally` (line 340) even on unwatched libraries.
  2. **`../` path traversal in `fileSubPath` across multi-root libraries (`BookFileAttachmentService.attachWithoutFileMove()`, lines 127-137):** When `sourceBook` and `targetBook` are on different `LibraryPathEntity` roots of the same library, `targetLibraryRoot.relativize(fileDir)` stores a `../otherRoot/...` string in `fileSubPath`, breaking watcher/rescan path matching (where `FileUtils.getRelativeSubPath` never produces `../`).
  3. **Detaching a supplementary file creates a bookless `BookEntity` (`BookFileDetachmentService.detachBookFile()`, lines 63-106):** Line 63 only validates `bookFormatCount` when `targetFile.isBookFormat()` is `true`; detaching a supplementary (`isBookFormat = false`) file creates a brand-new `BookEntity` with zero book-format files (which `rescanLibrary()`'s `detectUnexpectedFilelessBookIds()` or readers cannot handle properly).
* **User / Live-App Impact:**
  Orphaned/broken book file links on partial attach failures, broken rescan matching on multi-root library attaches, and invalid supplementary-only books created by detach.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Track completed `(source, destination)` moves in `attachWithFileMove()` and roll them back in `catch` on failure; only re-register monitoring when `targetBook.getLibrary().isWatch()`.
  2. Reject `attachWithoutFileMove()` when `sourceBook.getLibraryPath()` differs from `targetBook.getLibraryPath()` (require `moveFiles = true`), or validate `!newSubPath.startsWith("..")`.
  3. Reject detaching non-book (`!targetFile.isBookFormat()`) files in `BookFileDetachmentService.detachBookFile()`.
* **Regression & Side-Effect Check:**
  Verify UI only offers "Detach" on book-format files or displays a clear error if attempted on supplementary files.
* **Suggested Verification:**
  Unit tests covering: (a) rollback when second `Files.move` fails in `attachWithFileMove`; (b) rejecting cross-root `attachWithoutFileMove`; (c) rejecting supplementary file detachment.

---

### `[C03-17]` `DuplicateDetectionService` Strips Non-ASCII Filenames (False Positives) & Skips Hyphen Normalization on ISBNs (False Negatives)
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C03-QW11)`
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

### `[C03-18]` Minor Resource Hygiene & Dead Code in Ingestion Processors and Bookdrop
* **Severity:** `P3`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/book/BookCreatorService.java#L37`, `#L221-L234`; `fable-api/src/main/java/org/fable/service/fileprocessor/Azw3Processor.java#L145-L154`; `fable-api/src/main/java/org/fable/service/fileprocessor/MobiProcessor.java#L146-L155`; `fable-api/src/main/java/org/fable/service/fileprocessor/Fb2Processor.java#L141-L150`; `fable-api/src/main/java/org/fable/service/bookdrop/BookdropMonitoringService.java#L235-L240`; `fable-api/src/main/java/org/fable/service/bookdrop/BookdropEventHandlerService.java#L168-L171`
* **Evidence & Failure Mechanism:**
  1. `BookCreatorService.pendingComicMetadata` (`ConcurrentHashMap<Long, ComicMetadata>`) entries are never evicted if an exception occurs between `CbxProcessor.saveComicMetadata()` and `BookCreatorService.saveConnections()`.
  2. `Azw3Processor`, `MobiProcessor`, and `Fb2Processor` do not call `originalImage.flush()` after `fileService.saveCoverImages(originalImage, bookId)` (unlike `EpubProcessor`, `PdfProcessor`, `CbxProcessor`).
  3. `BookdropMonitoringService.java:236` calls `if (Files.isDirectory(fullPath))` on an `ENTRY_DELETE` event, which is always `false` for an already-deleted path.
  4. `BookdropEventHandlerService.java:168-171` contains an empty `if (fileQueue.isEmpty()) {} else {}` block and an unused `int queueSize = fileQueue.size()` at line 140.
* **User / Live-App Impact:**
  Negligible day-to-day impact; minor memory accumulation on failed comic imports and noisy dead branches.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Clear `pendingComicMetadata` in a `finally` block in `AbstractFileProcessor.createAndMapBook()`, add `try { ... } finally { originalImage.flush(); }` in the 3 ebook processors, and prune the dead branches in Bookdrop.
* **Regression & Side-Effect Check:**
  None.
* **Suggested Verification:**
  Existing unit test suites for processors and bookdrop.

---

## 4. Areas Verified Clean (No Issues Found)

* **Staging creation invariants (`BookCreatorService.java:111`, `PhysicalBookService.java:78`, `BookFileDetachmentService.java:85`):** Verified all book creation entrypoints across file scans, watcher, Bookdrop finalize, physical book creation/sidecars, and file detachment set `staged(true)`. (`BookUpdateService.java:353,382` `new BookEntity()` instances were verified to be ID-only JPA stubs for `UserBookProgressEntity`, not book inserts.)
* **`BookUpdateService.releaseFromStaging()` & `stageForReview()` (`BookUpdateService.java:147-218`):** Properly enforce `ADMIN` or `CAN_EDIT_METADATA` permission and `libraryVisibilityService.getAccessibleLibraryIds(user)` before transitioning `staged` state, and cleanly reject stale `FETCHED` metadata proposals on release.
* **`PathService.java`:** Properly normalizes paths, resolves symlinks via `toRealPath()` before applying OS denylist checks, and enforces non-admin path jailing to `/books/_users/{id}` + assigned library paths.
* **`FilenamePatternExtractor.java`:** Properly guards against ReDoS via 500-char pattern cap, `Pattern.quote()` on literal segments, 5-second timeout in a dedicated daemon `ExecutorService`, and graceful `@PreDestroy` shutdown.
* **`FileMoveService.java` & `FileMoveHelper.java`:** Uses backup temp moves, commits files before DB updates, rolls back disk moves if DB update fails, protects library roots with `Files.isSameFile` during empty parent directory cleanup, and checks `!Files.isSymbolicLink` before recursive directory cleanup.
* **`PathPatternResolver.java`:** Strips path separators (`/\:*?"<>|`) and control characters in `sanitize()`, strips trailing dots on non-folder directory components, and enforces UTF-8 byte-length truncation for filesystem safety.
* **`DirectoryTagQueueService.java` & `DirectoryTagService.java`:** Thread-safe synchronized coalescing queue and chunked idempotent tagging with cancellation checks.
* **`BookdropInboxService.java`:** Safely creates `.ignore` inside personal `/books/_users/{id}/bookdrop` inboxes so library scans do not ingest personal Bookdrop files, and enforces admin-vs-owner scoping in `BookDropService.resolveScopedFileIds()` and `BookdropMetadataHelper`.

---

## 5. Deferred / Out-of-Scope Observations

* **→ Hand off to Chunk 01 (Security & Multi-User Isolation):** Verify `AdditionalFileController` (`C03-10`) and `FileUploadController` (`C03-02`) alongside all other controllers for missing `@CheckBookAccess` / `LibraryVisibilityService` / `fileId`-to-`bookId` ownership checks. Also verify `BookdropFileController` endpoints for any additional scope checks.
* **→ Hand off to Chunk 02 (DB / JPA / Hibernate):** Audit all `@OneToMany` / `@ManyToMany` lazy collections on `LibraryEntity` (`libraryPaths`, `bookEntities`, `users`) and `BookEntity` (`bookFiles`, `metadata`) across background threads and non-HTTP tasks (`C03-01`), as well as `spring.jpa.open-in-view` (currently defaulting to `true`) masking lazy-load bugs in HTTP controllers like `DirectoryTreeService` and `BookDropService`.
* **→ Hand off to Chunk 04 (Metadata Engine & Scrapers):** `BookdropMetadataService.attachInitialMetadata()` is `@Transactional` while executing file I/O, OCR/ISBN discovery, and cover extraction (`BookdropMetadataService.java:53-84`), holding a DB connection during slow I/O. Also inspect `CbxMetadataExtractor`, `EpubMetadataExtractor`, `PdfMetadataExtractor`, and `AudiobookMetadataExtractor` for archive/temp-file safety.
* **→ Hand off to Chunk 05 (External Reader Protocols & Streaming):** `KoboAutoShelfService` (`C03-07`) and `CbxConversionService` / `CbxReaderService` (which also call `UnrarHelper` per `C03-03`) should be verified end-to-end for staging visibility filtering and streaming memory bounds (`AdditionalFileService.downloadFolderAsZip` OOM in `C03-10`).
* **→ Hand off to Chunk 11 (Infra, Docker & Resilience):** `BookdropEventHandlerService` (`C03-11`) and `LibraryHealthService` (`C03-05`) startup/outage recovery hooks should be reviewed alongside `entrypoint.sh`, container volume mount health, and scheduled cron recovery tasks.
* **→ Hand off to Chunk 12 (Test Suite Blind Spots):** `LibraryFileEventProcessorTest` mocked `LibraryRepository.findById()` with an eager in-memory `List`, completely masking the P0 `LazyInitializationException` (`C03-01`). Add real Spring Data JPA / Hibernate integration tests for background watcher and scan paths.
