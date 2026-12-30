# Quick Win + Pure Win Action Folder (`2026-12-26-v4.17.4`)

> **Filter:** Strictly findings that are **BOTH** `⚡ QUICK WIN` (`Effort: S`, `Risk: Low`, `Payoff: High`) **AND** `Pure Win` (**zero** speed, instant-access, click-count, or UX sacrifice), deduplicated across Chunks 01–12.

* **Total Deduplicated Quick + Pure Wins:** **`127`** (`P0: 16 | P1: 54 | P2: 50 | P3: 7`)
* **Excluded Quick Wins (Held Back Due to Speed / UX / Ops Tradeoffs):** `18` *(listed at bottom so nothing is lost)*
* **Strict Cross-Chunk Duplicates Omitted:** `3` (`C04-04 → C01-11`, `C05-04 → C01-06`, `C07-05 → C09-01`)

---

## 1. Files in This Folder

| File | Domain | Quick + Pure Wins | P0 / P1 / P2 / P3 | Held Back (Tradeoff) |
| :--- | :--- | :---: | :---: | :---: |
| [01-backend-security-and-auth.md](01-backend-security-and-auth.md) | Backend Security, Auth & Multi-User Isolation | **11** | `4 / 3 / 4 / 0` | 0 |
| [02-database-jpa-and-performance.md](02-database-jpa-and-performance.md) | Database Schema, JPA/Hibernate & Query Performance | **10** | `0 / 5 / 4 / 1` | 0 |
| [03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md) | Ingestion Pipeline, Watchers, Bookdrop & Staging | **12** | `3 / 4 / 5 / 0` | 0 |
| [04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md) | Metadata Engine, Scrapers, Cover Pipeline & Writers | **14** | `3 / 4 / 5 / 2` | 0 |
| [05-external-protocols-and-streaming.md](05-external-protocols-and-streaming.md) | External Reader Protocols & Streaming | **10** | `2 / 5 / 3 / 0` | 0 |
| [06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md) | AI Stack: Panel Detection & Semantic Search | **13** | `2 / 5 / 5 / 1` | 0 |
| [07-frontend-core-and-state.md](07-frontend-core-and-state.md) | Frontend Core, State, WebSockets & Performance | **8** | `1 / 3 / 3 / 1` | 4 |
| [08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md) | Browsers, Staging UI, Metadata Center & Bulk Workflows | **14** | `0 / 5 / 8 / 1` | 1 |
| [09-readers-and-media-players.md](09-readers-and-media-players.md) | Readers & Media Players (CBX, EPUB, PDF, Audiobook) | **12** | `1 / 8 / 3 / 0` | 6 |
| [10-mobile-responsive-and-i18n.md](10-mobile-responsive-and-i18n.md) | Mobile, Tablet, Responsive UX, Accessibility & i18n | **9** | `0 / 4 / 5 / 0` | 1 |
| [11-infra-docker-ci-and-tasks.md](11-infra-docker-ci-and-tasks.md) | Infrastructure, Docker, CI/CD, Resilience & Tasks | **8** | `0 / 6 / 1 / 1` | 6 |
| [12-test-suite-quick-wins.md](12-test-suite-quick-wins.md) | Test Suite Blind Spots | **6** | `0 / 2 / 4 / 0` | 0 |

---

## 2. Master Checklist by Severity (All Quick + Pure Wins)

### `P0` (16 items)

