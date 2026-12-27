# Audit Report — Chunk 08: Browsers, Staging UI, Metadata Center & Bulk Workflows

* **Cycle ID:** `2026-12-26-v4.17.4`
* **Date:** `2026-12-26`
* **App Version / Commit:** `v4.17.4 / 61408234c`
* **Auditor Model:** `Antigravity (Chunk 08 Auditor)`
* **Scope Inspected:**
  * `fable-ui/src/app/features/book/components/` (`book-browser`, `book-card`, `book-table`, `book-filter`, `book-selection.service`, `book-browser-entity.service`, `book-browser-query-params.service`, `book-browser-grid-reset.util`, `staging-triage.filter`, `book-searcher`, `series-page`, `duplicate-merger`, `book-file-attacher`, `multi-sort-popover`)
  * `fable-ui/src/app/features/series-browser/` (`series-browser`, `series-data.service`)
  * `fable-ui/src/app/features/author-browser/` (`author-browser`, `author.service`)
  * `fable-ui/src/app/features/story-arc/` (`story-arc-browser`, `story-arc-page`, `story-arc.service`)
  * `fable-ui/src/app/features/magic-shelf/` (`magic-shelf-component`, `magic-shelf.service`)
  * `fable-ui/src/app/features/metadata/` (`book-metadata-center`, `metadata-review-dialog`, `metadata-options-dialog/metadata-fetch-options`, `metadata-manager`, `metadata-searcher`, `metadata-picker`, `sidecar-viewer`, `bulk-metadata-update`, `multi-book-metadata-editor`, `multi-book-metadata-fetch`, `cover-search`)
  * `fable-ui/src/app/features/bookdrop/` (`bookdrop-file-review`)
  * `fable-ui/src/app/features/dashboard/` (`main-dashboard`, `dashboard-settings`)
  * `fable-ui/src/app/features/stats/` (`library-stats`, `user-stats`, `story-arc-stats`)
  * `fable-ui/src/app/features/notebook/` (`notebook`)
  * `fable-ui/src/app/features/library-creator/` (`library-creator`)
  * `fable-ui/src/app/features/settings/` (`user-management`, `task-management`, `backups`, `audit-logs`, `ai-settings`, `library-metadata-settings`)
  * Supporting references verified: `fable-ui/package.json`, `fable-ui/src/app/core/custom-reuse-strategy.ts`, `fable-ui/src/app/shared/service/write-progress.service.ts`, `fable-ui/src/app/shared/services/dialog-launcher.service.ts`, `fable-ui/src/app/features/book/service/book.service.ts`, `fable-ui/src/app/features/book/service/paged-grid-pilot.service.ts`, `fable-ui/src/app/features/book/service/book-metadata-manage.service.ts`.

---

## 1. Executive Summary

* **Overall Health Rating:** `Needs Attention`
* **Findings Breakdown:** `P0: 0 | P1: 7 | P2: 12 | P3: 4` *(23 total findings)*
* **High-Leverage Quick Wins (`⚡ QUICK WIN`):** `15`
* **Top 3 Takeaways:**
  1. **Stuck Loading States & Unhandled HTTP Failures Across Core Workflows:** Several high-traffic features (`BookBrowserComponent` / `SeriesPageComponent` deletion, `NotebookComponent`, `AuthorBrowserComponent`, `StoryArcStatsComponent`) lack `error` or `catchError` handlers, leaving the global `WriteProgressService` banner or page spinners permanently stuck on a single transient HTTP failure—and in `NotebookComponent`, permanently killing its `switchMap` streams until full reload.
  2. **High-Impact Network & CPU Waste From Missing `shareReplay(1)`, Multiplied Pollers & Un-hoisted Loops:** `LibraryStatsComponent` and `StoryArcStatsComponent` fire 5–6 duplicate `/api/v1/user-stats/story-arcs` requests per load; `BookBrowserComponent` (retained across routes in `CustomReuseStrategy`) + `BookSearcherComponent` spawn stacked 5-second `/api/v1/ai-search/status` pollers that never pause when detached or `READY`; and `BookBrowserEntityService.fetchMagicShelfBooks()` calls `JSON.parse()` once *per book* inside `.filter()`.
  3. **Selection, Lifecycle & Form Integrity Bugs in Bulk/Editing Flows:** `AuthorBrowserComponent` allows unconfirmed one-click bulk deletion including hidden filtered-out selections; `MagicShelfComponent` leaks subscriptions and overwrites in-progress form edits on any `shelvesState$` emission; `MetadataSearcherComponent` reads the wrong route param (`'id'` instead of `'bookId'`); and `BookdropFileReviewComponent` validates only the current page while submitting across all cached pages.

---

## 2. Top "Little Changes → Huge Wins" (`⚡ QUICK WIN`)

| ID | Title | Location (`file:line`) | Effort | Risk | Tradeoff | Expected Payoff |
| :--- | :--- | :--- | :---: | :---: | :---: | :--- |
| `C08-QW1` | Add `error` handlers calling `writeProgressService.fail()` on bulk book delete/remove (`C08-01`) | `features/book/components/book-browser/book-browser.component.ts:1793`, `series-page.component.ts:668` | S | Low | Pure Win | Eliminates permanently stuck write-progress overlay when delete/remove fails. |
| `C08-QW2` | Add confirmation dialog & prune filtered-out IDs before `AuthorBrowser.deleteSelected()` (`C08-02`) | `features/author-browser/components/author-browser/author-browser.component.ts:478` | S | Low | Tradeoff | Prevents accidental permanent bulk deletion of authors (including hidden ones). |
| `C08-QW3` | Add inner `catchError` & `finalize` in `NotebookComponent` (`C08-03`) | `features/notebook/components/notebook/notebook.component.ts:149` | S | Low | Pure Win | Prevents permanent spinner lockup and dead search/filter/export streams on HTTP error. |
| `C08-QW4` | Fix `params.get('id')` → `params.get('bookId')` & safe `buildProviderLink()` in `MetadataSearcher` (`C08-05`) | `features/metadata/component/book-metadata-center/metadata-searcher/metadata-searcher.component.ts:172` | S | Low | Pure Win | Stops stale auto-search triggers on book switch and prevents template crash on unknown providers. |
| `C08-QW5` | Add `takeUntilDestroyed` & `take(1)` in `MagicShelfComponent` and `DashboardSettingsComponent` (`C08-06`) | `features/magic-shelf/component/magic-shelf-component.ts:547`, `dashboard-settings.component.ts:92` | S | Low | Pure Win | Stops permanent RxJS leaks on dialog close and prevents unsaved Magic Shelf edits from being wiped. |
| `C08-QW6` | Add error handler to `AuthorBrowser.getAllAuthors()` & guard detached `router.events` (`C08-07`) | `features/author-browser/components/author-browser/author-browser.component.ts:255` | S | Low | Pure Win | Eliminates infinite spinner on API failure and stops detached AuthorBrowser from nuking menus app-wide. |
| `C08-QW7` | Deduplicate & pause 5s `/api/v1/ai-search/status` polling (`C08-08`) | `features/book/components/book-browser/book-browser.component.ts:790`, `book-searcher.component.ts:131` | S | Low | Pure Win | Eliminates 6–10× stacked background HTTP polling loops (70+ req/min) when AI Search is enabled. |
| `C08-QW8` | Eliminate 11+ duplicate HTTP calls across Stats, Bookdrop, Audit Logs & StoryArcService (`C08-09`) | `features/stats/component/library-stats/library-stats.component.ts:68`, `story-arc-stats.component.ts:29`, `bookdrop-file-review.component.ts:116`, `audit-logs.component.ts:121` | S | Low | Pure Win | Cuts 5–6× duplicate stats API calls, 2× Bookdrop/AuditLog initial loads, and 2× StoryArc reloads. |
| `C08-QW9` | Hoist `JSON.parse(magicShelf.filterJson)` outside `.filter()` (`C08-10`) | `features/book/components/book-browser/book-browser-entity.service.ts:181` | S | Low | Pure Win | Cuts Magic Shelf evaluation overhead from $N$ JSON parses to 1 per book-state emission. |
| `C08-QW10` | Add `.subscribe()` to cold `refreshBooks()` calls & null-guard `result?.assigned` (`C08-11`) | `features/book/components/book-browser/book-browser.component.ts:2838`, `2551`, `series-page.component.ts:734` | S | Low | Pure Win | Fixes stale AI badges after bulk mark/embed/delete and prevents `TypeError` on dialog dismiss. |
| `C08-QW11` | Include `book.seriesBooks` IDs in `visibleBookIds` & `BookSelectionService.selectAll()` (`C08-13`) | `features/book/components/book-browser/book-browser.component.ts:2015`, `book-selection.service.ts:83` | S | Low | Pure Win | Fixes false "hidden selected" warnings and incomplete Select All when Series Collapse is enabled. |
| `C08-QW12` | Guard `BookTable.scheduleVirtualScrollFix()` from resetting scroll on WS updates & fix `toggleMetadataLock()` (`C08-14`) | `features/book/components/book-browser/book-table/book-table.component.ts:203`, `550` | S | Low | Pure Win | Stops legacy table views (Staging, Magic Shelf, Search) from yanking scroll to row 0 on every update. |
| `C08-QW13` | Add `error` handler to `StoryArcPage.saveLayout()` & remove `history.back()` in `ngOnDestroy()` (`C08-15`) | `features/story-arc/components/story-arc-page/story-arc-page.component.ts:173`, `612` | S | Low | Pure Win | Surfaces failed saves instead of silent data loss and stops unexpected back-navigation on route leave. |
| `C08-QW14` | Fix dead format warning (`edit-settings`), bulk date UTC shift & null guards (`C08-16`) | `features/library-creator/library-creator.component.ts:215`, `bulk-metadata-update-component.ts:244`, `multi-book-metadata-fetch-component.ts:49` | S | Low | Pure Win | Restores format-removal warnings, fixes off-by-one published dates in western timezones, avoids null crashes. |
| `C08-QW15` | Add `shareReplay(1)` to `filteredSeries$` and `filteredAuthors$` (`C08-20`) | `features/series-browser/components/series-browser/series-browser.component.ts:227`, `author-browser.component.ts:286` | S | Low | Pure Win | Cuts redundant 2× filtering, sorting, and `localStorage` writes on every search/filter/book update. |

### 2b. Speed, Usability & Access Tradeoff Callouts

