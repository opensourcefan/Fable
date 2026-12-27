# Audit Report — Chunk 12: Test Suite Blind Spots & Master Rollup (Cycle 2026-12-26-v4.17.4)

* **Cycle ID:** `2026-12-26-v4.17.4`
* **Date:** `2026-12-26`
* **App Version / Commit:** `v4.17.4` / `61408234c`
* **Auditor Model:** Antigravity (Chunk 12 Synthesis & Test Suite Auditor)
* **Scope Inspected:**
  * All 11 completed chunk reports in `audit/cycles/2026-12-26-v4.17.4/chunk-01-*.md` through `chunk-11-*.md` (`5,462` lines, `190` raw findings).
  * Backend test suite: `fable-api/src/test/java/` (`234` test files across `981` main Java files; direct deep-reads of `LibraryFileEventProcessorTest.java`, `SidecarServiceTest.java`, `KomgaServiceTest.java`, `TaskServiceTest.java`, `AppSettingControllerTest.java`, `SendEmailV2ServiceTest.java`, `OidcAuthServiceTest.java`, `BookRepositorySummaryMetadataDataJpaTest.java`, `BookOpdsRepositoryDataJpaTest.java`, `UnrarHelperIntegrationTest.java`, `PdfMetadataWriterTest.java`, `EpubMetadataWriterTest.java`, `CbxMetadataWriterTest.java`).
  * Frontend test suite: `fable-ui/src/app/**/*.spec.ts` (`111` spec files across `459` non-spec TS files; direct deep-reads of `book-patch.service.spec.ts`, `auth-interceptor.service.spec.ts`, `auth.guard.spec.ts`, `visual-viewport.util.spec.ts`, `tablet-navigation-gestures.service.spec.ts`, `tiered-menu-viewport.service.spec.ts`, `mobile-back-navigation.service.spec.ts`, `pdf-reader.component.spec.ts`, `cbx-reader.component.spec.ts`).
  * AI sidecar test suites: `docker/ai-search/tests/` (`14` test modules + `__init__.py`, including `test_compression.py` and `test_pipeline.py`) and `docker/ai-panel/` (`0` test files).

---

## 1. Executive Summary

* **Overall Application Health Rating:** `Needs Attention` for **Single-Admin LAN** deployments (several live broken features, silent data/progress loss traps, and performance drags—nearly all fixable via small surgical patches); `High Risk` for **Multi-User / Sandboxed** deployments (systemic missing `@PreAuthorize` / `LibraryVisibilityService` / content-restriction gates across external protocols, AI endpoints, email/upload/additional-file endpoints, and frontend logout caches).
* **Test Suite Health Rating:** `Solid Unit Base with Severe Integration & Boundary Blind Spots` (`345` total JS/Java test files + `14` unexecuted Python test modules, yet **zero** `MockMvc`/`@WebMvcTest`/Spring Security filter tests across 71 controllers, only **5** real JPA/Hibernate tests—all on H2 instead of MariaDB 11.4—and **zero** runtime unit tests for `ebook-reader`, `audiobook-player`, `pdf-reader` component logic, `CustomReuseStrategy`, i18n key parity, or `docker/ai-panel`).

### 1.1 Raw vs. Deduplicated Master Totals (Cycle `2026-12-26-v4.17.4`)

| Scope | P0 (Critical) | P1 (High) | P2 (Medium) | P3 (Low) | Total Findings | Unique `⚡ QUICK WIN` |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| **Chunks 01–11 Raw Subtotal** | `25` | `74` | `74` | `17` | `190` | `142` *(132 Sec-2 rows)* |
| **Strict Cross-Chunk Duplicates Merged** | `-3` | `-3` | `0` | `0` | `-6` | `-3` |
| **Chunks 01–11 Deduplicated Unique (App Code & Infra)** | **`22`** | **`71`** | **`74`** | **`17`** | **`184`** | **`139`** |
| **Chunk 12 New Findings (Test Suite Blind Spots)** | `0` | `4` | `4` | `0` | `8` | `6` |
| **Full-Cycle Deduplicated Grand Total (Chunks 01–12)** | **`22`** | **`75`** | **`78`** | **`17`** | **`192`** | **`145`** |

#### Per-Chunk Breakdown (Raw)
| Chunk | Domain | Health Rating | P0 | P1 | P2 | P3 | Total | Sec-2 `⚡ QW` | Sec-3 `⚡ QW` |
| :--- | :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **C01** | Backend Core, Security & Multi-User Isolation | High Risk *(multi-user)* | 6 | 5 | 4 | 1 | 16 | 11 | 11 |
| **C02** | DB Schema, JPA/Hibernate & Query Perf | Needs Attention | 0 | 6 | 7 | 2 | 15 | 10 | 10 |
| **C03** | Ingestion Pipeline, Watchers, Bookdrop & Staging | High Risk | 3 | 7 | 7 | 1 | 18 | 11 | 12 |
| **C04** | Metadata Engine, Scrapers, Covers & Writers | Needs Attention | 3 | 7 | 6 | 2 | 18 | 14 | 15 |
| **C05** | External Reader Protocols & Streaming | High Risk | 6 | 8 | 8 | 1 | 23 | 11 | 11 |
| **C06** | AI Stack (Panel Detection & Semantic Search) | High Risk | 3 | 5 | 6 | 1 | 15 | 11 | 13 |
| **C07** | Frontend Core, State, WebSockets & Perf | Needs Attention | 2 | 6 | 5 | 1 | 14 | 12 | 13 |
| **C08** | Browsers, Staging UI, Metadata Center & Bulk | Needs Attention | 0 | 7 | 12 | 4 | 23 | 15 | 15 |
| **C09** | Readers & Media Players (CBX/EPUB/PDF/Audio) | Needs Attention | 2 | 9 | 8 | 1 | 20 | 18 | 18 |
| **C10** | Mobile, Tablet, Responsive UX, A11y & i18n | Needs Attention | 0 | 5 | 6 | 2 | 13 | 9 | 10 |
| **C11** | Infra, Docker, CI/CD, Resilience & Tasks | Needs Attention | 0 | 9 | 5 | 1 | 15 | 10 | 14 |
| **C12** | Test Suite Blind Spots *(this report)* | Needs Attention | 0 | 4 | 4 | 0 | 8 | 6 | 6 |

*(Note: 10 findings across Chunks 03, 04, 06, 07, 10, 11 were tagged `Yes (⚡ QUICK WIN)` in Section 3 and grouped into consolidated rows in their Section 2 tables, explaining `142` finding-level vs `132` table-row raw Quick Wins across Chunks 01–11.)*

### 1.2 Top 3 Cycle-Wide Takeaways
1. **Live Single-Admin Stability & Data Safety Have ~12 Immediate Surgical Fixes:** Even on a single-admin LAN instance, Fable v4.17.4 ships with live broken paths that can be fixed in hours with minimal risk: the file watcher throws `LazyInitializationException` on every event (`C03-01`), `SidecarService.backupLibrarySidecars` hard-deletes an entire library if a NAS drops (`C04-01`), AI Search locks out library page loads on startup (`C06-02`), EPUB/PDF/Audiobook readers can silently drop or zero out reading progress (`C09-01`, `C09-02`), Komga page reading is 100% inverted (`C05-07`), and `resetBrowserPageZoom()` permanently locks pinch-zoom off on every page load (`C10-01`).
2. **Multi-User / Sandboxed Deployments Need a Cohesive Authorization Pass (Wave 2):** Nearly every external protocol (`Komga`, `Kobo`, `OPDS`, `Email`), AI controller (`AiSearchController`, `AiController`, `ComicPanelFlowController`), file endpoint (`AdditionalFileController`, `FileUploadController`), and frontend logout cache (`PagedBookBrowserStateService`, `CustomReuseStrategy`) was built assuming a trusted single-admin session. Because the backend test suite has **0** `MockMvc`/Security tests (`C12-01`), these regressions slipped in undetected.
3. **Disproportionate Speed & Reliability Payoff From Tiny Changes:** `139` of the `184` unique app findings (`75.5%`) qualify as **`⚡ QUICK WIN`** (`Effort: S`, `Risk: Low`, `Payoff: High`). Adding one `@EntityGraph` node (`metadata.comicMetadata`) + one additive index migration (`V166`), moving 4 hot DOM/rAF listeners outside `NgZone`, debouncing sidebar badges, and deduping 5s AI polling will make Fable feel dramatically faster immediately—with zero schema risk and zero Phone Mode impact.

