# Quick Win + Pure Win Filter — Chunk 12: Test Suite Blind Spots

* **Cycle ID:** `2026-12-26-v4.17.4` (`v4.17.4 / 61408234c`)
* **Source Report:** [chunk-12-rollup-and-quick-wins.md](../chunk-12-rollup-and-quick-wins.md)
* **Included:** `6` findings (`P0: 0 | P1: 2 | P2: 4 | P3: 0`)
* **Filter Criteria:** `Quick Win = Yes (Effort S, Risk Low, Payoff High)` **AND** `Tradeoff Verdict = Pure Win` (zero speed, access, or UX sacrifice; deduplicated).

## Quick Index

| ID | Severity | Title |
| :--- | :---: | :--- |
| `C12-02` | `P1` | Over-Mocking JPA Entities & H2-Only Repository Tests Hid Hibernate 7 Detachment, Lazy-Load, and Pagination Crashes |
| `C12-04` | `P1` | Missing Destructive-Guard, Atomicity, Path-Traversal, Lock-Preservation & Subprocess-Timeout Tests in File Writers and Sidecar Backup |
| `C12-05` | `P2` | Zero Frontend Logout Cache-Reset Tests & Missing RxJS Cancellation / Lifecycle Round-Trip / Double-Call Edge Tests |
| `C12-06` | `P2` | Combinatorial & Method-Coverage Blind Spots in `OidcAuthServiceTest`, `KomgaServiceTest`, `Kobo*` & `TaskServiceTest` |
| `C12-07` | `P2` | AI Sidecar Test Blind Spots: 14 `ai-search` Test Modules Never Run in CI, Zero `ai-panel` Tests & False-Passing Compression/Reflection Assertions |
| `C12-08` | `P2` | Zero i18n Key-Parity Tests, Zero Specs for `bookdrop`/`notebook`/`stats`, & 40s+ `Thread.sleep(8000)` Debt in Watcher Tests |

---

### `[C12-02]` Over-Mocking JPA Entities & H2-Only Repository Tests Hid Hibernate 7 Detachment, Lazy-Load, and Pagination Crashes
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` *(adding 3 targeted regression tests to existing `BookRepositorySummaryMetadataDataJpaTest` is `S`)*
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-api/src/test/java/org/fable/service/watcher/LibraryFileEventProcessorTest.java#L63-L74`
  * `fable-api/src/test/java/org/fable/repository/BookRepositorySummaryMetadataDataJpaTest.java#L38-L128`
  * `fable-api/src/test/java/org/fable/repository/BookOpdsRepositoryDataJpaTest.java#L31-L50`
* **What the User Actually Sees / Feels:**
  Users experience sudden `500` errors on Staging release, comic rescans, review refresh, and Komga browsing—or broken live file watching—even when every backend unit test passes.
* **Speed / Usability / Access Tradeoff:**
  `Pure Win` — zero runtime app impact, and adding 4 tests into the *already-booted* `BookRepositorySummaryMetadataDataJpaTest` adds < 1 second to Gradle test execution.
* **Evidence & Failure Mechanism:**
  1. **Mocked Eager Collections Hid P0 Live Watcher Crash (`C03-01`):** In `LibraryFileEventProcessorTest.java#L63-L74`, `setUp()` builds an in-memory `LibraryEntity` with `libraryPaths(List.of(libraryPath))` and stubs `when(libraryRepository.findById(1L)).thenReturn(Optional.of(library))`. Because Mockito returns an eager Java `List` instead of a detached Hibernate lazy proxy, the test never failed even though `LibraryFileEventProcessor` throws `LazyInitializationException` on every real file-watcher event.
  2. **Incomplete `clearAutomatically` Regression Coverage Hid P1 Crashes (`C02-01`, `C02-02`):** `BookRepositorySummaryMetadataDataJpaTest.java#L105-L128` explicitly tests that `proposalRepository.updateStatusByBookIdsAndStatus()` keeps `entityManager.contains(book) == true`—proving the team previously hit a Hibernate 7 detachment bug—yet no equivalent test was added for `ComicCharacterRepository.deleteOrphaned()` (+3 sibling repos) or `BookReviewRepository.deleteByBookId()`, both of which still set `clearAutomatically = true`.
  3. **Zero JPA Coverage for Paginated `@EntityGraph` Queries (`C02-03`) & H2 Dialect Drift:** Only 5 of 234 tests exercise JPA repositories, and 4 of those 5 run on H2 (`H2Dialect`, `spring.flyway.enabled=false`, `ddl-auto=create-drop`). Neither `KomgaService.getAllBooks()` (`BookRepository.findAllWithMetadataByLibraryId(Pageable)` under `fail_on_pagination_over_collection_fetch: true`) nor `BookRepository.findAllGridSummaryByIds` (missing `metadata.comicMetadata` N+1, `C02-07`) has a query-count / pagination assertion.