| Finding ID | Tradeoff Verdict | What Fixing Might Cost (Speed / Clicks / Clutter / Access) | Recommended Sweet Spot / Worthy Sacrifice? |
| :--- | :---: | :--- | :--- |
| `C08-02` | `Tradeoff — Worth Weighing` | Adds 1 extra confirmation click on intentional bulk author deletions; pruning hidden selections on filter change stops users from accumulating selections across separate search queries. | **Worth fixing for destructive safety:** Always confirm bulk deletes with the exact author count (matching Book Browser / Story Arc), and either prune hidden selections or explicitly warn `"includes X hidden by current filter"` in the confirm prompt. |
| `C08-12` | `Tradeoff — Worth Weighing` | Adding a search debounce (e.g., 150–200ms) replaces instant per-character filtering with a brief pause after typing stops (noticeable on tiny LAN libraries where live keystroke filtering feels snappy). | **Hybrid sweet spot:** Ship the zero-cost `canAttachFiles()` caching unconditionally; keep search debounce short (`150ms`), flush immediately on `Enter` and `X` clear, and avoid unnecessary `gridRenderVersion` grid remounts on search changes. |
| `C08-19` | `Tradeoff — Worth Weighing` | Adding an explicit `X` close header to `columnPopover`, `multi-sort-popover`, `searchDropdown`, and `book-filter` adds visual chrome and slight header height to compact desktop popovers where clicking outside or pressing `Escape` already feels clean. | **Adaptive sweet spot:** Show explicit `X` close headers on touch/tablet/popover-sheet modes (`showFilterAsPopover` / compact viewports) to satisfy `.agent/AGENTS.md` without cluttering compact desktop mouse popovers (strictly respecting Phone Mode lock). |
| `C08-22` | `Worthy Sacrifice / Optional` | Memoizing 10+ translated option getters in `MagicShelfComponent` adds a `langChanges$` subscription and cached fields for overhead that is imperceptible on typical 1–3 rule Magic Shelves. | **Optional:** Worth doing if editing large multi-rule Magic Shelves feels sluggish, or fold into the next `MagicShelfComponent` edit. |
| `C08-23` | `Worthy Sacrifice / Optional` | Removing debug `console.log` statements has zero UX downside, but the issue itself is completely invisible to users outside browser DevTools (tiny string join only on unmatched Notebook citation clicks). | **Optional:** Low-priority housekeeping; clean up opportunistically when touching `NotebookComponent`, `BookCardComponent`, or `BookTableComponent`. |

---

## 3. Detailed Findings

### `[C08-01]` Stuck `WriteProgressService` Loading Banner on Book Deletion / Removal HTTP Failure
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW1)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L1791-L1800`
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L1838-L1850`
  * `fable-ui/src/app/features/book/components/series-page/series-page.component.ts#L666-L675`
  * `fable-ui/src/app/features/book/components/series-page/series-page.component.ts#L716-L727`
* **What the User Actually Sees / Feels:**
  If deleting or removing books fails (due to a server error, permission rejection, locked file, or brief LAN drop), the global "Deleting N books..." progress banner freezes on screen forever until you perform another write action or reload the browser tab.
* **Speed / Usability / Access Tradeoff:**
  Zero speed, click, or UX cost—adds an `error` callback only on failed HTTP responses so the happy path is completely unchanged.
* **Evidence & Failure Mechanism:**
  Both `confirmDeleteBooks()` and `removeSelectedBooks()` call `this.writeProgressService.show(...)` (which pushes `{ status: 'IN_PROGRESS' }` onto a singleton `BehaviorSubject` in `write-progress.service.ts#L18-L20`), then subscribe to `this.bookService.deleteBooks(...)` with **only a `next` callback and no `error` callback**:
  ```ts
  this.writeProgressService.show(this.t.translate('book.browser.loading.deleting', {count}));
  this.bookService.deleteBooks(this.selectedBooks, true)
    .subscribe(() => {
      this.writeProgressService.complete(`Deleted ${count} book${count === 1 ? '' : 's'}`);
      this.bookSelectionService.deselectAll();
    });
  ```
  `BookService.deleteBooks()` (`book.service.ts#L469-L472`) catches errors to show a toast and then rethrows via `return throwError(() => error)`. Because the subscriber provides no `error` handler, neither `writeProgressService.fail()` nor `clear()` is ever called. (By contrast, sibling methods `unshelfBooks`, `executeReleaseFromStaging`, `wipeSelectedMetadata`, and `restoreTitlesFromFilenamesForSelected` all pass `{ next, error: () => this.writeProgressService.fail(...) }`.)
* **User / Live-App Impact:**
  If deleting or removing books fails (HTTP 403, 500, file lock, or network drop), the global "Deleting N books..." progress indicator remains stuck in `IN_PROGRESS` indefinitely until another write operation overwrites it or the user reloads the app.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Pass an observer `{ next: ..., error: () => this.writeProgressService.fail(...) }` in all four `deleteBooks()` subscriptions across `BookBrowserComponent` and `SeriesPageComponent`.
* **Regression & Side-Effect Check:**
  `BookService.deleteBooks()` already fires an error toast; ensure `writeProgressService.fail(...)` does not duplicate noisy error toasts if `FailureNotificationService` is wired to both (use a concise failure message consistent with `unshelfBooks()`). No Phone Mode or DB impact.
* **Suggested Verification:**
  Unit test mocking `bookService.deleteBooks` returning `throwError(() => new Error('500'))` and asserting `writeProgressService.fail` is called.

---

### `[C08-02]` Unconfirmed Bulk Author Deletion Combined With Stale Hidden Selections Across Filters
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW2)`
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/features/author-browser/components/author-browser/author-browser.component.html#L245`
  * `fable-ui/src/app/features/author-browser/components/author-browser/author-browser.component.ts#L305`
  * `fable-ui/src/app/features/author-browser/components/author-browser/author-browser.component.ts#L478-L496`
* **What the User Actually Sees / Feels:**
  Clicking the bulk delete icon in Author Browser permanently deletes selected authors immediately with zero "Are you sure?" dialog—and if you checked authors earlier before changing a search or filter, those hidden off-screen authors are silently deleted too.
* **Speed / Usability / Access Tradeoff:**
  Adds **1 extra confirmation click** when intentionally bulk-deleting authors, and pruning hidden selections on filter change removes the ability to accumulate selections across separate search queries. **Recommended sweet spot:** Always show a confirmation dialog with the exact author count (matching Book Browser and Story Arc safety), and either prune hidden IDs on filter change or explicitly call out `"includes X hidden by current filter"` in the confirm prompt.
* **Evidence & Failure Mechanism:**
  1. In `author-browser.component.html#L245`, the bulk delete button invokes `(onClick)="deleteSelected()"` directly. Unlike `BookBrowserComponent.confirmDeleteBooks()` or `StoryArcPageComponent.deleteStoryArc()`, `deleteSelected()` (`author-browser.component.ts#L478-L496`) does **not** use `ConfirmationService`—it immediately sends `DELETE /api/v1/authors` for `this.selectionService.getSelectedIds()`.
  2. When the user searches or filters authors (`author-browser.component.ts#L286-L307`), `this.selectionService.setCurrentAuthors(result)` updates the visible list without pruning previously selected IDs that are no longer in `result`, and the footer provides no hidden-selection warning.
  3. Additionally, `removeAuthorsFromList(ids)` updates only the local `this.allAuthors$` `BehaviorSubject`, leaving `AuthorService.allAuthorsSubject` stale until the next `getAllAuthors()` call.
* **User / Live-App Impact:**
  A single accidental click on the bulk delete icon permanently deletes authors immediately with no confirmation. Worse, if the user selected authors, changed filters/search, and clicked delete, hidden authors not currently visible on screen are silently deleted as well.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Wrap `deleteSelected()` (and single `deleteAuthor()` if not already confirmed by card menu) in `ConfirmationService.confirm(...)` showing the exact author count, and either prune selections not present in the filtered list or explicitly display/confirm hidden selections. Also update `AuthorService`'s backing subject on deletion.
* **Regression & Side-Effect Check:**
  Ensure `ConfirmDialog` or root `ConfirmationService` host is active on `/authors`. No Phone Mode layout changes required.
* **Suggested Verification:**
  Unit test verifying `deleteSelected()` opens `ConfirmationService.confirm` and only calls `authorService.deleteAuthors` inside `accept()`.

---

### `[C08-03]` Notebook Stuck Infinite Loading/Export Spinners & Permanently Dead Streams on HTTP Error
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW3)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/notebook/components/notebook/notebook.component.ts#L149-L165`
  * `fable-ui/src/app/features/notebook/components/notebook/notebook.component.ts#L176-L182`
  * `fable-ui/src/app/features/notebook/components/notebook/notebook.component.ts#L311-L320`
* **What the User Actually Sees / Feels:**
  After a single transient server or network error while searching, filtering, paginating, or exporting in Notebook, the loading spinner spins forever (or the Export Markdown button stays permanently disabled) and every subsequent filter/search/page click stops responding until a full browser refresh.
* **Speed / Usability / Access Tradeoff:**
  Zero speed, click, or UX cost—pure error-path resilience so Notebook recovers cleanly instead of locking up.
* **Evidence & Failure Mechanism:**
  1. `loadTrigger$` (`lines 149-165`) sets `this.loading = true` inside `switchMap` and returns `this.notebookService.getNotebookEntries(...)` with **no `catchError` inside `switchMap`** and **no `error` handler on `.subscribe()`**. Any single HTTP error terminates the outer `loadTrigger$` subscription permanently and leaves `this.loading = true` forever.
  2. `bookFilterSubject` (`lines 176-182`) similarly uses `switchMap(filter => this.notebookService.getBooksWithAnnotations(...))` with no inner `catchError`; one failed lookup permanently kills the book filter dropdown.
  3. `exportMarkdown()` (`lines 311-320`) sets `this.exporting = true` and subscribes to `getExportEntries(...)` with only a `next` callback; on HTTP failure, `this.exporting` stays `true` forever with no error toast.
* **User / Live-App Impact:**
  A single transient server/network error while browsing, filtering, paginating, or exporting in Notebook permanently freezes the page spinner or disables the Export button, and makes all subsequent filter/search/page clicks completely unresponsive until a full browser refresh.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add `catchError` *inside* the inner `switchMap` of both `loadTrigger$` and `bookFilterSubject` (emitting `EMPTY_PAGE` / `[]` and invoking `this.toastError(...)`), and add `finalize(() => (this.exporting = false))` + `error` toast to `exportMarkdown()`.
* **Regression & Side-Effect Check:**
  Isolated to `NotebookComponent`; verify `EMPTY_PAGE` resets `loading = false` cleanly without wiping filter state.
* **Suggested Verification:**
  Vitest spec where first `getNotebookEntries` call fails and second `onFilterChange()` call succeeds, asserting `loading === false`, toast shown, and second call executes.

---

### `[C08-04]` Bookdrop Multi-Page Finalize Guard Mismatch & Unvalidated Cross-Page Selection
* **Severity:** `P1`
* **Quick Win:** `No` *(requires small logic + test alignment across page selection & unvisited-page defaults)*
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/bookdrop/component/bookdrop-file-review/bookdrop-file-review.component.ts#L163-L169`
  * `fable-ui/src/app/features/bookdrop/component/bookdrop-file-review/bookdrop-file-review.component.ts#L503-L513`
  * `fable-ui/src/app/features/bookdrop/component/bookdrop-file-review/bookdrop-file-review.component.ts#L525-L553`