### 1.3 Cross-Chunk Duplicate & Corroboration Map

#### A. Strict Duplicates Merged (6 Findings Subtracted from Raw Totals)
| Canonical ID (Kept) | Merged Duplicate ID(s) | Severity | Shared Root Cause |
| :--- | :--- | :---: | :--- |
| **`C01-03`** | `C06-01` *(+ `C01-02` on LLM keys)* | `P0` | Complete cross-library content exfiltration, unauthorized admin actions & plaintext LLM key disclosure across `AiSearchController`, `AiController`, `ComicPanelFlowController`. |
| **`C05-01` + `C05-02` + `C05-03`** | `C01-05` | `P0` | `C01-05` bundled Kobo singleton `token` race, Komga isolation bypass, and Kobo IDOR/isolation bypass; Chunk 05 cleanly decomposed them into 3 atomic P0 findings. |
| **`C01-06`** | `C05-04` | `P0` | Missing book access, library visibility & content restriction checks in `SendEmailV2Controller` / `SendEmailV2Service` (`⚡ QW`). |
| **`C01-11`** | `C04-04` | `P1` | Google Books API key logged in plaintext at `INFO` level in `GoogleParser.java:151-158` (`⚡ QW`). |
| **`C02-05`** | `C03-09` | `P1` | Outer `@Transactional` in `LibraryProcessingService.java:60` holding DB connections across scans while wrapping inner `REQUIRES_NEW` (HikariCP self-deadlock hazard). |
| **`C09-01`** | `C07-05` | `P0` | `BookPatchService.epubProgress$` (`book-patch.service.ts:27-66`) permanently dies on first HTTP error and drops final page turns via `exhaustMap` (`⚡ QW`). |

#### B. Partial Overlaps & Multi-Chunk Corroborations (Kept Separate for Distinct Sub-Issues, Fix Together)
| Corroborating IDs | Shared Surface / Theme | Distinct Parts Preserved in Each Finding |
| :--- | :--- | :--- |
| `C01-01` + `C03-10` | `AdditionalFileController` / `AdditionalFileService` | `C01-01` (P0) owns cross-library download/delete IDOR; `C03-10` (P1) adds unbounded heap ZIP OOM in `AdditionalFileService.zipDirectory()`. |
| `C03-02` + `C01-09` | `FileUploadController` / `FileUploadService` | `C03-02` (P0) owns upload visibility bypass; `C01-09` (P1) covers 6 other IDOR endpoints (file metadata, reviews, authors, bookdrop covers, sidecars, bulk ops). |
| `C05-05` + `C01-13` + `C02` Deferred | `EmailRecipientV2Service` | `C05-05` (P0) owns cross-user default email recipient corruption; `C01-13` (P2) retains Magic Shelf read IDOR & non-admin public shelf escalation. |
| `C05-06` + `C01-12` | `OpdsUserDetailsService` revocation | `C05-06` (P0) owns full OPDS staging leak, sandbox bypass & revocation; `C01-12` (P2) retains `?staged=true` bypass & `LibraryAccessAspect` personal-library bypass. |
| `C01-10` + `C03-07` | `BookEventBroadcaster` WS isolation | `C01-10` (P1) owns batch WS broadcast & `/topic/library-health`; `C03-07` (P1) adds `BookDropService` staged WS emit & `KoboAutoShelfService` tx/staging bug. |
| `C02-01` + `C04` Deferred | `Comic*Repository.deleteOrphaned()` | Independently caught by Chunk 02 (`clearAutomatically = true` detachment) and flagged in Chunk 04 deferred handoff. |
| `C02-05` + `C04-09` + `C04-10` + `C11-13` | Long `@Transactional` across I/O | `C02-05` (P1) covers core/pool-deadlock pattern; `C04-09` adds `MetadataFlushService` cancel misreporting; `C04-10` adds `BookMetadataUpdater` cover retries; `C11-13` covers `AppMigrationService`. |
| `C02-06` + `C03-15` + `C05-09` | Unclosed `Files.list()` FD leaks | `C02-06` (P1) covers `BookFileEntity.getFirstAudioFile()` inside grid TX; `C03-15` (P2) adds `FileFingerprint.java:55` & `AdditionalFileService.java:147`; `C05-09` (P1) adds `BookDownloadService.java:197` + double-heap ZIP OOM. |
| `C03-05` + `C11-10` | `LibraryHealthService` NAS mount recovery | `C03-05` (P1) covers partial-unmount deletion hazard; `C11-10` (P2) covers non-atomic map swap, `@PostConstruct` startup hang & empty bind-mount false positives. |
| `C04-17` + `C11-06` | `TempFetchedMetadataCleanupTask` | `C04-17` (P3) also covers `toggleFieldLocks` reflection whitelist; `C11-06` (P1) covers startup orphan-recovery race, `ACCEPTED` & `CANCELLED` `completedAt`. |
| `C01-15` + `C06-13` | `AiPanelDetectionEnabledInterceptor` | `C01-15` (P2) covers `/scan-missing` bypass + DuckDuckGo proxy; `C06-13` (P2) covers embedding/panel stop/cancel & concurrency gaps. |
| `C06-03` + `C11-07` | `docker/ai-search` `HF_HOME` split | `C06-03` (P0) covers `shutil.rmtree` path traversal + `app.py` cache path; `C11-07` (P1) covers `dev.docker-compose.yml` env split, `AUTO_CLEANUP_MODELS` & Ollama log. |
| `C07-10` + `C10-04` | `TabletNavigationGesturesService` death | `C10-04` (P1) owns `start()→stop()→start()` bug + `touchcancel` Kiosk sheet; `C07-10` (P2) retains `AppLayoutComponent` `router.events` leak. |
| `C07-13` + `C08-08` + `C10` Deferred | Multiplied 5s `/api/v1/ai-search/status` polling | `C07-13` (P2) covers Topbar polling + expensive sidebar getters; `C08-08` (P2) covers stacked `BookSearcher` + detached `BookBrowser` 5s loops. |
| `C08-19` + `C09-20` + `C10-08` | `.agent/AGENTS.md` §1 missing explicit `'X'` close | Distinct UI surfaces: Browser/Metadata popovers (`C08-19`), Reader overlays (`C09-20`), and Topbar/Mobile popovers + `#langMenuMobile` (`C10-08`). |
| `C05-08` + `C01` Deferred | `KomgaService.getCollections()` HTTP 500 | Independently spotted by Chunk 01 (deferred) and confirmed in Chunk 05 (`C05-08`, P1). |

---

## 2. Top 20 "Little Changes → Huge Wins" (`⚡ QUICK WIN`) Master Ranked Table

Strictly deduplicated across Chunks 01–12, ranked by **Impact / Effort**. Every item is `Effort: S` and `Risk: Low`.

