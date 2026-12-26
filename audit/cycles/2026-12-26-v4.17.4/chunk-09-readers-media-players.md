# Audit Report — Chunk 09: Readers & Media Players (CBX, EPUB, PDF, Audiobook)

* **Cycle ID:** `2026-12-26-v4.17.4`
* **Date:** `2026-12-26`
* **App Version / Commit:** `v4.17.4 / 61408234c`
* **Auditor Model:** Antigravity Research Subagent (Chunk 09)
* **Scope Inspected:**
  * `fable-ui/src/app/features/readers/cbx-reader/` (`cbx-reader.component.{ts,html,scss}`, `layout/header/*`, `layout/footer/*`, `layout/sidebar/*`, `layout/quick-settings/*`, `dialogs/*`)
  * `fable-ui/src/app/features/readers/ebook-reader/` (`ebook-reader.component.{ts,html}`, `core/{epub-streaming,event,loader,style,view-manager}.service.ts`, `state/{progress,reader-state}.service.ts`, `features/{annotations,bookmarks,fonts,notes,selection}/*`, `layout/{header,footer,sidebar,panel}/*`, `dialogs/*`, `shared/{visibility,header-footer}.util.ts`, `shared/selection-popup.component.ts`)
  * `fable-ui/src/app/features/readers/pdf-reader/` (`pdf-reader.component.{ts,html}`, `pdf-touch-navigation.handler.ts`, `pdf-mode-transition.util.ts`, `layout/pdf-sidebar.component.{ts,html}`)
  * `fable-ui/src/app/features/readers/audiobook-player/` (`audiobook-player.component.{ts,html}`, `audiobook.service.ts`, `audiobook.model.ts`)
  * Direct dependencies verified for traces: `fable-ui/src/app/features/book/service/book-patch.service.ts`, `fable-ui/src/app/shared/util/fullscreen.util.ts`, `fable-ui/src/app/app.component.html`

---

## 1. Executive Summary

* **Overall Health Rating:** `Needs Attention`
* **Findings Breakdown:** `P0: 2 | P1: 9 | P2: 8 | P3: 1` *(Total: 20 findings)*
* **High-Leverage Quick Wins (`⚡ QUICK WIN`):** `18`
* **Top 3 Takeaways:**
  1. **Silent Progress Data Loss Across All Four Readers:** A single transient HTTP error permanently kills the singleton EPUB progress pipeline (`BookPatchService.epubProgress$` has no `catchError` and uses `exhaustMap`), PDF/Audiobook `ngOnDestroy()` unconditionally overwrites saved progress with `0%`/`0:00` if closed before initial load completes, PDF touch/sidebar jumps bypass `onPageChange()`, and CBX Infinite/Long Strip scrolling never sets `hasPendingProgressSave`.
  2. **Severe Lifecycle & Event-Listener Leaks in EPUB & Audiobook Players:** `ReaderEventService` leaks a global `window.message` listener on every EPUB open (breaking single-click/tap navigation on the 2nd EPUB in a session), `EbookReaderComponent.updateBookmarkIndicator()` leaks a permanent RxJS subscription on every page turn, `EbookReaderComponent` shadows root `MessageService` (making all EPUB toasts invisible), and `AudiobookPlayerComponent` never clears `navigator.mediaSession` handlers on destroy (allowing hardware media keys to start ghost background playback).
  3. **High-Impact UX & Mode-Interaction Quick Wins:** Focused footer `<input type="range">` sliders hijack keyboard shortcuts and permanently trap `ArrowRight` in CBX Two-Page mode; CBX Magnifier compounds Panel Mode zoom and freezes stale crops on keyboard page turns; RTL + Two-Page + Fit-Width renders LTR due to CSS Grid ignoring `flex-direction: row-reverse`; and PDF cannot persist deletion of the last annotation.

---

## 2. Top "Little Changes → Huge Wins" (`⚡ QUICK WIN`)

| ID | Title | Location (`file:line`) | Effort | Risk | Tradeoff | Expected Payoff |
| :--- | :--- | :--- | :---: | :---: | :---: | :--- |
| `C09-QW1` | Add `catchError` + switch `exhaustMap` → `debounceTime + switchMap` in EPUB progress pipeline (`C09-01`) | `fable-ui/src/app/features/book/service/book-patch.service.ts:28` | S | Low | Tradeoff | Eliminates permanent session-wide EPUB progress loss after any network blip and stops dropping final page turns. |
| `C09-QW2` | Guard PDF & Audiobook `ngOnDestroy()` progress saves behind `hasLoaded` / `hasUserNavigated` flags (`C09-02`) | `pdf-reader.component.ts:376`, `audiobook-player.component.ts:172` | S | Low | Pure Win | Prevents accidental `0%` / `0:00` overwrites of hours of reading/listening progress on fast back-navigation or API hiccup. |
| `C09-QW3` | Store & remove `window.message` listener in `ReaderEventService.destroy()` (`C09-03`) | `ebook-reader/core/event.service.ts:64,171` | S | Low | Pure Win | Fixes broken click/tap page turns on the 2nd+ EPUB opened in a session and eliminates unbounded global listener leak. |
| `C09-QW4` | Replace per-page `bookmarks$.subscribe()` with single subscription + clear `relocateTimeout` on destroy (`C09-04`) | `ebook-reader/ebook-reader.component.ts:245,521` | S | Low | Pure Win | Stops leaking 1 RxJS subscription per page turn and prevents ghost reading sessions after closing EPUB reader. |
| `C09-QW5` | Remove `MessageService` from `EbookReaderComponent` `providers` (`C09-05`) | `ebook-reader/ebook-reader.component.ts:82` | S | Low | Pure Win | 1-line fix that immediately restores all bookmark, highlight, and note toasts in the EPUB reader. |
| `C09-QW6` | Pause/unload `<audio>` & clear `navigator.mediaSession` handlers/metadata in `AudiobookPlayerComponent.ngOnDestroy()` (`C09-06`) | `audiobook-player/audiobook-player.component.ts:151,417` | S | Low | Pure Win | Eliminates ghost background audio triggered by headphone/media keys and frees retained player components. |
| `C09-QW7` | Call `updateProgress()` + `readingSessionService.updateProgress()` on PDF touch/sidebar navigation (`C09-07`) | `pdf-reader/pdf-reader.component.ts:494,700` | S | Low | Pure Win | Fixes complete loss of incremental progress saving during tablet/phone swipe/tap reading and sidebar jumps. |
| `C09-QW8` | Persist empty `[]` in `PdfReaderComponent.persistAnnotations()` and wrap `JSON.parse` in `try/catch` (`C09-08`) | `pdf-reader/pdf-reader.component.ts:581,598` | S | Low | Pure Win | Fixes resurrecting deleted PDF annotations and prevents corrupt JSON from permanently disabling saves. |
| `C09-QW9` | Check `sleepTimerEndOfChapter` in `AudiobookPlayerComponent.onAudioEnded()` for folder-based audiobooks (`C09-09`) | `audiobook-player/audiobook-player.component.ts:392,1034` | S | Low | Pure Win | Makes "End of Chapter" sleep timer actually stop playback at track end for multi-track MP3 audiobooks. |
| `C09-QW10` | Blur range `<input>` on pointerup/change in CBX & EPUB footers (`C09-10`) | `cbx-footer.component.html:41`, `ebook-reader/layout/footer/footer.component.html:12` | S | Low | Tradeoff | Eliminates dead keyboard shortcuts and breaks the permanent Two-Page `ArrowRight` focus trap after scrubbing. |
| `C09-QW11` | Call `this.scheduleProgressSave()` in CBX `updateCurrentPageFromScroll()` (`C09-11`) | `cbx-reader/cbx-reader.component.ts:1168` | S | Low | Pure Win | 1-line fix ensuring Infinite Scroll & Long Strip progress is flushed on reader exit or series navigation. |
| `C09-QW12` | Refresh CBX Magnifier on page/panel turns & divide out CSS transform scale (`C09-12`) | `cbx-reader/cbx-reader.component.ts:3055` | S | Low | Tradeoff | Eliminates stale frozen magnifier lens after keyboard flips and stops 12x–40x compounded blur in Panel Mode. |
| `C09-QW13` | Fix CBX RTL + Two-Page + Fit-Width grid ordering, guard double-click zoom in Panel Mode, add `applyPanelPanBounds()` to zoom-out (`C09-13`) | `cbx-reader.component.scss:23,497`, `cbx-reader.component.ts:2265,3021` | S | Low | Tradeoff | Fixes inverted RTL manga pages in Fit-Width Two-Page mode and stops Panel Mode framing corruption on double-click. |
| `C09-QW14` | Move EPUB `mousemove` & CBX joystick `rAF` outside `NgZone` and dedupe `ReaderHeaderFooterVisibilityManager` emissions (`C09-15`) | `ebook-reader.component.ts:567`, `visibility.util.ts:107`, `cbx-reader.component.ts:2398` | S | Low | Pure Win | Cuts 60–120Hz full-tree Angular change detection during mouse movement in EPUB and joystick panning in CBX. |
| `C09-QW15` | Remove unused `getMetadata()` cover blob leak & deduplicate/clean custom-font `<style>` tag (`C09-16`) | `ebook-reader.component.ts:395`, `custom-font.service.ts:116` | S | Low | Pure Win | Stops leaking cover `blob:` URLs on every EPUB load and dead `<style>` nodes in `document.head`. |
| `C09-QW16` | Fix `/audiobook/` → `/audiobooks/` typo in `onCoverError()` & guard pre-play `seekRelative`/`seek` (`C09-17`) | `audiobook-player.component.ts:564,862` | S | Low | Pure Win | Restores broken audiobook cover fallback chain and prevents +30s/-30s before Play from resetting position to `0:30`. |
| `C09-QW17` | Debounce PDF `onPageChange` saves & clear `touchStartPointerId` on 2nd pointer down (`C09-18`) | `pdf-reader.component.ts:270`, `pdf-touch-navigation.handler.ts:73` | S | Low | Tradeoff | Cuts hundreds of redundant scroll POSTs and stops 2-finger pinch-zoom from triggering accidental page flips. |
| `C09-QW18` | Fix EPUB quick-settings `fontSize` `%` → `px` unit, remove/wire dead `jumpTo` button, add explicit `'X'` close buttons to overlays (`C09-20`) | `ebook-reader/layout/header/quick-settings.component.html:24`, `footer.component.html:84` | S | Low | Tradeoff | Fixes misleading font-size unit, dead UI button, and `.agent/AGENTS.md` explicit-dismissal compliance across reader overlays. |

### 2b. Speed, Usability & Access Tradeoff Callouts