- [ ] **`C01-01`** — Cross-Library Arbitrary File Download & Deletion IDOR in `AdditionalFileController` / `AdditionalFileService` *([01-backend-security-and-auth.md](01-backend-security-and-auth.md))*
- [ ] **`C01-02`** — Plaintext Secret Exposure via `GET /api/v1/settings`, `GET /api/v1/ai/search/llm-profiles`, and Incomplete Redaction in `/settings/export` *([01-backend-security-and-auth.md](01-backend-security-and-auth.md))*
- [ ] **`C01-04`** — OIDC `allowLocalAccountLinking = false` Bypass Allows Account Takeover of Local Accounts (Including Local `admin`) *([01-backend-security-and-auth.md](01-backend-security-and-auth.md))*
- [ ] **`C01-06`** — Cross-Library Book Exfiltration via Email (`SendEmailV2Controller` / `SendEmailV2Service`) *([01-backend-security-and-auth.md](01-backend-security-and-auth.md))*
- [x] **`C03-01`** — Live File Watcher Throws `LazyInitializationException` on Every Event (Detached `LibraryEntity.libraryPaths`) *([03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md))*
- [ ] **`C03-02`** — Missing Library Visibility Check in `FileUploadService.uploadFile()` Allows Cross-Library / Cross-User Uploads *([03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md))*
- [x] **`C03-03`** — Subprocess Pipe Deadlock, Unreachable Timeouts, Missing `-p-`, and Zombie Process Leaks in `UnrarHelper` *([03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md))*
- [x] **`C04-01`** — `SidecarService.backupLibrarySidecars` Hard-Deletes Every Book in a Library During a Temporary NAS/Mount Outage *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [x] **`C04-02`** — Non-Atomic File Replacement & Missing Backups in EPUB, PDF, CBX-RAR, and Audiobook Writers Risk Permanent Book Corruption/Loss *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [ ] **`C04-03`** — Path Traversal (Arbitrary File Overwrite) in `EpubMetadataWriter` via Crafted OPF `full-path` and Cover `href` *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [ ] **`C05-01`** — Mutable `token` Instance Field on Singleton `KoboController` Leaks Cross-User Kobo Auth Tokens *([05-external-protocols-and-streaming.md](05-external-protocols-and-streaming.md))*
- [ ] **`C05-05`** — Cross-User Data Corruption in `EmailRecipientV2Service` (`findAll()` & `count()` Unscoped by User) *([05-external-protocols-and-streaming.md](05-external-protocols-and-streaming.md))*
- [x] **`C06-02`** — Lock Inversion Freeze in `docker/ai-search/app.py` Amplified by Uncached Double `/health` Calls on Every Library Page Load *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [ ] **`C06-03`** — Path Traversal (`shutil.rmtree`) & Wrong Cache Directory in `docker/ai-search` Model Management *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [ ] **`C07-01`** — Cross-User Cache Leak on Soft Logout (`forceLogout`) in Paged Browser & Shelf State *([07-frontend-core-and-state.md](07-frontend-core-and-state.md))*
- [x] **`C09-02`** — PDF & Audiobook `ngOnDestroy()` Unconditionally Overwrite Saved Reading Progress with `0%` / `0:00` Before Initial Load Completes *([09-readers-and-media-players.md](09-readers-and-media-players.md))*

### `P1` (54 items)