| Rank | Finding ID(s) | Sev | Title & Exact Fix | Location (`file:line`) | Deployment Impact | Tradeoff | Expected Payoff |
| :---: | :--- | :---: | :--- | :--- | :---: | :---: | :--- |
| **1** | `C03-01` | `P0` | **Fix Live File Watcher `LazyInitializationException`** — fetch `libraryPaths` via `@EntityGraph`/`JOIN FETCH` in `LibraryRepository` | `LibraryRepository.java:12`, `LibraryFileEventProcessor.java:150` | **Both** *(LAN & Multi-User)* | Pure Win | Restores live file-watcher ingestion across every watched library (currently throws on every event). |
| **2** | `C04-01` | `P0` | **Guard `SidecarService.backupLibrarySidecars` Against NAS Drops** — check root mount health & refuse mass-prune on offline mounts | `SidecarService.java:160-197` | **Both** | Pure Win | ~10 lines prevent catastrophic full-library hard-deletion during a transient NAS/SMB disconnect. |
| **3** | `C06-02` | `P0` | **Eliminate AI Search `/health` Lock Freeze & Double Call** — release `_load_lock` during HF load, cache status 15–30s (3s timeout), remove 2nd call | `docker/ai-search/app.py:206`, `AiSearchHealthService.java:23`, `BookService.java:287,327` | **Both** | Pure Win | Ends app-wide library page freezes on AI startup/restart and cuts hundreds of blocking HTTP calls/min. |
| **4** | `C09-01` *(+ `C07-05`)* | `P0` | **Stop Permanent EPUB Progress Loss** — add inner `catchError` & replace `exhaustMap` with `debounceTime + switchMap` in `epubProgress$` | `fable-ui/.../book/service/book-patch.service.ts:27-66` | **Both** | Tradeoff *(tiny debounce; flush on exit)* | ~8 lines stop a single transient HTTP error from killing EPUB saves for the rest of the session & losing final page turns. |
| **5** | `C09-02` | `P0` | **Stop PDF & Audiobook `0%`/`0:00` Progress Overwrites** — gate `ngOnDestroy()` progress save behind `hasLoaded`/`hasUserNavigated` | `pdf-reader.component.ts:376`, `audiobook-player.component.ts:172` | **Both** | Pure Win | Prevents fast back-navigation or slow API loads from wiping hours of saved reading/listening progress. |
| **6** | `C02-01`, `C02-02` | `P1` | **Remove `clearAutomatically = true` Detachment Crashes** — drop flag on 4 `Comic*Repository` & `BookReviewRepository`; move review scrape out of `@Transactional` | `ComicCharacterRepository.java:14` (+3 siblings), `BookReviewRepository.java:14`, `BookReviewService.java:107-125` | **Both** | Pure Win | Eliminates Hibernate `LazyInitializationException` on rescans, stops silent loss of `metadataMatchScore`/`stagingCompletedAt`, unbreaks review refresh. |
| **7** | `C05-07`, `C05-08`, `C02-03` | `P1` | **Unbreak Komga API (3-Line Triple Fix)** — flip inverted `if (isPDF)`, fix `getCollections()` 500, use 2-step ID fetch in `getAllBooks()` | `KomgaService.java:202,283,347`, `BookRepository.java:574-599` | **Both** | Pure Win | Immediately restores 100% of Komga comic/PDF page reading, `/collections`, and `/books` under Hibernate 7. |
| **8** | `C03-03` | `P0` | **Fix `UnrarHelper` Subprocess Deadlock & Zombie Leaks** — drain stdout/stderr concurrently, add `-p-`, enforce `waitFor` timeout + `destroyForcibly()` | `UnrarHelper.java:55-131` | **Both** | Pure Win | Eliminates permanent library scan hangs on password-protected or corrupt RAR5/CBR archives. |
| **9** | `C02-07`, `C02-08` | `P2` | **Eliminate 100-Query Grid N+1 Storm + Add `V166` Composite Indexes** — add `"metadata.comicMetadata"` to `findAllGridSummaryByIds` + additive Flyway migration | `BookRepository.java:145`, new `db/migration/V166__*.sql` | **Both** | Pure Win | Cuts up to 100 N+1 queries on *every* paged library grid load and turns full-table scans (hashes, series, staging, AI badges) into B-tree lookups. |
| **10** | `C10-01` | `P1` | **Stop Permanent `user-scalable=no` Viewport Lock** — ignore already-locked meta in `resetBrowserPageZoom()` & remove duplicate boot `syncFullscreenState()` | `visual-viewport.util.ts:43`, `app.topbar.component.ts:205,420` | **Both** *(All modes incl. Phone)* | Tradeoff *(restores intended scalable chrome)* | Restores pinch-to-zoom accessibility across desktop, tablet, and Phone Mode on every page load & fullscreen toggle. |
| **11** | `C10-02`, `C10-03`, `C10-04` *(+ `C07-10`)* | `P1` | **Fix 3 Broken Daily UI Controls** — teleport Theme Configurator (`<p-popover appendTo="body">`), use `#mobileDirPop` on Tablet, recreate `sub` in `TabletNavigationGesturesService.start()` | `app.topbar.component.html:245`, `book-browser.component.ts:480`, `tablet-navigation-gestures.service.ts:174` | **Both** *(Zero Phone Mode change)* | Pure Win | Unclips invisible Theme Configurator, unbreaks Tablet Directory Explorer, and stops Tablet gestures from dying after visiting any reader. |
| **12** | `C07-06`, `C09-15` | `P1` | **Move Hot `mousemove`/Scroll/`rAF` Listeners Outside `NgZone`** — `runOutsideAngular` on divider drag, reading activity, EPUB hover, and CBX joystick | `resizable-divider.directive.ts:106`, `reading-session.service.ts:336`, `ebook-reader.component.ts:567`, `cbx-reader.component.ts:2398` | **Both** | Pure Win | Eliminates 60–120 Hz full-tree Angular change detection thrashing during drags, scrolling, EPUB reading, and CBX joystick panning. |
| **13** | `C07-08`, `C08-08`, `C08-09` | `P1` | **Eliminate Frontend HTTP Storms** — throttle `SidebarBadgeRefreshService` (`leading+trailing`), guard `AppMenuComponent.initMenus()`, share/pause 5s AI status poll, dedupe 11+ duplicate Stats/Bookdrop calls | `sidebar-badge-refresh.service.ts:9`, `app.menu.component.ts:222`, `book-searcher.component.ts:131`, `library-stats.component.ts:68` | **Both** | Pure Win *(with leading+trailing throttle)* | Cuts 70+ req/min background polling, 5–6× duplicate Stats fetches, and badge storms during bulk imports. |
| **14** | `C11-01`, `C11-02`, `C11-05`, `C11-08` | `P1` | **Fix Task Lock Leaks, Silent Cron Failures, Docker `HEALTHCHECK` & `.dockerignore`** — rollback `runningTasks` on throw, honor `TaskStatus.FAILED`, fix `FABLE_PORT` expansion & legacy `booklore-*` paths | `TaskService.java:248,328`, `Dockerfile:63-80`, `Dockerfile.ci:20`, `.dockerignore:1-15` | **Both** | Pure Win | Stops permanent `409 CONFLICT` task lockups, restores admin alerts on failed crons, fixes broken container healthchecks, cuts Docker context from GB→MB. |
| **15** | `C09-03`–`C09-06`, `C09-10`, `C09-11` | `P1` | **Reader Daily-Driver 6-Fix Bundle** — remove `window.message` leak, fix per-page bookmark leak, remove shadowed `MessageService`, clear `mediaSession`/audio on destroy, blur range sliders on `pointerup`, call `scheduleProgressSave()` in CBX scroll | `event.service.ts:64`, `ebook-reader.component.ts:82,245`, `audiobook-player.component.ts:151`, `cbx-footer.component.html:41`, `cbx-reader.component.ts:1168` | **Both** | Tradeoff *(`C09-10` blur on `pointerup` only)* | Fixes dead click/tap on 2nd EPUB, blackholed EPUB toasts, ghost audiobook playback, CBX `ArrowRight` focus trap, and lost infinite-scroll progress. |
| **16** | `C04-02`, `C04-03`, `C04-06` | `P0` | **Harden Metadata File Writers** — same-FS temp + atomic swap with backup, OPF/cover `startsWith(tempDir)` traversal check, preserve locked PDF fields | `EpubMetadataWriter.java:218,456`, `PdfMetadataWriter.java:121-216` | **Both** | Pure Win | Prevents permanent book corruption on crash/NAS swap, arbitrary file overwrite via crafted EPUBs, and silent erasure of locked PDF fields. |
| **17** | `C01-01`, `C01-06` *(+ `C05-04`)*, `C03-02`, `C05-01`, `C05-05` | `P0` | **Close 5 Surgical Multi-User P0 Isolation & Corruption Flaws** — remove mutable `KoboController.token` field; enforce visibility/ownership in AdditionalFile, Email, Upload & EmailRecipientV2 | `KoboController.java:37`, `AdditionalFileController.java:61`, `SendEmailV2Controller.java:27`, `FileUploadService.java:69`, `EmailRecipientV2Service.java:44-81` | **Multi-User** *(+ multi-Kobo LAN)* | Pure Win | Closes 5 P0 cross-user file/email/upload IDORs, Kobo token leakage, and cross-user default-recipient corruption in ~30 lines total. |
| **18** | `C01-02`, `C01-04`, `C01-08`, `C01-11` *(+ `C04-04`)* | `P0` | **Redact Secrets & Close Auth/OIDC Guardrails** — redact secrets in `/settings`, `/llm-profiles`, `/export`, `GoogleParser` logs; enforce `allowLocalLinking` in OIDC lock fallback; add JWT `typ` claim | `AppSettingController.java:41`, `OidcAuthService.java:231`, `JwtUtils.java:40`, `GoogleParser.java:157` | **Multi-User** *(+ LAN secret hygiene)* | Pure Win | Stops plaintext API keys/OIDC secrets in logs & responses, blocks OIDC local-admin takeover, and stops 30-day refresh tokens acting as access tokens. |
| **19** | `C07-01`, `C07-02`, `C07-03`, `C07-11` | `P0` | **Fix Frontend Logout Isolation, Auth Deadlock & Cold-Reload Guards** — clear paged caches/shelves/`CustomReuseStrategy` on logout, add `finalize()` to `isRefreshing`, add `filter(s => s.loaded)` to 4 guards | `paged-book-browser-state.service.ts:20`, `custom-reuse-strategy.ts:8`, `auth-interceptor.service.ts:46`, `core/security/guards/*.guard.ts` | **Both** *(P0 Multi-User / P1 LAN)* | Tradeoff *(`C07-02` LRU cap vs 0ms back-nav)* | Prevents cross-user data leaks on shared devices, stops permanent auth deadlocks on cancelled requests, fixes `/dashboard` bounce on reload. |
| **20** | `C06-03`, `C06-04`, `C06-06`, `C06-07`, `C06-08` | `P0` | **Harden AI Sidecars (`ai-search` + `ai-panel`)** — fix `shutil.rmtree` traversal & HF path, `conn.ping(reconnect=True)`, filter `b.deleted`, check HTTP status codes, lock `YOLO.predict()` | `docker/ai-search/app.py:171,1579`, `retrieval.py:359`, `AiSearchService.java:1335`, `docker/ai-panel/app.py:207` | **Both** | Pure Win | Eliminates container dir wipe, idle MariaDB disconnects, silent sidecar 500s, deleted-book search ghosts, and concurrent YOLO crashes. |