* **What the User Actually Sees / Feels:**
  When reviewing more than 50 files in Bookdrop, selecting valid files on Page 1 and flipping to Page 2 unexpectedly disables the Finalize button even though the counter shows files selected—or worse, lets you click Finalize while Page 1 files are missing a library/path, sending broken `libraryId: 0` entries that fail import.
* **Speed / Usability / Access Tradeoff:**
  Zero speed or convenience cost—validating cached cross-page selections is instantaneous in memory, and gating unvisited pages until default library/path are set strictly prevents broken import submissions.
* **Evidence & Failure Mechanism:**
  1. When `selectAllAcrossPages === false`, `get canFinalize()` (`lines 167-169`) checks only the **currently rendered page** (`this.bookdropFileUis.filter(f => f.selected)`), whereas `selectedCount` (`line 173`), `hasSelectedFiles` (`line 165`), and `finalizeImport()` (`lines 528-544`, via `getSelectedFiles()`) operate across **all cached pages** in `this.fileUiCache`.
     * *Case A (False Disable):* Selecting 5 valid files on Page 1 and moving to Page 2 leaves `selectedCount === 5`, yet `canFinalize` returns `false` because Page 2 has 0 selected rows.
     * *Case B (Invalid Payload):* Selecting files on Page 1 **without** library/path, then moving to Page 2 and selecting 1 file **with** library/path causes `canFinalize` to return `true`; `finalizeImport()` then sends `libraryId: Number(null)` (`0`) and `pathId: Number(null)` (`0`) for the Page 1 files!
  2. When `selectAllAcrossPages === true`, `areAllSelectedHaveLibraryAndPath()` (`lines 503-513`) iterates only `Object.values(this.fileUiCache)`. Unvisited pages (not yet in `fileUiCache`) are skipped, so `canFinalize` returns `true` even if `defaultLibraryId`/`defaultPathId` are unset.
  3. Additionally, `loadPage()` (`lines 212-215`) catches errors only with `console.error(...)` and shows no toast, rendering an empty page on backend failure.
* **User / Live-App Impact:**
  Multi-page Bookdrop reviews (> 50 files) either falsely lock the user out of finalizing or submit broken `libraryId: 0, pathId: 0` entries to the backend, failing imports or producing partial import errors.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  In `canFinalize`, validate `this.getSelectedFiles()` (all selected items in `fileUiCache`) when `!selectAllAcrossPages`, and when `selectAllAcrossPages` is true require either `(defaultLibraryId && defaultPathId)` or that all `totalRecords` are cached and assigned. Add `this.toastError(...)` in `loadPage()` error handler.
* **Regression & Side-Effect Check:**
  Check `BookdropFileReviewComponent` template binding to `canFinalize` and `applyLibraryDefaults()` to ensure default assignment also covers unvisited pages via `defaultLibraryId`/`defaultPathId`.
* **Suggested Verification:**
  Unit test simulating 2 pages in `fileUiCache` with selections on page 0 and viewing page 1, verifying `canFinalize` reflects all selected items across pages and never emits `libraryId: 0`.

---

### `[C08-05]` `MetadataSearcherComponent` Reads Wrong Route Param `'id'` Instead of `'bookId'`, Plus Uncaught `buildProviderLink()` Throw & Silent Errors
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW4)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/metadata/component/book-metadata-center/metadata-searcher/metadata-searcher.component.ts#L168-L197`
  * `fable-ui/src/app/features/metadata/component/book-metadata-center/metadata-searcher/metadata-searcher.component.ts#L414-L420`
  * `fable-ui/src/app/features/metadata/component/book-metadata-center/metadata-searcher/metadata-searcher.component.ts#L723-L752`
* **What the User Actually Sees / Feels:**
  When stepping Next/Previous between books in Metadata Center with auto-search turned on, the form briefly flashes the previous book and triggers an unwanted duplicate metadata search for the old book; a candidate from an unfamiliar provider crashes the whole Match results list; and failed scraper requests look identical to "No results found."
* **Speed / Usability / Access Tradeoff:**
  Makes stepping through books in Metadata Center **faster** (eliminates wasted scrape calls and avoids external provider rate-limiting) with zero click, access, or UI clutter cost.
* **Evidence & Failure Mechanism:**
  1. **Wrong Route Param (`line 172`):** The book route parameter is `'bookId'` (confirmed in `book-metadata-center.component.ts#L86` and `custom-reuse-strategy.ts#L22`), NOT `'id'`. Line 172 executes `const bookId = +params.get('id')!`, which evaluates `+null` → **`0`** on every route emission:
     * When navigating from Book 42 → Book 43, `this.bookId !== 0` is true, so it sets `this.bookId = 0`, clears results, and re-subscribes via `switchMap` to `combineLatest([this.book$, this.appSettings$])`.
     * Because `this.book$` uses `shareReplay({bufferSize: 1, refCount: true})` (`book-metadata-center.component.ts#L118`), it synchronously replays **Book 42** before Book 43 arrives from the API.
     * Since `this.bookId` was reset to `0`, `book.id !== this.bookId` (`42 !== 0`) evaluates `true`, re-populating the form with Book 42 and—when `autoBookSearch` is enabled—firing a **duplicate metadata scrape for the previous book (42)** immediately before switching to Book 43!
  2. **Template Crash (`line 751`):** `buildProviderLink(metadata)` ends with `throw new Error("No provider ID found in metadata.")`. Any scraped candidate lacking one of the hardcoded provider ID fields or `externalUrl` throws an uncaught error during Angular change detection, crashing the entire result list view.
  3. **Silent Search Failure (`lines 414-420`):** When `fetchBookMetadata` fails (provider timeout, 500, offline), the `error` callback only calls `console.error(...)` and clears `loading`; `MessageService` is not injected, leaving the user staring at "No results" with zero failure feedback.
* **User / Live-App Impact:**
  Navigating through books in Metadata Center with auto-search enabled wastes external scraper rate limits/API calls on the previous book on every Next/Previous click; unexpected provider payloads crash the Match tab; and search failures appear indistinguishable from empty results.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Read `params.get('bookId')` (and guard `if (!isNaN(bookId) && bookId > 0)` so dialog mode—where `route.paramMap` has no `bookId`—doesn't force `0`).
  2. Return `''` instead of throwing in `buildProviderLink()`.
  3. Inject `MessageService` / `FailureNotificationService` and display a toast on `fetchBookMetadata` error.
* **Regression & Side-Effect Check:**
  Test both route mode (`/book/:bookId?tab=match`) and dialog mode (`BookMetadataCenterComponent` opened via `DynamicDialog`, and `MultiBookMetadataEditorComponent`) where `route.paramMap` does not contain `bookId`.
* **Suggested Verification:**
  Unit test switching `paramMap` from `bookId=42` to `bookId=43` with `autoBookSearch=true` asserting `fetchBookMetadata` is NOT re-invoked for book 42, plus test `buildProviderLink({})` returns `''`.

---

### `[C08-06]` Permanent RxJS Subscription Leaks & Mid-Edit Form Clobbering in `MagicShelfComponent` and `DashboardSettingsComponent`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW5)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/magic-shelf/component/magic-shelf-component.ts#L547-L580`
  * `fable-ui/src/app/features/dashboard/components/dashboard-settings/dashboard-settings.component.ts#L92-L104`
* **What the User Actually Sees / Feels:**
  Every time you open and close the Magic Shelf or Dashboard Settings dialogs, background listeners pile up in memory and burn CPU on every book update—and if shelf or dashboard state finishes refreshing while you are mid-edit, your unsaved rule or layout changes are silently wiped back to the old values.
* **Speed / Usability / Access Tradeoff:**
  Makes long sessions **faster and leaner** while protecting unsaved user edits, with zero speed, click, or UX downside.
* **Evidence & Failure Mechanism:**
  1. `MagicShelfComponent` does not implement `OnDestroy` or use `takeUntilDestroyed`:
     * `line 547`: `this.bookService.bookState$.subscribe(...)` subscribes permanently to the root singleton `bookState$`. Every time the Magic Shelf dialog is opened and closed, another leaked listener stays alive forever, recomputing `categoryOptions` on every WebSocket book event.
     * `line 566`: `this.magicShelfService.getShelf(id).subscribe(...)` subscribes permanently to `shelvesState$.pipe(map(...))` (which never completes). Worse: if `shelvesState$` emits while the user is actively editing rules in the dialog (e.g. initial async fetch completing or another shelf changing), the callback **replaces `this.form = new FormGroup(...)`**, silently wiping all unsaved edits!
  2. `DashboardSettingsComponent` injects `DestroyRef` and uses `takeUntilDestroyed(this.destroyRef)` on `langChanges$` (`line 89`), but omits it on `this.configService.config$.subscribe(...)` (`line 92`) and `this.magicShelfService.shelvesState$.subscribe(...)` (`line 96`)—leaking both singleton subscriptions on every dialog open/close and clobbering `this.config` if `config$` emits while editing.
* **User / Live-App Impact:**
  Memory leaks accumulate over long sessions; users editing Magic Shelf rules or Dashboard settings can have their unsaved form state overwritten mid-edit.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Inject `DestroyRef` in `MagicShelfComponent`, pipe `bookState$` with `takeUntilDestroyed(this.destroyRef)` (or `filter(s => s.loaded), take(1)`), and pipe `getShelf(id)` with `filter(Boolean), take(1), takeUntilDestroyed(this.destroyRef)`. In `DashboardSettingsComponent`, add `take(1)` / `takeUntilDestroyed(this.destroyRef)` to lines 92 and 96.
* **Regression & Side-Effect Check:**
  Ensure `getShelf(id)` waits for `shelvesState$.loaded` (via `filter(Boolean)`) before `take(1)` so opening a Magic Shelf edit dialog before shelves finish loading still populates the form.
* **Suggested Verification:**
  Unit test verifying `bookState$` and `shelvesState$` observer counts return to baseline after destroying `MagicShelfComponent` / `DashboardSettingsComponent`, and that a subsequent `shelvesState$` emission does not reset dirty form values.

---

### `[C08-07]` `AuthorBrowserComponent` Infinite Loading Spinner on HTTP Failure & Detached Route DOM Corruption
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW6)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/author-browser/components/author-browser/author-browser.component.ts#L254-L268`
  * `fable-ui/src/app/features/author-browser/components/author-browser/author-browser.component.ts#L690-L707`
  * `fable-ui/src/app/core/custom-reuse-strategy.ts#L18`
* **What the User Actually Sees / Feels:**
  If `/api/v1/authors` fails to load, the Authors page spins forever with no error toast; and after visiting `/authors` once in a session, navigating anywhere else in Fable can abruptly strip or break PrimeNG popup menus on completely unrelated pages while resetting Author Browser's saved scroll position to `0`.
* **Speed / Usability / Access Tradeoff:**
  Zero speed, click, or UX cost—removes detached-route side effects and ensures failed loads surface cleanly.