| Finding ID | Tradeoff Verdict | What Fixing Might Cost (Speed / Clicks / Clutter / Access) | Recommended Sweet Spot / Worthy Sacrifice? |
| :--- | :---: | :--- | :--- |
| `C09-01` | `Tradeoff — Worth Weighing` | Adding `debounceTime(800)` delays EPUB progress persistence by ~0.8s compared to an instant POST on every page turn; if a tab is hard-killed mid-debounce (before `C09-19` `pagehide` flush lands), the very last flip could be missed. | **Worth fixing with flush:** `catchError` + `switchMap` is a pure reliability win. Keep the debounce short (`500–800ms`) and call `flushEpubProgress()` on `ngOnDestroy()` (and `pagehide` in `C09-19`) so rapid flips coalesce cleanly without losing exit progress. |
| `C09-10` | `Tradeoff — Worth Weighing` | Unconditionally blurring the footer `<input type="range">` on `(input)` or `(change)` would eject keyboard-only users who intentionally `Tab` to the scrubber and press `ArrowLeft`/`ArrowRight` to seek. | **Blur on pointer commit only:** Blur the range input on `(pointerup)` / `(mouseup)` (after pointer drag/click), on explicit Go-To-Page submit, and whenever the footer auto-hides—fixing the mouse focus trap and Two-Page `ArrowRight` lockup while preserving full keyboard `Tab` scrubbing. |
| `C09-12` | `Tradeoff — Worth Weighing` | Dividing out Panel Mode's CSS scale inside the CBX Magnifier caps extreme compounded magnification (`12x–40x`), which a few readers might occasionally want for microscopic speech bubbles or tiny margin notes inside a zoomed panel. | **Normalize with a readable ceiling:** Refreshing the frozen lens on page/panel turns is a pure win; for zoom, compute magnifier scale against the base unscaled page (or apply a mild extra multiplier capped at ~`8x–10x` / native image resolution) so Panel Mode stays crisp while still magnifying small lettering cleanly. |
| `C09-13` | `Tradeoff — Worth Weighing` | Blocking `onImageDoubleClick()` from entering `ACTUAL_SIZE` in Panel Mode removes a quick 1:1 native-pixel double-click shortcut if a user expected double-click to zoom further on a panel. | **Safe Panel Mode double-click:** RTL grid ordering, wide-spread single-page rendering, and `applyPanelPanBounds()` are pure wins. In Panel Mode, stop double-click from mutating persisted `fitMode` to `ACTUAL_SIZE` and instead map it to a non-destructive panel zoom toggle or pan/zoom reset. |
| `C09-18` | `Tradeoff — Worth Weighing` | Debouncing PDF `onPageChange()` (`1500ms`) replaces immediate per-page server writes with a short save lag during continuous vertical scrolling (up to 1.5s if the tab crashes before `C09-19` `pagehide` flush). | **Worth fixing with exit flush:** Unsubscribing `route.paramMap` and cancelling pinch-zoom swipes are pure wins. Use `debounceTime(1000–1500)` + guarded flush in `ngOnDestroy()` (and `pagehide` in `C09-19`) to eliminate 100-request scroll storms and out-of-order writes while keeping exits safe. |
| `C09-20` | `Tradeoff — Worth Weighing` | Adding explicit `'X'` close buttons across 9 reader sidebars/popovers/dropdowns adds minor header chrome (~28–36px) to otherwise minimalist reader overlays where desktop users already dismiss by clicking outside. | **Scoped chrome + pure-win fixes:** Fixing `16%` → `16px` and removing/wiring the dead `jumpTo` button are pure wins. Add compact `'X'` close buttons to full-height sidebars and multi-control popovers (Quick Settings, Joystick Settings, Location Popover) for `.agent/AGENTS.md` compliance; keeping single-select auto-closing desktop dropdowns minimal is an acceptable tradeoff if they close reliably on selection/backdrop tap. |

---

## 3. Detailed Findings

### `[C09-01]` EPUB Progress Pipeline Dies Permanently on Any Single HTTP Error and Drops Final Page Turns (`exhaustMap` + No `catchError`)
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW1`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:** `fable-ui/src/app/features/readers/ebook-reader/state/progress.service.ts#L82-L83` → `fable-ui/src/app/features/book/service/book-patch.service.ts#L28-L67`
* **What the User Actually Sees / Feels:**
  You read an EPUB normally, suffer one brief Wi-Fi hiccup or server restart without even noticing, read 40 more pages (or open a different EPUB later in the same browser tab), and when you come back later your bookmark/place has reverted to hours earlier. Even without a network glitch, flipping several pages quickly or jumping chapters and immediately closing the book often loses your final spot.
