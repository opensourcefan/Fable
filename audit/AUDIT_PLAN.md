# Fable Periodic Full-App Audit Plan

> **Purpose:** A repeatable, model-upgrade-driven deep audit framework for Fable. Run whenever a meaningfully stronger AI model becomes available (or after major feature milestones) to:
> 1. Surface **previously undetected bugs, race conditions, security/isolation flaws, performance bottlenecks, and data-integrity risks**.
> 2. Identify **"Little Changes → Huge Wins"** — surgical, low-risk improvements that deliver disproportionate gains in speed, reliability, or UX.
> 3. Prevent regression in a **live, deployed self-hosted application**.

---

## 1. Snapshot of Codebase Baseline (at Plan Creation)

* **App Version:** `v4.17.4` (`develop`)
* **Backend (`fable-api`):** Spring Boot 4.1.0, Java 25, Hibernate 7.4, MariaDB 11.4, Flyway (`981` main Java files, `234` test files, `163` DB migrations)
* **Frontend (`fable-ui`):** Angular 21, PrimeNG 21, RxStomp WebSockets, Transloco i18n, Vitest (`853` TS/HTML/SCSS source files, `111` spec files)
* **AI Sidecars (`docker/`):** `docker/ai-panel`, `docker/ai-search`
* **Deployment Context:** LAN / self-hosted Docker deployment (not intended to be public internet-facing, though still requiring strict auth, multi-user library/sandbox isolation, safe file handling, and outage/restart recovery).

---

## 2. Ground Rules for Every Audit Run

1. **Read-Only Audit Phase First:** Audit runs MUST NOT modify application code. Output goes strictly into `audit/cycles/<cycle-id>/`.
2. **Code Is Source of Truth:** Every finding MUST cite exact file paths, line numbers, and concrete failure mechanics derived from the actual code—never speculative or generic checklist filler.
3. **Live-App Zero-Regression Lens:** Every proposed fix must note potential side effects, DB migration safety, and exact verification commands.
4. **Respect Permanent Project Constraints:**
   * **Phone Mode Lock:** Never propose changes that alter `layoutMode === 'phone'`, `body.layout-phone`, `@media (max-width: 768px)`, or `.staging-triage-tabs--phone-row` unless explicitly requested.
   * **Mobile Overlay Rules (`.agent/AGENTS.md`):** Explicit close/dismiss controls, auto-closing on navigation/selection, ancestor clipping checks (`overflow: hidden`), and verified PrimeNG component APIs.
   * **Self-Hosted LAN Threat Model:** Prioritize multi-user data isolation, path traversal / zip-slip / archive safety, SSRF in metadata/AI calls, secret leakage in logs, and auth filter isolation over internet-CDN hardening.
5. **Differential Awareness:** Before starting a new cycle, read the previous cycle's rollup in `audit/cycles/` (if one exists) to verify whether prior findings were resolved or regressed, rather than rediscovering closed items.

---

## 3. Severity & "Little Change → Huge Win" Scoring Rubric

Every finding in a chunk report must be tagged with **both** a Severity and a Quick-Win classification:

### Severity (Risk / Bug Impact)
| Level | Meaning |
| :--- | :--- |
| **P0 — Critical** | Data loss/corruption, unauthenticated bypass, cross-user/library isolation breach, crash loop, or live outage risk. |
| **P1 — High** | Broken core workflow, Hibernate/transaction detachment error, silent failure on user action, severe memory leak, or major UI lockup. |
| **P2 — Medium** | Edge-case bug, noticeable performance lag, inconsistent state across tabs/WebSockets, or degraded UX. |
| **P3 — Low** | Minor polish, dead code, maintainability debt, or suboptimal defaults. |

### High-Leverage "Quick Win" Tag (`⚡ QUICK WIN`)
Flag any finding or enhancement with **`⚡ QUICK WIN`** when ALL three hold:
* **Effort:** `S` (< 2 hours / ≤ 3 files / no risky schema overhaul)
* **Risk:** `Low` (isolated blast radius, easily unit-tested)
* **Payoff:** `High` (visibly faster UI, eliminates a class of recurring bugs, cuts redundant queries/network calls, or removes daily user friction)

### User-Facing Symptom & Speed / Usability / Access Tradeoff Rubric
Every finding — especially in Frontend, Reader, Mobile, and UX chunks — MUST state in plain English **what the user actually sees/feels** AND classify whether fixing it carries any speed, access, click-count, or visual-clutter cost:

| Verdict | Meaning |
| :--- | :--- |
| **`Pure Win`** | Fixing makes the app faster, more reliable, or fixes broken behavior with **zero** speed, access, or convenience sacrifice. |
| **`Tradeoff — Worth Weighing`** | Fixing solves a real issue, **but** trades something tangible (e.g., an extra click, slight lazy-load fetch, extra UI chrome, or RAM vs. instant back-navigation). Must state the tradeoff explicitly and recommend a lowest-friction sweet spot. |
| **`Worthy Sacrifice / Optional`** | Current behavior is a reasonable tradeoff for LAN speed, instant access, or clean UI; only worth changing if the user explicitly prioritizes it. |

---

## 4. The 12 Manageable Audit Chunks

Each chunk is scoped to fit comfortably within **one focused AI session** so the model can read real code deeply rather than skimming. Chunks 01–11 can be run in any order (or in parallel across subagents); Chunk 12 runs last as the synthesis pass.

---

### Backend Chunks (`fable-api`)

#### Chunk 01 — Backend Core, Security, Auth & Multi-User Isolation
* **Scope:**
  * `fable-api/src/main/java/org/fable/config/security/` (filters, `SecurityConfig`, JWT, CORS, WebSocket auth)
  * `fable-api/src/main/java/org/fable/controller/` (endpoint `@PreAuthorize`, role & permission gates)
  * `fable-api/src/main/java/org/fable/interceptor/`
  * `fable-api/src/main/java/org/fable/service/security/`, `service/oidc/`, `service/user/`, `service/restriction/`, `service/audit/`
  * `LibraryVisibilityService` & user sandboxing (`docs/user-profiles-and-sandboxing.md`)
* **What to Hunt For:**
  * Endpoints missing `@PreAuthorize` or library visibility checks (IDOR across users/libraries, non-editor access to staged books).
  * Auth filter chain ordering bugs (JWT vs Kobo vs Komga vs KOReader vs OPDS).
  * Secret/API-key leakage in logs (e.g., Google Books API keys or tokens logged in URLs).
  * Session revocation, OIDC edge cases, WebSocket topic authorization.
* **Quick-Win Radar:** Missing centralized annotations, log redaction filters, tightening default timeouts/limits.

#### Chunk 02 — Database Schema, JPA/Hibernate & Query Performance
* **Scope:**
  * `fable-api/src/main/resources/db/migration/` (163 Flyway migrations)
  * `fable-api/src/main/java/org/fable/model/entity/` & `repository/`
  * `fable-api/src/main/java/org/fable/mapper/` & `service/book/BookQueryService.java`, `BookUpdateService.java`
* **What to Hunt For:**
  * Hibernate 7 bytecode-enhanced lazy loading traps (`LazyInitializationException` on `BookMetadataEntity.description` or associations after `@Modifying(clearAutomatically = true)` or outside transactions).
  * N+1 queries in library listing, paged grids, series/author views, staging counts, and magic shelves.
  * Missing composite indexes on hot filter/sort columns (`library_id`, `deleted`, `staging_completed_at`, `book_type`, `user_id`).
  * `spring.jpa.open-in-view` pitfalls, overly broad `@Transactional` scopes holding DB connections across HTTP/IO calls.
  * MariaDB 11.4 lock contention or deadlock risks during concurrent scans/updates.
* **Quick-Win Radar:** Single missing indexes, `@EntityGraph` / `JOIN FETCH` fixes, projection DTOs replacing full entity loads.

#### Chunk 03 — Ingestion Pipeline, File Watchers, Bookdrop & Staging
* **Scope:**
  * `service/watcher/`, `service/monitoring/`, `service/bookdrop/`, `service/upload/`, `service/fileprocessor/`, `service/file/`
  * `service/book/BookCreatorService.java`, `DuplicateDetectionService.java`, `BookFileAttachmentService.java`, `BookFileDetachmentService.java`
  * Staging lifecycle end-to-end (ingestion → staging → metadata → release → visibility).
* **What to Hunt For:**
  * Partial file writes / in-flight copy race conditions in `LibraryWatchService` and `BookdropMonitoringService`.
  * Archive security & resilience (corrupt CBZ/CBR/EPUB/PDF, zip-slip, rar/unrar subprocess hangs or zombie processes).
  * Books bypassing staging or getting stuck in staging after an outage/restart.
  * Duplicate detection false positives/negatives and orphaned files on disk or DB.
  * Recovery behavior when a library mount or NAS share temporarily disconnects.