* **Evidence & Failure Mechanism:**
  1. **Stuck Loading Spinner (`lines 254-268`):** `this.authorService.getAllAuthors().subscribe()` has no `error` handler. If `GET /api/v1/authors` fails, `AuthorService.allAuthorsSubject` remains `null`, `this.authorsLoaded` stays `false`, and `this.loading` remains `true` forever with no error toast.
  2. **Detached Route Interference (`lines 690-707`):** Because `'authors'` is listed in `CustomReuseStrategy.BOOK_BROWSER_PATHS` (`custom-reuse-strategy.ts#L18`), navigating away from `/authors` **detaches** `AuthorBrowserComponent` without calling `ngOnDestroy()`. Its `router.events` listener (`NavigationStart`) stays active forever across the entire application, executing:
     ```ts
     private dismissBodyMenus(): void {
       document.querySelectorAll('.p-tieredmenu-overlay').forEach(el => el.remove());
     }
     ```
     Removing `.p-tieredmenu-overlay` nodes directly from `document.body` outside Angular/PrimeNG lifecycle corrupts PrimeNG `TieredMenu` internal state on other routes, and `saveScrollPosition()` lacks an `el.isConnected` guard (unlike `BookBrowserComponent#L835`), overwriting the saved scroll position with `0` on every subsequent navigation. (Furthermore, `AuthorBrowserComponent` never calls `scrollService.getPosition(...)` to restore scroll position at all.)
* **User / Live-App Impact:**
  Any `/api/v1/authors` backend error leaves `/authors` spinning indefinitely; after visiting `/authors` once in a session, every subsequent navigation in Fable rips `.p-tieredmenu-overlay` DOM nodes out of `document.body`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add an `error` callback to `getAllAuthors().subscribe(...)` that sets `this.authorsLoaded = true; this.updateLoading(); this.toastError(...); this.cdr.markForCheck();`.
  2. Guard `NavigationStart` handling with `el?.isConnected` (or implement `onRouteDetached`/`onRouteReattached`) and remove the raw DOM `.remove()` hack (use proper PrimeNG menu dismissal / component lifecycle).
* **Regression & Side-Effect Check:**
  Verify `app.layout.component.ts` route-detach hook invokes `onRouteDetached` if added, and confirm AuthorCard TieredMenus still close cleanly on route navigation.
* **Suggested Verification:**
  Unit test mocking `getAllAuthors()` error verifying `loading === false` and toast fired; test navigating away from `/authors` does not remove unrelated `.p-tieredmenu-overlay` nodes.

---

### `[C08-08]` Unbounded Multiplied 5-Second `/api/v1/ai-search/status` Polling Across `BookSearcher` and Detached `BookBrowser` Instances
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW7)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L733-L737`
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L790-L806`
  * `fable-ui/src/app/features/book/components/book-searcher/book-searcher.component.ts#L131-L147`
  * `fable-ui/src/app/core/custom-reuse-strategy.ts#L12-L20`
* **What the User Actually Sees / Feels:**
  Mostly invisible on the surface during normal browsing, but if AI Search is enabled and you browse several libraries/shelves, your browser quietly fires 60–120+ redundant status requests per minute nonstop—even while reading a book or idling—draining laptop/tablet battery and adding background noise to the server.
* **Speed / Usability / Access Tradeoff:**
  Makes the app **faster and lighter** with zero UX loss. Deduplicating N× pollers into one shared service and pausing detached views has zero tradeoff; optionally slowing cadence from 5s to ~30s once `READY` trades only a few extra seconds before noticing an unexpected sidecar crash in exchange for dramatically lower idle traffic.
* **Evidence & Failure Mechanism:**
  When `aiSearchEnabled === true`:
  * `BookSearcherComponent` (always mounted in the global topbar) starts `interval(5000)` calling `GET /api/v1/ai-search/status` indefinitely (`book-searcher.component.ts#L145`).
  * **Every** `BookBrowserComponent` instance ALSO starts its own independent `interval(5000)` calling `GET /api/v1/ai-search/status` (`book-browser.component.ts#L805`).
  * `CustomReuseStrategy` caches every visited `library/:libraryId/books`, `shelf/:shelfId/books`, `magic-shelf/:magicShelfId/books`, `all-books`, and `not-shelfed` instance permanently in `storedRoutes` (`custom-reuse-strategy.ts#L9, 12-20`).
  * `BookBrowserComponent.onRouteDetached()` (`lines 733-737`) unsubscribes `bookStateSubscription` but does **not** call `this.stopAiStatusPolling()`.
  * Neither poller ever stops or backs off when `status === 'READY'`, nor uses `exhaustMap` to prevent overlapping slow requests.
* **User / Live-App Impact:**
  A user with AI Search enabled who visits All Books + 5 libraries + 3 shelves accumulates **10 concurrent 5-second HTTP pollers** firing **120 requests/minute** to `/api/v1/ai-search/status` continuously—even while reading a book in a reader or idling on Settings.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Consolidate AI search status into a single shared root service (e.g., `AiSearchStatusService` with `shareReplay(1)` + `exhaustMap`), poll only while status is `'STARTING'` (or at a slower cadence when `'READY'`), and pause polling in `BookBrowserComponent.onRouteDetached()` (resuming in `onRouteReattached()`).
* **Regression & Side-Effect Check:**
  Ensure status transitions (`STARTING` → `READY` → `ERROR`) still reflect immediately in both topbar `BookSearcherComponent` and `BookBrowserComponent`.
* **Suggested Verification:**
  Inspect Network tab after navigating across 4 libraries and opening a reader: verify at most 1 status poller exists (or 0 while idle/READY).

---

### `[C08-09]` 11+ Redundant Duplicate HTTP Requests Across Stats, Bookdrop, Audit Logs, and Story Arcs
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW8)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/stats/component/library-stats/library-stats.component.ts#L68-L75, #L91-L102, #L142-L158` + `library-stats.component.html#L47-L65, #L219-L258, #L376-L400`
  * `fable-ui/src/app/features/stats/component/story-arc-stats/story-arc-stats.component.ts#L29-L48` + `story-arc-stats.component.html#L32-L67`
  * `fable-ui/src/app/features/bookdrop/component/bookdrop-file-review/bookdrop-file-review.component.ts#L115-L126`
  * `fable-ui/src/app/features/settings/audit-logs/audit-logs.component.ts#L121, #L159-L164` + `audit-logs.component.html#L64-L75`
  * `fable-ui/src/app/features/story-arc/service/story-arc.service.ts#L21-L24, #L49-L93`
* **What the User Actually Sees / Feels:**
  Opening Library Stats, Story Arc Stats, Bookdrop, or Audit Logs feels noticeably slower/heavier than necessary because the UI fires 2× to 6× identical backend requests simultaneously on page load (and Story Arc Stats spins forever if the call fails); every Story Arc edit also fetches the arc list twice.
* **Speed / Usability / Access Tradeoff:**
  Directly makes all four pages **faster** and cuts redundant backend DB queries with zero visual, click, or usability cost.
* **Evidence & Failure Mechanism:**
  1. **`LibraryStatsComponent`:** `storyArcs$` (`line 68`), `embeddingModels$` (`line 142`), `llmModels$` (`line 147`), and `booksSummary$` (`line 91`) are cold observables **without `shareReplay(1)`**. Template `| async` bindings subscribe **5×** to `storyArcs$` (5 identical `GET /api/v1/user-stats/story-arcs` calls), **2×** to `embeddingModels$`, **2×** to `llmModels$`, and **4×** to `booksSummary$` (4 full-library aggregations).
  2. **`StoryArcStatsComponent`:** `storyArcStats$` (`line 29`) is a cold `http.get` without `shareReplay(1)` or `catchError`. Template binds `totalArcs$`, `totalBooks$`, `completedArcsCount$`, `overallProgress$` (which subscribes to *both* `totalBooks$` and `totalReadBooks$`), and `storyArcStats$` → **6 simultaneous identical `GET /api/v1/user-stats/story-arcs` calls** (and stuck loading spinner on error).
  3. **`BookdropFileReviewComponent`:** `activatedRoute.queryParams.pipe(startWith({}), tap(() => this.loadPage(0))).subscribe()` (`lines 115-120`) fires `loadPage(0)` **twice** synchronously on mount because `queryParams` is already a `BehaviorSubject` that emits immediately on subscribe. (Additionally, both `queryParams` and `libraryService.libraryState$` at `line 122` lack `takeUntilDestroyed(this.destroyRef)` and leak.)
  4. **`AuditLogsComponent`:** Calls `this.loadLogs()` in `ngOnInit()` (`line 121`) AND binds PrimeNG `<p-table [lazy]="true" (onLazyLoad)="onLazyLoad($event)">` (`audit-logs.component.html#L64-L75`) without `[lazyLoadOnInit]="false"`, firing `GET /api/v1/audit-logs` **twice** on mount.
  5. **`StoryArcService`:** Constructor subscribes to `sidebarBadgeRefresh.refresh$` and calls `this.reloadStoryArcs()` (`lines 21-24`), while `bulkAdd`, `saveLayout`, `deleteStoryArc`, and `removeBooksFromStoryArc` (`lines 51-52, 70-71, 80-81, 90-91`) call **both** `this.reloadStoryArcs()` AND `this.sidebarBadgeRefresh.requestRefresh()`, firing `GET /api/v1/story-arcs` **twice** on every mutation.
* **User / Live-App Impact:**
  Noticeable latency and wasted backend DB/HTTP load on Stats, Bookdrop, Audit Logs, and Story Arc editing; leaked `libraryState$` subscription on every Bookdrop visit.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add `shareReplay(1)` (and `catchError`) to cold observables in `LibraryStatsComponent` and `StoryArcStatsComponent`; remove `startWith({})` and add `takeUntilDestroyed(this.destroyRef)` in `BookdropFileReviewComponent`; remove the manual `this.loadLogs()` in `AuditLogsComponent.ngOnInit()` (or set `[lazyLoadOnInit]="false"`); and remove the duplicate direct `this.reloadStoryArcs()` calls in `StoryArcService` where `sidebarBadgeRefresh.requestRefresh()` is already triggered.
* **Regression & Side-Effect Check:**
  Verify `AuditLogsComponent` still restores query-param page/filters before PrimeNG's initial `onLazyLoad` fires (it calls `restoreFromQueryParams()` synchronously in `ngOnInit`, so `[first]="currentPage * rows"` is ready before `ngAfterViewInit`).
* **Suggested Verification:**
  Check browser Network tab on `/library-stats`, `/story-arc-stats`, `/bookdrop`, and `/settings/audit-logs` verifying each endpoint is called exactly once per visit.

---

### `[C08-10]` `JSON.parse(magicShelf.filterJson)` Invoked Once Per Book Inside `.filter()` Loop
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW9)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-ui/src/app/features/book/components/book-browser/book-browser-entity.service.ts#L170-L185`
* **What the User Actually Sees / Feels:**
  Opening a Magic Shelf or receiving background book updates while viewing one causes noticeable UI hitching/stutters on large libraries (thousands of books), and a single malformed shelf rule freezes the view with an uncaught error.