* **Speed / Usability / Access Tradeoff:**
  Adding `catchError` and switching `exhaustMap` to `switchMap` is a pure reliability win with zero UX cost. Adding `debounceTime(500–800)` makes rapid page-flipping lighter on the server and browser, **trading away instant per-page writes** (~0.5–0.8s delay before the POST fires, which could drop the last flip if the tab is hard-killed before `C09-19`'s `pagehide` flush). Sweet spot: keep the debounce tight (`500–800ms`) and immediately flush on `ngOnDestroy()` (and `pagehide` via `C09-19`).
* **Evidence & Failure Mechanism:**
  1. `ReaderProgressService.handleRelocateEvent()` calls `this.bookPatchService.saveEpubProgress(this.bookId, cfi, href ?? '', percentage, this.bookFileId)` (`progress.service.ts:82`).
  2. `BookPatchService` (`providedIn: 'root'`) wires `epubProgress$` once in its constructor (`book-patch.service.ts:61-67`) with `this.epubProgress$.subscribe()` and **no error handler**:
     ```ts
     private epubProgress$ = this.epubProgressSubject.pipe(
       distinctUntilChanged(...),
       exhaustMap(payload => {
         ...
         return this.http.post<void>(`${this.url}/progress`, body);
       }),
       share()
     );
     ```
  3. **Failure Mode A (Permanent pipeline death):** There is no `catchError` inside `exhaustMap`. If any single `POST /api/v1/books/progress` fails (transient Wi-Fi drop, container restart, 502/503, token refresh hiccup), the observable errors out and unsubscribes from `epubProgressSubject`. Every future `saveEpubProgress()` call emits into a dead subject for the remainder of the SPA session.
  4. **Failure Mode B (Lost final position on rapid flipping):** `exhaustMap` ignores all incoming emissions while an HTTP request is in flight. If the user flips pages rapidly or jumps to a chapter while the prior `POST` is still pending, the final CFI emitted after `relocateTimeout` (100ms) is silently dropped by `exhaustMap` and never saved.
* **User / Live-App Impact:**
  Complete, silent loss of EPUB reading progress across all books after a single network glitch, plus lost last-read position when flipping quickly or jumping chapters and closing the reader.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Replace `exhaustMap` with `debounceTime(800)` (or `auditTime(800)`) + `switchMap` (or `concatMap` on latest debounced value), wrap the inner `this.http.post(...)` in `catchError(() => EMPTY)` (or log + notify without terminating the stream), and expose a `flushEpubProgress()` method invoked from `EbookReaderComponent.ngOnDestroy()`.
* **Regression & Side-Effect Check:**
  Verify `BookPatchService` unit tests (if any) and ensure `distinctUntilChanged` does not suppress retries after a failed save (only deduplicate against last *successfully* persisted payload or skip `distinctUntilChanged` on error). No Phone Mode or DB migration impact.
* **Suggested Verification:**
  Vitest unit test on `BookPatchService`: (1) return HTTP 500 on first `saveEpubProgress`, then verify a second `saveEpubProgress` still issues an HTTP POST; (2) emit A then B while A's HTTP call is pending, verify B is persisted.

---

### `[C09-02]` PDF & Audiobook `ngOnDestroy()` Unconditionally Overwrite Saved Reading Progress with `0%` / `0:00` Before Initial Load Completes
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW2`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/readers/pdf-reader/pdf-reader.component.ts#L304-L307,L338-L377`
  * `fable-ui/src/app/features/readers/audiobook-player/audiobook-player.component.ts#L151-L176,L209-L296,L796-L817,L912-L919`
* **What the User Actually Sees / Feels:**
  You accidentally tap a PDF or a 15-hour audiobook you were halfway through and immediately hit Back before it finishes loading (or while the server hiccups). Next time you open it, your progress has been wiped back to `0%` / `0:00`.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — zero UX, speed, or access cost.** Guarding exit saves until initial progress/page metadata actually loads also eliminates a redundant duplicate POST when clicking Back in the audiobook player, making navigation slightly cleaner while still saving legitimate seeks back to page 1 or `0:00` once loaded.
* **Evidence & Failure Mechanism:**
  1. **PDF Reader:** `ngOnDestroy()` unconditionally calls `this.updateProgress()` (`pdf-reader.component.ts:376`), which runs:
     ```ts
     const percentage = this.totalPages > 0 ? Math.round((this.page / this.totalPages) * 1000) / 10 : 0;
     this.bookService.savePdfProgress(this.bookId, this.page, percentage, this.bookFileId).subscribe();
     ```
     If the user navigates back before `onPdfPagesLoaded` sets `this.totalPages` (e.g., large PDF loading over LAN, or load error where `isLoading` finishes with `totalPages === 0`), `updateProgress()` posts `percentage: 0` (and `page: undefined` if `getBookByIdFromAPI` hasn't resolved yet), overwriting the user's saved PDF progress in the database.
  2. **Audiobook Player:** `loadAudiobook()` (`audiobook-player.component.ts:209-245`) sets `this.audiobookInfo = info` and `this.isLoading = false` as soon as `getAudiobookInfo()` resolves (with `currentTime = 0`, `currentTrackIndex = 0`), then fetches `book.audiobookProgress` asynchronously in `loadBookDetails()` (`248-296`, which also silently swallows errors at line 286). If the user clicks Back or navigates away before `loadBookDetails()` returns — or if `getBookByIdFromAPI` fails — `closeReader()` (`913`) and `ngOnDestroy()` (`172`) both unconditionally call `this.saveProgress()`, posting `positionMs: 0, trackIndex: 0, percentage: 0` and wiping out hours of saved audiobook progress. (Additionally, clicking Back calls `saveProgress()` twice: once in `closeReader()` and again in `ngOnDestroy()`.)
* **User / Live-App Impact:**
  Opening a PDF or audiobook and backing out quickly (or hitting a transient API error) permanently resets the user's saved progress to `0%` / `0:00`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  * PDF: Guard `updateProgress()` with `if (!this.bookId || this.totalPages <= 0 || !Number.isFinite(this.page) || this.page < 1) return;`, and track `hasDirtyProgress` so `ngOnDestroy()` only saves if the user actually loaded/navigated pages.
  * Audiobook: Track `private progressLoaded = false` (set `true` only after `loadBookDetails()` applies saved progress or once the user explicitly initiates playback/seeks) and `private progressDirty = false`; guard `saveProgress()` so it never posts `0:00` before `progressLoaded` is true, and avoid double-posting between `closeReader()` and `ngOnDestroy()`.
* **Regression & Side-Effect Check:**
  Ensure legitimate seeks back to `0:00` / page `1` still save once the book/audiobook has finished loading (`progressLoaded = true` and `progressDirty = true`). No Phone Mode or DB impact.
* **Suggested Verification:**
  Vitest unit tests: destroy `PdfReaderComponent` before `onPdfPagesLoaded` and destroy `AudiobookPlayerComponent` before `getBookByIdFromAPI` resolves; assert `savePdfProgress` / `AudiobookService.saveProgress` are NOT called.

---

### `[C09-03]` `ReaderEventService` Permanently Leaks `window.message` Listener on Every EPUB Open, Breaking Click/Tap Navigation on Subsequent EPUBs
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW3`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-ui/src/app/features/readers/ebook-reader/core/event.service.ts#L56-L72,L171-L177,L185-L189,L418-L461`
* **What the User Actually Sees / Feels:**
  The first EPUB you open turns pages cleanly on click or tap. After you close it and open a second EPUB in the same browser tab, tapping the left/right edges or center of the page becomes erratic or stops responding altogether (and normal slightly-slow clicks >200ms are silently ignored).
* **Speed / Usability / Access Tradeoff:**
  **Pure win — faster and zero UX cost.** Cleaning up the global `window.message` listener and timers on destroy removes duplicate event handling, stops memory/listener accumulation across books, and restores responsive tap/click page turning.
* **Evidence & Failure Mechanism:**
  1. `ReaderEventService` is a root singleton (`@Injectable({ providedIn: 'root' })`, lines 26–28).
  2. Every time an EPUB opens, `ReaderViewManagerService.createView()` calls `eventService.initialize()`, which invokes `attachWindowMessageHandler()` (`event.service.ts:171-177`):
     ```ts
     window.addEventListener('message', (event) => {
       if (event.data?.type === 'iframe-click') {
         this.handleIframeClickMessage(event.data);
       }
     });
     ```
     The anonymous listener is **never stored and never removed in `destroy()`** (`event.service.ts:64-72`).
  3. On the 2nd EPUB opened in the same tab, two `window.message` listeners are registered. A single click/tap inside the EPUB iframe posts one `iframe-click` message, invoking `handleIframeClickMessage()` **twice back-to-back (~0ms apart)**:
     * Call #1 sets `this.lastClickTime = now`, `this.lastClickZone = currentZone`, and schedules `setTimeout(..., 300)`.
     * Call #2 (~0ms later) hits `if (timeSinceLastClick < 300 && this.lastClickZone === currentZone)` (`443-448`), treats the single click as a **double-click**, updates `this.lastClickTime = now2`, and returns early. If `now2 > now` (even 1ms), Call #1's timer check `Date.now() - this.lastClickTime >= 300` can also fail or behave erratically; with 3+ EPUBs opened, listeners stack further and permanently leak for the tab lifetime.
  4. **Secondary bugs in the same service:** `destroy()` does not clear `longHoldTimeout` or `selectionChangeTimeout`, and in `processIframeClick()` (`458`), `if (!this.longHoldTimeout) return;` checks a 500ms timer started at `mousedown` (`186`) after waiting 300ms in `handleIframeClickMessage()` (`450`) — meaning any normal click held >200ms before release has `longHoldTimeout === null` by the time the 300ms timer fires and is silently dropped.
* **User / Live-App Impact:**
  Opening a 2nd EPUB in the same browser session degrades or breaks single-click/tap page turning and middle-tap header toggling, while leaking global `window` listeners on every book open.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Store a bound `windowMessageHandler` reference, remove any existing listener before re-attaching and inside `destroy()`, clear `longHoldTimeout`/`selectionChangeTimeout` in `destroy()`, and track `wasLongHold` as a boolean cleared on `mousedown` rather than relying on `longHoldTimeout` staying non-null across the 300ms click-debounce delay.
* **Regression & Side-Effect Check:**
  Check that opening EPUB A → closing → opening EPUB B preserves single-click left/right page turns, middle-tap chrome toggle, and text selection without double-firing.
* **Suggested Verification:**
  Vitest test calling `eventService.initialize()` → `destroy()` → `initialize()` and dispatching a single `iframe-click` `MessageEvent`; verify `handleIframeClickMessage` / `prev()` / `next()` fires exactly once.

---

### `[C09-04]` `EbookReaderComponent.updateBookmarkIndicator()` Leaks an RxJS Subscription on Every Page Turn & Leaves `relocateTimeout` Uncleaned on Destroy
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW4`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-ui/src/app/features/readers/ebook-reader/ebook-reader.component.ts#L129-L130,L245-L270,L455-L466,L521-L530`
* **What the User Actually Sees / Feels:**
  During a long EPUB reading session, toggling a bookmark grows progressively heavier in the background as hundreds of stacked subscriptions fire at once; closing the reader immediately after flipping a page can also record a stray ghost reading session.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — faster and zero UX cost.** Maintaining one `bookmarks$` subscription and cancelling pending timeouts on destroy reduces CPU/memory usage linearly with session length while keeping bookmark ribbon updates instantaneous.
* **Evidence & Failure Mechanism:**
  1. Every `relocate` event (every page turn) runs `this.updateBookmarkIndicator()` (`459`), which executes (`521-530`):
     ```ts
     private updateBookmarkIndicator(): void {
       const currentCfi = this.progressService.currentCfi;
       this.sidebarService.bookmarks$
         .pipe(takeUntil(this.destroy$))
         .subscribe(bookmarks => {
           this.isCurrentCfiBookmarked = currentCfi
             ? bookmarks.some(b => b.cfi === currentCfi)
             : false;
           this.headerService.setCurrentCfiBookmarked(this.isCurrentCfiBookmarked);
         });
     }
     ```
     Each call adds a **new long-lived subscription** to `bookmarks$` that only tears down when the entire reader closes, capturing the stale `currentCfi` from that page. After 150 page turns, toggling a bookmark synchronously triggers 150 stacked callbacks calling `setCurrentCfiBookmarked()` 150 times.
  2. In `ngOnDestroy()` (`245-270`), `this.relocateTimeout` and `this.sectionFractionsTimeout` are never cleared via `clearTimeout()`. If the user closes the reader within 100ms of a page turn, `relocateTimeout` fires *after* `progressService.endSession()` and `progressService.reset()`, calling `progressService.handleRelocateEvent()` which starts a new unended reading session and fires an unexpected progress save.
* **User / Live-App Impact:**
  Linear memory/CPU leak during long EPUB reading sessions and ghost reading sessions when closing immediately after a page turn.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Subscribe to `this.sidebarService.bookmarks$` **once** in `ngOnInit()` (storing `private latestBookmarks: BookMark[]` and calling a synchronous `recomputeBookmarkIndicator()` that reads `this.progressService.currentCfi`), and clear both `relocateTimeout` and `sectionFractionsTimeout` in `ngOnDestroy()`.
* **Regression & Side-Effect Check:**
  Verify bookmark ribbon (`isCurrentCfiBookmarked`) and header icon still update immediately both on page turn and on bookmark add/delete.
* **Suggested Verification:**
  Unit test emitting 50 `relocate` events followed by 1 `bookmarks$` emission; assert `headerService.setCurrentCfiBookmarked` is called once (not 50 times), and assert destroying within 50ms of `relocate` does not invoke `handleRelocateEvent`.

---

### `[C09-05]` `EbookReaderComponent` Shadows Root `MessageService` Without `<p-toast>`, Blackholing All EPUB Reader Toasts
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW5`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-ui/src/app/features/readers/ebook-reader/ebook-reader.component.ts#L81-L83`, `ebook-reader.component.html#L1-L98` (cf. `fable-ui/src/app/app.component.html#L34`)
* **What the User Actually Sees / Feels:**
  When you add a bookmark, highlight a passage, save a note, or hit a save error inside the EPUB reader, nothing pops up to confirm whether it succeeded or failed — leaving you guessing if the action actually saved.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — zero speed or access cost.** Removing one redundant provider line restores the intended PrimeNG feedback toasts (matching CBX, PDF, and Audiobook readers) without adding any extra clicks, layout clutter, or runtime overhead.
* **Evidence & Failure Mechanism:**
  `AppComponent` renders the global `<p-toast></p-toast>` (`app.component.html:34`) bound to the root `MessageService`. However, `EbookReaderComponent` declares `MessageService` in its own component `providers` array (`ebook-reader.component.ts:82`) while `ebook-reader.component.html` contains **no `<p-toast>`**. Consequently, `ReaderBookmarkService`, `ReaderAnnotationHttpService`, and `ReaderNoteService` (all provided on `EbookReaderComponent`) inject the shadowed local `MessageService`. Every `messageService.add(...)` call (bookmark added/duplicate/failed, highlight added/duplicate/removed/failed, note saved/updated/failed) emits into an unsubscribed instance and is never displayed.
* **User / Live-App Impact:**
  Users receive zero visual toast feedback in the EPUB reader when creating/deleting bookmarks, highlights, or notes — including zero error feedback when a save fails or a duplicate (409) is rejected.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Remove `MessageService` from `EbookReaderComponent`'s `providers` array (line 82) so child services inherit the root `MessageService` connected to `<p-toast>` in `AppComponent` (matching CBX, PDF, and Audiobook players).
* **Regression & Side-Effect Check:**
  Verify `<p-toast>` z-index appears above `#foliate-container` and reader overlays (including in fullscreen mode if `document.documentElement` is fullscreened — `<p-toast>` is inside `app-root`, so it renders inside `document.documentElement` fullscreen!).
* **Suggested Verification:**
  Open an EPUB, add a bookmark, highlight text, and save a note; confirm PrimeNG toast notifications appear for each action.

---

### `[C09-06]` `AudiobookPlayerComponent` Never Clears `navigator.mediaSession` Handlers or Pauses `<audio>` on Destroy, Enabling Ghost Background Playback
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW6`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-ui/src/app/features/readers/audiobook-player/audiobook-player.component.ts#L151-L176,L417-L445,L487-L538`
* **What the User Actually Sees / Feels:**
  After exiting the audiobook player back to your library, pressing Play on Bluetooth headphones, a keyboard media key, or the OS lock-screen media card can unexpectedly start invisible audiobook audio that has no on-screen pause button and keeps firing background progress requests until you close the browser tab.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — zero UX cost and lower memory usage.** Clearing the detached `<audio>` element and Media Session handlers on destroy frees retained player instances and stops accidental ghost playback; active playback while inside the player (including backgrounded tabs) is completely unaffected.
* **Evidence & Failure Mechanism:**
  1. `setupMediaSession()` (`417-445`) registers 7 global `navigator.mediaSession.setActionHandler` callbacks (`play`, `pause`, `seekbackward`, `seekforward`, `previoustrack`, `nexttrack`, `seekto`) capturing `this` (`AudiobookPlayerComponent`) and sets `navigator.mediaSession.metadata` and `playbackState`.
  2. `ngOnDestroy()` (`151-176`) **never** pauses/clears `this.audioElement.nativeElement` (`pause()`, `removeAttribute('src')`, `load()`), **never** removes pending `canplay` event listeners attached in `togglePlay()`/`selectChapter()`/`goToBookmark()`, and **never** unregisters the 7 Media Session action handlers (`setActionHandler(action, null)`) or clears `metadata = null` / `playbackState = 'none'`.
  3. Because the global `navigator.mediaSession` retains the closures, the destroyed `AudiobookPlayerComponent` and its detached `HTMLAudioElement` cannot be garbage-collected. Pressing a headphone/keyboard Play button or OS media notification after exiting the player invokes `this.togglePlay()` on the destroyed component, calling `audio.play()` on the detached `<audio>` element and restarting `this.startProgressSaveInterval()` (a 5s `setInterval` that can never be cleared).
* **User / Live-App Impact:**
  Memory leak of destroyed player instances and detached audio buffers; hardware media keys can trigger unstoppable ghost audio playback and orphaned background API polling after leaving the audiobook player.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  In `ngOnDestroy()`: (1) remove any tracked `canplay` listener, call `audio.pause()`, clear `audio.src = ''` and `audio.load()`; (2) clear all 7 `navigator.mediaSession.setActionHandler(..., null)`, set `metadata = null`, and set `playbackState = 'none'`.
* **Regression & Side-Effect Check:**
  Ensure navigating from Audiobook A directly to Audiobook B (`route.paramMap` change without destroy) also pauses/resets audio and re-initializes Media Session cleanly in `resetState()`.
* **Suggested Verification:**
  Play an audiobook, navigate back to library, press hardware/OS Play key (or inspect `navigator.mediaSession.playbackState` / unit-test `setActionHandler` called with `null` on destroy); verify no audio resumes and no interval restarts.

---

### `[C09-07]` PDF Touch Navigation & Sidebar Page/Bookmark Jumps Never Persist Progress or Update Reading Sessions
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW7`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-ui/src/app/features/readers/pdf-reader/pdf-reader.component.ts#L270-L279,L494-L505,L700-L717`
* **What the User Actually Sees / Feels:**
  Reading a PDF on a tablet/phone with swipe/tap page turns, or jumping to a page/bookmark via the PDF sidebar, never saves your new page until you explicitly click the in-app Close button — if you close the tab or the mobile browser refreshes in the background, your reading progress and reading stats vanish.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — zero UX cost.** Routing touch and sidebar navigation through the same (debounced, per `C09-18`) progress-save path keeps swiping and sidebar jumps instant while guaranteeing progress and reading-session stats stay accurate.
* **Evidence & Failure Mechanism:**
  1. `onPageChange(page)` (`270-279`) guards progress persistence with `if (page !== this.page)`:
     ```ts
     onPageChange(page: number): void {
       if (page !== this.page) {
         this.page = page;
         this.updateBookmarkState();
         this.updateProgress();
         const percentage = this.totalPages > 0 ? Math.round((this.page / this.totalPages) * 1000) / 10 : 0;
         this.readingSessionService.updateProgress(this.page.toString(), percentage);
       }
     }
     ```
  2. However, `PdfTouchNavigationHandler`'s `onPrev`/`onNext` callbacks (`700-717`) and `onSidebarPageSelect`/`onSidebarBookmarkSelect` (`494-505`) mutate `this.page = newPage` directly and only call `this.updateBookmarkState()`.
  3. When Angular pushes `[page]="page"` into `<ngx-extended-pdf-viewer>`, PDF.js navigates and emits `(pageChange)` with `newPage`. Because `this.page` was already set to `newPage`, `if (page !== this.page)` evaluates to **`false`**, completely skipping both `this.updateProgress()` and `this.readingSessionService.updateProgress(...)`.
* **User / Live-App Impact:**
  On touch devices in Single-Page / Horizontal PDF mode (or after sidebar page/bookmark jumps), incremental reading progress is **never** saved while reading and reading-session stats miss page progression. If the tab is closed or killed by the mobile OS without tapping the explicit Close button, the entire session's progress is lost.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Extract a `private navigateToPage(targetPage: number): void` helper used by `onPrev`, `onNext`, `onSidebarPageSelect`, and `onSidebarBookmarkSelect` that updates `this.page`, `updateBookmarkState()`, schedules debounced `updateProgress()`, and calls `readingSessionService.updateProgress(...)` (matching `onPageChange`).
* **Regression & Side-Effect Check:**
  Ensure `onPageChange` still skips redundant work when `page === this.page` so a single navigation doesn't double-save. Phone Mode layout untouched.
* **Suggested Verification:**
  Unit test invoking `onSidebarPageSelect(12)` and `touchHandler` `onNext()`; verify `savePdfProgress` (debounced) and `readingSessionService.updateProgress('12', ...)` are invoked.

---

### `[C09-08]` PDF Reader Cannot Persist Deletion of the Last Annotation & Unguarded `JSON.parse` Can Permanently Disable Saving
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW8`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-ui/src/app/features/readers/pdf-reader/pdf-reader.component.ts#L581-L608`
* **What the User Actually Sees / Feels:**
  You delete the last highlight, drawing, or text note on a PDF, close the book, and reopen it — and the deleted annotation pops right back onto the page. If saved annotation data ever gets corrupted, every future highlight or note on that PDF silently fails to save.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — zero speed, click, or UX cost.** Gating empty-array persistence behind an `annotationsDirty` flag avoids extra network calls on untouched PDFs while ensuring intentional deletions actually stick.
* **Evidence & Failure Mechanism:**
  1. `persistAnnotations()` (`598-608`):
     ```ts
     const serialized = this.pdfViewerService.getSerializedAnnotations();
     if (serialized && serialized.length > 0) {
       const cleaned = serialized.map(({id: _id, ...rest}: EditorAnnotation) => rest);
       const data = JSON.stringify(cleaned);
       this.pdfAnnotationService.saveAnnotations(this.bookId, data).subscribe();
     }
     ```
     When a user deletes all remaining highlights/drawings/text annotations, `serialized` is `[]` (or `null`), so `serialized.length > 0` is `false` and `saveAnnotations()` is **never called**. Reopening the PDF restores all deleted annotations from the server.
  2. In `loadAnnotations()` (`581-596`), `const annotations = JSON.parse(response.data);` has no `try/catch`. If stored annotation JSON is ever malformed, the exception aborts the `next` callback before `this.annotationsLoaded = true` (`590`), permanently disabling `onAnnotationEditorEvent()` and `persistAnnotations()` for that book.
* **User / Live-App Impact:**
  Users cannot permanently remove their last PDF annotation (it always resurrects on reload), and a corrupted annotation payload silently breaks all future annotation saves.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Track `private annotationsDirty = false` (set in `onAnnotationEditorEvent()`), persist `JSON.stringify(cleaned)` whenever `this.annotationsDirty` is true even if `cleaned.length === 0` (clearing `annotationsDirty = false` on save), and wrap `JSON.parse` in `loadAnnotations()` inside `try/catch` with `finally { this.annotationsLoaded = true; }`.
* **Regression & Side-Effect Check:**
  Verify backend `PdfAnnotationController` accepts `data: "[]"` cleanly (or deletes the annotation record when empty) and verify `ngOnDestroy()` does not send an unnecessary `saveAnnotations("[]")` for PDFs where annotations were never modified (`annotationsDirty === false`).
* **Suggested Verification:**
  Add 1 highlight to a PDF, wait for save, delete that highlight, close and reopen the PDF; verify the highlight stays deleted.

---

### `[C09-09]` Audiobook "End of Chapter" Sleep Timer Is Completely Broken on Folder-Based (Multi-Track) Audiobooks
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW9`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-ui/src/app/features/readers/audiobook-player/audiobook-player.component.ts#L392-L409,L1034-L1044`
* **What the User Actually Sees / Feels:**
  You put on a multi-file MP3/M4A audiobook at bedtime, set the Sleep Timer to "End of Chapter," and fall asleep — only to wake up hours later and discover the player kept playing through every remaining track all night and lost your place.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — zero UX or performance cost.** Checking the existing `sleepTimerEndOfChapter` flag inside `onAudioEnded()` adds no UI or overhead and does not affect normal continuous track playback when the sleep timer is off.
* **Evidence & Failure Mechanism:**
  1. `checkSleepTimerEndOfChapter()` (`1034-1044`) only checks `this.getCurrentChapter()`, which inspects `this.audiobookInfo?.chapters`. Folder-based (multi-file MP3/M4A) audiobooks populate `audiobookInfo.tracks`, not `chapters`, so `getCurrentChapter()` always returns `undefined`.
  2. When the current track finishes, `onAudioEnded()` (`392-409`) immediately checks `if (this.currentTrackIndex < this.audiobookInfo.tracks.length - 1) { this.nextTrack(); }` without checking `this.sleepTimerEndOfChapter && this.sleepTimerActive`.
* **User / Live-App Impact:**
  Users who set the Sleep Timer to "End of Chapter" on any folder-based multi-track audiobook wake up to find the player kept advancing through every track all night, losing their listening place.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  In `onAudioEnded()`, if `this.sleepTimerActive && this.sleepTimerEndOfChapter` is true for a folder-based audiobook, advance `currentTrackIndex` cleanly (or stop at end of current track) and call `this.triggerSleepTimerStop()` instead of `this.nextTrack()`. Also optionally support fade-out in the final seconds of the track in `checkSleepTimerEndOfChapter()`.
* **Regression & Side-Effect Check:**
  Verify single-file M4B chapter-based audiobooks continue stopping via `currentChapter.endTimeMs - 1000`, and verify normal auto-advance to `nextTrack()` is unaffected when `sleepTimerEndOfChapter` is `false`.
* **Suggested Verification:**
  Unit test with `folderBased: true`, 3 tracks, `setSleepTimerEndOfChapter()` active, then trigger `onAudioEnded()` on track 0; verify `triggerSleepTimerStop()` runs and `nextTrack()` is NOT called.

---

### `[C09-10]` Keyboard Focus Trap on Footer Range Sliders Breaks Reader Shortcuts & Permanently Locks CBX Two-Page `ArrowRight`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW10`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/features/readers/cbx-reader/layout/footer/cbx-footer.component.html#L41-L50` & `cbx-footer.component.ts#L137-L141`
  * `fable-ui/src/app/features/readers/cbx-reader/cbx-reader.component.ts#L1044-L1060,L1331-L1336`
  * `fable-ui/src/app/features/readers/ebook-reader/layout/footer/footer.component.html#L12-L19` & `footer.component.ts#L96-L100` & `core/event.service.ts#L127-L130`
* **What the User Actually Sees / Feels:**
  On desktop, you drag or click the bottom page/progress slider to jump ahead, move the mouse away so the footer hides, and press `Space`, `F`, or `ArrowRight`. Shortcuts stop working entirely; in CBX Two-Page mode `ArrowRight` keeps snapping you back to the same spread forever; in RTL manga mode arrows flip backwards; and in Panel Mode arrows skip whole pages instead of panels until you click back onto the canvas.
* **Speed / Usability / Access Tradeoff:**
  **Keyboard-accessibility tradeoff — needs targeted blur.** If you naively blur the range `<input>` on `(input)` or `(change)`, keyboard-only users who intentionally `Tab` onto the scrubber can no longer adjust it with `ArrowLeft`/`ArrowRight`. **Lowest-friction sweet spot:** blur the slider **only on pointer commit (`pointerup`/`mouseup`)**, on Go-To-Page submit, and when the footer auto-hides — fixing the mouse focus trap with zero loss of keyboard-only `Tab` scrubbing.
* **Evidence & Failure Mechanism:**
  1. Both CBX (`<input type="range" class="page-slider">`) and EPUB (`<input type="range" class="progress-slider">`) footer sliders retain DOM focus after clicking/dragging, even after the footer auto-hides (it hides via CSS transform/opacity, not `display: none`).
  2. Both global keyboard handlers (`cbx-reader.component.ts:1333` and `event.service.ts:128`) bail out when `target.tagName === 'INPUT'`.
  3. Consequently, after scrubbing the footer slider:
     * **All reader shortcuts die** (`Space`, `F`, `P`, `M`, `D`, `L`, `I`, `T`, `S`, `N`, `Escape`, `PageUp`, `PageDown`, `Home`, `End`).
     * **CBX Two-Page Mode permanent `ArrowRight` lockup:** Suppose `currentPage = 0` (page 1, `pageSpread = ODD`). Pressing `ArrowRight` increments the focused range slider from `1` → `2` → `goToPage(2)` → `currentPage = 1` → `alignCurrentPageToParity()` (`1048-1054`) walks backward to `i = 0` (`pages[0] === 1`, odd) and **snaps `currentPage` back to `0`**. Pressing `ArrowRight` repeatedly is permanently trapped on page 1!
     * **CBX Panel Mode & RTL:** Native range input `ArrowRight`/`ArrowLeft` skips entire pages instead of stepping panels, and flips in the inverted LTR direction during RTL manga reading.
     * Same focus retention occurs after submitting the CBX Go-To-Page `<input type="number">` (`cbx-footer.component.ts:130-135`) and header panel-travel slider (`cbx-header.component.html:77`).
* **User / Live-App Impact:**
  Any desktop user who touches the footer scrubber finds keyboard shortcuts mysteriously broken, RTL inverted, Panel Mode skipped, and Two-Page `ArrowRight` completely stuck until they click back onto the page canvas.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Call `(event.target as HTMLElement).blur()` on `(change)` / `(pointerup)` / `(mouseup)` of the range sliders (and after `onGoToPage()` in CBX footer / `onGoToPercentage()` in EPUB footer) — or when the footer hides — returning focus to the reader container while keeping keyboard-only Tab navigation usable while dragging.
* **Regression & Side-Effect Check:**
  Ensure blurring happens on `(change)` / `(pointerup)` (commit) rather than `(input)` (mid-drag) so continuous dragging isn't interrupted. No Phone Mode impact.
* **Suggested Verification:**
  Click the CBX footer slider in Two-Page mode, move mouse away so footer hides, then press `ArrowRight`, `Space`, and `F`; verify spread advances by 2 pages and fullscreen toggles normally.

---

### `[C09-11]` CBX Infinite Scroll / Long Strip Progress Silently Lost on Reader Close or Series Navigation Within 2 Seconds
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW11`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-ui/src/app/features/readers/cbx-reader/cbx-reader.component.ts#L1157-L1208`
* **What the User Actually Sees / Feels:**
  You scroll to the final panel of a Webtoon/Long Strip chapter and immediately tap Back or "Continue to Next Book." Back in your library, the chapter stays marked unread at 95–98% instead of 100% finished.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — zero speed or UX cost.** The 1-line switch to `this.scheduleProgressSave()` keeps the exact same 2-second scroll debounce during reading and only ensures the pending final page is flushed when you leave.
* **Evidence & Failure Mechanism:**
  In `updateCurrentPageFromScroll()` (`1157-1174`):
  ```ts
  if (newPage !== this.currentPage) {
    this.currentPage = newPage;
    this.progressSaveSubject$.next();
    this.updateSessionProgress();
    this.updateFooterPage();
  }
  ```
  Unlike `advancePage()` (`1029`), which calls `this.scheduleProgressSave()` (setting `this.hasPendingProgressSave = true` before `.next()`), `updateCurrentPageFromScroll()` calls `this.progressSaveSubject$.next()` directly. As a result, `this.hasPendingProgressSave` remains `false`. When the user exits the reader or clicks "Continue to Next Book" within the 2000ms `debounceTime`, `flushPendingProgressSave()` (`1201-1207`) sees `!this.hasPendingProgressSave` and returns immediately without saving the last scrolled page.
* **User / Live-App Impact:**
  Webtoon / Long Strip / Infinite Scroll readers who scroll to the end of a chapter and immediately close or advance to the next issue lose their final page progress (causing the book to stay stuck at 95–98% instead of marking finished).
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Change line 1168 from `this.progressSaveSubject$.next();` to `this.scheduleProgressSave();`.
* **Regression & Side-Effect Check:**
  Zero side effects — `scheduleProgressSave()` simply sets `hasPendingProgressSave = true` and emits to the same `progressSaveSubject$`.
* **Suggested Verification:**
  Unit test scrolling to page 10 in `LONG_STRIP` mode and calling `ngOnDestroy()` within 500ms; assert `bookService.saveCbxProgress` is called with page 10.

---

### `[C09-12]` CBX Magnifier Compounded Zoom in Panel/Manual-Zoom Mode & Stale Frozen Lens on Keyboard/Panel Turn
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW12`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:** `fable-ui/src/app/features/readers/cbx-reader/cbx-reader.component.ts#L873-L910,L2136-L2200,L3055-L3114` & `cbx-reader.component.scss#L471`
* **What the User Actually Sees / Feels:**
  While using the comic Magnifier lens in Panel Mode, hovering shows an ultra-blurry 12x–40x mosaic instead of crisp zoomed lettering; and if you flip pages or advance panels with arrow keys without wiggling the mouse, the lens stays frozen showing artwork from the previous page/panel.
* **Speed / Usability / Access Tradeoff:**
  Refreshing the lens on page/panel turns and disabling the `.page-image:hover` 1.02x scale drift while Magnifier is active are pure wins. Normalizing the magnifier zoom against Panel Mode's CSS scale **trades away extreme compounded zoom (`12x–40x`)** that a user might occasionally want on tiny speech bubbles inside an already-zoomed panel. **Lowest-friction sweet spot:** compute magnifier zoom relative to the unscaled base page (or apply a bounded extra boost over current panel scale capped around `8x–10x` / native pixel limit) so tiny text stays sharp and legible without exploding into unreadable pixel blur.
* **Evidence & Failure Mechanism:**
  1. **Compounded Zoom:** In `updateMagnifier()` (`3055-3114`), `imgRect = target.getBoundingClientRect()` returns the *already CSS-transformed* bounding box. When Panel Mode (`scale(1..10)`) or `manualPageZoom` (`1..3.5`) is active, `renderedWidth` already includes that scale, and `bgWidth = renderedWidth * zoom` (`3096`) multiplies it again by `magnifierZoom` (e.g., `4x` panel × `3x` magnifier = **`12x`**, up to **`40x`** blurry pixelation). Additionally, in normal paginated mode, `.page-image:hover { transform: scale(1.02); }` (`cbx-reader.component.scss:471`) animates over 200ms while hovering, causing `imgRect` to drift under a stationary cursor.
  2. **Stale Frozen Lens:** `refreshMagnifier()` (`2994-2998`) is only called when changing magnifier zoom/lens size — never after `transitionToNewPage()`, `onPageImageLoad()`, or `tryNavigatePanel()`. If the user flips pages or steps panels via keyboard while holding the mouse still, the magnifier lens continues displaying the previous page's image / previous panel transform until the mouse moves.
* **User / Live-App Impact:**
  Magnifier becomes unusable (heavily over-zoomed blur) in Panel Mode and shows stale previous-page artwork after keyboard navigation.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Call `this.refreshMagnifier()` on `onPageImageLoad()` and after panel index changes (via `requestAnimationFrame` once the new transform/image commits), and hide/refresh when transitioning pages.
  2. Compute the effective active image scale (`panelScale` or `manualPageZoom`) and either compute magnifier magnification relative to the base unscaled image size (so `3x` means `3x` of base fit size, or clamped to a sane cap above current scale) and disable `.page-image:hover { transform: scale(1.02) }` when `.magnifier-active` is set.
* **Regression & Side-Effect Check:**
  Verify magnifier accuracy across `FIT_PAGE`, `FIT_WIDTH`, `FIT_HEIGHT`, `ACTUAL_SIZE`, `TWO_PAGE`, and `PANEL_MODE`.
* **Suggested Verification:**
  Enable Magnifier + Panel Mode, step through panels with `ArrowRight` without moving the mouse, and verify the lens updates immediately and maintains legible zoom.

---

### `[C09-13]` CBX Reader Mode Interaction Bugs: RTL + Two-Page + Fit-Width Renders LTR; Double-Click Actual Size Breaks Panel Mode; Spread Detection Repeats Pages
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW13`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/features/readers/cbx-reader/cbx-reader.component.scss#L23-L31,L497-L505`
  * `fable-ui/src/app/features/readers/cbx-reader/cbx-reader.component.ts#L795-L804,L901-L910,L998-L1020,L2265-L2272,L3021-L3053`
* **What the User Actually Sees / Feels:**
  Manga readers using RTL + Two-Page + Fit-Width see the right and left pages swapped backwards; double-clicking an image while in Panel Mode launches the panel off-screen and overwrites your saved fit preference; wide double-page comic spreads get squished beside the next page and then show that next page a second time; and zooming out a panned panel can leave it stranded off-center.
* **Speed / Usability / Access Tradeoff:**
  Fixing RTL grid order, wide-spread single-page rendering, and `applyPanelPanBounds()` on zoom-out are pure wins with zero downside. Guarding `onImageDoubleClick()` in Panel Mode **trades away the quick double-click jump to `ACTUAL_SIZE`** for users who wanted instant 1:1 inspection. **Lowest-friction sweet spot:** prevent double-click in Panel Mode from mutating persisted `fitMode` to `ACTUAL_SIZE`, and instead map double-click to a safe, non-destructive Panel Mode action (toggling temporary panel zoom or resetting panel pan/zoom).
* **Evidence & Failure Mechanism:**
  1. **RTL + Two-Page + Fit-Width (`scss:23-31` vs `497-505`):** `.rtl-reading .two-page-view` sets `flex-direction: row-reverse`, but `.fit-width.two-page-view` overrides `.current-page-layer` to `display: grid; grid-template-columns: 1fr 1fr;`. `flex-direction` has zero effect on CSS Grid, so RTL manga spreads render left-to-right!
  2. **Double-Click Actual Size + Panel Mode (`ts:3021-3032`):** `onImageDoubleClick()` unconditionally switches `fitMode` to `ACTUAL_SIZE` and persists it to the backend via `onFitModeChange()`, even while `isPanelModeActive` is true. In `ACTUAL_SIZE`, `.pages-wrapper` expands to native image pixels while Panel Mode applies `translate3d(...) scale(panelScale)` on top, shooting the panel far off-screen. Also, changing fit mode manually via Quick Settings never clears `this.originalFitMode`, so the next double-click restores a stale fit mode instead of toggling Actual Size.
  3. **Wide Spread Detection (`ts:795-804,901-910,998-1020,3051-3053`):** `shouldShowSinglePage(this.currentPage)` is only consulted in `advancePage(1)` (to step by 1 instead of 2). It is **never** checked in `updateCurrentImageUrls()` or `getNewImageUrls()`, so a wide double-page spread at page `N` still renders squished next to page `N+1`, and then `advancePage(1)` advances to `N+1`, showing page `N+1` twice! Backward stepping (`1010-1015`) always subtracts `step = 2` without checking spread pages.
  4. **Panel Zoom Out Unbounded (`ts:2265-2272`):** `onPanelZoomOutRequested()` omits `this.applyPanelPanBounds()` (unlike `onPanelZoomInRequested()` right below it), leaving a panned panel stranded out-of-bounds when zoomed out.
* **User / Live-App Impact:**
  Manga readers using RTL + Two-Page + Fit-Width read pages in the wrong order; double-clicking in Panel Mode breaks framing and mutates saved fit settings; double-page comic spreads render squished and duplicate adjacent pages.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add `direction: rtl;` on `.rtl-reading .two-page-view.fit-width .current-page-layer, .previous-page-layer` (or render `currentImageUrls` in reversed order / use `flex` instead of `grid`).
  2. Ignore `onImageDoubleClick()` when `this.isPanelModeActive` (or reset panel zoom/pan instead), and clear `originalFitMode = null` when `onFitModeChange` is triggered from Quick Settings.
  3. Guard the 2nd URL in `updateCurrentImageUrls()`/`getNewImageUrls()` with `&& !this.shouldShowSinglePage(this.currentPage)` (and re-run when `onPageImageLoad` detects a spread on `currentPage`).
  4. Add `this.applyPanelPanBounds();` to `onPanelZoomOutRequested()`.
* **Regression & Side-Effect Check:**
  Check Phone Mode lock (none of these touch `<= 768px` phone layout rules). Ensure `direction: rtl` on the grid container doesn't invert text inside `.panel-indicator` (Panel Mode is disabled in Two-Page view anyway).
* **Suggested Verification:**
  Unit + visual check: RTL + Two-Page + Fit-Width renders page `N` on right and `N+1` on left; double-click in Panel Mode does not mutate `fitMode` to `ACTUAL_SIZE`; wide spread renders single image and advances cleanly.

---

### `[C09-14]` CBX Series Switching & Rapid Page Flipping Race Conditions
* **Severity:** `P2`
* **Quick Win:** `No` *(moderate refactor of load pipeline, ~1-2h)*
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-ui/src/app/features/readers/cbx-reader/cbx-reader.component.ts#L277,L399-L515,L883-L942`
* **What the User Actually Sees / Feels:**
  Rapidly flipping through uncached comic pages can suddenly flash you backward to an earlier page's artwork even though the footer says you're further ahead; jumping quickly between issues in a series can mix pages or wide-spread layouts from the previous issue into the new one.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — faster and zero UX cost.** Using `switchMap` and a monotonic transition token cancels stale in-flight book/page loads instead of wasting work rendering superseded pages, making fast flipping feel snappier and eliminating out-of-order flicker.
* **Evidence & Failure Mechanism:**
  1. `this.route.paramMap.subscribe((params) => { ... })` (`399`) has **no `takeUntil(this.destroy$)`** and nests `.subscribe()` inside `.subscribe()` (`getBookByIdFromAPI` → `pagesObservable.subscribe`) instead of flattening with `switchMap`. Navigating rapidly between series books (same component instance) allows an older book's slower API response to resolve after the newer book and overwrite `pages`, `currentBook`, `currentImageUrls`, and start a reading session for the wrong book.
  2. `this.pageDimensionsCache` (`277`) is **never cleared** when `bookId` changes in `route.paramMap`, leaking wide-spread page dimensions from Book A into Book B at the same page indices.
  3. `preloadImagesAndTransition(urls)` (`913-942`) spawns `new Image()` loads with no request-ID / generation counter, and `transitionToNewPage()` (`883-887`) schedules an uncancelled `setTimeout(..., 150)`. Flipping rapidly across uncached pages lets a slower earlier page finish `onload` last and overwrite `this.currentImageUrls` backward to an older page while `currentPage` and the footer display the newer page.
* **User / Live-App Impact:**
  Rapidly flipping uncached comic pages can snap the displayed artwork backward out of sync with the page number; quick series navigation can display the wrong book's pages or wrong spread layout.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Pipe `route.paramMap` with `switchMap` + `takeUntil(this.destroy$)` for the entire book + settings + pages chain; clear `pageDimensionsCache` and `preloadedImages` on book change; add a monotonic `transitionToken` counter in `transitionToNewPage()`/`preloadImagesAndTransition()` and store/clear the 150ms fade `setTimeout` handle.
* **Regression & Side-Effect Check:**
  Ensure `ngOnDestroy()` also clears the fade transition timer handle.
* **Suggested Verification:**
  Unit test invoking `preloadImagesAndTransition(['p2'])` then `preloadImagesAndTransition(['p3'])`, resolving `'p3'` first and `'p2'` second; assert `currentImageUrls` stays `['p3']`.

---

### `[C09-15]` Hot-Path Rendering & Change Detection Lag: EPUB `document:mousemove` and CBX 60fps Joystick `rAF` Run Inside `NgZone`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW14`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/readers/ebook-reader/ebook-reader.component.ts#L168-L173,L241-L243,L567-L570`
  * `fable-ui/src/app/features/readers/ebook-reader/shared/visibility.util.ts#L86-L109`
  * `fable-ui/src/app/features/readers/cbx-reader/cbx-reader.component.ts#L518-L520,L2398-L2426`
* **What the User Actually Sees / Feels:**
  Moving the mouse across an EPUB quietly spikes CPU usage on every pixel moved, and panning a comic with the on-screen joystick feels slightly choppy/sluggish while draining laptop/tablet battery faster than necessary.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — visibly faster and zero UX cost.** Moving these hot loops outside `NgZone` and deduping visibility updates cuts 60–120Hz full-tree change detection down to zero idle work while keeping hover-reveal and joystick panning identical in behavior.
* **Evidence & Failure Mechanism:**
  1. **EPUB mousemove storm:** `EbookReaderComponent` attaches `@HostListener('document:mousemove', ['$event'])` (`567`) inside `NgZone`, and `ReaderHeaderFooterVisibilityManager.updateVisibility()` (`visibility.util.ts:107`) calls `this.notifyStateChange()` **unconditionally** on every mouse move even when `headerVisible` and `footerVisible` did not change. Every pixel of mouse movement triggers full Angular change detection across `EbookReaderComponent` (including `ngDoCheck()` synchronizing 7 mobile-back surfaces) + `BehaviorSubject.next()` on `headerService.forceVisible$`. (Notice CBX already worked around this via `runOutsideAngular` + state deduping, whereas EPUB did not.)
  2. **CBX joystick 60fps CD storm:** `startJoystickAnimationLoop()` (`cbx-reader.component.ts:2398-2426`) calls `requestAnimationFrame(tick)` inside `NgZone`. Every 16ms frame triggers full CD across `CbxReaderComponent`, `CbxHeaderComponent`, `CbxFooterComponent`, and `CbxSidebarComponent` — invoking `ngDoCheck()` on both reader and header and recomputing template getters 60 times/sec during panning.
* **User / Live-App Impact:**
  Noticeable frame drops, jank, and elevated CPU/battery usage when moving the cursor in EPUBs or panning comics with the mobile joystick.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Deduplicate `headerVisible`/`footerVisible` inside `ReaderHeaderFooterVisibilityManager.updateVisibility()` so `notifyStateChange()` only fires when values actually change; register `EbookReaderComponent`'s `document:mousemove` listener outside `NgZone` (`runOutsideAngular`) and re-enter `ngZone.run()` only inside the state-change callback.
  2. Run `startJoystickAnimationLoop()` inside `ngZone.runOutsideAngular()` and directly update `style.transform` on the page image / joystick thumb `ElementRef` (re-entering `NgZone` only on joystick start/release).
* **Regression & Side-Effect Check:**
  Do not alter Phone Mode layout rules (`layoutMode === 'phone'`). Verify header/footer hover reveal still works immediately when entering top/bottom trigger zones and joystick thumb/image pan stays visually identical.
* **Suggested Verification:**
  Angular DevTools profiler / unit test spying on `ApplicationRef.tick` during 50 `mousemove` events in middle of EPUB viewport (expect 0 ticks when visibility unchanged).

---

### `[C09-16]` EPUB Cover Blob URL Memory Leak & Accumulating Dead Custom-Font `<style>` Elements in `document.head`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW15`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/readers/ebook-reader/core/view-manager.service.ts#L228-L259` & `ebook-reader.component.ts#L395`
  * `fable-ui/src/app/features/readers/ebook-reader/dialogs/settings-dialog.component.ts#L52` & `features/fonts/custom-font.service.ts#L116-L122`
* **What the User Actually Sees / Feels:**
  Largely invisible on a single book, but over a long session opening multiple EPUBs and tweaking reader settings, browser tab memory climbs steadily from leaked cover image blobs and orphaned `<style>` blocks left behind in the document head.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — faster EPUB startup and zero UX cost.** Removing the unused `getMetadata()` cover extraction shaves wasted blob work off every EPUB open, and reusing/cleaning a single named `<style>` element keeps DOM and memory clean with zero visual change.
* **Evidence & Failure Mechanism:**
  1. `EbookReaderComponent.loadBookFromAPI()` executes `switchMap(() => this.viewManager.getMetadata())` (`ebook-reader.component.ts:395`) and discards the result. Inside `getMetadata()`, `getCoverUrl()` (`view-manager.service.ts:255-259`) extracts the EPUB cover blob and calls `URL.createObjectURL(blob)` with **no `URL.revokeObjectURL()` anywhere in the codebase**. Every EPUB opened leaks its cover image blob in browser memory for the life of the tab.
  2. Every time the user opens the EPUB Settings dialog, `ReaderSettingsDialogComponent.ngOnInit()` (`settings-dialog.component.ts:52`) calls `customFontService.injectCustomFontsStylesheet()`, which creates a brand-new `<style>` element with `@font-face` rules referencing `blob:` URLs and appends it to `document.head` (`custom-font.service.ts:116-122`) with no ID deduplication and no removal on destroy. When the EPUB reader closes, `epubCustomFontService.cleanup()` revokes the font blob URLs, leaving orphaned `<style>` tags pointing to dead `blob:` URLs in `document.head` across sessions.
* **User / Live-App Impact:**
  Gradual memory leak of decoded cover blobs and accumulating dead `<style>` tags in `document.head` during extended browsing/reading sessions.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Remove the unused `switchMap(() => this.viewManager.getMetadata())` call in `ebook-reader.component.ts:395` (and track/revoke any cover object URL created in `ReaderViewManagerService.destroy()`). Give the custom-font `<style>` tag a deterministic `id = 'fable-epub-custom-fonts'` so re-injection replaces existing content, and remove it in `EpubCustomFontService.cleanup()`.
* **Regression & Side-Effect Check:**
  Confirm `ReaderBookMetadataDialogComponent` uses `urlHelperService.getCoverUrl(...)` (`metadata-dialog.component.ts:35`), not `viewManager.getMetadata()`, so removing line 395 has zero impact on metadata display.
* **Suggested Verification:**
  Open/close an EPUB and Settings dialog 3 times; verify `URL.revokeObjectURL` matches `URL.createObjectURL` count and `document.querySelectorAll('#fable-epub-custom-fonts').length <= 1` (0 after reader close).

---

### `[C09-17]` Audiobook Cover Fallback Typo (`/audiobook/` vs `/audiobooks/`), Pre-Play Seek Bugs, Uncancelled Track-Switch Timers & Ignored `bookType`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW16`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/readers/audiobook-player/audiobook-player.component.ts#L209-L231,L540-L572,L611-L677,L859-L871`
  * `fable-ui/src/app/features/readers/audiobook-player/audiobook.service.ts#L40-L43`
* **What the User Actually Sees / Feels:**
  Audiobooks without embedded artwork display a broken image icon instead of falling back to the book's library cover; tapping `+30s` or scrubbing the timeline before pressing Play resets your 1:23:45 timestamp back to `0:30` (or snaps back on Play); rapidly skipping tracks can fail to start audio or log console errors; and alternate-format audiobook links ignore `bookType`.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — faster track switching and zero UX cost.** Replacing blind 100ms `setTimeout` delays with a tracked `canplay` listener actually makes track switches start as soon as audio is ready (and stops failed retries), while fixing cover fallback and pre-play seeks removes daily friction with zero downside.
* **Evidence & Failure Mechanism:**
  1. **Broken cover fallback chain (`859-871`):** `AudiobookService.getEmbeddedCoverUrl()` returns `.../api/v1/audiobooks/${bookId}/cover` (**plural** `/audiobooks/`). `onCoverError()` checks `if (this.coverUrl && !this.coverUrl.includes('/audiobook/') && this.coverUrl !== this.bookCoverUrl)` (**singular** `/audiobook/`). Because `/audiobooks/` never matches `/audiobook/`, when both stored audiobook cover and embedded cover 404, `onCoverError()` repeatedly assigns `embeddedCoverUrl` and **never** falls back to `this.bookCoverUrl` or clears `this.coverUrl = undefined` (leaving a broken image icon instead of book cover/placeholder).
  2. **Pre-Play seek bugs (`540-572`):** Before the user presses Play (`audioInitialized === false`), `audio.src` is empty (`audio.currentTime === 0`), while `this.currentTime` holds `this.savedPosition` (e.g., `1:23:45`). Clicking `+30s` / `-30s` calls `seekRelative()` (`564-572`), which computes `audio.currentTime + seconds` (`0 + 30 = 30`) and overwrites `this.currentTime = 30`, destroying the saved position! Likewise, dragging the slider (`seek()`, `540-556`) before Play sets `audio.currentTime` on an unloaded element without updating `this.savedPosition`, so pressing Play immediately jumps back to the old `savedPosition`.
  3. **Blind `setTimeout(..., 100)` track-switch playback (`611-677`):** `previousTrack()`, `nextTrack()`, and `selectTrack()` call `audio.load()` followed by uncancellable `setTimeout(() => audio.play(), 100)` with no `canplay` wait, no `.catch()` handler on `play()`'s Promise (causing unhandled `AbortError`/`NotAllowedError` rejections), and no cleanup on `ngOnDestroy()`.
  4. **Ignored `bookType` query param (`213`):** `loadAudiobook()` calls `audiobookService.getAudiobookInfo(this.bookId)` without reading `this.route.snapshot.queryParamMap.get('bookType')`, even though `AudiobookService.getAudiobookInfo(bookId, bookType)` explicitly supports alternative audiobook formats. Also `getAudiobookInfo` lacks `takeUntil(this.destroy$)` and `switchMap`.
* **User / Live-App Impact:**
  Broken cover image icons on audiobooks lacking embedded art, accidental reset to `0:30` if user taps +30s before Play, unhandled promise rejections / racey playback when skipping tracks quickly, and broken alternative-format audiobook loading.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Fix `onCoverError()` to check `this.coverUrl !== embeddedCoverUrl` (or track a `coverFallbackStage: 0 | 1 | 2`).
  2. In `seek()` and `seekRelative()`, when `!this.audioInitialized`, compute relative to `this.currentTime` and update `this.savedPosition = newTime`.
  3. Replace the 100ms `setTimeout` in `previousTrack`/`nextTrack`/`selectTrack` with a tracked single `canplay` listener (cleared on re-switch/destroy) and attach `.catch(() => { this.isPlaying = false; })` to `audio.play()`.
  4. Pass `bookType` from query params to `getAudiobookInfo()` and use `switchMap` + `takeUntil(this.destroy$)`.
* **Regression & Side-Effect Check:**
  Test single-file M4B and multi-track folder MP3 audiobooks with missing embedded covers and rapid track skipping.
* **Suggested Verification:**
  Unit test `onCoverError()` called 3 times sequentially verifying `audiobook-cover` → `/audiobooks/{id}/cover` → `bookCoverUrl` → `undefined`; unit test `seekRelative(30)` when `!audioInitialized` with `currentTime = 600` expecting `630`.

---

### `[C09-18]` PDF Unthrottled Progress API Spam on Scroll, Unmanaged `route.paramMap`, & Multi-Touch Pinch Triggering Spurious Page Turns
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW17`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/features/readers/pdf-reader/pdf-reader.component.ts#L212-L267,L270-L279`
  * `fable-ui/src/app/features/readers/pdf-reader/pdf-touch-navigation.handler.ts#L73-L135`
* **What the User Actually Sees / Feels:**
  Scrolling quickly through a long PDF fires a burst of dozens or hundreds of simultaneous progress-save requests (which can even race and save an earlier page last); on touchscreens in single-page/horizontal PDF mode, pinching with two fingers to zoom in often accidentally flips the page when you lift your fingers.
* **Speed / Usability / Access Tradeoff:**
  Unsubscribing `route.paramMap` and cancelling touch-swipe tracking on a 2nd finger are pure wins. Debouncing `onPageChange()` (`1000–1500ms`) makes fast PDF scrolling noticeably lighter on the browser and LAN server, **trading away instant per-page server writes** (up to ~1.5s window if the browser tab is hard-killed before `C09-19`'s `pagehide` flush). **Lowest-friction sweet spot:** `debounceTime(1000–1500)` paired with a guarded flush on `ngOnDestroy()` (and `pagehide` via `C09-19`).
* **Evidence & Failure Mechanism:**
  1. **API spam (`270-279`):** In continuous vertical scroll mode (the default), `onPageChange()` invokes `this.updateProgress()` synchronously on every page crossed — scrolling rapidly through 100 pages fires 100 simultaneous unthrottled `POST /api/v1/books/progress` requests (which can also arrive out of order on the server!).
  2. **Unmanaged `route.paramMap` (`212-267`):** `this.route.paramMap.subscribe(...)` is never unsubscribed on `ngOnDestroy()`, nests `getBookByIdFromAPI().subscribe(...)` without `switchMap`, and never resets `this.annotationsLoaded = false` if `bookId` changes.
  3. **Multi-touch pinch triggers swipe (`pdf-touch-navigation.handler.ts:73-135`):** In `onPointerDown`, when a 2nd finger touches down for pinch-zoom, `if (this.touchStartPointerId != null) return;` ignores the 2nd pointer **without cancelling** the tracked 1st pointer. When the 1st finger lifts after pinching horizontally by `>= 60px`, `onPointerUp` fires `onNext()` / `onPrev()`, unexpectedly flipping pages mid-pinch.
* **User / Live-App Impact:**
  Server/network storm and potential out-of-order progress writes during fast PDF scrolling; accidental page turns during pinch-to-zoom on touch screens in single-page/horizontal PDF modes.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Debounce `savePdfProgress` via a `progressSaveSubject$` (`debounceTime(1500)`) with a guarded flush in `ngOnDestroy()`.
  2. Convert `route.paramMap` to `switchMap` + `takeUntil(this.destroy$)` and reset `annotationsLoaded = false` on book change.
  3. In `PdfTouchNavigationHandler`, track active pointer count (or `Set<number>` of active pointer IDs); on 2nd pointer down, set `multiTouchActive = true` and `clearTouch()`, resetting `multiTouchActive` only once all pointers lift.
* **Regression & Side-Effect Check:**
  Preserve Phone Mode lock (`@media (max-width: 768px)` / `isPhone` UI untouched). Ensure single-finger tap zones and swipes remain responsive.
* **Suggested Verification:**
  Unit test in `PdfTouchNavigationHandler`: dispatch pointerdown(id=1) → pointerdown(id=2) → pointerup(id=1, deltaX=-100); assert neither `onNext` nor `onPrev` is called.

---

### `[C09-19]` Missing `pagehide` / `visibilitychange` Progress Flush Across All Four Readers
* **Severity:** `P2`
* **Quick Win:** `No` *(requires small shared `keepalive` fetch helper alongside existing `BookService` / `ReadingSessionService`)*
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/readers/cbx-reader/cbx-reader.component.ts#L3128-L3144`
  * `fable-ui/src/app/features/readers/ebook-reader/ebook-reader.component.ts#L245-L270`
  * `fable-ui/src/app/features/readers/pdf-reader/pdf-reader.component.ts#L338-L377`
  * `fable-ui/src/app/features/readers/audiobook-player/audiobook-player.component.ts#L151-L176`
* **What the User Actually Sees / Feels:**
  If you finish reading a page or listening to an audiobook and simply close the browser tab, hit Refresh, or switch away on your phone (where the OS later suspends the tab) instead of tapping the in-app Back button, your last few seconds of progress aren't saved and your reading session is left unclosed.
* **Speed / Usability / Access Tradeoff:**
  **Pure win — zero UX, speed, or click cost.** A `keepalive` flush only fires when progress is actually dirty on tab hide/close, never pauses background audiobook playback, and makes debounced progress saves (`C09-01`, `C09-11`, `C09-18`) safe against abrupt tab closes.
* **Evidence & Failure Mechanism:**
  None of the four readers register `pagehide`, `beforeunload`, or `visibilitychange` (`hidden`) listeners. Angular's `ngOnDestroy()` only executes on in-app SPA route navigation — **not** when the user closes a browser tab, refreshes the page, or backgrounds a mobile browser tab before the OS reclaims it. Even if `ngOnDestroy()` ran, standard Angular `HttpClient` XHR requests are cancelled by browsers during page teardown unless sent with `fetch(..., { keepalive: true })`.
* **User / Live-App Impact:**
  Closing a tab or backgrounding a mobile browser loses up to 2s of CBX flipping, 5s of Audiobook playback, or debounced PDF/EPUB progress, and leaves reading sessions unclosed.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add a `document:visibilitychange` (`hidden`) + `window:pagehide` flush hook in each reader (using `fetch` with `keepalive: true` + Bearer header for `pagehide` progress saves when dirty, and flushing debounced saves on `visibilitychange === 'hidden'`).
* **Regression & Side-Effect Check:**
  Ensure `visibilitychange` flush does not double-end active reading sessions (only flush progress on `hidden`; end session on `pagehide` / `ngOnDestroy`, and respect `AudiobookPlayerComponent` background audio playback where `visibilitychange` should save progress without pausing audio!).
* **Suggested Verification:**
  Dispatch `pagehide` / `visibilitychange` (`hidden`) in reader unit tests and verify pending dirty progress is flushed without stopping active audiobook playback.

---

### `[C09-20]` Missing Explicit Close ('X') Controls on Reader Overlays (`.agent/AGENTS.md` Rule #1) & Minor EPUB UI Defects
* **Severity:** `P3`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C09-QW18`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/features/readers/cbx-reader/layout/quick-settings/cbx-quick-settings.component.html#L1-L163`
  * `fable-ui/src/app/features/readers/cbx-reader/layout/sidebar/cbx-sidebar.component.html#L4-L17`
  * `fable-ui/src/app/features/readers/cbx-reader/layout/header/cbx-header.component.html#L28-L49,L104-L136,L145-L204`
  * `fable-ui/src/app/features/readers/ebook-reader/layout/header/quick-settings.component.html#L1-L51`
  * `fable-ui/src/app/features/readers/ebook-reader/layout/sidebar/sidebar.component.html#L6-L24`
  * `fable-ui/src/app/features/readers/ebook-reader/layout/panel/panel.component.html#L6-L14`
  * `fable-ui/src/app/features/readers/ebook-reader/layout/footer/footer.component.html#L33-L97`
  * `fable-ui/src/app/features/readers/pdf-reader/layout/pdf-sidebar.component.html#L17-L27`
* **What the User Actually Sees / Feels:**
  When opening reader sidebars, quick-settings sheets, or joystick controls on touch screens, there is no visible `X` button to close them (forcing you to tap carefully outside without accidentally triggering a page turn). Separately, EPUB Quick Settings displays font sizes as `"16%"` instead of `"16px"`, and the three-dots `Jump to` button in the EPUB location popover does nothing when tapped.
* **Speed / Usability / Access Tradeoff:**
  Fixing `"16%"` → `"16px"` and removing/wiring the dead `jumpTo` button are pure wins with zero downside. Adding explicit `'X'` close chrome to reader overlays **trades a small amount of visual minimalism / ~28–36px of internal header space** for predictable, safe touch dismissal (and `.agent/AGENTS.md` Rule #1 compliance). **Lowest-friction sweet spot:** definitely add a compact `'X'` close button in full-height sidebars (CBX/EPUB/PDF) and multi-control popovers (Quick Settings, Joystick Settings, Location Popover); for tiny single-select action dropdowns (`ai-dropdown`, `overflow-dropdown`) that auto-close immediately on item tap, keeping chrome minimal on desktop is a reasonable optional tradeoff.
* **Evidence & Failure Mechanism:**
  1. **`.agent/AGENTS.md` Rule #1 (Explicit Dismissal):** While `audiobook-player.component.html:302-308` and `ebook-reader/dialogs/settings-dialog.component.html:26` properly include an explicit `'X'` close button in their headers, the following overlays/sheets/popovers have **no explicit close button** and rely solely on backdrop tapping or back-button:
     * CBX Quick Settings panel, CBX Sidebar, CBX Header dropdowns (`ai-dropdown`, `overflow-dropdown`, and especially `joystick-dropdown` which stays open across multiple setting taps).
     * EPUB Quick Settings panel, EPUB Right Sidebar, EPUB Left Panel (Search/Notes), EPUB Footer `.location-popover`.
     * PDF Left Sidebar (`pdf-sidebar.component.html`).
  2. **EPUB Quick Settings wrong font-size unit (`ebook-reader/layout/header/quick-settings.component.html:24`):** Displays `<span>{{ state.fontSize }}%</span>`, whereas `state.fontSize` is in CSS pixels (`10`–`32`, applied as `font-size: ${fontSize}px;` in `style.service.ts:64`), showing misleading values like `"16%"`.
  3. **Dead button in EPUB Location Popover (`ebook-reader/layout/footer/footer.component.html:84-86`):** `<button class="nav-btn" [title]="t('jumpTo')"><app-reader-icon name="dots-vertical" [size]="20"></app-reader-icon></button>` has no `(click)` binding and performs no action when clicked.
* **User / Live-App Impact:**
  Mobile/tablet users must guess to tap outside overlays to dismiss them (especially awkward on full-height sidebars and multi-control popovers like Joystick Settings), see `"16%"` instead of `"16px"` for EPUB font size, and encounter a non-functional button in the EPUB location popover.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add a compact header close (`X`) button inside each listed overlay/sidebar header (modeling `audiobook-player`'s sidebar header), change `{{ state.fontSize }}%` to `{{ state.fontSize }}px` in `quick-settings.component.html:24`, and either wire or remove the dead `jumpTo` button in `footer.component.html:84-86`.
* **Regression & Side-Effect Check:**
  Respect Phone Mode lock: add close buttons inside overlay/sheet interiors without modifying `layoutMode === 'phone'` / `@media (max-width: 768px)` shell layout rules, and verify no ancestor container clips the close button with `overflow: hidden`.
* **Suggested Verification:**
  Manual check on tablet/desktop viewports opening each reader sidebar/quick-settings/popover and dismissing via the `'X'` button; verify EPUB font size shows `16px`.

---

## 4. Areas Verified Clean (No Issues Found)

* `fable-ui/src/app/shared/util/fullscreen.util.ts` — checked cross-browser Fullscreen API (`fullscreenchange` + `webkitfullscreenchange`, `visibilitychange` resync, `.catch(() => undefined)` promise handling); cleanly handles Chrome/Edge/Safari/Firefox transitions without throwing.
* `fable-ui/src/app/features/readers/cbx-reader/cbx-reader.component.ts` (`preloadedImages` eviction in `cleanupPreloadedImages`, lines 849–858; `boundMouseMove` registered outside `NgZone` with visibility deduplication, lines 322–358; `acquireReaderBrowserZoomLock` / `releaseReaderBrowserZoomLock` paired in `ngOnInit`/`ngOnDestroy`) — confirmed properly bounded and cleaned up.
* `fable-ui/src/app/features/readers/ebook-reader/ebook-reader.component.ts` (`_fileUrl` Blob URL creation at line 432 and `URL.revokeObjectURL` at line 264) & `features/fonts/custom-font.service.ts` (`cleanup()` revoking all `customFontBlobUrls` at line 70) — confirmed main EPUB blob and custom font blobs are properly revoked on destroy.
* `fable-ui/src/app/features/readers/pdf-reader/pdf-reader.component.ts` (PDF.js `eventBus` listeners `sidebarviewchanged`, `scrollmodechanged`, `annotationeditormodechanged`, `cursortoolchanged`, `toolbarMenuOutsideListener`, `resizeListener`, and `modeTransitionRafHandles`/`modeTransitionTimers` teardown in `ngOnDestroy()`, lines 338–379) & `pdf-mode-transition.util.ts` — confirmed clean listener teardown and well-structured Book Mode relayout guards.
* `fable-ui/src/app/features/readers/audiobook-player/audiobook-player.component.html` (`sidebar-header` close button at lines 302–308; `p-menu` `appendTo="body"` for sleep timer) — confirmed compliant with `.agent/AGENTS.md` overlay dismissal and clipping rules.

---

## 5. Deferred / Out-of-Scope Observations

* **→ Hand off to Chunk 07 / Chunk 08:** `BookPatchService` (`fable-ui/src/app/features/book/service/book-patch.service.ts`) is shared across the book feature; its `epubProgress$` pipeline bug is reported here as `C09-01` because it directly breaks EPUB progress persistence, and Chunk 07/12 should coordinate any broader state-service refactor there.
* **→ Hand off to Chunk 10:** Verify all `readerCbx.*`, `readerEbook.*`, `readerPdf.*`, and `readerAudiobook.*` Transloco keys referenced in these templates exist in `fable-ui/src/i18n/en/*.json`, and audit `MobileBackNavigationService` history stack behavior when multiple reader overlays transition simultaneously.
* **→ Hand off to Chunk 12:** `cbx-reader` and `pdf-reader` have `.spec.ts` files, while `ebook-reader` and `audiobook-player` currently have **zero** `.spec.ts` unit test files — leaving regressions like `C09-03`, `C09-04`, `C09-05`, `C09-06`, and `C09-09` completely uncovered by CI.