* **Quick-Win Radar:** Debounce/stability checks, subprocess timeouts, idempotent retry guards on startup.

#### Chunk 04 — Metadata Engine, Scrapers, Cover Pipeline & Writers
* **Scope:**
  * `service/metadata/` (all services, `parser/`, `extractor/`, `writer/`, `sidecar/`)
  * `service/AuthorMetadataService.java`, `service/hardcover/`
* **What to Hunt For:**
  * Unbounded/slow HTTP scraping, redirect loops (e.g., Goodreads), missing per-provider circuit breakers or timeouts blocking reactive/virtual threads.
  * Metadata write-back corruption risks (PDF/EPUB/CBZ atomic temp-file write + rename vs in-place corruption on crash).
  * Cover generation/resizing memory spikes (large comic images decoded in heap simultaneously).
  * Batch metadata task cancellation, progress reporting accuracy, and lock/unlock field preservation.
* **Quick-Win Radar:** Provider failure fast-fail/backoff, memory-bounded image scaling, atomic file swap guards.

#### Chunk 05 — External Reader Protocols & Streaming Integrations
* **Scope:**
  * `service/kobo/`, `service/komga/`, `service/koreader/`, `service/opds/`, `service/email/`
  * `service/FileStreamingService.java`, `service/book/BookDownloadService.java`, `service/reader/`, `service/progress/`, `service/ReadingSessionService.java`
* **What to Hunt For:**
  * Staging visibility leaks into OPDS, Kobo, Komga, or KOReader feeds (non-editors or devices seeing unreviewed books).
  * Streaming resource leaks (unclosed streams, range-request bugs, broken pipe noise, large comic page extraction thrashing disk/CPU).
  * Progress sync conflicts between web readers and Kobo/KOReader/Komga.
  * Komga Clean Mode edge cases (`docs/komga-clean-mode.md`).
* **Quick-Win Radar:** Page extraction caching/pooling, missing `stagingCompletedAt` filters in external protocol queries, HTTP caching headers (`ETag`/`Cache-Control`).

#### Chunk 06 — AI Stack: Panel Detection & Semantic Search (Backend + Docker Sidecars)
* **Scope:**
  * `fable-api/src/main/java/org/fable/service/ai/`
  * `fable-api/src/main/java/org/fable/controller/ComicPanelFlowController.java`, `AiSearchController.java` (and related controllers)
  * `docker/ai-panel/` & `docker/ai-search/` (Python/inference services, Dockerfiles, requirements)
* **What to Hunt For:**
  * Concurrency bugs, stuck `AtomicBoolean` flags or unrecovered background jobs on service restart/OOM.
  * Timeouts, retry behavior, and graceful degradation when AI sidecars are offline, slow, or restarting.
  * Per-user vs global panel flow storage inconsistencies (e.g., `hasAiPanelData` badge vs user-scoped `ComicPanelFlowEntity`).
  * Embedding drift (stale embeddings when metadata changes or books are deleted/released from staging).
  * Python sidecar memory leaks (PyTorch/ONNX/Pillow buffers, unbounded request queues).
* **Quick-Win Radar:** Health check caching, batch size tuning, automatic cleanup/re-indexing hooks, better error surfacing to UI.

---

### Frontend Chunks (`fable-ui`)

#### Chunk 07 — Frontend Core, State Architecture, WebSockets & Performance
* **Scope:**
  * `fable-ui/src/app/app.component.ts`, `app.config.ts`, `app.routes.ts`
  * `fable-ui/src/app/core/` & `fable-ui/src/app/shared/` (services, websocket, directives, interceptors, guards)
  * `fable-ui/src/app/features/book/service/` (`book-state.service.ts`, `book-socket.service.ts`, `book.service.ts`, `paged-grid-pilot.service.ts`)
* **What to Hunt For:**
  * RxJS subscription leaks (missing `takeUntil` / `takeUntilDestroyed`), duplicate subscriptions on re-login or reconnect.
  * WebSocket reconnect storms, stale state after disconnect/sleep/wake, list-vs-paged cache divergence.
  * Excessive Angular change detection triggers (mousemove/scroll/resize inside `NgZone`, heavy template getters called every CD cycle).
  * Initial bundle size (`4.90 MB` raw / `914 kB` transfer at baseline) — eagerly imported heavy dependencies that could be lazy-loaded.
* **Quick-Win Radar:** Moving hot listeners outside `NgZone`, memoizing expensive template getters, lazy-loading heavy dialogs/charts, tightening WebSocket resync.