* **Speed / Usability / Access Tradeoff:**
  Purely **faster** ($O(N) \to O(1)$ JSON parses per book-state emission) with zero UX, click, or access cost.
* **Evidence & Failure Mechanism:**
  ```ts
  const filteredBooks = allBooks.filter(book =>
    this.bookRuleEvaluatorService.evaluateGroup(book, JSON.parse(magicShelf.filterJson!) as GroupRule, allBooks)
  );
  ```
  `JSON.parse(magicShelf.filterJson!)` runs on every iteration of `allBooks.filter(...)`—so in a 5,000-book library, every `bookState$` emission (including every WebSocket update) parses the same JSON string **5,000 times** on the main thread. There is also no `try/catch` around `JSON.parse`, so a corrupted shelf rule throws an uncaught error and breaks the `bookState$` stream permanently (unlike `MainDashboardComponent.getMagicShelfBooks()` at `main-dashboard.component.ts#L283-L289` and `MagicShelfService.getBookCount()` at `magic-shelf.service.ts#L163-L170`, which both parse once outside the loop inside `try/catch`).
* **User / Live-App Impact:**
  Multi-hundred-millisecond main-thread jank on large libraries whenever viewing a Magic Shelf or receiving WebSocket updates; full page freeze/error on malformed `filterJson`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Parse `const parsedRule = JSON.parse(magicShelf.filterJson) as GroupRule;` once *before* `allBooks.filter(...)` wrapped in `try/catch`, returning an empty book list (or error state) if parsing fails.
* **Regression & Side-Effect Check:**
  Verify `BookRuleEvaluatorService.evaluateGroup` does not mutate the `GroupRule` object (it only reads properties). Zero UI/Phone Mode side effects.
* **Suggested Verification:**
  Unit test with `vi.spyOn(JSON, 'parse')` on a 100-book `BookState` asserting `JSON.parse` is called once instead of 100 times.

---

### `[C08-11]` Unsubscribed Cold `bookService.refreshBooks()` Calls & Uncaught `TypeError` on Dialog Dismiss
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW10)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L2547-L2555`
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L2838, #L2905, #L2939`
  * `fable-ui/src/app/features/book/components/series-page/series-page.component.ts#L730-L748`
* **What the User Actually Sees / Feels:**
  After bulk-marking books for AI Search, running Embed Now, or deleting embeddings, the AI badges on book cards stay stale until you manually reload the page; and dismissing the Media Type or Shelf assigner dialogs via `X` or `Escape` throws background console errors.
* **Speed / Usability / Access Tradeoff:**
  Zero UX, click, or clutter cost—simply executes the refresh call the code already intended to trigger and safely handles empty dialog close values.
* **Evidence & Failure Mechanism:**
  1. `BookService.refreshBooks()` (`book.service.ts#L336-L355`) returns a cold `Observable<Book[]>` wrapping `this.http.get(...)`. In `BookBrowserComponent`, three bulk AI actions—`markSelectedForAiSearch()` (`line 2838`), `embedSelectedNow()` (`line 2905`), and `deleteSelectedEmbeddings()` (`line 2939`)—call `this.bookService.refreshBooks();` **without `.subscribe()`**, making the call a complete no-op (contrast with `lines 2456` and `2882` which properly call `.subscribe()`).
  2. `BookBrowserComponent.openBookTypeAssigner()` (`line 2551`) and `SeriesPageComponent.openShelfAssigner()` / `openBookTypeAssigner()` (`lines 734, 745`) check `if (result.assigned)` without checking `result` for `undefined`. Closing the dialog via the `X` button, Escape, or mask emits `undefined` to `onClose`, throwing `TypeError: Cannot read properties of undefined (reading 'assigned')`.
* **User / Live-App Impact:**
  AI Search bookmark/embedded badges on book cards stay stale after bulk mark/embed/delete actions until a manual page reload; dismissing Media Type or Shelf assigner dialogs throws console exceptions.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Append `.pipe(takeUntil(this.destroy$)).subscribe()` (or `.subscribe()` if it should finish even if route changes) on the three `refreshBooks()` calls, and change `if (result.assigned)` to `if (result?.assigned)`.
* **Regression & Side-Effect Check:**
  Verify `refreshBooks()` updates paged caches as well if in paged pilot mode; no Phone Mode impact.
* **Suggested Verification:**
  Unit tests asserting `bookService.refreshBooks` observable is subscribed upon `markSelectedForAiSearch`/`deleteSelectedEmbeddings`, and closing assigner dialogs with `undefined` does not throw.

---

### `[C08-12]` Un-debounced Keystroke Grid Remounting & `O(N × S)` Template Method in `BookBrowserComponent`
* **Severity:** `P2`
* **Quick Win:** `No` *(requires careful coordination with `clearSearch()` and `PagedGridPilotService`)*
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L2395-L2401, #L2986-L2998`
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.html#L424, #L475, #L685`
* **What the User Actually Sees / Feels:**
  Typing a word into the Book Browser search bar causes visible cover flicker and input stutter on medium/large libraries because every letter tears down and rebuilds every visible book card; selecting hundreds of books also makes clicks feel sluggish while the bulk toolbar is open.
* **Speed / Usability / Access Tradeoff:**
  Caching `canAttachFiles()` is a **pure win** (strictly faster, zero cost). Debouncing search input (e.g., 150–200ms) makes typing much smoother on larger libraries, **but** trades instant per-keystroke filtering for a brief pause after you stop typing (which can feel slightly less immediate on small LAN libraries). **Recommended sweet spot:** Always cache `canAttachFiles()`; keep search debounce tight (`150ms`), flush immediately on `Enter` and clicking `X` clear, and avoid bumping `gridRenderVersion` on search changes if card track keys don't require full remounting.
* **Evidence & Failure Mechanism:**
  1. Both mobile and desktop search inputs bind `(ngModelChange)="onSearchTermChange($event)"` directly (`html#L424, #L475`). On **every single keystroke**, `onSearchTermChange()` (`ts#L2395-L2401`) synchronously calls `this.applySortCriteria(...)` whenever `getPagedPilotEntity()` is truthy (All Books, Library, Shelf, Not Shelfed, Staging). Inside `applySortCriteria()`:
     * `shouldResetGridViewport(...)` returns `true` (because `searchTerm` changed), incrementing `this.gridRenderVersion += 1` (`line 1882`), which changes the `@for` track key `row.key + ':' + gridRenderVersion` (`html#L827`)—**destroying and recreating every rendered `<app-book-card>` DOM subtree and subscriptions on every letter typed**.
     * It immediately tears down and re-creates `bookState$` + `PagedGridPilotService.connect(...)`.
  2. In `book-browser.component.html#L685`, `[disabled]="selectedCount === 0 || !canAttachFiles()"` invokes `canAttachFiles()` (`ts#L2986-L2998`) on every change detection cycle while books are selected. `canAttachFiles()` runs `(currentState.books || []).filter(book => selectedBookIds.includes(book.id))`—an $O(N \times S)$ linear scan with `Array.includes` over the entire library (and also fails to work if full `bookState$.books` isn't populated yet in paged mode).
* **User / Live-App Impact:**
  Typing in the library search box causes visible cover flicker, input lag, and CPU spikes on medium/large libraries; selecting hundreds of books causes sluggish UI interaction while the selection toolbar is open.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Debounce search-triggered `applySortCriteria` via a `searchTerm$.pipe(debounceTime(200), distinctUntilChanged())` subscription (skipping re-run when `term.trim().length === 1`, since search requires ≥ 2 chars anyway).
  2. Cache `canAttachFilesResult: boolean` inside `syncSelectionState()` using `this.selectedBookIds.has(book.id)` ($O(N)$ once per selection change instead of $O(N \times S)$ per CD cycle), and fall back to `this.bookSelectionService.getCurrentBooks()` when `bookState$` isn't hydrated.
* **Regression & Side-Effect Check:**
  Preserve immediate reset on `clearSearch()` (`term === ''`) so clicking the `X` clear button feels instantaneous.
* **Suggested Verification:**
  Typing `"batman"` rapidly in DevTools Performance profiler should trigger 1 grid reset instead of 6, and `canAttachFiles` should no longer appear in CD flamegraphs.

---

### `[C08-13]` Collapsed Series Selection & `selectAllBooks()` / `hiddenSelectedCount` Mismatch
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW11)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L1545-L1562, #L1772-L1774, #L2015`
  * `fable-ui/src/app/features/book/components/book-browser/book-selection.service.ts#L36-L44, #L83-L87`
* **What the User Actually Sees / Feels:**
  With Series Collapse enabled, checking a single collapsed series card pops up a false "X selected books are hidden" warning (and an unnecessary extra confirmation dialog when releasing from Staging), while clicking "Select All" silently grabs only one book per series instead of all books inside each series.
* **Speed / Usability / Access Tradeoff:**
  Zero speed or UX cost—actually **removes** false warnings and extra unwanted confirmation prompts while making "Select All" work as expected.
* **Evidence & Failure Mechanism:**
  When Series Collapse is enabled, a representative card's `book.seriesBooks` holds all books in that collapsed series.
  * Clicking a collapsed series checkbox calls `BookSelectionService.selectBook(book)` (`book-selection.service.ts#L36-L44`), which adds **every `b.id` in `book.seriesBooks`** to `selectedBooks`.
  * However, `BookBrowserComponent` builds `this.visibleBookIds = new Set(books.map(book => book.id))` (`book-browser.component.ts#L2015`), capturing **only the single representative `book.id`** per collapsed series!
  * Consequently:
    1. `updateSelectionVisibility()` (`lines 1545-1562`) counts all other books in the selected collapsed series as **"hidden selections"**, showing a warning badge (`hasHiddenSelections = true`, `hiddenSelectedCount = N - 1`) and triggering the "hidden selections" confirmation dialog on Release from Staging even though the user only selected 1 visible series card.
    2. Clicking **Select All** (`selectAllBooks()` at `line 1772`, and `BookSelectionService.selectAll()` at `book-selection.service.ts#L83-L87`) only selects the single representative `book.id` per collapsed series instead of all books in each series.
* **User / Live-App Impact:**
  Confusing false "X selected books are hidden" warnings when selecting collapsed series, and bulk operations after "Select All" in collapsed-series mode silently skip 90%+ of the books in those series.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Extract a small helper `expandBookIds(books: Book[]): number[]` that flattens `book.seriesBooks ? book.seriesBooks.map(b => b.id) : [book.id]`, and use it for `this.visibleBookIds` in `BookBrowserComponent` and `selectAll()` in `BookSelectionService`.
* **Regression & Side-Effect Check:**
  Check `BookCardComponent` `[isSelected]` binding (`selectedBooks.has(book.id)`) — since the representative book's `id` is included in `seriesBooks`, checkbox checked state stays consistent.