* **User / Live-App Impact:**
  Hibernate 7 runtime exceptions (`LazyInitializationException`, `IllegalSelectQueryException`) and 100-query N+1 storms pass CI green and only explode against real MariaDB sessions in production.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Extend `BookRepositorySummaryMetadataDataJpaTest` to cover: (1) `LibraryRepository.findByIdWithPaths()` outside a transaction, (2) `Comic*Repository.deleteOrphaned()` and `BookReviewRepository.deleteByBookId()` preserving `entityManager.contains(book)`, (3) `BookRepository` paginated Komga queries under `fail_on_pagination_over_collection_fetch=true`, and (4) `Hibernate.isPropertyInitialized(book.getMetadata(), "comicMetadata")` in `findAllGridSummaryByIds`.
* **Regression & Side-Effect Check:**
  Test-only; verify `BookRepositorySummaryMetadataDataJpaTest` explicitly enables `hibernate.query.fail_on_pagination_over_collection_fetch=true`.
* **Suggested Verification:**
  Run `./gradlew test --tests "*DataJpaTest*"`.

---

### `[C12-04]` Missing Destructive-Guard, Atomicity, Path-Traversal, Lock-Preservation & Subprocess-Timeout Tests in File Writers and Sidecar Backup
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-api/src/test/java/org/fable/service/metadata/sidecar/SidecarServiceTest.java#L144-L169`
  * `fable-api/src/test/java/org/fable/service/metadata/writer/EpubMetadataWriterTest.java#L90-L535`
  * `fable-api/src/test/java/org/fable/service/metadata/writer/PdfMetadataWriterTest.java#L75-L400`
  * `fable-api/src/test/java/org/fable/util/UnrarHelperIntegrationTest.java#L20-L89`
* **What the User Actually Sees / Feels:**
  Invisible until disaster strikes—a NAS disconnect wipes a library during sidecar backup, a RAR5 comic hangs scans forever, or PDF metadata writes erase locked fields—with no test catching regressions.
* **Speed / Usability / Access Tradeoff:**
  `Pure Win` — zero runtime app cost; `@TempDir` unit tests execute in milliseconds.
* **Evidence & Failure Mechanism:**
  1. `SidecarServiceTest.java#L144-L169` asserts `backupLibrarySidecars_prunesMissingBooksAndReportsPrunedCount()` with 1 active + 1 missing book, never testing the NAS-disconnect scenario where the library root is offline or 100% of books report `missingSource` (`C04-01`, P0).
  2. Across `EpubMetadataWriterTest.java`, `PdfMetadataWriterTest.java`, and `CbxMetadataWriterTest.java`, there are **zero** tests for: (a) locked field preservation (`*Locked = true` — hid `C04-06`, P1), (b) malformed OPF `full-path` / cover `href` containing `../../` (`C04-03`, P0), (c) crash/IOException mid-write preserving the original file intact (`C04-02`, P0), or (d) temp-directory cleanup on RAR rewrite (`C04-08`, P1).
  3. `UnrarHelperIntegrationTest.java#L20-L25` silently skips all tests via `assumeThat(UnrarHelper.isAvailable())` when `unrar` is absent in CI, and only tests a tiny 4-file fixture—never testing password-protected RAR prompts (`-p-`), >64 KB stderr/stdout pipe saturation, or hung process termination (`C03-03`, P0).
* **User / Live-App Impact:**
  File-destructive P0 bugs (full-library hard-deletion on NAS drop, non-atomic book truncation, EPUB arbitrary file overwrite, permanent RAR scan hangs) had zero automated guardrails.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add four focused test cases alongside Wave 1/2 fixes: (1) `SidecarServiceTest` verifying zero deletions when library mount is unhealthy / mass-missing threshold trips, (2) `EpubMetadataWriterTest` asserting `../../evil` OPF/cover traversal throws without touching outside files, (3) `PdfMetadataWriterTest` asserting locked fields survive metadata writes, and (4) a unit test in `UnrarHelperTest` using a mock/stub script emitting >128 KB stderr or hanging past timeout.
* **Regression & Side-Effect Check:**
  Test-only; use `@TempDir` exclusively so no host files are touched.
