# Quick Win + Pure Win Filter — Chunk 07: Frontend Core, State, WebSockets & Performance

* **Cycle ID:** `2026-12-26-v4.17.4` (`v4.17.4 / 61408234c`)
* **Source Report:** [chunk-07-frontend-core-state.md](../chunk-07-frontend-core-state.md)
* **Included:** `8` findings (`P0: 1 | P1: 3 | P2: 3 | P3: 1`)
* **Filter Criteria:** `Quick Win = Yes (Effort S, Risk Low, Payoff High)` **AND** `Tradeoff Verdict = Pure Win` (zero speed, access, or UX sacrifice; deduplicated).

## Quick Index

| ID | Severity | Title |
| :--- | :---: | :--- |
| `C07-01` | `P0` | Cross-User Cache Leak on Soft Logout (`forceLogout`) in Paged Browser & Shelf State |
| `C07-03` | `P1` | Permanent Auth Refresh Deadlock on Cancelled Requests/Navigations + Duplicate Token Save & Transient Startup Wipe |
| `C07-06` | `P1` | Severe `NgZone` Change-Detection Thrashing in `ResizableDividerDirective` and `ReadingSessionService` |
| `C07-07` | `P1` | Unauthenticated Startup Fetch in `LibraryHealthService`, Unchecked 401 Refresh in `AuthInterceptorService`, and Leaked 30s Poller in `MetadataProgressService` |
| `C07-10` | `P2` | `TabletNavigationGesturesService` Permanently Breaks After Visiting Any Reader + `AppLayoutComponent` Leaks `router.events` |
| `C07-11` | `P2` | Four Permission Route Guards Redirect Authorized Users to `/dashboard` on Cold Reload / Deep Link |
| `C07-13` | `P2` | Expensive Template Getters & Unfiltered `router.events` in Sidebar/Topbar + Continuous 5s AI Status Polling |
| `C07-14` | `P3` | Offline Probe Hits Non-Existent `/api/public/settings`, Uncached Canvas Cover Generation, Dead `SecurePipe`, and Pre-Auth ReadingSession Flush |

---

### `[C07-01]` Cross-User Cache Leak on Soft Logout (`forceLogout`) in Paged Browser & Shelf State
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C07-QW1`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/shared/service/auth.service.ts#L132-L148`
  * `fable-ui/src/app/features/book/service/paged-book-browser-state.service.ts#L20-L56`
  * `fable-ui/src/app/features/book/service/paged-grid-pilot.service.ts#L53-L140`
  * `fable-ui/src/app/features/book/service/shelf.service.ts#L13-L55`
  * `fable-ui/src/app/shared/websocket/notification-event.service.ts#L14-L35`
* **What the User Actually Sees / Feels:**
  Completely invisible in normal single-user LAN use (and also invisible after clicking manual **Logout**, which already hard-reloads the tab). It only presents on a shared device/tablet/kiosk when User A's session expires or is revoked (`forceLogout` navigates to `/login` in-place) and User B logs in without refreshing the browser — User B immediately sees User A's cached book grids, shelves, and notifications instead of their own.
* **Speed / Usability / Access Tradeoff:**
  Zero speed, click, or convenience cost during active browsing. On a single-user LAN setup, the only edge-case difference is that if your session expires and you log straight back in on the same tab, your first post-login view does one fresh ~20–50ms LAN fetch instead of reusing pre-logout cache (which is desirable anyway since data may have changed). **Sweet spot:** reset the four singletons when `token$` becomes `null` rather than converting `forceLogout()` into a heavy `window.location.reload()`, preserving smooth SPA login transitions while closing the P0 leak.