### 2b. Master Speed, Usability & Access Tradeoff Callouts (Chunks 07–11)

Across **Chunks 07–11 (`85` findings total)**, **`60` (`70.6%`) are `Pure Win`** (fixes make Fable strictly faster or restore broken features with zero UX cost), **`20` (`23.5%`) are `Tradeoff — Worth Weighing`**, and **`5` (`5.9%`) are `Worthy Sacrifice / Optional`**. Review this table before implementing any item that could trade away speed, instant LAN access, or clean UI ergonomics:

| Finding ID(s) | Verdict | What the User Feels Today | What Fixing Might Cost (Speed / Clicks / Chrome / Access) | Recommended Sweet Spot |
| :--- | :---: | :--- | :--- | :--- |
| **`C07-02`** | `Tradeoff — Worth Weighing` | Switching back to Library/Series/Authors is **instant (0ms)**, but detached views grow RAM over long sessions and persist across soft-logout. | Tight LRU eviction (e.g., 3–4 routes) forces full grid re-renders when hopping across 5+ libraries. | **Clear on logout (`Pure Win`) + fix detached pollers (`C08-08`).** Keep a generous LRU cap (6–8 desktop, 3–4 tablet/mobile) or skip tight LRU if desktop RAM is ample. |
| **`C07-09`** | `Tradeoff — Worth Weighing` | Cold boot downloads `4.67 MB` raw (`1.13 MB` gzip) once; every dialog thereafter opens in **0ms**. | Lazy-loading dialogs adds ~30–80ms first-click LAN fetch when opening Metadata Center / Bulk Edit / Upload. | Convert unused **routes** (`Setup`, `Login`, `Authors`, `Series`) & `@defer` AI search when disabled. **Keep top 2–3 frequent dialogs eager** (worthy sacrifice on fast LAN). |
| **`C07-08`** | `Tradeoff — Worth Weighing` | Bulk imports fire hundreds/thousands of sidebar badge queries, slowing the UI. | Trailing-only debounce adds ~300–400ms lag on single-book edits. | Use `throttleTime(350, asyncScheduler, { leading: true, trailing: true })` → **0ms instant update** for single edits + throttled bulk imports. |
| **`C07-12`** | `Tradeoff — Worth Weighing` | Sleeping a laptop/tablet can leave stale grids after WebSocket reconnect. | Aggressive resync on every tab switch causes cover flicker & extra fetches. | Trigger resync **only** on real STOMP reconnect, `online`, or hidden > 30–60s (safe `JSON.parse` + single STOMP boot remain `Pure Win`). |
| **`C08-02`** | `Tradeoff — Worth Weighing` | Bulk Author delete works in 1 click, but misclicks permanently wipe authors (including hidden filtered-out selections). | Adds 1 confirmation click before deleting authors. | **Worthy trade:** Add confirm dialog + prune hidden selections (consistent with Book Browser). |
| **`C08-12`** | `Tradeoff — Worth Weighing` | Library search filters on every keystroke, but paged grids remount all card DOM on every letter (flicker/lag). | Heavy debounce (300–500ms) makes typing feel sluggish on small LAN libraries. | Short **`150ms` debounce** + instant clear on `X`/`Enter`, plus avoid unnecessary `gridRenderVersion` DOM teardown. |
| **`C08-19`, `C09-20`, `C10-08`** | `Tradeoff — Worth Weighing` | Compact desktop popovers (`Sort`, `Columns`, `Filter`, single-select dropdowns) look clean and close on outside click, but touchscreens lack explicit `X` close controls. | Adding header bars with `X` buttons to every small desktop dropdown adds visual clutter and vertical height. | Add inline `X` in **existing** header rows (zero extra height) and touch/tablet sheets; keep compact single-select desktop dropdowns minimal. (`#langMenuMobile` `appendTo="body"` + auto-close is `Pure Win`.) |
| **`C09-01`, `C09-18`** | `Tradeoff — Worth Weighing` | EPUB `exhaustMap` silently drops saves; PDF fires a POST on every scrolled page. | Debouncing (`500–1500ms`) adds a small window before writes hit the server if the tab is hard-killed. | Pair tight debounce (`500–800ms` EPUB, `1000ms` PDF) with guarded `ngOnDestroy()` + `pagehide` flush (`C09-19`). |
| **`C09-10`** | `Tradeoff — Worth Weighing` | After scrubbing CBX/EPUB footer slider, keyboard `→` skips panels or locks on Page 1 in Two-Page mode. | Blurring on every `(input)`/`(change)` breaks keyboard-only users who `Tab` to the slider intentionally. | Blur **only on `pointerup`/`mouseup`**, Go-To-Page submit, and footer auto-hide — preserves keyboard `Tab` scrubbing. |
| **`C09-12`** | `Tradeoff — Worth Weighing` | CBX Magnifier in Panel Mode stacks zoom (`3×` × `4×` = `12×+` blur) and freezes stale crops on `→`. | Normalizing lens zoom down to full-page scale could feel too weak on tiny speech bubbles inside a panel. | Always refresh lens on `→` (`Pure Win`); cap total effective zoom (~`6×–8×`) or add a modest `1.5×–2×` boost over panel scale instead of unbounded multiplication. |
| **`C09-13`** | `Tradeoff — Worth Weighing` | Double-clicking in CBX Panel Mode mutates saved `fitMode = ACTUAL_SIZE` and shoots panels off-screen. | Blocking double-click completely removes quick 1:1 pixel zoom in Panel Mode. | Block `fitMode = ACTUAL_SIZE` mutation; map double-click in Panel Mode to a safe panel zoom toggle/reset. (RTL grid & spread fixes are `Pure Win`.) |
| **`C10-01`** | `Tradeoff — Worth Weighing` | Pinch-to-zoom is accidentally locked (`user-scalable=no`) across the whole app on boot. | Some touch users prefer non-reader chrome not zooming accidentally on rapid taps. | Fix double-call bug to restore Fable's intended split: scalable normal pages + zoom-locked readers only (respects Phone Mode Lock). |
| **`C11-03`, `C11-07`, `C11-09`, `C11-10`, `C11-11`** | `Tradeoff — Worth Weighing` | Slow DB recovery crashes Fable on boot; `flyway.repair()` runs silently; AI containers run as root; CI skips pytest. | `initialization-fail-timeout: 60000` delays fail-fast on bad DB creds; dropping auto-repair could affect legacy Booklore DBs; non-root AI containers need host volume `chown`; extra CI steps add ~30s. | Gate runtime `flyway.repair()` via env var; use `PUID`/`PGID` `su-exec` in AI containers; run `pytest` in parallel (path-filtered) and deduplicate `npm ci` so CI actually gets **faster**. |
| **`C08-22`, `C08-23`, `C10-12`, `C10-13`, `C11-12`** | `Worthy Sacrifice / Optional` | Minor `console.log` noise, unmemoized Magic Shelf dropdown getters, raw `matchMedia` dialog sizing, minor press-jump polish, and Helm/Podman example chart drift (if using Docker Compose only). | Touching these delivers negligible day-to-day benefit for non-trivial churn. | **Defer / skip** unless actively working in those files (cherry-pick only the 1-line `scrollLock` destroy guard in `C10-12` and dead `SWAGGER_ENABLED` doc cleanup in `C11-12`). |