- [ ] **`C01-08`** — Refresh Tokens Accepted as 30-Day Access Tokens Across All HTTP Filters & WebSockets (Survives Logout and Password Reset) *([01-backend-security-and-auth.md](01-backend-security-and-auth.md))*
- [ ] **`C01-10`** — WebSocket Multi-User Isolation Leaks (`BookEventBroadcaster` Batch Broadcast & Global `/topic/library-health`) *([01-backend-security-and-auth.md](01-backend-security-and-auth.md))*
- [ ] **`C01-11`** — Google Books API Key Logged in Plaintext at `INFO` Level on Every Lookup *([01-backend-security-and-auth.md](01-backend-security-and-auth.md))*
- [x] **`C02-01`** — `Comic*Repository.deleteOrphaned()` (`clearAutomatically = true`) detaches `BookEntity` mid-`BookMetadataUpdater.setBookMetadata()`, breaking Library Rescan and silently losing `metadataMatchScore` & `stagingCompletedAt` *([02-database-jpa-and-performance.md](02-database-jpa-and-performance.md))*
- [x] **`C02-02`** — `BookReviewService.refreshReviews()` crashes with `LazyInitializationException` due to `clearAutomatically = true` AND holds `@Transactional` across external HTTP scraping *([02-database-jpa-and-performance.md](02-database-jpa-and-performance.md))*
- [x] **`C02-03`** — `GET /komga/api/v1/books` (`KomgaService.getAllBooks`) and `BookRepository` paginated `@EntityGraph` queries fail at runtime under `fail_on_pagination_over_collection_fetch: true` *([02-database-jpa-and-performance.md](02-database-jpa-and-performance.md))*
- [x] **`C02-04`** — Multi-user Magic Shelf bug: `BookRuleEvaluatorService.toSpecification()` filters `LEFT JOIN userBookProgress` in `WHERE`, silently hiding books read by other users *([02-database-jpa-and-performance.md](02-database-jpa-and-performance.md))*
- [x] **`C02-06`** — `BookFileEntity.getFirstAudioFile()` leaks unclosed `Files.list()` OS directory streams and performs synchronous NAS I/O inside `@Transactional(readOnly = true)` during every paged grid & DTO map *([02-database-jpa-and-performance.md](02-database-jpa-and-performance.md))*
- [x] **`C03-06`** — Five Watch-Lifecycle Bugs Silently Kill or Corrupt `LibraryWatchService` Monitoring State *([03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md))*
- [x] **`C03-07`** — Staged Book WebSocket Visibility Leaks & Broken `KoboAutoShelfService` Transaction/Staging Semantics *([03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md))*
- [x] **`C03-08`** — `LibraryProcessingService.rescanLibrary()` Uses Wrong Walker for `BOOK_PER_FOLDER` / `BOOK_PER_FILE` Libraries, Destroying Folder Audiobooks *([03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md))*
- [ ] **`C03-10`** — Cross-Book IDOR on Additional File Download/Delete & Unbounded Heap ZIP OOM in `AdditionalFileService` *([03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md))*
- [ ] **`C04-05`** — SSRF Bypasses, Local-File Read Fallback, Duplicate Downloads, and Unbounded Heap Buffering in Cover URL Downloaders *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [x] **`C04-06`** — `PdfMetadataWriter` Silently Wipes All Locked Metadata Fields from PDF XMP and Info Dictionary on Any Metadata Write *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [ ] **`C04-07`** — `MetadataManagementService` Bypasses All Metadata Field Locks, Crashes on Physical/Folder Books, and Holds DB TX Across Disk I/O *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [x] **`C04-08`** — `CbxMetadataWriter` Leaks Extracted RAR Temp Directories Forever (Pass-by-Value Bug) and Leaks `.bak` Files in Library Folder on Write Failure *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [x] **`C05-07`** — Inverted `isPDF` Condition in `KomgaService.getBookPageImage` Breaks 100% of Komga Page Reading *([05-external-protocols-and-streaming.md](05-external-protocols-and-streaming.md))*
- [x] **`C05-08`** — `GET /komga/api/v1/collections` Always Fails with HTTP 500 (`IllegalStateException`) *([05-external-protocols-and-streaming.md](05-external-protocols-and-streaming.md))*
- [x] **`C05-10`** — Progress Scale Mismatch (`0..1` vs `0..100`) Corrupts `ReadingSessionService` Distributions, Listening Completion & Finish Funnel *([05-external-protocols-and-streaming.md](05-external-protocols-and-streaming.md))*
- [x] **`C05-12`** — `KoboSettingsService.getCurrentUserSettings()` Performs DB Writes Inside `@Transactional(readOnly = true)` *([05-external-protocols-and-streaming.md](05-external-protocols-and-streaming.md))*
- [ ] **`C05-13`** — Multi-Format Progress Overwrites Primary Format Progress & Missing Access/Ownership Validation in `ReadingProgressService` *([05-external-protocols-and-streaming.md](05-external-protocols-and-streaming.md))*
- [ ] **`C06-04`** — `AiSearchService` & `AiSearchHealthService` Silently Swallow All HTTP 4xx/5xx Errors from Python Sidecar *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [ ] **`C06-05`** — Scheduled `AI_SEARCH_EMBED_MARKED` Cron Fails with FK Violation (`user_id = -1`) & Multi-User Visibility Mismatch *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [ ] **`C06-06`** — Soft-Deleted, Staged, and Access-Revoked Books Leak Into AI Search Results and Inflate AI Stats *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [ ] **`C06-07`** — `docker/ai-search` MariaDB Pool Never Reconnects Stale/Dropped Connections After Idle Timeout or DB Restart *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [ ] **`C06-08`** — Concurrent `YOLO.predict()` Not Thread-Safe + Unsynchronized Reload Races in `docker/ai-panel/app.py` *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [x] **`C07-03`** — Permanent Auth Refresh Deadlock on Cancelled Requests/Navigations + Duplicate Token Save & Transient Startup Wipe *([07-frontend-core-and-state.md](07-frontend-core-and-state.md))*
- [x] **`C07-06`** — Severe `NgZone` Change-Detection Thrashing in `ResizableDividerDirective` and `ReadingSessionService` *([07-frontend-core-and-state.md](07-frontend-core-and-state.md))*
- [ ] **`C07-07`** — Unauthenticated Startup Fetch in `LibraryHealthService`, Unchecked 401 Refresh in `AuthInterceptorService`, and Leaked 30s Poller in `MetadataProgressService` *([07-frontend-core-and-state.md](07-frontend-core-and-state.md))*
- [x] **`C08-01`** — Stuck `WriteProgressService` Loading Banner on Book Deletion / Removal HTTP Failure *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [x] **`C08-03`** — Notebook Stuck Infinite Loading/Export Spinners & Permanently Dead Streams on HTTP Error *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [x] **`C08-05`** — `MetadataSearcherComponent` Reads Wrong Route Param `'id'` Instead of `'bookId'`, Plus Uncaught `buildProviderLink()` Throw & Silent Errors *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [x] **`C08-06`** — Permanent RxJS Subscription Leaks & Mid-Edit Form Clobbering in `MagicShelfComponent` and `DashboardSettingsComponent` *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [x] **`C08-07`** — `AuthorBrowserComponent` Infinite Loading Spinner on HTTP Failure & Detached Route DOM Corruption *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [x] **`C09-03`** — `ReaderEventService` Permanently Leaks `window.message` Listener on Every EPUB Open, Breaking Click/Tap Navigation on Subsequent EPUBs *([09-readers-and-media-players.md](09-readers-and-media-players.md))*
- [x] **`C09-04`** — `EbookReaderComponent.updateBookmarkIndicator()` Leaks an RxJS Subscription on Every Page Turn & Leaves `relocateTimeout` Uncleaned on Destroy *([09-readers-and-media-players.md](09-readers-and-media-players.md))*
- [x] **`C09-05`** — `EbookReaderComponent` Shadows Root `MessageService` Without `<p-toast>`, Blackholing All EPUB Reader Toasts *([09-readers-and-media-players.md](09-readers-and-media-players.md))*
- [x] **`C09-06`** — `AudiobookPlayerComponent` Never Clears `navigator.mediaSession` Handlers or Pauses `<audio>` on Destroy, Enabling Ghost Background Playback *([09-readers-and-media-players.md](09-readers-and-media-players.md))*
- [x] **`C09-07`** — PDF Touch Navigation & Sidebar Page/Bookmark Jumps Never Persist Progress or Update Reading Sessions *([09-readers-and-media-players.md](09-readers-and-media-players.md))*
- [x] **`C09-08`** — PDF Reader Cannot Persist Deletion of the Last Annotation & Unguarded `JSON.parse` Can Permanently Disable Saving *([09-readers-and-media-players.md](09-readers-and-media-players.md))*
- [x] **`C09-09`** — Audiobook "End of Chapter" Sleep Timer Is Completely Broken on Folder-Based (Multi-Track) Audiobooks *([09-readers-and-media-players.md](09-readers-and-media-players.md))*
- [x] **`C09-11`** — CBX Infinite Scroll / Long Strip Progress Silently Lost on Reader Close or Series Navigation Within 2 Seconds *([09-readers-and-media-players.md](09-readers-and-media-players.md))*
- [x] **`C10-02`** — Topbar Theme Configurator (`<app-theme-configurator>`) Completely Clipped to Invisible by `.topbar-desktop-items` `overflow-y: hidden` (Desktop & Tablet) & Off-Screen Under `body.header-bottom` *([10-mobile-responsive-and-i18n.md](10-mobile-responsive-and-i18n.md))*
- [x] **`C10-03`** — Directory Explorer Completely Broken in Tablet Mode: Tapping Folder Icon Hides Book Grid While Directory Panel Is `display: none` *([10-mobile-responsive-and-i18n.md](10-mobile-responsive-and-i18n.md))*
- [x] **`C10-04`** — `TabletNavigationGesturesService` Permanently Dies After First Reader Round-Trip & Opens Kiosk Sheet on Cancelled Touches *([10-mobile-responsive-and-i18n.md](10-mobile-responsive-and-i18n.md))*
- [x] **`C10-05`** — Mobile Back-Navigation Race Reverts Route Navigation From Mobile Search & Notifications Popover, and Leaks `mobileNotificationBackHandle` *([10-mobile-responsive-and-i18n.md](10-mobile-responsive-and-i18n.md))*
- [x] **`C11-01`** — `TaskService.initializeTask()` & `runAsync()` Permanently Leak `runningTasks` Lock on Transient DB or Executor Failure *([11-infra-docker-ci-and-tasks.md](11-infra-docker-ci-and-tasks.md))*
- [x] **`C11-02`** — All 4 Synchronous Cron Tasks Silently Report `COMPLETED` on Failure & Suppress Admin Error Notifications *([11-infra-docker-ci-and-tasks.md](11-infra-docker-ci-and-tasks.md))*
- [ ] **`C11-04`** — `tag-pipeline.yml` `workflow_dispatch` Builds Wrong Branch Under Version Tag & `stable-release.yml` Push Never Triggers `master-pipeline.yml` *([11-infra-docker-ci-and-tasks.md](11-infra-docker-ci-and-tasks.md))*
- [ ] **`C11-05`** — `Dockerfile` `HEALTHCHECK` Always Fails on Default Runtime (Unexpanded `ARG FABLE_PORT`), `Dockerfile.ci` Omits `HEALTHCHECK` & `--enable-native-access`, and `/api/v1/healthcheck` Ignores DB State *([11-infra-docker-ci-and-tasks.md](11-infra-docker-ci-and-tasks.md))*
- [x] **`C11-06`** — Startup Orphan-Recovery Race, Unrecovered `ACCEPTED` Tasks, Missing `completedAt` on `CANCELLED`, and Destructive On-Demand Temp-Metadata Cleanup *([11-infra-docker-ci-and-tasks.md](11-infra-docker-ci-and-tasks.md))*
- [ ] **`C11-08`** — `.dockerignore` Still References Legacy `booklore-*` Paths (Massive Build Context Bloat & Local Secrets/Data Sent to Docker Daemon) *([11-infra-docker-ci-and-tasks.md](11-infra-docker-ci-and-tasks.md))*
- [ ] **`C12-02`** — Over-Mocking JPA Entities & H2-Only Repository Tests Hid Hibernate 7 Detachment, Lazy-Load, and Pagination Crashes *([12-test-suite-quick-wins.md](12-test-suite-quick-wins.md))*
- [ ] **`C12-04`** — Missing Destructive-Guard, Atomicity, Path-Traversal, Lock-Preservation & Subprocess-Timeout Tests in File Writers and Sidecar Backup *([12-test-suite-quick-wins.md](12-test-suite-quick-wins.md))*