* **Evidence & Failure Mechanism:**
  `AuthService.logout()` performs a hard `window.location.reload()` (`auth.service.ts:124`), but `AuthService.forceLogout(reason)` (`auth.service.ts:132-135`, triggered on `session_expired` in `AuthInterceptorService` or `session_revoked` via `/user/queue/session-revoked`) only calls `this.clearSession()` and `this.router.navigate(['/login'])` **without reloading the page**.
  While `BookService`, `LibraryService`, `MagicShelfService`, and `UserService` subscribe to `authService.token$` and reset their BehaviorSubjects when `token === null`, the following root singletons do **not**:
  1. `PagedBookBrowserStateService` (`paged-book-browser-state.service.ts:20-56`) keeps its own `pagedBookBrowserStateSubject.value.cache` populated with `AppPageResponse<Book>` pages (which include User A's books, staged items, personal ratings, and reading progress). Although `BookService` clears `BookStateService.pagedCache`, `PagedBookBrowserStateService` never syncs that reset.
  2. `PagedGridPilotService.connect()` (`paged-grid-pilot.service.ts:125-171`) reads cached pages directly from `this.pagedBookBrowserStateService.getCurrentState().cache`. When User B logs into the same browser session and navigates to `/all-books` or `/library/:id/books`, `getCachedPages()` hits User A's stale cache and emits User A's books **without calling the API** — bypassing backend library visibility/sandbox and staging restrictions.
  3. `ShelfService` (`shelf.service.ts:13-55`) never subscribes to `authService.token$`. Once `shelfStateSubject` has `loaded: true`, User B inherits User A's private shelves list from memory.
  4. `NotificationEventService` (`notification-event.service.ts:14-35`) retains User A's `historicalNotificationsSubject` and `latestNotificationSubject` across soft logout.
* **User / Live-App Impact:**
  Direct multi-user data isolation breach in shared-device/kiosk/tablet households whenever a session expires or is revoked and another user signs in without manually refreshing the tab.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Subscribe to `authService.token$.pipe(distinctUntilChanged())` (or invoke a centralized session-reset hook from `AuthService.clearSession()`) in `PagedBookBrowserStateService` (`reset()`), `PagedGridPilotService` (`resetActiveQuery()` + emit `{books: null, loaded: false, error: null}`), `ShelfService` (mirror `LibraryService`'s `token$` reset pattern), and `NotificationEventService` (`applyRemoteClearAll()`).
* **Regression & Side-Effect Check:**
  Ensure `BookService` / `PagedGridPilotService` re-fetch cleanly when a new non-null token arrives after `token === null`. No Phone Mode or `.agent/AGENTS.md` layout impact.
* **Suggested Verification:**
  Unit test simulating User A populating `PagedBookBrowserStateService`, `PagedGridPilotService`, and `ShelfService` -> `authService.forceLogout('session_revoked')` -> User B login -> assert `cache` is empty, `bookState$` resets to `{books: null, loaded: false}`, and `ShelfService` triggers a fresh `GET /api/v1/shelves`.

---

### `[C07-03]` Permanent Auth Refresh Deadlock on Cancelled Requests/Navigations + Duplicate Token Save & Transient Startup Wipe
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C07-QW3`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/core/security/auth-interceptor.service.ts#L44-L91`
  * `fable-ui/src/app/core/security/auth.guard.ts#L32-L57`
  * `fable-ui/src/app/core/security/auth-initializer.ts#L46-L61`
  * `fable-ui/src/app/shared/service/auth.service.ts#L64-L72`
* **What the User Actually Sees / Feels:**
  Invisible until an access token expires at the exact moment the user clicks another sidebar item, types into search, or navigates away — at which point every subsequent page click spins forever and live WebSocket updates go silent until a manual F5 reload. Separately, reloading the tab while the Fable/NAS Docker container is mid-restart unexpectedly logs the user out on phones/tablets instead of keeping their 30-day session alive.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win — makes the app both faster and more resilient with zero UX cost.** Removing the duplicate `saveInternalTokens()` eliminates a redundant `/api/v1/users/me` round-trip on every 401 refresh, replacing 50ms `timer(0, 50)` polling with a shared `refreshInFlight$` eliminates waiting jitter, and preserving the refresh token on transient 502/503 startup blips prevents unnecessary re-logins.
* **Evidence & Failure Mechanism:**
  1. **Permanent `isRefreshing` Deadlock:** In `auth-interceptor.service.ts:46-73`, when a 401 arrives, `authService.isRefreshing = true` is set, and `authService.internalRefreshToken().pipe(switchMap(...), catchError(...))` is returned **with no `finalize()` operator**. If the triggering HTTP request is unsubscribed mid-flight (e.g., user navigates away, component destroys with `takeUntil(destroy$)`, or a `switchMap` search/filter cancels the prior request), RxJS tears down the observable without executing `switchMap` or `catchError`. **`authService.isRefreshing` remains `true` forever.**
     The exact same missing `finalize()` exists in `auth.guard.ts:36-57` (cancelling an in-flight route navigation by clicking another link unsubscribes the `CanActivateFn` observable and locks `isRefreshing = true` permanently).
     Once stuck, every subsequent 401 retry (`auth-interceptor.service.ts:78-80`), `AuthGuard` (`auth.guard.ts:67-69`), `AuthService.ensureFreshAccessToken()` (`auth.service.ts:207-214`, used by STOMP `beforeConnect`), and `executeProactiveRefresh()` (`auth.service.ts:273`) either polls `timer(0, 50)` **forever** or aborts immediately — freezing the app until hard reload.
  2. **Duplicate `saveInternalTokens()` & Double `/users/me` Fetch:** `authService.internalRefreshToken()` already calls `this.saveInternalTokens(response)` in its `tap()` (`auth.service.ts:68`). `auth-interceptor.service.ts:55` calls `authService.saveInternalTokens(response)` a **second time**, emitting `tokenSubject.next()` twice, re-scheduling the proactive refresh timer twice, and triggering `StartupService` (`startup.service.ts:13-22`) to fire two back-to-back `GET /api/v1/users/me` calls on every 401 refresh.
  3. **Startup Refresh Wipes Session on Transient Outage:** In `auth-initializer.ts:53-59`, if the user reloads the page with an expired access token during a brief server restart / 502 / 503 / network blip, the error handler unconditionally calls `authService.clearSessionOnLoginPage()` — destroying their 30-day refresh token, contradicting the transient-outage preservation implemented in `auth-interceptor.service.ts:66`, `auth.guard.ts:52`, and `auth.service.ts:227`.
* **User / Live-App Impact:**
  Rapid navigation or search typing right when an access token expires permanently deadlocks all API calls and WebSocket reconnects with spinning 50ms polling timers until the user manually refreshes the page; reloading during a brief NAS/Docker container restart unexpectedly logs users out on mobile/tablets.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Centralize single-flight refresh inside `AuthService` as a shared in-flight `Observable<AuthTokenResponse>` (`shareReplay(1)` + `finalize(() => { this.isRefreshing = false; this.refreshInFlight$ = null; })`) backed by `AuthService` itself (unsubscribing a single caller should not cancel or leak the lock, or if cancelled, `finalize()` guarantees release).
  2. Remove the duplicate `authService.saveInternalTokens(response)` at `auth-interceptor.service.ts:55`.
  3. In `auth-initializer.ts:53-59`, guard `clearSessionOnLoginPage()` with `if (!isTransientNetworkError(err))`.
  4. Replace `timer(0, 50)` polling loops in `auth-interceptor.service.ts:78`, `auth.guard.ts:67`, and `auth.service.ts:209` with subscribing to the shared `refreshInFlight$` observable.
* **Regression & Side-Effect Check:**
  Check existing tests `auth-interceptor.service.spec.ts`, `auth.guard.spec.ts`, `auth-initializer.spec.ts` which assert `isRefreshing` and `refreshTokenSubject` transitions.
* **Suggested Verification:**
  Add unit tests in `auth-interceptor.service.spec.ts` and `auth.guard.spec.ts` that unsubscribe the first 401/guard observable while `POST /api/v1/auth/refresh` is pending, then verify a second request/navigation succeeds instead of deadlocking.

---

### `[C07-06]` Severe `NgZone` Change-Detection Thrashing in `ResizableDividerDirective` and `ReadingSessionService`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C07-QW5`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/shared/directives/resizable-divider.directive.ts#L106-L148`, `#L206-L213`, `#L325-L345`, `#L396-L414`
  * `fable-ui/src/app/shared/service/reading-session.service.ts#L336-L352`
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.ts#L995-L1012`
* **What the User Actually Sees / Feels:**
  Directly felt in daily desktop and tablet use as subtle-to-noticeable scroll jank, micro-stutters when moving the mouse over large book grids or inside CBX/EPUB/PDF readers, and higher laptop CPU/fan usage or tablet battery drain — especially pronounced in libraries with many sidebar items (which compound with `C07-13`).
* **Speed / Usability / Access Tradeoff:**
  **Pure Win — directly makes the entire app feel snappier and smoother with zero UX cost.** Running global `pointermove`, capture-phase `scroll`, `MutationObserver`/`ResizeObserver`, and idle-detection listeners outside `NgZone` drops idle/scroll Angular change-detection ticks from 60–120/sec to 0 while keeping drag-resizing and reading-session idle tracking visually identical.
* **Evidence & Failure Mechanism:**
  1. `ResizableDividerDirective` (`blResizable`) is mounted continuously on both `.layout-sidebar` (`app.layout.component.html:4`) and `<app-directory-panel>` (and inside mobile popovers). In `ngOnInit()`, it registers all of the following **inside Angular's `NgZone`**:
     - `this.renderer.listen(document, 'pointermove', onPointerMove)` (`:210`) — fires on **every single mouse/pointer move anywhere in the document**, even when `this.dragging === false`, triggering a full top-down Angular change-detection cycle at 60–120Hz!
     - `window.addEventListener('scroll', updatePos, true)` (`:113`) — **capture-phase scroll listener on `window`**, firing on every scroll frame of every scrollable container (virtual book grids, tables, sidebars, dialogs), calling `scheduleUpdateHandlePosition()` -> `requestAnimationFrame()` (also inside `NgZone`, triggering a second CD cycle!) -> `getBoundingClientRect()`, `getComputedStyle()`, and `document.querySelector(...)` (forced synchronous layout reflow!).
     - `new MutationObserver(() => this.scheduleUpdateHandlePosition())` on `document.body` (`:120-128`) — fires on every PrimeNG tooltip/ripple/popover DOM append or body class toggle inside `NgZone`.
     - Furthermore, `onTransitionStart` (`:133-141`) launches a recursive `requestAnimationFrame(loop)` without assigning its ID to `this.animationLoopId` (making `if (this.animationLoopId) cancelAnimationFrame(this.animationLoopId)` at `:404` dead code) and `ngOnDestroy` does not set `this.isTransitioning = false`, so destroying the directive mid-transition leaks an infinite rAF loop.
  2. `ReadingSessionService.startIdleDetection()` (`reading-session.service.ts:336-352`) subscribes to `fromEvent(document, 'mousemove' | 'mousedown' | 'keypress' | 'scroll' | 'touchstart')` **inside `NgZone`** for the entire duration of any open reader session — triggering full Angular CD on every mousemove/scroll inside the CBX/EPUB/PDF readers (which never need CD just to reset a `setTimeout` idle timer!).
  3. `AppTopBarComponent` (`app.topbar.component.ts:995-1012`) attaches `@HostListener('document:click')`, `@HostListener('document:touchstart')`, and `@HostListener('document:keydown.enter')` unconditionally inside `NgZone`, even on Desktop where `this.mobileUx.isMobileOrTablet` is `false`.
* **User / Live-App Impact:**
  Constant main-thread jank, dropped frames while scrolling large book grids or moving the mouse across cards/readers, and heightened battery drain on tablets/laptops. Compounded directly by expensive Default-CD template getters in the sidebar and topbar (`C07-13`).
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Inject `NgZone` in `ResizableDividerDirective` and wrap listener registration (`resize`, `scroll`, `ResizeObserver`, `MutationObserver`, `pointerdown`/`pointermove`/`pointerup`, `transitionstart`, and `requestAnimationFrame`) in `this.ngZone.runOutsideAngular(...)`. Only attach `document` `pointermove`/`pointerup` while `dragging === true` (remove on `endDrag`), store the transition loop ID in `this.animationLoopId`, and set `this.isTransitioning = false` in `ngOnDestroy()`.
  2. Inject `NgZone` in `ReadingSessionService` and wrap `startIdleDetection()` (`fromEvent` + `setTimeout`) in `this.ngZone.runOutsideAngular(...)` (only re-entering `NgZone` if needed when `endSession()` triggers Angular state, or leave HTTP calls outside zone).
  3. In `AppTopBarComponent`, replace the 3 always-on `@HostListener`s with listeners attached outside `NgZone` (or only while `showMobileWriteIndicator` is true), entering `NgZone` only when actually dismissing an active indicator.
* **Regression & Side-Effect Check:**
  `ResizableDividerDirective` manipulates DOM styles and CSS variables directly via `Renderer2`/`document.documentElement.style` and does not rely on Angular bindings, so running outside `NgZone` has zero visual regressions — verify sidebar/directory resize on desktop mouse, tablet touch, and Phone Mode (unchanged).
* **Suggested Verification:**
  Profile with Angular DevTools Profiler / `ApplicationRef.tick` counter while moving mouse across book browser and scrolling: CD cycles per second during mousemove/scroll should drop from 60–120/sec to 0.

---

### `[C07-07]` Unauthenticated Startup Fetch in `LibraryHealthService`, Unchecked 401 Refresh in `AuthInterceptorService`, and Leaked 30s Poller in `MetadataProgressService`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C07-QW6`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/app.component.ts#L96-L103`
  * `fable-ui/src/app/features/book/service/library-health.service.ts#L17-L29`
  * `fable-ui/src/app/core/security/auth-interceptor.service.ts#L31-L41`
  * `fable-ui/src/app/shared/service/metadata-progress.service.ts#L53-L76`
* **What the User Actually Sees / Feels:**
  When opening `/login` in a fresh or incognito tab, the URL unexpectedly jumps to `/login?reason=session_expired` with console 401 errors even before logging in. Immediately after signing in, library-health warning indicators may be missing until a later WebSocket event fires. On shared devices after a soft logout or admin-to-non-admin switch, invisible 401/403 requests keep polling every 30 seconds (or active metadata progress stops updating after switching from non-admin to admin).
* **Speed / Usability / Access Tradeoff:**
  **Pure Win — eliminates wasted network calls and fixes missing initial health badges with zero UX downside.** Gating health fetches and the 30s metadata poller on live authenticated permissions (and pausing ticks while `document.hidden`) makes login cleaner and cuts idle background traffic.
* **Evidence & Failure Mechanism:**
  1. **Unauthenticated `/login` 401 -> `session_expired` cascade:** `AuthInitializer` calls `authInitService.markAsInitialized()` (`auth-initializer.ts:62`) even when the visitor is completely unauthenticated on `/login` or `/setup`. `AppComponent.ngOnInit` (`app.component.ts:96-103`) immediately runs `this.libraryHealthService.initialize()` and sets `this.subscriptionsInitialized = true`.
     - `LibraryHealthService.initialize()` immediately fires an unauthenticated `GET /api/v1/libraries/health` (`library-health.service.ts:18`) with no error handler.
     - The backend responds `401 Unauthorized`.
     - `AuthInterceptorService` (`auth-interceptor.service.ts:37`) checks `if (error.status === 401 && isApiRequest && !isPublicAuthEndpoint(req.url))` **without checking whether the user even has a refresh token**, enters `handle401Error()`, POSTs `{ refreshToken: null }` to `/api/v1/auth/refresh`, fails, and calls `authService.forceLogout('session_expired')` — redirecting fresh unauthenticated visitors to `/login?reason=session_expired`!
     - Worse, because `this.subscriptionsInitialized` was already flipped to `true` on `/login`, `LibraryHealthService.initialize()` **never runs again after actual login**, so initial library-health badges are never fetched on login until a later STOMP broadcast arrives.
  2. **Leaked 30s Poller & Broken Role Switch in `MetadataProgressService` (`metadata-progress.service.ts:53-76`):**
     - `constructor()` subscribes to `this.userService.userState$.pipe(filter(userState => !!userState?.user), take(1))`.
     - Once an admin/editor logs in, `merge(timer(0, 30000), this.refreshTrigger$)` starts polling `GET /api/v1/metadata/tasks/active` every 30 seconds **forever** — even after `forceLogout` (firing 401s on `/login` every 30s -> repeated `forceLogout` calls!) or after a non-editor user logs in (firing 403s every 30s and retaining the previous admin's `progressMap`!).
     - Conversely, if a non-editor logs in first, `take(1)` completes immediately; if an admin logs in later in the same tab, `pollerActive` stays `false` forever and active metadata tasks are never polled or reconciled.
* **User / Live-App Impact:**
  Spurious "Session expired" redirects and console 401 errors on `/login`; missing library health warnings immediately after logging in; persistent background 401/403 polling every 30 seconds after soft logout or user switch.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `AuthInterceptorService`, only enter `handle401Error()` if `authService.getInternalRefreshToken()` (or an attached bearer token) exists; otherwise pass the 401 straight through.
  2. Have `LibraryHealthService` trigger its initial `GET /api/v1/libraries/health` whenever `authService.token$` transitions from `null` to a valid token (and clear `healthSubject` on `null`), rather than once during unauthenticated `AppComponent` init.
  3. In `MetadataProgressService`, remove `take(1)` and use `userState$.pipe(map(s => this.hasMetadataPermissions(s?.user ?? null)), distinctUntilChanged(), switchMap(allowed => allowed ? merge(timer(0, 30000), this.refreshTrigger$).pipe(...) : EMPTY))` (clearing `progressMap` and `activeTasksSubject` when `!allowed`, and skipping ticks when `document.hidden`).
* **Regression & Side-Effect Check:**
  Verify `AppComponent` WebSocket subscriptions (`rxStompService.watch(...)`) still activate cleanly upon login (RxStomp's `watch()` safely queues subscriptions until `stompService.activate()`). Check `auth-interceptor.service.spec.ts` and `metadata-progress.service.spec.ts`.
* **Suggested Verification:**
  Open `/login` in an incognito window -> verify Network tab shows zero requests to `/api/v1/libraries/health` or `/api/v1/auth/refresh` and URL stays `/login` (not `?reason=session_expired`). Unit-test `MetadataProgressService` switching admin -> `null` -> non-editor -> admin.

---

### `[C07-10]` `TabletNavigationGesturesService` Permanently Breaks After Visiting Any Reader + `AppLayoutComponent` Leaks `router.events`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C07-QW8`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/shared/layout/component/layout-main/app.layout.component.ts#L57-L61`, `#L70`, `#L159-L168`
  * `fable-ui/src/app/core/services/tablet-navigation-gestures.service.ts#L41`, `#L171-L220`
* **What the User Actually Sees / Feels:**
  Invisible on desktop mice (aside from gradual memory leakage after many reader open/close cycles). On tablets, after opening and exiting just a single book, toggling tablet navigation gestures or rotating/switching layout modes silently stops working until the browser tab is reloaded, and every screen tap runs extra Angular change detection globally.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win — restores broken tablet gestures and lowers global touch/pointer CPU overhead with zero speed, click, or layout cost.** Moving the 8 `document` touch/pointer listeners outside `NgZone` improves responsiveness on all devices while preserving Phone Mode guards verbatim.
* **Evidence & Failure Mechanism:**
  1. In `app.routes.ts:62-81`, the four reader routes (`pdf-reader`, `ebook-reader`, `cbx-reader`, `audiobook-player`) are siblings of `AppLayoutComponent`. Opening any book destroys `AppLayoutComponent`, and navigating back creates a new `AppLayoutComponent`.
  2. `AppLayoutComponent.ngOnDestroy()` (`:167`) calls `this.tabletNavGestures.ngOnDestroy()` directly on the `providedIn: 'root'` singleton `TabletNavigationGesturesService`. That calls `this.sub.unsubscribe()` (`tablet-navigation-gestures.service.ts:206`), permanently setting `this.sub.closed = true`.
  3. When the user exits the reader and `AppLayoutComponent.ngOnInit()` calls `this.tabletNavGestures.start()` (`:70`), `this.sub.add(combineLatest(...).subscribe(...))` and `this.sub.add(this.router.events.pipe(...).subscribe(...))` (`:176-192`) **immediately unsubscribe both newly added subscriptions** because `this.sub` is already closed! Furthermore, all 8 `document` event listeners (`pointerdown`/`up`/`cancel`, `touchstart`/`move`/`end`/`cancel`, `contextmenu`) are attached inside `NgZone`, triggering Angular change detection on every touch/pointer event globally even when gestures are disabled.
  4. In `AppLayoutComponent` constructor (`:57-61`), `this.router.events.pipe(filter(event => event instanceof NavigationEnd)).subscribe(...)` is never stored or unsubscribed in `ngOnDestroy()`. Every reader round-trip leaks another permanent `router.events` listener holding a closure over the destroyed `AppLayoutComponent` instance.
* **User / Live-App Impact:**
  After reading a single book and returning to the library on a tablet, toggling tablet navigation gestures or rotating/changing layout modes stops taking effect and `onReaderRoute` state stops updating; meanwhile every reader open/close leaks an `AppLayoutComponent` subscription.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `TabletNavigationGesturesService`, introduce a dedicated `stop()` method (called by `AppLayoutComponent.ngOnDestroy()` and `ngOnDestroy()`), guard `start()` against double-registration, recreate `this.sub = new Subscription()` inside `start()` after calling `stop()`, and register the 8 `document` listeners inside `ngZone.runOutsideAngular(...)`.
  2. Store the `router.events` subscription in `AppLayoutComponent` and unsubscribe it in `ngOnDestroy()`.
* **Regression & Side-Effect Check:**
  `TabletNavigationGesturesService` explicitly disables itself in Phone Mode (`layoutMode === 'phone'` / `isPhone`); preserve those exact guards. Check `tablet-navigation-gestures.service.spec.ts`.
* **Suggested Verification:**
  Add a unit test calling `service.start()` -> `service.stop()` -> `service.start()` and verifying that subsequent `uiPrefs.tabletNavGestures$` and `router.events` emissions still update `service.isEnabled`.

---

### `[C07-11]` Four Permission Route Guards Redirect Authorized Users to `/dashboard` on Cold Reload / Deep Link
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C07-QW9`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/core/security/guards/bookdrop.guard.ts#L6-L20`
  * `fable-ui/src/app/core/security/guards/library-stats.guard.ts#L6-L20`
  * `fable-ui/src/app/core/security/guards/manage-library.guard.ts#L6-L20`
  * `fable-ui/src/app/core/security/guards/user-stats.guard.ts#L6-L20`
  * `fable-ui/src/app/app.routes.ts#L55-L56`
* **What the User Actually Sees / Feels:**
  Directly felt in everyday use: hit browser refresh (F5) or click a bookmark to `/bookdrop`, `/library-stats`, or `/reading-stats`, and even an admin user gets immediately bounced back to `/dashboard`, forcing extra clicks to navigate back to the page they were already on.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win — eliminates frustrating extra clicks and fixes broken bookmarks with zero noticeable latency.** Waiting for `state.loaded` reuses the already in-flight `/api/v1/users/me` boot request (matching `EditMetadataGuard`), and prepending `AuthGuard` closes a token-refresh gap on direct visits to `/bookdrop` and `/metadata-manager`.
* **Evidence & Failure Mechanism:**
  All four guards pipe `userService.userState$` directly into `map(state => ...)` **without `filter(state => state.loaded)` and `take(1)`**, and call `router.navigate(['/dashboard']); return false;` instead of returning a `UrlTree` (in contrast to `EditMetadataGuard` at `edit-metdata.guard.ts:10-20`, which properly waits for `state.loaded`, uses `take(1)`, and returns `router.createUrlTree(['/dashboard'])`).
  Because `userService.userState$` is a `BehaviorSubject` initialized to `{ user: null, loaded: false, error: null }`, any browser refresh (`F5`) or direct bookmark navigation to `/bookdrop`, `/library-stats`, or `/reading-stats` evaluates the guard synchronously while `state.user` is `null` and immediately bounces even an admin user to `/dashboard`.
  Additionally, `app.routes.ts:55-56` defines `canActivate: [BookdropGuard]` on `/bookdrop` and `canActivate: [EditMetadataGuard]` on `/metadata-manager` **without `AuthGuard`**, bypassing `AuthGuard`'s expired-token refresh and default-password enforcement on direct visits.
* **User / Live-App Impact:**
  Refreshing the browser or opening a bookmark to Bookdrop, Library Stats, or Reading Stats always kicks authorized users back to Dashboard.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Update all 4 guards to match `EditMetadataGuard`: `filter(state => state.loaded), take(1), map(state => hasPermission ? true : router.createUrlTree(['/dashboard']))`, and prepend `AuthGuard` to `/bookdrop` and `/metadata-manager` in `app.routes.ts:55-56`.
* **Regression & Side-Effect Check:**
  Ensure `userService.userState$` always reaches `loaded: true` (confirmed: `fetchMyself()` sets `loaded: true` in both `tap` and `catchError`, and `token === null` sets `loaded: true`).
* **Suggested Verification:**
  Unit test each guard with initial `{ user: null, loaded: false }` followed by `{ user: adminUser, loaded: true }` — assert the guard waits and resolves to `true`, and resolves to `UrlTree('/dashboard')` for unauthorized users.

---

### `[C07-13]` Expensive Template Getters & Unfiltered `router.events` in Sidebar/Topbar + Continuous 5s AI Status Polling
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C07-QW10`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/shared/layout/component/layout-menu/app.menuitem.component.ts#L104-L119`, `#L448-L455`
  * `fable-ui/src/app/shared/layout/component/layout-menu/app.menu.component.ts#L152-L162`, `#L199-L200`
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.ts#L432-L477`, `#L928-L932`, `#L1310-L1330`
* **What the User Actually Sees / Feels:**
  Feels like heavier clicks, slower sidebar highlighting, and sluggish scrolling on libraries with many shelves, magic shelves, story arcs, or media types (compounding `C07-06`). When AI Search is enabled, leaving Fable open in a background tab continuously pings the server every 5 seconds forever; and on mobile/tablet, navigating directly from the notification popover into a reader can leave a stuck back-button handler.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win — makes UI interactions faster and stops wasted background polling with zero UX cost.** Caching `isRouteActive`/`iconSelection` on `NavigationEnd`, filtering `router.events`, switching AI status polling to `exhaustMap`, and pausing polling only while `document.hidden` (with an immediate tick on tab resume) keeps live topbar status instant when viewing the app. *(Optional further tweak: slowing visible polling from `5s` to `30s` once `READY` trades 25s slower offline detection for fewer idle LAN pings — skip if you prefer instant AI sidecar health visibility.)*
* **Evidence & Failure Mechanism:**
  1. **Per-CD-cycle URL parsing across all sidebar items:** `AppMenuitemComponent.isRouteActive` (`app.menuitem.component.ts:104-119`) is a template getter (Default CD strategy) instantiated once per sidebar item (easily 30–100+ instances across Home, Libraries, Users, Shelves, Magic Shelves, Story Arcs, Media Types). On **every change-detection cycle**, each instance calls `this.router.parseUrl(this.router.url)` once or twice (full URL tree parsing + object allocation!). Similarly, `getIconSelection()` (`:448-455`) allocates a fresh `{ type, value }` object on every CD cycle, and `AppMenuComponent.visibleSectionOrder` (`app.menu.component.ts:152-162`) allocates a new filtered array on every CD cycle.
  2. **Unfiltered `router.events` subscription:** `AppMenuComponent` (`:199-200`) subscribes to all `router.events` without `filter(e => e instanceof NavigationEnd)`, executing `router.parseUrl(this.router.url)` ~12 times per route navigation.
  3. **Continuous un-throttled 5s AI status polling & minor `ngOnDestroy` leaks in `AppTopBarComponent`:**
     - `startAiStatusPolling()` (`app.topbar.component.ts:454-470`) runs `interval(5000)` calling `GET /api/v1/ai/search/status` every 5 seconds continuously whenever `aiSearchEnabled` is true — even while the browser tab is hidden/backgrounded, and uses nested `.subscribe()` inside `interval(5000)` rather than `exhaustMap`, allowing overlapping in-flight requests if the AI sidecar hangs > 5s.
     - `ngOnDestroy()` (`:432-452`) does not clear `this.aiSearchSingleDismissTimer` (`:161`) and does not release `this.mobileNotificationBackHandle` (`:175`).
     - Getters `visibleDesktopToolbarItems` (`:928`), `metadataFetchStatusClasses` (`:954`), and `recoveredMetadataFetchProgress` (`:1310`, which runs `Object.values().filter().sort()` and constructs a new object) re-compute and re-allocate on every CD cycle.
* **User / Live-App Impact:**
  Noticeable CD sluggishness on libraries with many shelves/story arcs, unnecessary background HTTP traffic every 5s while tabs sit idle, and risk of a stuck mobile back-button handle if a user navigates directly from the mobile notification popover into a reader.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Compute `isRouteActive` and `iconSelection` in `AppMenuitemComponent` only on `ngOnInit`/`ngOnChanges`/`NavigationEnd` (store as plain boolean/field).
  2. Filter `AppMenuComponent`'s `router.events` with `filter(e => e instanceof NavigationEnd)`.
  3. In `AppTopBarComponent.startAiStatusPolling()`, use `interval(5000).pipe(startWith(0), filter(() => !document.hidden), exhaustMap(...), takeUntil(this.destroy$))` (or slow polling to 30s once `searchStatus === 'READY'`), and clear `aiSearchSingleDismissTimer` + release `mobileNotificationBackHandle` in `ngOnDestroy()`.
* **Regression & Side-Effect Check:**
  Ensure active highlighting still updates when switching between `/all-books` and `/all-books?filter=customMediaType:...` (both trigger `NavigationEnd`). No Phone Mode CSS changes.
* **Suggested Verification:**
  Verify `AppMenuitemComponent` active highlight toggles accurately on query-param filter changes without calling `router.parseUrl` during unrelated CD ticks; verify `AppTopBarComponent` stops `/api/v1/ai/search/status` calls when `document.hidden === true`.

---

### `[C07-14]` Offline Probe Hits Non-Existent `/api/public/settings`, Uncached Canvas Cover Generation, Dead `SecurePipe`, and Pre-Auth ReadingSession Flush
* **Severity:** `P3`
* **Quick Win:** `Yes (⚡ QUICK WIN)` *(trivial 1–5 line cleanups)*
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/app.component.ts#L151-L163`
  * `fable-ui/src/app/shared/service/url-helper.service.ts#L27-L109`
  * `fable-ui/src/app/core/security/secure-pipe.ts#L1-L20`
  * `fable-ui/src/app/shared/service/reading-session.service.ts#L43-L46`
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.ts#L55, #L84`
* **What the User Actually Sees / Feels:**
  Mostly invisible in normal single-user LAN browsing. Users only notice subtle scroll hiccups when viewing many coverless books (which synchronously re-draw a `<canvas>` on every URL getter call), inaccurate offline-banner detection when the server actually drops, or harmless 401/404 noise in backend logs after reloading with queued offline reading sessions.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win — speeds up coverless book rendering via small memoization cache and cleans up false offline probes and dead code with zero UX or convenience cost.**
* **Evidence & Failure Mechanism:**
  1. `AppComponent.checkServerReachable()` (`app.component.ts:154`) calls `fetch('/api/public/settings', { method: 'HEAD', ... })`, which does not exist on the backend (the real endpoint is `${API_CONFIG.BASE_URL}/api/v1/public-settings` per `PublicAppSettingController.java:14` and `SecurityConfig.java:55`). It also ignores `API_CONFIG.BASE_URL` and treats 401/404 responses as reachable because `fetch()` resolves on HTTP error statuses.
  2. `UrlHelperService` (`url-helper.service.ts:27-109`) instantiates `new CoverGeneratorComponent()` and synchronously renders a `<canvas>` + `toDataURL()` on **every call** to `getThumbnailUrl` / `getCoverUrl` / `getAudiobookCoverUrl` / `getAudiobookThumbnailUrl` whenever `coverUpdatedOn` is falsy — with no memoization cache.
  3. `SecurePipe` (`core/security/secure-pipe.ts:11-20`) is unused dead code (`grep` confirms zero references) that would leak `URL.createObjectURL(blob)` if ever adopted (unlike `SecureSrcDirective`, which revokes blob URLs in `cleanup()`).
  4. `ReadingSessionService` constructor (`reading-session.service.ts:45`) calls `this.flushPendingSessions()` during `APP_INITIALIZER` (injected eagerly by `ConnectionRecoveryService` at `main.ts:31`) **before** `initializeAuthFactory()` finishes; if queued offline sessions exist while logged out or with an expired access token, it fires premature unauthenticated POSTs.
  5. `AppTopBarComponent` (`app.topbar.component.ts:55, 84`) imports `Popover` twice in its `imports` array.
* **User / Live-App Impact:**
  Spurious 401/404 server log noise on offline transitions, repeated canvas allocations for coverless books, premature pre-auth session POST attempts on reload, and minor code debt.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Point `checkServerReachable()` to `${API_CONFIG.BASE_URL}/api/v1/public-settings` (check `res.ok`); add a small bounded `Map<string, string>` memo cache keyed by `title|author|isSquare` in `UrlHelperService`; remove unused `SecurePipe`; defer `ReadingSessionService.flushPendingSessions()` until an authenticated token is present (e.g., `authInit` / `token$` / `ConnectionRecoveryService`); remove duplicate `Popover` import.
* **Regression & Side-Effect Check:**
  Verify `HEAD /api/v1/public-settings` (or `GET`) returns `200 OK` without auth in `SecurityConfig.java:55`.
* **Suggested Verification:**
  Trigger `window.dispatchEvent(new Event('offline'))` and verify the probe targets `/api/v1/public-settings`; verify `UrlHelperService.getThumbnailUrl(id)` returns the cached data URL on repeated calls for coverless books.

---

## Excluded From This Chunk (Quick Wins With Tradeoffs / Optional)

* `C07-02` (`P0`, `Tradeoff — Worth Weighing`) — `CustomReuseStrategy` Never Clears or Destroys Detached Routes (Cross-User Leak & Unbounded Memory Leak) *(see [chunk-07-frontend-core-state.md](../chunk-07-frontend-core-state.md))*
* `C07-08` (`P1`, `Tradeoff — Worth Weighing`) — Sidebar Badge HTTP Storm: Un-debounced `SidebarBadgeRefreshService` & `AppMenuComponent.initMenus()` Recreating All Streams on Every `userState$` Emission *(see [chunk-07-frontend-core-state.md](../chunk-07-frontend-core-state.md))*
* `C07-09` (`P2`, `Tradeoff — Worth Weighing`) — Initial Bundle Bloat (`4.67 MB` Raw / `1.13 MB` Gzip): Eager Dialog Services Defeat Lazy Loading *(see [chunk-07-frontend-core-state.md](../chunk-07-frontend-core-state.md))*
* `C07-12` (`P2`, `Tradeoff — Worth Weighing`) — WebSocket Reconnect Resync Gaps, Unprotected `JSON.parse()` in Topic Subscriptions, and Double Startup Activation *(see [chunk-07-frontend-core-state.md](../chunk-07-frontend-core-state.md))*