---

## 3. Test Suite Blind Spot Findings (Chunk 12)

### `[C12-01]` Zero Spring MVC / Spring Security / AOP Integration Tests Across All 71 Backend Controllers
* **Severity:** `P1`
* **Quick Win:** `No` *(full 71-controller matrix is Medium effort; adding a baseline security smoke suite for top P0 controllers is `S`)*
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:** `fable-api/src/test/java/org/fable/controller/` (`10` of `71` controllers tested; `0` `@WebMvcTest`, `0` `@AutoConfigureMockMvc`, `0` `MockMvc`, `0` `@WithMockUser`, `0` `@PreAuthorize` assertions across all `234` test files)
* **What the User Actually Sees / Feels:**
  Invisible during normal runtime, *except* that security/visibility regressions pass CI green and reach live deployments undetected (primarily impacting multi-user/sandboxed households).
* **Speed / Usability / Access Tradeoff:**
  Zero runtime app speed or UX impact. Adds ~10–15s to backend test suite boot time if a new Spring context is spawned; sweet spot is sharing one cached `@SpringBootTest` + `@AutoConfigureMockMvc` context covering only P0/P1 endpoints first.
* **Evidence & Failure Mechanism:**
  A full scan of all `234` backend test files shows `123` `@ExtendWith(MockitoExtension.class)` unit tests, `9` `@SpringBootTest` tests, `1` `@DataJpaTest` test, and **zero** `MockMvc` / `@WebMvcTest` / Spring Security filter-chain tests. Every existing controller test—e.g., `AppSettingControllerTest.java#L22-L93`—instantiates the controller directly via `@InjectMocks` and invokes Java methods directly. This completely bypasses:
  1. `SecurityConfig` filter chain ordering (`JwtAuthenticationFilter`, `KoboAuthenticationFilter`, `KomgaAuthenticationFilter`, `OpdsUserDetailsService`).
  2. Spring Method Security (`@PreAuthorize`) and custom AOP aspects (`@CheckBookAccess`, `@CheckLibraryAccess`).
  3. `WebMvcConfig` interceptors (`AiPanelDetectionEnabledInterceptor`, `KomgaCleanInterceptor`).
  4. HTTP serialization/redaction of DTOs (`GET /api/v1/settings`, `GET /api/v1/ai/search/llm-profiles`).
* **User / Live-App Impact:**
  This single blind spot allowed **13+ P0/P1 multi-user isolation and secret-exposure bugs** to ship undetected: `C01-01` (`AdditionalFileController`), `C01-02` (`AppSettingController` / `AiSearchController`), `C01-03` (`AiSearchController` / `AiController` / `ComicPanelFlowController`), `C01-06`/`C05-04` (`SendEmailV2Controller`), `C01-09` (7 IDOR endpoints), `C01-15` (unintercepted `/scan-missing` & DuckDuckGo proxy), `C03-02` (`FileUploadController`), and `C05-02`/`C05-03`/`C05-06` (Komga/Kobo/OPDS isolation).
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Introduce a lightweight `@SpringBootTest` + `@AutoConfigureMockMvc` (or `@WebMvcTest` with `SecurityConfig` + AOP aspects imported) security contract suite that asserts: (a) a non-admin user without library access receives `403` on every mutating/download/AI/email/upload/additional-file endpoint, (b) non-admin `GET /api/v1/settings` and `/llm-profiles` never contain plaintext secrets, and (c) revoked `canAccessOpds` / refresh tokens are rejected by filters.
* **Regression & Side-Effect Check:**
  Test-only addition; zero production runtime impact. Keep mocked repositories/beans scoped to a single shared Spring test context so CI runtime stays under 15 seconds.
* **Suggested Verification:**
  Add `SecurityControllerIsolationMockMvcTest.java` and run `./gradlew test --tests "*SecurityControllerIsolationMockMvcTest*"`.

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