#### Chunk 08 — Browsers, Staging UI, Metadata Center & Bulk Workflows
* **Scope:**
  * `features/book/`, `features/series-browser/`, `features/author-browser/`, `features/story-arc/`, `features/magic-shelf/`
  * `features/metadata/`, `features/bookdrop/`, `features/dashboard/`, `features/stats/`, `features/notebook/`, `features/library-creator/`, `features/settings/`
* **What to Hunt For:**
  * Selection state bugs (stale selected IDs after tab switches, filtering, deletion, or WebSocket updates).
  * Virtual scroll / grid layout glitches, image flicker, redundant API calls on filter/sort changes.
  * PrimeNG v21 API deprecations, unverified bindings, popover/dialog/menu clipping or focus-trap issues.
  * Error handling gaps (spinners stuck forever on failed HTTP calls, silent failures without user toast).
* **Quick-Win Radar:** Eliminating duplicate API calls on navigation, fixing stuck loading states, unifying repeated menu/toolbar logic, keyboard UX shortcuts.

#### Chunk 09 — Readers & Media Players (CBX, EPUB, PDF, Audiobook)
* **Scope:**
  * `fable-ui/src/app/features/readers/cbx-reader/`
  * `fable-ui/src/app/features/readers/ebook-reader/`
  * `fable-ui/src/app/features/readers/pdf-reader/`
  * `fable-ui/src/app/features/readers/audiobook-player/`
* **What to Hunt For:**
  * Frame drops / repaint lag during page turns, zoom, pan, panel transitions, and magnifier tracking.
  * Memory leaks from preloaded images, PDF.js canvases, blob URLs (`URL.revokeObjectURL`), or audio buffers.
  * Progress-save races (losing last page on tab close/back button, or spamming the API on rapid flipping).
  * Keyboard focus traps (e.g., focused footer `<input type="range">` hijacking arrow keys), fullscreen transition glitches across Chrome/Edge/Safari/Firefox.
  * Interaction conflicts between reader modes (Magnifier + Panel Mode compounded zoom/stale lens, Two-Page + RTL, Double-click zoom + Panel Mode).
* **Quick-Win Radar:** Blurring range inputs after interaction, refreshing magnifier on panel/page turn, revoking object URLs, optimizing preload windows.

#### Chunk 10 — Mobile, Tablet, Responsive UX, Accessibility & i18n
* **Scope:**
  * `core/services/mobile-ux.service.ts`, `shared/service/mobile-back-navigation.service.ts`, `shared/service/tiered-menu-viewport.service.ts`
  * `shared/util/overlay-dismiss.util.ts`, `visual-viewport.util.ts`, `fullscreen.util.ts`
  * Global styles (`fable-ui/src/styles.scss`) & `fable-ui/src/i18n/en/*.json`
* **What to Hunt For:**
  * Touch/ghost-click bugs, stuck back-button handlers, soft-keyboard viewport overlap, clipped popovers/sheets on tablet & landscape viewports.
  * Missing explicit dismiss buttons on overlays/menus (`.agent/AGENTS.md` compliance).
  * Missing or mismatched `en/*.json` i18n keys referenced in templates/TS (resulting in raw key strings shown to users).
  * **Guardrail:** Audit Phone Mode (`<= 768px` / `body.layout-phone`) strictly as read-only verification — flag critical brokenness separately without proposing unrequested layout redesigns.
* **Quick-Win Radar:** Fixing missing i18n keys, unifying overlay dismiss logic, tightening viewport clamping edge cases.

---

### Cross-Cutting, Infra & Synthesis Chunks

#### Chunk 11 — Infrastructure, Docker, CI/CD, Resilience & Scheduled Tasks
* **Scope:**
  * `Dockerfile`, `Dockerfile.ci`, `entrypoint.sh`, `dev.docker-compose.yml`, `example-docker/`, `example-podman/`, `example-chart/`
  * `.github/workflows/*`
  * `fable-api/src/main/java/org/fable/crons/`, `task/`, `service/task/`, `service/migration/`
  * `fable-api/build.gradle`, `fable-ui/package.json` (dependency hygiene & CVE posture)
* **What to Hunt For:**
  * Outage & restart recovery: what happens when MariaDB restarts, NAS volume remounts slowly, or container restarts mid-task?
  * Scheduled task overlap/re-entrancy, silent cron failures, lack of backoff/jitter.
  * Docker image bloat, JVM flags (`JAVA_TOOL_OPTIONS`), non-root permissions, healthcheck accuracy.
  * CI blind spots (lint/test steps skipped, missing build checks, slow redundant steps).
  * Major dependency vulnerabilities or deprecated APIs approaching removal (Spring Boot 4 / Hibernate 7 / Angular 21 / Node 22).
