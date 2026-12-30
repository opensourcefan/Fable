# Quick Win + Pure Win Filter — Chunk 08: Browsers, Staging UI, Metadata Center & Bulk Workflows

* **Cycle ID:** `2026-12-26-v4.17.4` (`v4.17.4 / 61408234c`)
* **Source Report:** [chunk-08-browsers-staging-metadata-ui.md](../chunk-08-browsers-staging-metadata-ui.md)
* **Included:** `14` findings (`P0: 0 | P1: 5 | P2: 8 | P3: 1`)
* **Filter Criteria:** `Quick Win = Yes (Effort S, Risk Low, Payoff High)` **AND** `Tradeoff Verdict = Pure Win` (zero speed, access, or UX sacrifice; deduplicated).

## Quick Index

| ID | Severity | Title |
| :--- | :---: | :--- |
| `C08-01` | `P1` | Stuck `WriteProgressService` Loading Banner on Book Deletion / Removal HTTP Failure |
| `C08-03` | `P1` | Notebook Stuck Infinite Loading/Export Spinners & Permanently Dead Streams on HTTP Error |
| `C08-05` | `P1` | `MetadataSearcherComponent` Reads Wrong Route Param `'id'` Instead of `'bookId'`, Plus Uncaught `buildProviderLink()` Throw & Silent Errors |
| `C08-06` | `P1` | Permanent RxJS Subscription Leaks & Mid-Edit Form Clobbering in `MagicShelfComponent` and `DashboardSettingsComponent` |
| `C08-07` | `P1` | `AuthorBrowserComponent` Infinite Loading Spinner on HTTP Failure & Detached Route DOM Corruption |
| `C08-08` | `P2` | Unbounded Multiplied 5-Second `/api/v1/ai-search/status` Polling Across `BookSearcher` and Detached `BookBrowser` Instances |
| `C08-09` | `P2` | 11+ Redundant Duplicate HTTP Requests Across Stats, Bookdrop, Audit Logs, and Story Arcs |
| `C08-10` | `P2` | `JSON.parse(magicShelf.filterJson)` Invoked Once Per Book Inside `.filter()` Loop |
| `C08-11` | `P2` | Unsubscribed Cold `bookService.refreshBooks()` Calls & Uncaught `TypeError` on Dialog Dismiss |
| `C08-13` | `P2` | Collapsed Series Selection & `selectAllBooks()` / `hiddenSelectedCount` Mismatch |
| `C08-14` | `P2` | Legacy Table View Force-Scrolls to Row 0 on Every WebSocket Update & Empty-Lock-Key Inversion in `BookTableComponent` |
| `C08-15` | `P2` | Silent Save Failures & Unexpected `window.history.back()` on Route Leave in `StoryArcPageComponent` |
| `C08-16` | `P2` | Dead Format-Removal Warning in Library Settings, UTC Date Shift & Null-Crash Hazards in Bulk Metadata Dialogs |
| `C08-20` | `P3` | Double Computation of `filteredSeries$` and `filteredAuthors$` (Missing `shareReplay(1)`) |

---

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

## Excluded From This Chunk (Quick Wins With Tradeoffs / Optional)

* `C08-02` (`P1`, `Tradeoff — Worth Weighing`) — Unconfirmed Bulk Author Deletion Combined With Stale Hidden Selections Across Filters *(see [chunk-08-browsers-staging-metadata-ui.md](../chunk-08-browsers-staging-metadata-ui.md))*