### `P2` (50 items)

- [ ] **`C01-12`** — Non-Editor Access to `?staged=true` Query, `LibraryAccessAspect` Admin Personal-Library Bypass, and OPDS Revocation Gap *([01-backend-security-and-auth.md](01-backend-security-and-auth.md))*
- [ ] **`C01-13`** — Magic Shelf Read IDOR, Non-Admin Public Shelf Escalation, and Cross-User Default Email Recipient Corruption *([01-backend-security-and-auth.md](01-backend-security-and-auth.md))*
- [ ] **`C01-14`** — OIDC Group Sync (`ON_LOGIN`) Retains Stale Admin Privileges on Empty Group Match, Non-Atomic OIDC State Check, Refresh Race, and Broken Bearer-Only Logout *([01-backend-security-and-auth.md](01-backend-security-and-auth.md))*
- [ ] **`C01-15`** — Missing `AiPanelDetectionEnabledInterceptor` Coverage on `/scan-missing` & Unprotected DuckDuckGo Cover Proxy *([01-backend-security-and-auth.md](01-backend-security-and-auth.md))*
- [x] **`C02-07`** — 100-query N+1 storm on every paged library grid load (`findAllGridSummaryByIds` omits `metadata.comicMetadata`) *([02-database-jpa-and-performance.md](02-database-jpa-and-performance.md))*
- [x] **`C02-08`** — Missing composite & lookup indexes on `book_file`, `book_embeddings`, `book_metadata`, `book`, and `metadata_fetch_proposals` *([02-database-jpa-and-performance.md](02-database-jpa-and-performance.md))*
- [x] **`C02-09`** — Eager `@ManyToOne` / `@OneToOne` association cascade on `UserBookProgressEntity`, `UserBookFileProgressEntity`, `BookFileEntity`, and `FableUserEntity` causes hidden secondary `SELECT`s *([02-database-jpa-and-performance.md](02-database-jpa-and-performance.md))*
- [x] **`C02-10`** — Severe over-fetching & N+1 storms in Magic Shelf, Story Arc, Library Rescan, and Embedding updates *([02-database-jpa-and-performance.md](02-database-jpa-and-performance.md))*
- [x] **`C03-12`** — `FileUploadService.uploadFile()` Silently Fails to Ingest Books into Unwatched Libraries *([03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md))*
- [x] **`C03-13`** — `PendingDeletionPool` & `LibraryFileEventProcessor` Edge-Case Bugs (Wrong WS Payload, Null-Hash NPE, Supplementary Count, Drain Gap, Unstopped Thread) *([03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md))*
- [ ] **`C03-14`** — Unbounded 7z/RAR Cover Memory Allocation & Early-Return Loop Bug in `CbxProcessor` *([03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md))*
- [x] **`C03-15`** — Unclosed `Files.list()` Directory Streams Leak Native File Descriptors *([03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md))*
- [ ] **`C03-17`** — `DuplicateDetectionService` Strips Non-ASCII Filenames (False Positives) & Skips Hyphen Normalization on ISBNs (False Negatives) *([03-ingestion-watchers-and-staging.md](03-ingestion-watchers-and-staging.md))*
- [ ] **`C04-11`** — `GoodReadsParser` Swallows `InterruptedException` (Breaking Task Cancellation), Fetches `/book/show/null`, Sends Amazon Headers, and Misses HTTP 5xx Classification *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [ ] **`C04-12`** — Cover Pipeline Memory, Concurrency & Notification Gaps (Unbounded Bulk Virtual Threads, 300-DPI PDF OOM, Unbounded CBX Cover Decode, 1.92M-Call Texture Loop, Missing WS Notify) *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [ ] **`C04-13`** — Non-Atomic Scraper Rate Limiters, 1-Hour Blocking on Interactive ComicVine 429s, Unbounded `volumeCache`, and `TaskCancellationManager` Leaks in `IsbnDiscoveryTask` *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [x] **`C04-14`** — `MetadataChangeDetector` Silently Drops Comic Creator Replacements of Equal Count and Skips File Write-Back for Comic Metadata, Tags, Moods, PageCount, and Narrator *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [ ] **`C04-15`** — `MetadataRefreshService` Drops Audible-Specific Fields, Ignores Audible Provider Enabled Toggle, and Lets Blank P1 Strings Block P2–P4 Fallback *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [x] **`C05-15`** — `CbxReaderService.sortNaturally()` Crashes on 10+ Digit Filenames & Retries 20x on Client Disconnect *([05-external-protocols-and-streaming.md](05-external-protocols-and-streaming.md))*
- [ ] **`C05-16`** — Missing HTTP Caching Headers on External Reader Images, Invalid `Expires` Header Format & Redundant DB/Disk Lookups *([05-external-protocols-and-streaming.md](05-external-protocols-and-streaming.md))*
- [ ] **`C05-19`** — OPDS Feed Unescaped `<id>` XML Breakage, Full-Table `ORDER BY RAND()` on `/surprise`, Broken Pagination/Sorting & `size <= 0` HTTP 500 *([05-external-protocols-and-streaming.md](05-external-protocols-and-streaming.md))*
- [ ] **`C06-09`** — Broken Contextual Compression Index Bug Drops Matching Sentences and Always Keeps First N Sentences *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [ ] **`C06-10`** — Self-Reflection Retry Builds `strict_system_prompt` and Never Passes It to `synthesize()` *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [ ] **`C06-11`** — Useless Page-Number-Only Fallback in `AiPanelDetectionService` Doubles HTTP Traffic on Cover/Blank Pages and Doubles Timeout on Errors *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [ ] **`C06-12`** — CBX OCR Page-Number Attribution Permanently Stalls on First Textless Page (Typically Cover Page 1) *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [ ] **`C06-14`** — Performance & Memory Bottlenecks: `LONGTEXT` Panel Stats Heap Load, Unused JSON Vector Transfers, Single-Chunk CPU Embedding, and Unbounded OCR Subprocess *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [x] **`C07-10`** — `TabletNavigationGesturesService` Permanently Breaks After Visiting Any Reader + `AppLayoutComponent` Leaks `router.events` *([07-frontend-core-and-state.md](07-frontend-core-and-state.md))*
- [x] **`C07-11`** — Four Permission Route Guards Redirect Authorized Users to `/dashboard` on Cold Reload / Deep Link *([07-frontend-core-and-state.md](07-frontend-core-and-state.md))*
- [x] **`C07-13`** — Expensive Template Getters & Unfiltered `router.events` in Sidebar/Topbar + Continuous 5s AI Status Polling *([07-frontend-core-and-state.md](07-frontend-core-and-state.md))*
- [ ] **`C08-08`** — Unbounded Multiplied 5-Second `/api/v1/ai-search/status` Polling Across `BookSearcher` and Detached `BookBrowser` Instances *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [ ] **`C08-09`** — 11+ Redundant Duplicate HTTP Requests Across Stats, Bookdrop, Audit Logs, and Story Arcs *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [x] **`C08-10`** — `JSON.parse(magicShelf.filterJson)` Invoked Once Per Book Inside `.filter()` Loop *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [x] **`C08-11`** — Unsubscribed Cold `bookService.refreshBooks()` Calls & Uncaught `TypeError` on Dialog Dismiss *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [x] **`C08-13`** — Collapsed Series Selection & `selectAllBooks()` / `hiddenSelectedCount` Mismatch *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [x] **`C08-14`** — Legacy Table View Force-Scrolls to Row 0 on Every WebSocket Update & Empty-Lock-Key Inversion in `BookTableComponent` *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [x] **`C08-15`** — Silent Save Failures & Unexpected `window.history.back()` on Route Leave in `StoryArcPageComponent` *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [x] **`C08-16`** — Dead Format-Removal Warning in Library Settings, UTC Date Shift & Null-Crash Hazards in Bulk Metadata Dialogs *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [x] **`C09-15`** — Hot-Path Rendering & Change Detection Lag: EPUB `document:mousemove` and CBX 60fps Joystick `rAF` Run Inside `NgZone` *([09-readers-and-media-players.md](09-readers-and-media-players.md))*
- [x] **`C09-16`** — EPUB Cover Blob URL Memory Leak & Accumulating Dead Custom-Font `<style>` Elements in `document.head` *([09-readers-and-media-players.md](09-readers-and-media-players.md))*
- [x] **`C09-17`** — Audiobook Cover Fallback Typo (`/audiobook/` vs `/audiobooks/`), Pre-Play Seek Bugs, Uncancelled Track-Switch Timers & Ignored `bookType` *([09-readers-and-media-players.md](09-readers-and-media-players.md))*
- [x] **`C10-06`** — 7 Missing English i18n Keys Render Raw Key Strings to Users (Including 5 Broken `|| 'fallback'` Guards) *([10-mobile-responsive-and-i18n.md](10-mobile-responsive-and-i18n.md))*
- [x] **`C10-07`** — Tablet Popover Geometry (`mobile-sidebar-popover`, `mobile-right-sidebar-popover`, `dir-mobile-panel-popover`) Breaks at `992px–1024px` & Forced Tablet Mode + Invalid Global `::ng-deep` *([10-mobile-responsive-and-i18n.md](10-mobile-responsive-and-i18n.md))*
- [x] **`C10-09`** — `AppTopBarComponent` Document `touchstart`/`click`/`keydown.enter` Listeners Dismiss Tablet Status Pills Before Tap Can Open Log & Trigger Full CD on Every Tap *([10-mobile-responsive-and-i18n.md](10-mobile-responsive-and-i18n.md))*
- [ ] **`C10-10`** — Accessibility Blockers: Static `<html lang="en">` Across 19 Locales, 45+ Unlabeled Icon-Only Navigation/Toolbar Buttons, and Non-Semantic Filter Rows *([10-mobile-responsive-and-i18n.md](10-mobile-responsive-and-i18n.md))*
- [ ] **`C10-11`** — `MobileUxService` Delays Initial `body.layout-*` Class Assignment by 150ms & Runs Global `resize` Listener Inside `NgZone` *([10-mobile-responsive-and-i18n.md](10-mobile-responsive-and-i18n.md))*
- [ ] **`C11-14`** — Unbounded `task_history` Growth, Missing `cron_expression` Guard in `TaskCronService`, Uncancellable `O(N^2)` `BookRecommendationUpdaterTask`, and Redundant DB Lookup in `rescheduleTask()` *([11-infra-docker-ci-and-tasks.md](11-infra-docker-ci-and-tasks.md))*
- [ ] **`C12-05`** — Zero Frontend Logout Cache-Reset Tests & Missing RxJS Cancellation / Lifecycle Round-Trip / Double-Call Edge Tests *([12-test-suite-quick-wins.md](12-test-suite-quick-wins.md))*
- [ ] **`C12-06`** — Combinatorial & Method-Coverage Blind Spots in `OidcAuthServiceTest`, `KomgaServiceTest`, `Kobo*` & `TaskServiceTest` *([12-test-suite-quick-wins.md](12-test-suite-quick-wins.md))*
- [ ] **`C12-07`** — AI Sidecar Test Blind Spots: 14 `ai-search` Test Modules Never Run in CI, Zero `ai-panel` Tests & False-Passing Compression/Reflection Assertions *([12-test-suite-quick-wins.md](12-test-suite-quick-wins.md))*
- [ ] **`C12-08`** — Zero i18n Key-Parity Tests, Zero Specs for `bookdrop`/`notebook`/`stats`, & 40s+ `Thread.sleep(8000)` Debt in Watcher Tests *([12-test-suite-quick-wins.md](12-test-suite-quick-wins.md))*