### `[C12-03]` Zero Runtime Unit Tests for EPUB Reader, Audiobook Player, PDF Reader Logic & `BookPatchService.epubProgress$`
* **Severity:** `P1`
* **Quick Win:** `No` *(building full reader harnesses is `M`; adding `book-patch.service.spec.ts` `epubProgress$` error-recovery test is `S`)*
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/readers/ebook-reader/` (`32` TS files, **`0` `.spec.ts` files**)
  * `fable-ui/src/app/features/readers/audiobook-player/` (`4` TS files, **`0` `.spec.ts` files**)
  * `fable-ui/src/app/features/readers/pdf-reader/pdf-reader.component.spec.ts#L1-L45` (all 26 tests are `readFileSync` static HTML/SCSS/TS string assertions—**0** component instantiations)
  * `fable-ui/src/app/features/book/service/book-patch.service.spec.ts#L1-L142` (only 2 tests: `updateBookShelves` & `updateFileType`; **0** tests for `saveEpubProgress()` / `epubProgress$`)
* **What the User Actually Sees / Feels:**
  Reading/listening progress loss, broken 2nd-EPUB clicks, and missing EPUB toasts ship straight to live users because the existing PDF spec only checks HTML strings and EPUB/Audiobook have zero tests.
* **Speed / Usability / Access Tradeoff:**
  `Pure Win` — zero runtime app impact; targeted Vitest specs for progress-saving & destroy lifecycles run in < 1 second.
* **Evidence & Failure Mechanism:**
  All three non-CBX readers lack runtime behavioral tests. In `pdf-reader.component.spec.ts#L22-L44`, every test reads raw template text with `readFileSync` and asserts attribute strings; `PdfReaderComponent` is never instantiated, so `ngOnDestroy()` (`C09-02`), `updateProgress()` (`C09-07`), and `persistAnnotations()` (`C09-08`) are never executed. Meanwhile, `book-patch.service.spec.ts` never calls `saveEpubProgress()`, completely missing the unhandled error inside `exhaustMap` that permanently kills EPUB progress saving (`C09-01`/`C07-05`).
* **User / Live-App Impact:**
  Directly allowed **both frontend reader P0s** (permanent EPUB progress pipeline death `C09-01`, `0%`/`0:00` progress wipes on destroy `C09-02`) and **7 P1 reader bugs** (`C09-03`–`C09-09`, including dead click/tap on 2nd EPUB, blackholed EPUB toasts, ghost audiobook playback, and broken folder-audiobook sleep timers) to ship unchallenged.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Immediate (`S`): Add `saveEpubProgress()` HTTP-503 recovery & rapid-turn flush tests to `book-patch.service.spec.ts`.
  2. Immediate (`S`): Add lightweight runtime unit specs for `ReaderEventService.destroy()` (`window.message` cleanup), `AudiobookPlayerComponent.ngOnDestroy()` (`hasLoaded` guard + `mediaSession`/audio pause), and `PdfReaderComponent.ngOnDestroy()` / `persistAnnotations([])`.
* **Regression & Side-Effect Check:**
  Test-only; preserve the existing static template regression tests in `pdf-reader.component.spec.ts` (they guard Phone Mode toolbar wiring!).
* **Suggested Verification:**
  `cd fable-ui && npx vitest run src/app/features/book/service/book-patch.service.spec.ts src/app/features/readers/`.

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

## 4. Phased Remediation Roadmap (Zero-Regression Live Self-Hosted Discipline)

Designed so each release batch is **small, independently shippable, rollback-safe, and respects Fable's permanent constraints** (zero breaking Flyway edits, Phone Mode Lock preserved, `.agent/AGENTS.md` compliance).

### Wave 1 — Immediate: Live Stability, Data-Loss Prevention & High-Payoff 1-Line Fixes
*Goal: Eliminate every crash, silent data/progress wipe, and broken daily feature affecting live single-admin and multi-user deployments.*

#### Batch `v4.17.5` — Backend Live Stability & Data-Loss Guardrails *(~1 day, zero DB migrations)*
* **Scope:**
  * `C03-01`: Fix `LibraryFileEventProcessor` `LazyInitializationException` (`JOIN FETCH` / `@EntityGraph` on `LibraryEntity.libraryPaths`) + `C03-06` (5 watch-lifecycle fixes) + `C03-08` (`rescanLibrary()` walker for `BOOK_PER_FOLDER`).
  * `C04-01`: Add NAS mount-health & mass-missing threshold guard in `SidecarService.backupLibrarySidecars` before calling `bookDeletionService.deleteRemovedBooks()`.
  * `C02-01` + `C02-02`: Remove `clearAutomatically = true` from 4 `Comic*Repository.deleteOrphaned()` repos & `BookReviewRepository.deleteByBookId()`; move `BookReviewService.refreshReviews()` HTTP scrape outside `@Transactional`.
  * `C02-06` + `C03-15`: Wrap leaked `Files.list()` streams in `try-with-resources` (`BookFileEntity`, `FileFingerprint`, `AdditionalFileService`).
  * `C05-07` + `C05-08` + `C02-03`: Unbreak Komga API (flip `if (isPDF)`, fix `getCollections()` 500, 2-step `getAllBooks()` pagination).
  * `C03-03`: Fix `UnrarHelper` pipe deadlock, `-p-`, timeout, and `destroyForcibly()`.
  * `C11-01` + `C11-02` + `C11-05` + `C11-06` + `C11-08` + `C11-09`: Rollback `TaskService.runningTasks` on throw, honor `TaskStatus.FAILED` in `runSync()`, fix startup orphan-recovery order & `ACCEPTED`/`CANCELLED`, fix `Dockerfile`/`Dockerfile.ci` `HEALTHCHECK` & `.dockerignore`, set Hikari `initialization-fail-timeout: 60000` + graceful task shutdown.
  * `C06-02` + `C06-04` + `C06-07` + `C06-08`: Release `_load_lock` during HF model load + cache `/health` (15–30s TTL) + remove double call in `BookService`; check HTTP errors in `AiSearchService`/`AiSearchHealthService`; add `conn.ping(reconnect=True)` in `ai-search`; add inference lock around `YOLO.predict()` in `ai-panel`.
* **Live-DB / Safety Notes:** Zero Flyway schema changes. All fixes are pure Java/Python/Dockerfile logic.
* **Verification Gate:** `./gradlew test` (plus new Wave 1 regression tests from `C12-02`, `C12-04`, `C12-06`), `pytest docker/ai-search/tests`, verify `docker build` context size & container `healthy` status, live-test adding a file to a watched library and opening a comic via Komga.

#### Batch `v4.17.6` — Frontend Readers, Viewport Lock & Broken Daily UI Fixes *(~1 day, zero DB migrations)*
* **Scope:**
  * `C09-01` (`+ C07-05`): Add `catchError` + `debounceTime + switchMap` in `BookPatchService.epubProgress$`.
  * `C09-02`: Gate PDF & Audiobook `ngOnDestroy()` progress save behind `hasLoaded`/`hasUserNavigated`.
  * `C09-03`–`C09-11`: Remove `window.message` leak in `ReaderEventService`, fix per-page `bookmarks$` leak & `relocateTimeout`, remove shadowed `MessageService` in `EbookReaderComponent`, pause `<audio>` & clear `mediaSession` on destroy, persist PDF touch/sidebar jumps & empty `[]` annotations, fix folder-audiobook "End of Chapter" sleep timer, blur range sliders on pointerup/change, call `scheduleProgressSave()` in CBX infinite scroll.
  * `C10-01`: Fix double `resetBrowserPageZoom()` permanently locking `<meta name="viewport">` to `user-scalable=no` (restores pinch-zoom across Desktop, Tablet, and Phone Mode without changing any Phone Mode CSS/layout).
  * `C10-02` + `C10-03` + `C10-04` (`+ C07-10`) + `C10-05`: Teleport `<app-theme-configurator>` into `<p-popover appendTo="body">` (with close button), enable `#mobileDirPop` for Tablet Mode, recreate `this.sub` in `TabletNavigationGesturesService.start()` + handle `touchcancel`, fix `AppLayoutComponent` `router.events` leak, fix mobile search/notifications back-navigation race.
  * `C07-03` + `C07-07` + `C07-11`: Add `finalize()` to `isRefreshing` lock, gate `LibraryHealthService` on auth token, block 401 refresh without refresh token, scope `MetadataProgressService` poller to live `userState$`, fix all 4 cold-reload permission guards.
  * `C08-01` + `C08-02` + `C08-03` + `C08-05` + `C08-06` + `C08-07`: Fix stuck `WriteProgressService` banner, confirm & prune bulk author delete, fix Notebook infinite spinners, fix `MetadataSearcher` `'id'→'bookId'`, fix `MagicShelf`/`DashboardSettings` leaks, fix `AuthorBrowser` infinite spinner & detached `router.events`.