* **Suggested Verification:**
  Unit tests in `book-selection.service.spec.ts` and `book-browser` verifying `selectAll()` selects all `seriesBooks` IDs and `hiddenSelectedCount === 0` after selecting a collapsed series card.

---

### `[C08-14]` Legacy Table View Force-Scrolls to Row 0 on Every WebSocket Update & Empty-Lock-Key Inversion in `BookTableComponent`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW12)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/book/components/book-browser/book-table/book-table.component.ts#L131-L145, #L168, #L195-L207, #L545-L552`
* **What the User Actually Sees / Feels:**
  While scrolled down in Table View (in Staging, Magic Shelves, Search results, or Directory view), clicking Lock on a row—or having any background metadata update arrive—violently jumps the table back to the very top; and clicking the Lock icon on paged table rows sends "Unlock" instead of "Lock."
* **Speed / Usability / Access Tradeoff:**
  Zero speed, click, or UX cost—strictly preserves the user's scroll position and fixes inverted lock toggles.
* **Evidence & Failure Mechanism:**
  1. **Scroll Yank (`lines 195-207`):** Whenever `books` changes in non-paged/legacy mode (which includes **Staging**, **Magic Shelf**, **Search active**, **Directory-scoped**, and **Series-collapsed** views), `ngOnChanges` executes:
     ```ts
     if (currentBooks.length > 0 && !changes['books'].firstChange && !this.pagedPilotActive) {
       this.scheduleVirtualScrollFix();
     }
     ```
     `scheduleVirtualScrollFix()` (`lines 131-145`) runs `scroller.scrollToIndex(1, 'auto')` followed by `scroller.scrollToIndex(0, 'auto')`. Thus, any WebSocket book update—such as clicking the inline Lock/Unlock button on row 150 or a background metadata task completing—immediately **yanks the user's scroll position back to row 0**.
  2. **Lock Inversion (`lines 545-552`):** `toggleMetadataLock()` computes:
     ```ts
     const lockKeys = Object.keys(metadata).filter(key => key.endsWith('Locked'));
     const allLocked = lockKeys.every(key => metadata[key] === true);
     const lockAction = allLocked ? 'UNLOCK' : 'LOCK';
     ```
     When `metadata` comes from a paged grid summary (`adaptGridSummaryToBook`, which omits `*Locked` properties), `lockKeys` is `[]`, `[].every(...)` returns **`true`**, and clicking the unlocked icon sends `'UNLOCK'` instead of `'LOCK'`! (Compare with `computeMetadataLocked` at `line 502`, which correctly checks `lockedKeys.length > 0 && ...`.)
  3. **Minor OnPush resize gap (`line 168`):** `window.addEventListener('resize', this.onResize)` updates `this.scrollHeight` without calling `this.cdr.markForCheck()` in an `OnPush` component.
* **User / Live-App Impact:**
  Table view in Staging, Magic Shelves, or filtered search jumps back to the top on every single book mutation; clicking lock on paged table rows sends UNLOCK instead of LOCK.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Only call `scheduleVirtualScrollFix()` when `previousBooks.length === 0 && currentBooks.length > 0` (the 0→N initial populate bug described in the comment); add `lockKeys.length > 0 &&` in `toggleMetadataLock()`; call `this.cdr.markForCheck()` in `setScrollHeight()` on resize.
* **Regression & Side-Effect Check:**
  Confirm initial empty→populated render in PrimeNG virtual scroll table still renders rows immediately.
* **Suggested Verification:**
  Unit test in `book-table.component.spec.ts` verifying `ngOnChanges` with `previousBooks.length > 0` does not call `scrollToIndex(0)`, and `toggleMetadataLock({ bookId: 1 })` dispatches `'LOCK'`.

---

### `[C08-15]` Silent Save Failures & Unexpected `window.history.back()` on Route Leave in `StoryArcPageComponent`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW13)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/story-arc/components/story-arc-page/story-arc-page.component.ts#L173-L176`
  * `fable-ui/src/app/features/story-arc/components/story-arc-page/story-arc-page.component.ts#L612-L625`
* **What the User Actually Sees / Feels:**
  If saving a Story Arc drag-and-drop reorder, chapter rename, or description edit fails on the server, the page looks saved while silently discarding your work on next reload; and clicking a book or sidebar link while the mobile summary dialog is open unexpectedly bounces you backward away from the page you just clicked.
* **Speed / Usability / Access Tradeoff:**
  Zero speed, click, or clutter cost—prevents silent data loss and fixes broken outbound navigation.
* **Evidence & Failure Mechanism:**
  1. `saveLayout()` (`lines 612-625`) subscribes with `{ next: () => ... }` and **no `error` callback**. Every chapter reorder, drag-and-drop book move, core-issue toggle, chapter rename, and description edit routes through `saveLayout()`. If the `PUT /api/v1/story-arcs/{name}/layout` request fails (403/500/network), the error is completely silent while the UI displays the mutated local state as if saved.
  2. `ngOnDestroy()` (`lines 173-176`) executes:
     ```ts
     if (this.hasPushedHistoryState) {
       this.hasPushedHistoryState = false;
       window.history.back();
     }
     ```
     If the user navigates directly to another route (e.g. clicking a book link or sidebar route) while the mobile summary dialog is open, `ngOnDestroy()` calls `window.history.back()`, immediately pulling the user backward away from the destination they just clicked.
* **User / Live-App Impact:**
  Silent loss of Story Arc edits on backend/network errors; broken navigation when leaving a Story Arc while the summary dialog is open.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add `error: () => { this.toastError('Error', 'Failed to save story arc layout'); }` to `saveLayout()` (and optionally reload canonical state on error). Remove `window.history.back()` from `ngOnDestroy()` (or migrate to `MobileBackNavigationService`, which passes `removeHistoryEntry: false` on destroy).
* **Regression & Side-Effect Check:**
  Keep `window.history.back()` only in explicit UI close (`onSummaryDialogHide`), not component destruction.
* **Suggested Verification:**
  Unit test mocking `storyArcService.saveLayout` error asserting `toastError` is called, and verifying `ngOnDestroy()` does not call `window.history.back()`.

---

### `[C08-16]` Dead Format-Removal Warning in Library Settings, UTC Date Shift & Null-Crash Hazards in Bulk Metadata Dialogs
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW14)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/library-creator/library-creator.component.ts#L214-L226` (vs `dialog-launcher.service.ts#L152-L155`)
  * `fable-ui/src/app/features/metadata/component/bulk-metadata-update/bulk-metadata-update-component.ts#L67-L72, #L244`
  * `fable-ui/src/app/features/metadata/component/multi-book-metadata-fetch/multi-book-metadata-fetch-component.ts#L49-L52`
* **What the User Actually Sees / Feels:**
  Admins unchecking a file format in Library Settings never see the intended warning that existing books in that format will be excluded; users in North/South America bulk-editing a publication date see their chosen date saved 1 day earlier; and typing quickly into bulk metadata fields before library data hydrates can throw errors.
* **Speed / Usability / Access Tradeoff:**
  Zero speed or convenience cost—restores a warning only when unchecking a format that already has books, fixes off-by-one dates, and prevents startup race crashes.
* **Evidence & Failure Mechanism:**
  1. **`LibraryCreatorComponent` dead format warning (`lines 214-226`):** `getFormatWarning()` and `hasAnyFormatWarning()` guard with `if (this.mode !== 'edit') return null;`. However, `DialogLauncherService.openLibrarySettingsDialog()` (`dialog-launcher.service.ts#L153`) passes `mode: 'edit-settings'` (and `openLibraryDirectoriesDialog()` passes `'edit-directories'`). `mode === 'edit'` is never passed, making the warning about existing books in unchecked formats completely unreachable.
  2. **`BulkMetadataUpdateComponent` UTC off-by-one (`line 244`) & uninitialized arrays (`lines 67-72`):**
     * `new Date(formValue.publishedDate).toISOString().split('T')[0]` converts a local-midnight `Date` from PrimeNG `<p-datepicker>` to UTC before slicing `YYYY-MM-DD`, shifting the saved date **1 day earlier** for every user in negative UTC offsets (all of North/South America).
     * `allAuthors!`, `allGenres!`, `allMoods!`, `allTags!`, `allPublishers!`, `allSeries!` are `undefined` until `bookState$` emits `loaded: true`. Typing in any autocomplete before load throws `TypeError: Cannot read properties of undefined (reading 'filter')`.
  3. **`MultiBookMetadataFetchComponent` null dereference (`lines 49-52`):** Subscribes to `appSettings$` without `filter(Boolean)` and accesses `settings!.defaultMetadataRefreshOptions`, throwing if `appSettings$` is initially `null`.
* **User / Live-App Impact:**
  Admins unchecking formats in Library Settings receive zero warning that existing books will be excluded; bulk-edited publication dates save 1 day off in western timezones; fast interactions while state hydrates throw `TypeError`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Change `this.mode !== 'edit'` to `!this.isEditMode()` in `LibraryCreatorComponent`; initialize all 6 autocomplete arrays to `[]` and format `publishedDate` using local `getFullYear()/getMonth()+1/getDate()` in `BulkMetadataUpdateComponent`; add `filter(Boolean)` before subscribing in `MultiBookMetadataFetchComponent`.
* **Regression & Side-Effect Check:**
  Verify `hasAnyFormatWarning()` only shows in settings/edit modes (not directory mode, where format checkboxes are hidden anyway).
* **Suggested Verification:**
  Unit tests for `LibraryCreatorComponent` in `'edit-settings'` mode showing format warning, and `BulkMetadataUpdateComponent` formatting `new Date(2025, 4, 10)` as `'2025-05-10'` regardless of timezone.

---

### `[C08-17]` `BookMetadataCenterComponent` Stream Fragility & Out-of-Order Recommendations Race
* **Severity:** `P2`
* **Quick Win:** `No`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/metadata/component/book-metadata-center/book-metadata-center.component.ts#L103-L118`
  * `fable-ui/src/app/features/metadata/component/book-metadata-center/book-metadata-center.component.ts#L121-L135, #L163-L175`
* **What the User Actually Sees / Feels:**
  Stepping rapidly through Next/Previous in Metadata Center can leave the previous book's recommendations displayed under the current book; opening a direct `/book/:bookId` link waits for the entire library book list to load first; and one failed book fetch breaks Next/Previous navigation until reload.
* **Speed / Usability / Access Tradeoff:**
  Makes deep-linking directly to a book page **faster** (no waiting for full library state) and eliminates stale recommendations with zero UX or click cost.