### `P3` (7 items)

- [x] **`C02-15`** — Query correctness & JPA hygiene defects (soft-deleted book counts, `LIKE` on `LocalDate`, Lombok `@Data` on entity, duplicate stream build, legacy HikariCP test query) *([02-database-jpa-and-performance.md](02-database-jpa-and-performance.md))*
- [x] **`C04-17`** — `TempFetchedMetadataCleanupTask` Deletes Live `IN_PROGRESS` Jobs On-Demand; `BookMetadataService.toggleFieldLocks` Allows Arbitrary Single-`Boolean` Reflection Setter Invocation *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [ ] **`C04-18`** — Minor Cleanup: Dead Stub Classes, `RanobeDbParser` `ERROR`-Level Info Logging, and `AudiobookMetadataWriter` Ignoring `narratorLocked` *([04-metadata-covers-and-writers.md](04-metadata-covers-and-writers.md))*
- [ ] **`C06-15`** — Redundant `/health` Calls & Uncached Fallback Probing in `AiServiceHealthService` + Dead Code & Doc Drift *([06-ai-stack-and-sidecars.md](06-ai-stack-and-sidecars.md))*
- [ ] **`C07-14`** — Offline Probe Hits Non-Existent `/api/public/settings`, Uncached Canvas Cover Generation, Dead `SecurePipe`, and Pre-Auth ReadingSession Flush *([07-frontend-core-and-state.md](07-frontend-core-and-state.md))*
- [ ] **`C08-20`** — Double Computation of `filteredSeries$` and `filteredAuthors$` (Missing `shareReplay(1)`) *([08-browsers-staging-and-metadata-ui.md](08-browsers-staging-and-metadata-ui.md))*
- [ ] **`C11-15`** — Dependency Hygiene, Dead Configuration & Build Drift (`build.gradle`, `package.json`, `application.yaml`) *([11-infra-docker-ci-and-tasks.md](11-infra-docker-ci-and-tasks.md))*