* **Suggested Verification:**
  `./gradlew test --tests "*SidecarServiceTest*" --tests "*MetadataWriterTest*" --tests "*UnrarHelper*"`.

---

### `[C12-05]` Zero Frontend Logout Cache-Reset Tests & Missing RxJS Cancellation / Lifecycle Round-Trip / Double-Call Edge Tests
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/core/custom-reuse-strategy.ts` (**`0` `.spec.ts` files**)
  * `fable-ui/src/app/core/security/guards/{bookdrop,library-stats,manage-library,user-stats}.guard.ts` (**`0` `.spec.ts` files**)
  * `fable-ui/src/app/core/security/auth-interceptor.service.spec.ts#L25-L70` & `auth.guard.spec.ts#L95-L120`
  * `fable-ui/src/app/core/services/tablet-navigation-gestures.service.spec.ts#L88-L96`
  * `fable-ui/src/app/shared/util/visual-viewport.util.spec.ts#L62-L72`
* **What the User Actually Sees / Feels:**
  Regressions like dead tablet gestures after exiting a reader, locked pinch-zoom on boot, stuck auth refresh spinners, and `/dashboard` reload bounces slip past existing specs that only test single-call happy paths.
* **Speed / Usability / Access Tradeoff:**
  `Pure Win` — zero runtime app impact; all 5 specs run in < 500ms in Vitest.
* **Evidence & Failure Mechanism:**
  1. **Zero Logout Reset Coverage (`C07-01`, `C07-02`, P0):** Zero specs under `features/book/service/` or `shared/service/` test `forceLogout` / `token$ === null` clearing `PagedBookBrowserStateService`, `PagedGridPilotService`, `ShelfService`, or `CustomReuseStrategy.storedRoutes`.
  2. **Synchronous-Only Auth Mocks (`C07-03`, P1):** `auth-interceptor.service.spec.ts#L29` mocks `internalRefreshToken` with synchronous `throwError(...)`; it never tests unsubscribing while a `Subject`-backed refresh is in flight, hiding the permanent `isRefreshing = true` deadlock.
  3. **Single-Pass Lifecycle Mocks (`C10-04`/`C07-10`, `C10-01`, P1):** `tablet-navigation-gestures.service.spec.ts#L88` calls `service.start()` once and never exercises `start() → stop() → start()` (the reader round-trip lifecycle), hiding the dead `Subscription` bug. `visual-viewport.util.spec.ts#L62-L72` calls `resetBrowserPageZoom()` once instead of twice before `rAF`, hiding the permanent `user-scalable=no` viewport lock.
* **User / Live-App Impact:**
  All five bugs were deterministic, 100% reproducible in Vitest in milliseconds, yet slipped through because existing specs only tested single-call happy paths.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add 5 short Vitest specs: (1) `custom-reuse-strategy.spec.ts` testing logout clear + component destroy, (2) in-flight `unsubscribe()` test in `auth-interceptor.service.spec.ts` & `auth.guard.spec.ts`, (3) `start() → stop() → start()` + `touchcancel` test in `tablet-navigation-gestures.service.spec.ts`, (4) back-to-back `resetBrowserPageZoom()` test in `visual-viewport.util.spec.ts`, and (5) cold-reload (`loaded: false → true`) test for the 4 permission guards.
* **Regression & Side-Effect Check:**
  Test-only; zero UI/Phone Mode impact.
* **Suggested Verification:**
  `cd fable-ui && npx vitest run src/app/core/ src/app/shared/util/visual-viewport.util.spec.ts`.

---

### `[C12-06]` Combinatorial & Method-Coverage Blind Spots in `OidcAuthServiceTest`, `KomgaServiceTest`, `Kobo*` & `TaskServiceTest`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-api/src/test/java/org/fable/config/security/oidc/OidcAuthServiceTest.java#L322-L360`
  * `fable-api/src/test/java/org/fable/service/komga/KomgaServiceTest.java#L1-L294`
  * `fable-api/src/test/java/org/fable/service/task/TaskServiceTest.java#L53-L250`
  * `fable-api/src/test/java/org/fable/controller/` (no `KoboControllerTest.java` or `KomgaControllerTest.java`)
* **What the User Actually Sees / Feels:**
  Core flows like Komga comic reading, scheduled task error alerts, and Kobo/OIDC logins break silently in production even though their service classes appear covered by existing test files.
* **Speed / Usability / Access Tradeoff:**
  `Pure Win` — zero runtime app impact; pure Mockito unit tests run in milliseconds.