* **Evidence & Failure Mechanism:**
  1. `this.book$` (`lines 103-118`) nests `bookState$` → `distinctUntilChanged()` → `switchMap(book => getBookByIdFromAPI(book.id, true))` with **no `catchError`**.
     * If `getBookByIdFromAPI` fails once (e.g. transient 500 or deleted book), the outer `book$` observable **terminates with error**, breaking subsequent Next/Previous navigation in the Metadata Center.
     * Because `book$` gates on `bookState$.books?.find(b => b.id === bookId)` before calling `getBookByIdFromAPI`, deep-linking to `/book/:bookId` blocks until the full library state loads—even though `getBookByIdFromAPI` only needs `bookId`.
     * Whenever a WebSocket update clones the book in `bookState$`, reference-based `distinctUntilChanged()` fires a fresh full `GET /api/v1/books/{id}?withDescription=true`.
  2. `fetchBookRecommendationsIfNeeded(bookId)` (`lines 121-127, 163-175`) starts a new standalone `.subscribe()` on every `currentBookId$` emission without cancelling previous in-flight requests (no `switchMap`) and without an `error` handler. Rapidly clicking Next/Previous allows a slower recommendation response for Book A to overwrite `this.recommendedBooks` while viewing Book B.
  3. Minor: `route.queryParamMap` (`lines 129-136`) pipes `map(params => ({ tab, returnTo }))` into `distinctUntilChanged()` without a comparator; new object literals always fail `===`, making `distinctUntilChanged()` a no-op.
* **User / Live-App Impact:**
  A single failed book load breaks book navigation in Metadata Center; rapid book stepping can display the wrong book's recommendations.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add inner `catchError` around `getBookByIdFromAPI` (showing an error state/toast without killing `book$`), convert `fetchBookRecommendationsIfNeeded` into a `currentBookId$.pipe(distinctUntilChanged(), switchMap(...))` pipeline with `catchError(() => of([]))`, and pass a field comparator to `distinctUntilChanged` on `queryParamMap`.
* **Regression & Side-Effect Check:**
  Verify live metadata updates (editing title/tags/cover in Metadata Editor or Picker) still propagate into `MetadataViewerComponent` when decoupling `book$` from full `bookState$` gating.
* **Suggested Verification:**
  Unit test simulating failed `getBookByIdFromAPI` for Book 1 followed by switching to Book 2, and delayed recommendations for Book 1 resolving after Book 2.

---

### `[C08-18]` Silent Error Swallowing Across Metadata Review, Cover Search, Book Card AI Marks, and Audit Logs
* **Severity:** `P2`
* **Quick Win:** `No` *(spread across 4 components; low risk individually)*
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/metadata/component/metadata-review-dialog/metadata-review-dialog-component.ts#L69-L118, #L157-L200, #L257-L272`
  * `fable-ui/src/app/features/metadata/component/cover-search/cover-search.component.ts#L91-L112`
  * `fable-ui/src/app/features/book/components/book-browser/book-card/book-card.component.ts#L1158-L1185`
  * `fable-ui/src/app/features/settings/audit-logs/audit-logs.component.ts#L154-L157`
* **What the User Actually Sees / Feels:**
  When a server error occurs, the Metadata Review dialog abruptly vanishes or Tag/Next clicks silently do nothing, Cover Search misleads you with "No covers found" (and double-clicking a cover can save twice), and failed AI-mark or Audit Log fetches fail with zero feedback.
* **Speed / Usability / Access Tradeoff:**
  Zero speed or happy-path visual cost—toasts only appear when an HTTP call actually fails, and the `isSaving` guard stops accidental duplicate cover saves.
* **Evidence & Failure Mechanism:**
  * **`MetadataReviewDialogComponent`:**
    * `ngOnInit()` (`line 115`): `getTaskWithProposals(taskId)` `error: () => this.dialogRef.close()` silently closes the dialog with zero toast explaining why it vanished (also lacks `takeUntilDestroyed`).
    * `onTagAndAdvance()` (`lines 177-199`) and `onNext()` (`lines 264-268`): neither `saveTag$` nor `completeReview()` has an `error` callback—on failure, the action silently aborts with no error toast.
  * **`CoverSearchComponent`:** `onSearch()` (`lines 105-110`) sets `coverImages = []`, `hasSearched = true` on HTTP error with only `console.error`, displaying "No covers found" instead of an error toast. `selectAndSave()` (`line 114`) also lacks an `isSaving` guard against double-clicking.
  * **`BookCardComponent`:** `unmarkForEmbedding` (`line 1162`) and `markForEmbedding` (`line 1178`) have only `next:` callbacks and silently drop errors.
  * **`AuditLogsComponent`:** `loadLogs()` (`line 154`) resets `this.loading = false` on error with no user error message.
* **User / Live-App Impact:**
  Failed actions appear as silent no-ops or misleading empty states, confusing users during metadata review and administration.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add `error` callbacks invoking `MessageService` / `FailureNotificationService` in all four components, and add an `isSaving` guard to `CoverSearchComponent.selectAndSave()`.
* **Regression & Side-Effect Check:**
  Pure error-path additions; zero impact on happy-path behavior or Phone Mode.
* **Suggested Verification:**
  Unit tests verifying error toasts fire when each respective service call returns `throwError`.

---

### `[C08-19]` Mobile & Tablet Popovers Missing Explicit Close/Dismiss Buttons (`.agent/AGENTS.md` Compliance)
* **Severity:** `P2`
* **Quick Win:** `No` *(UI additions across 4 popovers; must carefully respect Phone Mode lock)*
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.html#L163-L191` (`columnPopover`)
  * `fable-ui/src/app/features/book/components/book-browser/sorting/multi-sort-popover/multi-sort-popover.component.html#L1-L71` (`sortPopover`)
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.html#L410-L460` (`searchDropdown`)
  * `fable-ui/src/app/features/book/components/book-browser/book-filter/book-filter.component.html#L1-L46` (when hosted inside `mobileRightSidebarPop` at `book-browser.component.html#L505-L525`)
* **What the User Actually Sees / Feels:**
  On tablets and touchscreens, opening the Column picker, Multi-Sort menu, Search dropdown, or Filter popover shows no explicit `X` close button, forcing you to find empty backdrop space to tap outside (or use hardware back). On desktop with a mouse, clicking outside or pressing `Escape` already works effortlessly.