---

## 3. Excluded Quick Wins (18 Items Held Back Due to Tradeoffs / Optional)

These were tagged `⚡ QUICK WIN` in their source reports, but intentionally excluded here because fixing them carries a speed, click-count, visual-chrome, or operational tradeoff (review Section `2b` of each source report before applying):

| ID | Severity | Verdict | Title | Source |
| :--- | :---: | :---: | :--- | :--- |
| `C07-02` | `P0` | `Tradeoff — Worth Weighing` | `CustomReuseStrategy` Never Clears or Destroys Detached Routes (Cross-User Leak & Unbounded Memory Leak) | [chunk-07-frontend-core-state.md](../chunk-07-frontend-core-state.md) |
| `C07-08` | `P1` | `Tradeoff — Worth Weighing` | Sidebar Badge HTTP Storm: Un-debounced `SidebarBadgeRefreshService` & `AppMenuComponent.initMenus()` Recreating All Streams on Every `userState$` Emission | [chunk-07-frontend-core-state.md](../chunk-07-frontend-core-state.md) |
| `C07-09` | `P2` | `Tradeoff — Worth Weighing` | Initial Bundle Bloat (`4.67 MB` Raw / `1.13 MB` Gzip): Eager Dialog Services Defeat Lazy Loading | [chunk-07-frontend-core-state.md](../chunk-07-frontend-core-state.md) |
| `C07-12` | `P2` | `Tradeoff — Worth Weighing` | WebSocket Reconnect Resync Gaps, Unprotected `JSON.parse()` in Topic Subscriptions, and Double Startup Activation | [chunk-07-frontend-core-state.md](../chunk-07-frontend-core-state.md) |
| `C08-02` | `P1` | `Tradeoff — Worth Weighing` | Unconfirmed Bulk Author Deletion Combined With Stale Hidden Selections Across Filters | [chunk-08-browsers-staging-metadata-ui.md](../chunk-08-browsers-staging-metadata-ui.md) |
| `C09-01` | `P0` | `Tradeoff — Worth Weighing` | EPUB Progress Pipeline Dies Permanently on Any Single HTTP Error and Drops Final Page Turns (`exhaustMap` + No `catchError`) | [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md) |
| `C09-10` | `P1` | `Tradeoff — Worth Weighing` | Keyboard Focus Trap on Footer Range Sliders Breaks Reader Shortcuts & Permanently Locks CBX Two-Page `ArrowRight` | [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md) |
| `C09-12` | `P2` | `Tradeoff — Worth Weighing` | CBX Magnifier Compounded Zoom in Panel/Manual-Zoom Mode & Stale Frozen Lens on Keyboard/Panel Turn | [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md) |
| `C09-13` | `P2` | `Tradeoff — Worth Weighing` | CBX Reader Mode Interaction Bugs: RTL + Two-Page + Fit-Width Renders LTR; Double-Click Actual Size Breaks Panel Mode; Spread Detection Repeats Pages | [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md) |
| `C09-18` | `P2` | `Tradeoff — Worth Weighing` | PDF Unthrottled Progress API Spam on Scroll, Unmanaged `route.paramMap`, & Multi-Touch Pinch Triggering Spurious Page Turns | [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md) |
| `C09-20` | `P3` | `Tradeoff — Worth Weighing` | Missing Explicit Close ('X') Controls on Reader Overlays (`.agent/AGENTS.md` Rule #1) & Minor EPUB UI Defects | [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md) |
| `C10-01` | `P1` | `Tradeoff — Worth Weighing` | Double `resetBrowserPageZoom()` on Every Page Load & Fullscreen Toggle Permanently Locks Viewport Meta to `user-scalable=no` (All Modes, Including Phone Mode) | [chunk-10-mobile-responsive-i18n.md](../chunk-10-mobile-responsive-i18n.md) |
| `C11-03` | `P1` | `Tradeoff — Worth Weighing` | `migrations-check.yml` Defeats Flyway Checksum Validation, Runs Against Wrong MariaDB/Flyway Versions & Skips Direct `develop` Pushes | [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md) |
| `C11-07` | `P1` | `Tradeoff — Worth Weighing` | AI Sidecar Container & Startup Script Defects: `HF_HOME` Path Split, Destructive `AUTO_CLEANUP_MODELS`, Dead Seed Logic, Unbounded Ollama Log & Root Execution | [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md) |
| `C11-09` | `P1` | `Tradeoff — Worth Weighing` | Outage & Restart Recovery Gaps: Zero Startup DB Retry (`initialization-fail-timeout: 1ms`) and Abrupt Background Task Termination on `SIGTERM` | [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md) |
| `C11-10` | `P2` | `Tradeoff — Worth Weighing` | `LibraryHealthService` NAS Resilience & Concurrency Bugs: Non-Atomic Map Swap, `@PostConstruct` Startup Hang Risk, and Empty Bind-Mount False Positives | [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md) |
| `C11-11` | `P2` | `Tradeoff — Worth Weighing` | CI/CD Blind Spots, Broken Test Heap Env Var, Unpinned Privileged Action & Redundant Pipeline Steps | [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md) |
| `C11-12` | `P2` | `Worthy Sacrifice / Optional` | Deployment Templates & Helper Script Drift: Broken Helm Template, Dead `SWAGGER_ENABLED`, Podman Secret Reuse, Node 22/24 Mismatch & Missing `APP_VERSION` in Local Builds | [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md) |