* **Evidence & Failure Mechanism:**
  1. **`OidcAuthServiceTest.java#L322-L360` Missed P0 Account Takeover (`C01-04`):** Line 324 tests `(autoProvision=false, allowLocalLinking=false)` with an existing local user, and line 348 tests `(autoProvision=true, allowLocalLinking=false)` with `findByUsername() -> Optional.empty()`. The exact production matrix cell `(autoProvision=true, allowLocalLinking=false, existingLocalUser)`—which enters the synchronized fallback and hijacks local `admin`—was omitted.
  2. **`KomgaServiceTest.java#L1-L294` Missed 100%-Broken Page Reading & 500 Collections (`C05-07`, `C05-08`):** Only tests `getBooksBySeries`, `getBookPages`, and `getAllSeries`. Never calls `getBookPageImage()` (inverted `if (isPDF)`), `getCollections()` (guaranteed HTTP 500), or `getAllBooks()`.
  3. **`TaskServiceTest.java#L53-L250` Missed Lock Leaks & Silent Sync Failures (`C11-01`, `C11-02`):** Mocks `taskExecutor` (`L53`) without ever running its `Runnable`, leaves `testGetAvailableTasksReturnsNonNull()` `@Disabled` (`L91`), never tests `initializeTask()` or `taskExecutor.execute()` throwing (permanent `runningTasks` lock leak), and never tests `mockTask.execute()` returning `TaskStatus.FAILED` in `runSync()`.
  4. **No `KoboControllerTest`:** Hid the mutable singleton `token` instance field (`C05-01`, P0).
* **User / Live-App Impact:**
  High-severity bugs in OIDC login, Komga reading, Kobo concurrency, and scheduled task recovery all existed in classes that *appeared* well-tested by file count.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add the missing matrix/method tests directly to `OidcAuthServiceTest`, `KomgaServiceTest`, and `TaskServiceTest`, plus a concurrent two-user test on `KoboController` verifying no token leakage across requests.
* **Regression & Side-Effect Check:**
  Test-only; also evaluate re-enabling or removing the 4 `@Disabled` Java tests (`TaskServiceTest:91`, `BookDropServiceTest:256`, and the 2 live-network scraper tests).
* **Suggested Verification:**
  `./gradlew test --tests "*OidcAuthServiceTest*" --tests "*KomgaServiceTest*" --tests "*TaskServiceTest*"`.

---

### `[C12-07]` AI Sidecar Test Blind Spots: 14 `ai-search` Test Modules Never Run in CI, Zero `ai-panel` Tests & False-Passing Compression/Reflection Assertions
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `.github/workflows/develop-pipeline.yml` (no `pytest` step for `docker/ai-search/tests/`)
  * `docker/ai-panel/` (`0` test files)
  * `docker/ai-search/tests/test_compression.py#L45-L54`
  * `docker/ai-search/tests/test_pipeline.py#L236-L264`
* **What the User Actually Sees / Feels:**
  AI Search compression drops matching sentences, self-reflection ignores its own critique, and sidecar regressions ship untested—even though 14 pytest files already exist in the repo.
* **Speed / Usability / Access Tradeoff:**
  `Pure Win` — zero runtime app impact; running pytest in a parallel CI job takes < 15s (3s test execution) and does not slow down backend/frontend jobs.
* **Evidence & Failure Mechanism:**
  1. **Disconnected CI:** `docker/ai-search/tests/` contains `14` well-structured pytest files (`test_adaptive_routing.py`, `test_chunk_filter.py`, `test_citation.py`, `test_compression.py`, `test_decomposition.py`, `test_disclaimer.py`, `test_ensure_citations.py`, `test_hyde.py`, `test_multi_query.py`, `test_pipeline.py`, `test_query_parser.py`, `test_reflection.py`, `test_shared_secret.py`, `test_synthesis.py`, `test_vector_codec.py`), yet **none of them run in GitHub Actions** (`C11-11`).
  2. **False-Passing `test_compression.py#L45-L54` (`C06-09`):** The test text puts the query-matching sentence (`"Galactic Warriors is a science fiction comic."`) at **sentence index 0**. Because `compression.py`'s post-sort index bug always keeps indices `0..target_count-1`, the test passed even though matching sentences at index 3–4 are silently dropped.
  3. **False-Passing `test_pipeline.py#L236-L264` (`C06-10`):** `test_pipeline_with_self_reflection_retry()` comments `# Third call: retry synthesis with stricter prompt` (`L236`), yet never inspects `system_prompt` on call #3—so it passed while `pipeline.py` discarded `strict_system_prompt`.
  4. **Zero HTTP/Concurrency/Sidecar-App Tests:** Neither `docker/ai-search/app.py` (lock inversion `C06-02`, path traversal `C06-03`, DB reconnect `C06-07`) nor `docker/ai-panel/app.py` (YOLO concurrency & reload race `C06-08`) has FastAPI `TestClient` coverage.