* **Phone Mode Lock & Speed-Tradeoff Guardrail:** `C10-01` & `C10-05` fix JS viewport/history bugs without altering any `@media (max-width: 768px)`, `body.layout-phone`, or `.staging-triage-tabs--phone-row` styling. `C10-02`–`C10-04` apply strictly to Desktop/Tablet modes. Apply the sweet spots from Section 2b (`C09-01` tight debounce + exit flush; `C09-10` blur on `pointerup` only so keyboard `Tab` scrubbing stays intact; `C08-02` confirm + prune hidden selections).
* **Verification Gate:** `cd fable-ui && npm test` (plus new Wave 1 specs from `C12-03`, `C12-05`), `npm run build`, manual smoke check in Desktop, Tablet, and Phone Mode (confirming Phone Mode layout unchanged and pinch-zoom unlocked).

---

### Wave 2 — Short-Term: Performance Quick Wins, Multi-User Security Hardening & Operational Polish
*Goal: Deliver visible UI/DB speedups, close all multi-user P0/P1 isolation gaps, harden file writers/CI, and lock in regression tests.*

#### Batch `v4.17.7` — Performance Quick Wins & Additive DB Index Migration (`V166`) *(~1 day)*
* **Scope:**
  * `C02-07` + `C02-08` + `C02-09` + `C02-10` + `C02-04`: Add `"metadata.comicMetadata"` to `findAllGridSummaryByIds`, ship additive `V166__add_hot_query_indexes.sql` (`book_file`, `book_embeddings`, `book_metadata`, `book`, `metadata_fetch_proposals`), convert `UserBookProgressEntity`/`UserBookFileProgressEntity` `@ManyToOne` to `LAZY`, replace over-fetching with ID-only queries, fix Magic Shelf `LEFT JOIN ... ON user_id` (`C02-04`).
  * `C02-05` quick win (`C02-QW8`): Remove outer `@Transactional` from `BookMetadataService.bulkUpdateMetadata` and `wipeBookMetadata`.
  * `C07-06` + `C09-15` + `C10-09` + `C10-11`: Move hot listeners (`ResizableDividerDirective`, `ReadingSessionService`, EPUB `mousemove`, CBX joystick `rAF`, `AppTopBarComponent` dismiss, `MobileUxService` resize) outside `NgZone`; remove 150ms initial `body.layout-*` delay.
  * `C07-08` + `C07-13` + `C08-08` + `C08-09` + `C08-10` + `C08-14` + `C08-20`: Debounce `SidebarBadgeRefreshService`, guard `AppMenuComponent.initMenus()`, cache `isRouteActive`, share/pause 5s AI status polling, eliminate 11+ duplicate Stats/Bookdrop/AuditLog/StoryArc calls, hoist `JSON.parse(magicShelf.filterJson)`, fix `BookTable` WS scroll jump, add `shareReplay(1)` to `filteredSeries$`/`filteredAuthors$`.
  * `C05-10` + `C05-12` + `C05-13` + `C05-15` + `C05-16` + `C05-19`: Fix `ReadingSessionService` `0..1` vs `0..100` stats scale, remove `readOnly = true` on `KoboSettingsService`, stop alt-format overwriting primary progress, fix `CbxReaderService.sortNaturally()` 10-digit crash, add HTTP caching headers & collapse 3× EPUB / 2× audiobook lookups, XML-escape OPDS `<id>` & fix `/surprise` `ORDER BY RAND()`.
  * `C06-09` + `C06-10` + `C06-11` + `C06-12` + `C06-14` + `C06-15`: Fix `compression.py` index bug, pass `strict_system_prompt` in `pipeline.py`, remove redundant page-only fallback POST in `AiPanelDetectionService`, fix CBX OCR page-1 stall, skip unused JSON vector fetch + batch local CPU embeddings, add `pytesseract` timeout.
* **Live-DB Migration & Tradeoff Guardrail (`V166`):** Strictly additive `CREATE INDEX IF NOT EXISTS` statements only (zero column drops, zero rewrites, fast metadata-safe online DDL in MariaDB 11.4). Back up DB before applying; never modify prior migrations `V1`–`V165`. For `C07-08`, use `throttleTime(350, asyncScheduler, { leading: true, trailing: true })` so single-book badge updates stay 0ms instant while bulk imports stay throttled.
* **Verification Gate:** Test `V166` on a MariaDB 11.4 container against full `V1..V166` Flyway chain, verify query count drop on paged grid load, run `./gradlew test` + `npm test` + `pytest docker/ai-search/tests`.

#### Batch `v4.17.8` — Multi-User Security Hardening, Safe Writers & CI/i18n Polish *(~2 days, zero DB migrations)*
* **Scope:**
  * **P0/P1 Multi-User Backend Security Bundle:** `C01-01` (`AdditionalFileController` book-ownership + `canDownload`), `C01-02` (secret redaction in `/settings`, `/llm-profiles`, `/settings/export`), `C01-03` (`AiSearchController`/`AiController`/`ComicPanelFlowController` `@PreAuthorize` + visibility), `C01-04` (`OidcAuthService` `allowLocalLinking` lock check), `C01-06`/`C05-04` (`SendEmailV2Controller` access check), `C01-07` (content restrictions on `/books/paged`, library/batch/public-shelf endpoints), `C01-08` (JWT `typ` claim rejecting refresh tokens), `C01-09` (remaining 6 IDOR endpoints), `C01-10`/`C03-07` (WS per-recipient filtering & `KoboAutoShelfService` staging), `C01-11`/`C04-04` (Google Books key log redaction), `C01-12`–`C01-15`, `C03-02` (`FileUploadService` visibility), `C05-01` (remove mutable `KoboController.token`), `C05-02` (Komga isolation), `C05-03` (Kobo isolation), `C05-05` (`EmailRecipientV2Service` user scoping), `C05-06` (OPDS staged/sandbox/revocation), `C06-03` (`ai-search` `shutil.rmtree` traversal & HF path), `C06-05` (`AI_SEARCH_EMBED_MARKED` `user_id = -1` FK fix), `C06-06` (filter `b.deleted`/staged from AI Search).
  * **Frontend Multi-User Logout Isolation:** `C07-01` (reset paged caches & `ShelfService` on `token$ === null`), `C07-02` (clear & destroy `CustomReuseStrategy.storedRoutes` on logout; keep generous LRU cap 6–8 desktop / 3–4 mobile so back-navigation stays instant).
  * **Safe Metadata Writers & Cover Pipeline:** `C04-02` (same-FS atomic writes + backups), `C04-03` (EPUB OPF/cover traversal guard), `C04-05` (SSRF + cover single-download + heap cap), `C04-06` (preserve locked PDF fields), `C04-07` (`MetadataManagementService` locks & null-checks), `C04-08` (`CbxMetadataWriter` temp/`.bak` cleanup), `C04-11`–`C04-15` (Goodreads interrupt/5xx, cover decode caps, ComicVine 429, `MetadataChangeDetector`, Audible/blank fallback).
  * **i18n, Overlay Dismissal & CI Fixes:** `C10-06` (add 7 missing `en/*.json` keys + `C12-08` `i18n-keys.spec.ts`), `C10-07`–`C10-10` (tablet popover geometry, adaptive inline/touch `'X'` close buttons per Section 2b without bloating compact desktop dropdowns, `<html lang>` + `aria-label`), `C08-19` + `C09-20` (touch/sidebar `'X'` buttons), `C09-12` + `C09-13` (CBX magnifier refresh + bounded zoom cap & safe Panel Mode double-click / RTL fixes), `C11-03` + `C11-04` + `C11-07` + `C11-11` (fix `migrations-check.yml` MariaDB 11.4 + Flyway 12.9.0, fix `tag-pipeline.yml`, fix `HF_HOME`/`AUTO_CLEANUP_MODELS`, wire parallel `pytest` in CI, fix `FABLE_TEST_MAX_HEAP`).
  * **Test Harness Hardening:** `C12-01` baseline `MockMvc` security test suite for all fixed P0/P1 controllers, plus `C12-07` & `C12-08` fixes.