* **Quick-Win Radar:** Better Docker healthchecks, startup retry/backoff for DB/mounts, cron overlap guards, pruning unused dependencies.

#### Chunk 12 — Test Suite Blind Spots & Master "Little Changes → Huge Wins" Rollup
* **Scope:**
  * `fable-api/src/test/java/` (`234` files) & `fable-ui/src/app/**/*.spec.ts` (`111` files)
  * All Chunk 01–11 reports from the current audit cycle.
* **What to Produce:**
  * **Test Blind Spot Map:** High-risk workflows with zero or brittle/mock-heavy test coverage (e.g., where mocks hide real Hibernate/SQL or Angular template bugs).
  * **Executive Summary & Top 15 "Little Changes → Huge Wins" Table:** Deduplicated, cross-chunk ranked list sorted by `Impact / Effort`.
  * **Phased Remediation Roadmap:**
    * *Wave 1 (Immediate):* P0/P1 bugs + zero-risk `⚡ QUICK WIN` items.
    * *Wave 2 (Short-Term):* P2 reliability/performance wins.
    * *Wave 3 (Backlog / Architectural):* Larger refactors deferred until warranted.

---

## 5. How to Run an Audit Cycle

### Step 1 — Create a Cycle Folder
Pick a cycle ID combining date, app version, and model name, e.g.:
```
audit/cycles/2026-12-v4.17.4-model-x/
```

### Step 2 — Run Chunks Individually (Recommended) or in Parallel Batches
Hand the AI model the prompt template below for **one chunk per turn/subagent** so it stays sharp and thorough. Each chunk writes its report to:
```
audit/cycles/<cycle-id>/chunk-01-backend-security.md
audit/cycles/<cycle-id>/chunk-02-db-jpa-migrations.md
...
audit/cycles/<cycle-id>/chunk-12-rollup-and-quick-wins.md
```

### Copy-Paste Chunk Execution Prompt
```text
Run Audit Chunk [XX] from audit/AUDIT_PLAN.md for cycle [CYCLE-ID].

Rules:
1. DO NOT edit any application code or config files — audit only.
2. Follow audit/REPORT_TEMPLATE.md strictly and save the report to:
   audit/cycles/[CYCLE-ID]/chunk-[XX]-[slug].md
3. Base every finding strictly on verified code evidence (exact file paths, line numbers, and execution trace).
4. Actively hunt for TWO categories:
   (a) Real bugs, edge cases, race conditions, leaks, or regressions not caught before.
   (b) "⚡ QUICK WIN" opportunities — small, low-risk changes with huge performance, reliability, or UX payoff.
5. For EVERY finding, explicitly state in plain English **What the User Actually Sees / Feels** and assign a **Speed / Usability / Access Tradeoff Verdict** (`Pure Win` | `Tradeoff — Worth Weighing` | `Worthy Sacrifice / Optional`) — ensuring enhancements never come at an unstated cost to app speed, instant access, or daily usability.
6. Respect Fable's permanent constraints (self-hosted LAN posture, zero-regression live DB/migrations, Phone Mode lock, .agent/AGENTS.md).
7. If a previous cycle exists in audit/cycles/, note any recurring or regressed issues.
```

### Step 3 — Run Chunk 12 (Synthesis Rollup)
Once Chunks 01–11 are complete, run Chunk 12 to produce `chunk-12-rollup-and-quick-wins.md`, review the **Top 15 Quick Wins** and **P0/P1 Findings**, and approve only the specific waves/items you want implemented.

---

## 6. Audit Cycle Ledger

Update this table after each audit cycle so future AI models have historical continuity.

| Cycle ID | Date | App Version | AI Model | Chunks Run | P0/P1 Found | `⚡ QUICK WIN` Found | Status | Rollup Link |
| :--- | :--- | :--- | :--- | :--- | :---: | :---: | :--- | :--- |
| `2026-12-26-v4.17.4` | `2026-12-26` | `v4.17.4` (`61408234c`) | Antigravity (12 chunk auditors) | 12 / 12 | 22 P0 / 75 P1 *(dedup: 22/71 app + 4 test)* | 145 *(dedup: 139 app + 6 test)* | Complete | [chunk-12-rollup-and-quick-wins.md](cycles/2026-12-26-v4.17.4/chunk-12-rollup-and-quick-wins.md) |