* **User / Live-App Impact:**
  AI regressions can merge into `develop` with zero automated Python checks, and RAG quality features (compression, self-reflection) silently malfunction even when pytest is run locally.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Wire `pytest docker/ai-search/tests` into `develop-pipeline.yml`, move the matching sentence to index 3–4 in `test_compression.py`, assert `system_prompt` contains the critique on call #3 in `test_pipeline.py`, and add minimal FastAPI `TestClient` tests for `ai-search` model deletion path traversal and `ai-panel` `/health` + reload locking.
* **Regression & Side-Effect Check:**
  CI-only + test-only; pytest suite mocks external LLMs/DB and runs in <3 seconds without GPU or model downloads.
* **Suggested Verification:**
  `pytest docker/ai-search/tests`.

---

### `[C12-08]` Zero i18n Key-Parity Tests, Zero Specs for `bookdrop`/`notebook`/`stats`, & 40s+ `Thread.sleep(8000)` Debt in Watcher Tests
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` *(i18n parity spec is ~40 lines, `Effort: S`)*
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/i18n/en/*.json` (`0` i18n parity specs across `fable-ui`)
  * `fable-ui/src/app/features/bookdrop/` (`9` TS files, `0` specs), `features/notebook/` (`3` TS files, `0` specs), `features/stats/` (`39` TS files, `0` specs)
  * `fable-api/src/test/java/org/fable/service/watcher/LibraryFileEventProcessorTest.java#L173,L188,L206,L221,L234`
* **What the User Actually Sees / Feels:**
  Users see raw i18n key strings (`book.aiSearch.searching`, `notebook.deleteSuccess`) and broken Bookdrop/Notebook/Stats flows; developers wait an extra 40+ seconds on every backend test run for hardcoded `sleep(8000)` calls.
* **Speed / Usability / Access Tradeoff:**
  `Pure Win` — zero runtime app impact, and replacing `Thread.sleep(8000)` makes backend tests **40s faster**.
* **Evidence & Failure Mechanism:**
  1. **No i18n Key Parity Gate (`C10-06`):** No Vitest test or build script checks that every `transloco` / `translate('...')` key in `fable-ui/src/app/` exists in `fable-ui/src/i18n/en/*.json`. Consequently, 7 missing keys (including 5 broken `|| 'fallback'` expressions where Transloco returns the raw key string) shipped to users across all 19 locales.
  2. **Zero Coverage on Interactive Data Workflows:** `bookdrop` (9 files), `notebook` (3 files), and `stats` (39 files) have **0** specs—hiding `C08-03` (Notebook infinite spinners/dead streams), `C08-04` (Bookdrop multi-page finalize mismatch), and `C08-09` (5–6× duplicate Stats API fetches).
  3. **Flaky/Slow Wall-Clock Sleeps:** `LibraryFileEventProcessorTest.java` executes five hardcoded `Thread.sleep(8000)` calls (`L173, L188, L206, L221, L234`), adding 40+ seconds of wall-clock latency to every backend test run while remaining vulnerable to CI CPU jitter.
* **User / Live-App Impact:**
  Raw i18n keys leak into the UI whenever features are refactored, interactive state bugs in Bookdrop/Notebook/Stats go uncaught, and slow sleeps discourage running backend tests locally.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add a fast Vitest `i18n-keys.spec.ts` that scans `src/app/**/*.{html,ts}` for static Transloco keys and asserts every key resolves in `src/i18n/en/*.json`; inject configurable debounce durations (e.g., 50ms in tests) into `LibraryFileEventProcessor` to replace `Thread.sleep(8000)` with `Awaitility`/latches; add smoke specs for `NotebookComponent` error recovery and `BookdropFileReviewComponent` selection guards.
* **Regression & Side-Effect Check:**
  Test-only; ensure dynamic template keys (e.g., `'prefix.' + var`) are explicitly skipped by the regex scanner to avoid false positives.
* **Suggested Verification:**
  `cd fable-ui && npx vitest run src/app/shared/i18n-keys.spec.ts`.

---