* **Verification Gate:** Full CI green (`./gradlew test`, `npm test`, `npm run build`, `pytest docker/ai-search/tests`, fixed `migrations-check.yml`), plus a 2-user manual sandbox test (Admin + Restricted User verifying zero cross-library leaks across Web, Komga, Kobo, OPDS, Email, AI Search, and Soft Logout).

---

### Wave 3 — Architectural / Planned Backlog (`v4.18.0+`)
*Goal: Structural cleanups requiring multi-file design work—defer until Waves 1 & 2 are stable in production.*

| Initiative | Source Findings | Scope & Expected Payoff |
| :--- | :--- | :--- |
| **1. Decompose Monolithic `@Transactional` Scopes & Disable `open-in-view`** | `C02-05`, `C02-13`, `C04-09`, `C04-10`, `C11-13` | Split disk I/O, NAS scans, and outbound HTTP calls out of MariaDB transactions in `LibraryProcessingService`, `MetadataFlushService`, `BookMetadataUpdater`, and `AppMigrationService`; then flip `spring.jpa.open-in-view: false` cleanly. |
| **2. Unify Paged vs. Legacy Book State Architecture** | `C07-04`, `C07-12`, `C08-04`, `C08-12`, `C08-13`, `C08-17` | Eliminate cache divergence between `BookStateService` and `PagedBookBrowserStateService`/`PagedGridPilotService`, add clean WebSocket reconnect resync, debounce grid search remounts, and unify series selection. |
| **3. Selective Lazy-Loading & Bundle Pruning (`C07-09` Sweet Spot)** | `C07-09`, `C07-14`, `C11-15` | Convert non-landing routes (`Setup`, `Login`, `Authors`, `Series`) to `loadComponent`, `@defer` `<app-ai-search-dialog>` when AI search is disabled, lazy-load rare/admin dialogs (`DialogLauncherService`), and remove legacy `ng-lazyload-image` — **while keeping top 2–3 frequent daily dialogs eager/preloaded so LAN dialog opens stay 0ms instant**. |
| **4. Shared vs. Per-User AI Search Embedding Architecture & Archive Extraction Cache** | `C06-05`, `C05-09`, `C05-14`, `C05-17`, `C05-18`, `C03-04`, `C03-05`, `C03-11` | Move `book_embeddings` to book-scoped storage filtered by user library access at query time (fixing cron `user_id = -1` & eliminating duplicate per-user embeddings); stream folder-zip downloads without heap buffering; add in-flight file-stability checks for watchers and solid-archive page extraction pooling. |
| **5. Schema/Query Refinements & Deployment Template Overhaul** | `C02-11`, `C02-12`, `C02-14`, `C09-14`, `C09-19`, `C11-12`, `C11-14` | Make `book.deleted` `NOT NULL DEFAULT 0`, avoid lazy `authors` traversal in `@PrePersist/@PreUpdate`, add `pagehide`/`visibilitychange` reader flushes, add `task_history` retention pruning, and overhaul Helm chart (`example-chart/`) & Podman templates (`example-podman/`). |

---

## 5. Areas Verified Clean (Strong Existing Test Patterns Worth Preserving)

These test files represent Fable's best existing verification patterns and should be used as templates when closing Wave 1/2 blind spots:

* `fable-api/src/test/java/org/fable/repository/BookRepositorySummaryMetadataDataJpaTest.java` — Excellent Hibernate 7 bytecode-enhancement & detachment test (`Hibernate.isPropertyInitialized` + `entityManager.contains(book)` after `@Modifying` queries). Ideal base to extend for `C12-02`.
* `fable-api/src/test/java/org/fable/repository/BookAdditionalFileRepositoryTest.java` — The sole `@DataJpaTest` + `@Testcontainers` repository test in the backend; proven model for real MariaDB 11.4 query verification.
* `fable-api/src/test/java/org/fable/service/BookRuleEvaluator*Test.java` (`4` integration test classes) — Thorough end-to-end JPA `Specification` coverage for Magic Shelf rule evaluation (only needs 1 multi-user progress test added for `C02-04`).
* `fable-api/src/test/java/org/fable/service/library/LibraryVisibilityServiceTest.java` & `service/network/NetworkSafetyWave1Test.java` — Clean unit coverage of core visibility rules and SSRF URL helpers.
* `fable-ui/src/app/shared/service/tiered-menu-viewport.service.spec.ts` — High-precision DOM geometry tests for desktop flyouts and mobile/tablet accordion clamping without clipping.
* `fable-ui/src/app/shared/service/mobile-back-navigation.service.spec.ts` — Thorough layout-mode matrix (`phone`, `tablet`, `desktop`, `auto-shape`) verifying Phone Mode back-button registration invariants.
* `fable-ui/src/app/shared/overlay-append-to.batch.spec.ts` & `features/book/components/book-browser/book-browser-staging-phone-row.spec.ts` — Smart static regression guards protecting PrimeNG `appendTo="body"` rules and Phone Mode staging triage lock invariants.
* `fable-ui/src/app/features/readers/cbx-reader/cbx-reader.component.spec.ts` — Strong behavioral coverage for CBX panel navigation, two-finger pinch/pan, joystick dampening/clamping, and END-state wrapping (`22` runtime specs).
* `docker/ai-search/tests/test_shared_secret.py`, `test_vector_codec.py`, `test_citation.py`, `test_chunk_filter.py` — Fast, deterministic, zero-network pytest modules ready to be activated in CI immediately (`C12-07`).

---

## 6. Cycle Ledger Update Snippet (Ready for `audit/AUDIT_PLAN.md` §6)

| Cycle ID | Date | App Version | AI Model | Chunks Run | P0/P1 Found *(dedup)* | `⚡ QUICK WIN` Found *(dedup)* | Status | Rollup Link |
| :--- | :--- | :--- | :--- | :--- | :---: | :---: | :--- | :--- |
| `2026-12-26-v4.17.4` | `2026-12-26` | `v4.17.4` (`61408234c`) | Antigravity (12 chunk auditors) | 12 / 12 | 22 P0 / 71 P1 *(app)* + 4 P1 *(tests)* | 139 *(app)* + 6 *(tests)* | Complete | `audit/cycles/2026-12-26-v4.17.4/chunk-12-rollup-and-quick-wins.md` |