* **Speed / Usability / Access Tradeoff:**
  Adding an `X` close header unconditionally adds **extra visual chrome and slight vertical header height** to compact desktop popovers where mouse click-outside feels cleaner. **Recommended sweet spot:** Show explicit `X` close buttons on touch/tablet/popover-sheet modes (`showFilterAsPopover` / compact viewports, matching Display Settings' `seriesCollapseOverlay`) while keeping compact desktop mouse popovers lean—strictly honoring Phone Mode lock.
* **Evidence & Failure Mechanism:**
  `.agent/AGENTS.md` Rule #1 ("Overlay & Popover Usability") requires:
  > *Explicit Dismissal: Any mobile popover, menu, or sheet must include an explicit close/dismiss button (e.g., an 'X' button in a header). Do not rely solely on tapping outside the overlay to close it.*
  While `seriesCollapseOverlay` (Display Settings, `book-browser.component.html#L209-L220`) properly includes an explicit close button, `columnPopover`, `multi-sort-popover`, `searchDropdown` (whose clear button only appears when `bookTitle` is non-empty), and `book-filter` (when rendered inside `mobileRightSidebarPop` on tablets/mobile) have **no explicit close/dismiss button** in their header, relying solely on `[dismissable]="true"` backdrop taps or hardware back navigation.
* **User / Live-App Impact:**
  On touch/tablet screens where popovers span much of the viewport, users lack an obvious explicit dismiss control.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add an optional `@Input() showCloseButton` / `@Output() closeRequested` header close button (`pi pi-times` or `pi pi-arrow-left` matching Display Settings) to `MultiSortPopoverComponent`, `BookFilterComponent` (enabled when `showFilterAsPopover`), `columnPopover`, and `searchDropdown`.
* **Regression & Side-Effect Check:**
  **Phone Mode Lock:** Do NOT alter `layoutMode === 'phone'`, `body.layout-phone`, `@media (max-width: 768px)`, or `.staging-triage-tabs--phone-row` layout rules; keep close buttons cleanly scoped inside each popover's own header container and verify no ancestor `overflow: hidden` clips them.
* **Suggested Verification:**
  Manual tablet/desktop-touch verification opening each popover and dismissing via the explicit header button, ensuring `onHide` releases its `MobileBackHandle`.

---

### `[C08-20]` Double Computation of `filteredSeries$` and `filteredAuthors$` (Missing `shareReplay(1)`)
* **Severity:** `P3`
* **Quick Win:** `Yes (⚡ QUICK WIN — C08-QW15)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/series-browser/components/series-browser/series-browser.component.ts#L227-L255` + `series-browser.component.html#L78`
  * `fable-ui/src/app/features/author-browser/components/author-browser/author-browser.component.ts#L286-L330` + `author-browser.component.html#L279`
* **What the User Actually Sees / Feels:**
  Imperceptible on small libraries, but on large Series or Author collections every search keystroke, filter click, or sort change runs the full filter, natural sort, and `localStorage` write twice back-to-back, making interactions slightly heavier than necessary.
* **Speed / Usability / Access Tradeoff:**
  Purely **faster** (cuts CPU and `localStorage` writes in half) with zero visual, click, or UX cost.
* **Evidence & Failure Mechanism:**
  Both `SeriesBrowserComponent.filteredSeries$` and `AuthorBrowserComponent.filteredAuthors$` are cold `combineLatest(...).pipe(map(...))` pipelines without `shareReplay(1)`. Each is subscribed **twice**: once imperatively in `ngOnInit()` (to update virtual grid signals/letter index) and once via `| async` in the template. Every search keystroke, filter change, sort change, or book-state update runs full filtering, natural-string sorting, `localStorage.set(...)`, and `selectionService.setCurrentAuthors(...)` **twice**.
* **User / Live-App Impact:**
  2× unnecessary main-thread CPU work and duplicate `localStorage` serialization on every keystroke/filter interaction in Series and Author browsers.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Append `shareReplay({ bufferSize: 1, refCount: true })` to both `filteredSeries$` and `filteredAuthors$` (and move the `localStorage.set` side-effect out of `map` into a `tap` or the single imperative subscriber).
* **Regression & Side-Effect Check:**
  Verify `refCount: true` releases cleanly on destroy and still works across `CustomReuseStrategy` detach/reattach.
* **Suggested Verification:**
  Unit test spying on `applySort` / `localStorage.set` verifying only 1 invocation per filter/search change.

---

### `[C08-21]` Unconditional `getStagingTriage()` Fetches Outside Staging & Duplicate `showFilter$` Subscription
* **Severity:** `P3`
* **Quick Win:** `No`
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L1047-L1116`
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L1244-L1248, #L1397-L1403`
* **What the User Actually Sees / Feels:**
  Invisible in day-to-day single-admin LAN browsing, but fires unnecessary `/api/v1/metadata-tasks/staging-triage` background requests (including silent `403` responses for non-editor accounts) whenever opening All Books, Libraries, Shelves, or receiving metadata progress updates.
* **Speed / Usability / Access Tradeoff:**
  Zero speed, click, or UX cost—removes redundant network chatter and duplicate filter-toggle listeners while keeping `/staging` triage loading identical.
* **Evidence & Failure Mechanism:**
  1. `setupPendingReviewSubscription()` calls `this.refreshStagingTriage()` (`GET /api/v1/metadata-tasks/staging-triage`) unconditionally in `ngOnInit()` (`line 1048`) and on every `metadataProgressService.progressUpdates$` completion (`line 1103`)—even when the `BookBrowserComponent` is viewing All Books, Library, Shelf, or Magic Shelf, or when detached in `CustomReuseStrategy` (`isRouteAttached === false`). Similarly, `bookUpdates$` (`line 1054`) and `bookCatalogChanges$` (`line 1061, 1091`) do not check `this.isRouteAttached`.
  2. `this.sidebarFilterTogglePrefService.showFilter$` is subscribed **twice** in `ngOnInit()` (`line 1244` inside `setupQueryParamSubscription()` and `line 1398` inside `setupFilterToggleSubscription()`).
* **User / Live-App Impact:**
  Redundant `/api/v1/metadata-tasks/staging-triage` requests across non-Staging routes (including 403s for non-editor users, though 403 toasts are suppressed) and duplicate `showFilter$` callbacks.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Guard `refreshStagingTriage()` and WS triage handlers with `this.entityType === EntityType.STAGING && this.isRouteAttached`, and remove the duplicate `setupFilterToggleSubscription()` method.
* **Regression & Side-Effect Check:**
  Ensure navigating to `/staging` (or reattaching `/staging`) still triggers `refreshStagingTriage()` immediately.
* **Suggested Verification:**
  Network check confirming `/all-books` and `/library/:id/books` do not call `/api/v1/metadata-tasks/staging-triage`.

---

### `[C08-22]` Non-Memoized Option Getters Re-Allocating Arrays Every CD Cycle in `MagicShelfComponent`
* **Severity:** `P3`
* **Quick Win:** `No`
* **Tradeoff Verdict:** `Worthy Sacrifice / Optional`
* **Location:** `fable-ui/src/app/features/magic-shelf/component/magic-shelf-component.ts#L253-L425`
* **What the User Actually Sees / Feels:**
  Completely imperceptible when creating or editing typical 1–3 rule Magic Shelves; only becomes noticeable as minor dropdown/typing lag when building very large, deeply nested multi-rule Magic Shelves.
* **Speed / Usability / Access Tradeoff:**
  Memoizing has no user-facing downside (slightly faster on complex shelves), **but** because the dialog is opened infrequently and typical shelves feel instant today, leaving the concise getter code as-is is a reasonable optional deferral unless complex-shelf lag is encountered.
* **Evidence & Failure Mechanism:**
  `MagicShelfComponent` uses `Default` change detection and exposes 10+ template-bound option getters (`conditionOptions`, `fieldOptions`, `readStatusOptions`, `booleanOptions`, `contentRatingOptions`, `seriesStatusOptions`, `seriesGapsOptions`, `seriesPositionOptions`, `isLatestOptions`, `metadataPresenceOptions`, `dateUnitOptions`, `datePeriodOptions`) that allocate fresh nested arrays/objects and invoke `TranslocoService.translate()` dozens of times on every change detection cycle.
* **User / Live-App Impact:**
  Noticeable input lag when building complex multi-rule Magic Shelves as every `<p-select>` receives a brand-new `[options]` array reference on every keystroke/focus event.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Compute these option arrays once in `ngOnInit()` (and refresh on `translocoService.langChanges$` with `takeUntilDestroyed`), matching the pattern already used in `DashboardSettingsComponent.buildTranslatedOptions()`.
* **Regression & Side-Effect Check:**
  Verify dynamic language switching still refreshes option labels.
* **Suggested Verification:**
  Assert strict reference equality (`component.fieldOptions === component.fieldOptions`) across consecutive CD cycles.

---

### `[C08-23]` Leftover Production `console.log` Noise (Including Full Library Title Dump in Notebook)
* **Severity:** `P3`
* **Quick Win:** `No`
* **Tradeoff Verdict:** `Worthy Sacrifice / Optional`
* **Location:**
  * `fable-ui/src/app/features/notebook/components/notebook/notebook.component.ts#L151, #L539-L568`
  * `fable-ui/src/app/features/book/components/book-browser/book-card/book-card.component.ts#L1296-L1305`
  * `fable-ui/src/app/features/book/components/book-browser/book-table/book-table.component.ts#L555-L563`
* **What the User Actually Sees / Feels:**
  Completely invisible to users during normal use unless browser DevTools Console is open (with a tiny string allocation only when clicking an unmatched citation in Notebook).
* **Speed / Usability / Access Tradeoff:**
  Zero UX impact either way—removing these logs cleans up DevTools noise slightly, making it a purely optional low-priority cleanup to bundle when next editing these files.
* **Evidence & Failure Mechanism:**
  `NotebookComponent.onNotebookTextClick()` (`line 568`) joins and prints every book title in the user's entire library via `console.log('Available book titles in state: [...]')` whenever a citation title isn't matched, and `BookCardComponent`/`BookTableComponent` log 4 `console.log` lines on every drag start.
* **User / Live-App Impact:**
  Console clutter and unnecessary string allocation across large libraries in production.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Remove the debug `console.log` statements.
* **Regression & Side-Effect Check:**
  None.
* **Suggested Verification:**
  Code inspection / lint check.

---

## 4. Areas Verified Clean (No Issues Found)

* **PrimeNG v21 Component API Hygiene across Chunk 08:** Scanned all Chunk 08 templates/TS for legacy removed tags/bindings (`p-overlayPanel`, `p-dropdown`, `p-calendar`, `p-inputSwitch`, `p-sidebar`, `p-tabView`, `p-chips`, `[showArrow]`); zero legacy PrimeNG component tags or unverified bindings remain in Chunk 08 (confirmed against `primeng: ^21.1.9` in `fable-ui/package.json`).
* `fable-ui/src/app/features/book/components/duplicate-merger/duplicate-merger.component.ts` — checked RxJS lifecycle, error handling, and loading flag resets (`isScanning`); all subscriptions properly use `takeUntil(this.destroy$)` and error handlers reset `isScanning = false` with user-facing toasts.
* `fable-ui/src/app/features/settings/ai-settings/ai-settings.component.ts` — checked RxJS lifecycle and polling timers; all long-lived streams (`libraryState$`, `batchProgress$`, `isStopping$`, dialog live streams) use `takeUntil(this.destroy$)` or `take(1)`, and `ngOnDestroy` cleans up back handles and polling subscriptions.
* `fable-ui/src/app/features/settings/library-metadata-settings/library-metadata-settings.component.ts` — checked `appSettings$` subscriptions (`lines 50, 190, 201`); `ngOnInit` uses `takeUntilDestroyed(this.destroyRef)` and helper methods synchronously `.unsubscribe()` immediately; sidecar export/import spinners reset on both `next` and `error`.
* `fable-ui/src/app/features/settings/user-management/user-management.component.ts` — checked RxJS lifecycle, back-navigation cleanup, and HTTP error handling; all `ngOnInit` streams use `take(1), takeUntil(this.destroy$)` and CRUD calls show error toasts.
* `fable-ui/src/app/features/settings/task-management/task-management.component.ts` — checked `loading`, `executingTasks`, `cronUpdating`, and `loadingHistoryTypes` flags; all use `finalize(...)` to guarantee reset on error, and `taskProgress$` subscription is unsubscribed in `ngOnDestroy`.
* `fable-ui/src/app/features/settings/backups/backups.component.ts` — checked `isSidecarBackupRunning` (`finalize(...)`), `isSidecarHistoryLoading`, and `take(1)` on `userState$`/`libraryState$`; all loading flags reset reliably on error.
* `fable-ui/src/app/features/book/components/book-file-attacher/book-file-attacher.component.ts` — checked RxJS cleanup (`take(1), takeUntil(this.destroy$)`) and `isAttaching` reset on `error`; clean.
* `fable-ui/src/app/features/metadata/component/book-metadata-center/sidecar-viewer/sidecar-viewer.component.ts` — checked `WriteProgressService` calls (`exportToSidecar`, `importFromSidecar`) and `loading`/`exporting`/`importing` flags; all properly call `complete()`/`fail()` and guard post-destroy UI updates with `ifAlive()`.
* `fable-ui/src/app/features/metadata/component/metadata-manager/metadata-manager.component.ts` — checked `WriteProgressService` calls (`performRename`, `performMerge`, `performDelete`), dialog back handles, and `BookMetadataManageService` (`consolidateMetadata`/`deleteMetadata` use `refreshBooksSnapshotAfter(...)` before completing); clean (minor: `selectSimilar()` doesn't update `selectAll*` checkbox state).
* `fable-ui/src/app/features/book/components/book-browser/book-filter/book-filter.component.ts` — checked RxJS cleanup (`takeUntil(this.destroy$)`), panel persistence, and `OnPush` updates; clean.
* `fable-ui/src/app/features/book/components/book-browser/staging-triage.filter.ts` — checked exclusive triage bucket filtering and initial-load fallback; clean.
* `fable-ui/src/app/features/stats/component/user-stats/user-stats.component.ts` — checked subscriptions (`takeUntil(this.destroy$)`) and mobile back handle cleanup; clean.

---

## 5. Deferred / Out-of-Scope Observations

* **→ Hand off to Chunk 07 (Frontend Core / State Architecture):**
  * `fable-ui/src/app/core/custom-reuse-strategy.ts#L9-L20`: `storedRoutes` caches every unique visited `library/:libraryId/books`, `shelf/:shelfId/books`, `magic-shelf/:magicShelfId/books`, `all-books`, `not-shelfed`, `authors`, and `series` route handle **unboundedly** for the entire session (no LRU eviction or logout clear), amplifying any background subscriptions/pollers (like `C08-07` and `C08-08`) and retaining detached DOM/component trees in memory.
  * `fable-ui/src/app/features/dashboard/services/dashboard-config.service.ts#L32`: Root service subscribes to `magicShelfService.shelvesState$` in constructor (acceptable for root singleton, worth reviewing logout/re-login behavior in Chunk 07).
  * `fable-ui/src/app/features/book/service/paged-grid-pilot.service.ts#L504-L508`: `emitCachedState()` re-runs client-side `sortService.applyMultiSort(books, query.sortCriteria)` across all loaded pages every time another page appends; verify whether server sort order already guarantees consistency or if multi-page client re-sorting causes visual jumps while scrolling.
* **→ Hand off to Chunk 10 (Mobile / Responsive UX & i18n):**
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L780, L840`: Note hardcoded English strings in several places (e.g., `'Edit Media Type'`, `'Delete Media Type'`, `'AI-Search Selected'`, `'Embed Now'`, `'Mark for Embedding'`, `'Delete Embeddings'`, `"Here's a random cover to distract you..."`, `'Remove Until Next Scan'`) alongside Transloco keys—audit i18n completeness in Chunk 10.
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.html#L949-L997`: Verified Phone Mode staging triage row (`.staging-triage-tabs--phone-row`) remains intact and untouched per Phone Mode Lock.
