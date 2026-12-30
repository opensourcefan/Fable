# Quick Win + Pure Win Filter — Chunk 09: Readers & Media Players (CBX, EPUB, PDF, Audiobook)

* **Cycle ID:** `2026-12-26-v4.17.4` (`v4.17.4 / 61408234c`)
* **Source Report:** [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md)
* **Included:** `12` findings (`P0: 1 | P1: 8 | P2: 3 | P3: 0`)
* **Filter Criteria:** `Quick Win = Yes (Effort S, Risk Low, Payoff High)` **AND** `Tradeoff Verdict = Pure Win` (zero speed, access, or UX sacrifice; deduplicated).

## Quick Index

| ID | Severity | Title |
| :--- | :---: | :--- |
| `C09-02` | `P0` | PDF & Audiobook `ngOnDestroy()` Unconditionally Overwrite Saved Reading Progress with `0%` / `0:00` Before Initial Load Completes |
| `C09-03` | `P1` | `ReaderEventService` Permanently Leaks `window.message` Listener on Every EPUB Open, Breaking Click/Tap Navigation on Subsequent EPUBs |
| `C09-04` | `P1` | `EbookReaderComponent.updateBookmarkIndicator()` Leaks an RxJS Subscription on Every Page Turn & Leaves `relocateTimeout` Uncleaned on Destroy |
| `C09-05` | `P1` | `EbookReaderComponent` Shadows Root `MessageService` Without `<p-toast>`, Blackholing All EPUB Reader Toasts |
| `C09-06` | `P1` | `AudiobookPlayerComponent` Never Clears `navigator.mediaSession` Handlers or Pauses `<audio>` on Destroy, Enabling Ghost Background Playback |
| `C09-07` | `P1` | PDF Touch Navigation & Sidebar Page/Bookmark Jumps Never Persist Progress or Update Reading Sessions |
| `C09-08` | `P1` | PDF Reader Cannot Persist Deletion of the Last Annotation & Unguarded `JSON.parse` Can Permanently Disable Saving |
| `C09-09` | `P1` | Audiobook "End of Chapter" Sleep Timer Is Completely Broken on Folder-Based (Multi-Track) Audiobooks |
| `C09-11` | `P1` | CBX Infinite Scroll / Long Strip Progress Silently Lost on Reader Close or Series Navigation Within 2 Seconds |
| `C09-15` | `P2` | Hot-Path Rendering & Change Detection Lag: EPUB `document:mousemove` and CBX 60fps Joystick `rAF` Run Inside `NgZone` |
| `C09-16` | `P2` | EPUB Cover Blob URL Memory Leak & Accumulating Dead Custom-Font `<style>` Elements in `document.head` |
| `C09-17` | `P2` | Audiobook Cover Fallback Typo (`/audiobook/` vs `/audiobooks/`), Pre-Play Seek Bugs, Uncancelled Track-Switch Timers & Ignored `bookType` |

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

## Excluded From This Chunk (Quick Wins With Tradeoffs / Optional)

* `C09-01` (`P0`, `Tradeoff — Worth Weighing`) — EPUB Progress Pipeline Dies Permanently on Any Single HTTP Error and Drops Final Page Turns (`exhaustMap` + No `catchError`) *(see [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md))*
* `C09-10` (`P1`, `Tradeoff — Worth Weighing`) — Keyboard Focus Trap on Footer Range Sliders Breaks Reader Shortcuts & Permanently Locks CBX Two-Page `ArrowRight` *(see [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md))*
* `C09-12` (`P2`, `Tradeoff — Worth Weighing`) — CBX Magnifier Compounded Zoom in Panel/Manual-Zoom Mode & Stale Frozen Lens on Keyboard/Panel Turn *(see [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md))*
* `C09-13` (`P2`, `Tradeoff — Worth Weighing`) — CBX Reader Mode Interaction Bugs: RTL + Two-Page + Fit-Width Renders LTR; Double-Click Actual Size Breaks Panel Mode; Spread Detection Repeats Pages *(see [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md))*
* `C09-18` (`P2`, `Tradeoff — Worth Weighing`) — PDF Unthrottled Progress API Spam on Scroll, Unmanaged `route.paramMap`, & Multi-Touch Pinch Triggering Spurious Page Turns *(see [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md))*
* `C09-20` (`P3`, `Tradeoff — Worth Weighing`) — Missing Explicit Close ('X') Controls on Reader Overlays (`.agent/AGENTS.md` Rule #1) & Minor EPUB UI Defects *(see [chunk-09-readers-media-players.md](../chunk-09-readers-media-players.md))*
