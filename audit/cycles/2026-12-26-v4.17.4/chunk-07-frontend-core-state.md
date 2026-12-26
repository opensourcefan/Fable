# Audit Report — Chunk 07: Frontend Core, State Architecture, WebSockets & Performance

* **Cycle ID:** `2026-12-26-v4.17.4`
* **Date:** `2026-12-26`
* **App Version / Commit:** `v4.17.4 / 61408234c`
* **Auditor Model:** Antigravity (Chunk 07 Auditor)
* **Scope Inspected:**
  * Entry/routing/config: `fable-ui/src/main.ts`, `fable-ui/src/app/app.component.ts`, `app.component.html`, `app.routes.ts`, `fable-ui/angular.json`, `fable-ui/package.json`, `fable-ui/src/styles.scss`, `fable-ui/dist/app/browser/` (production bundle artifact inspection)
  * Core (`fable-ui/src/app/core/`): `custom-reuse-strategy.ts`, `config/transloco-loader.ts`, `security/auth.guard.ts`, `security/auth-initializer.ts`, `security/auth-initialization-service.ts`, `security/auth-interceptor.service.ts`, `security/network-retry.interceptor.ts`, `security/oidc.service.ts`, `security/oidc-callback/oidc-callback.component.ts`, `security/secure-pipe.ts`, `security/secure-src.directive.ts`, `security/guards/{bookdrop,edit-metdata,library-stats,manage-library,user-stats}.guard.ts`, `services/{mobile-ux,post-login-initializer,tablet-navigation-gestures}.service.ts`, `util/network-error.util.ts`
  * Shared (`fable-ui/src/app/shared/`): `websocket/{rx-stomp.service.ts,rx-stomp.config.ts,rx-stomp-service-factory.ts,notification-event.service.ts}`, `service/{auth,app-config,app-settings,connection-recovery,startup,metadata-progress,ai-panel-scan-progress,ai-search-scan-progress,reading-session,sse-stream,url-helper,failure-notification,local-storage,scroll-lock}.service.ts`, `services/{dialog-launcher,book-cover,icon-cache}.service.ts`, `directives/{resizable-divider,long-press,touch-swipe}.directive.ts`, `layout/component/{layout-main/app.layout.component.*,layout-main/service/app.layout.service.ts,layout-topbar/app.topbar.component.*,layout-sidebar/app.sidebar.component.ts,layout-menu/app.menu.component.ts,layout-menu/app.menuitem.component.ts}`
  * Book state & services (`fable-ui/src/app/features/book/service/` & related): `book-state.service.ts`, `book-socket.service.ts`, `book.service.ts`, `book-patch.service.ts`, `book-metadata-manage.service.ts`, `paged-grid-pilot.service.ts`, `paged-book-browser-state.service.ts`, `library.service.ts`, `library-health.service.ts`, `shelf.service.ts`, `sidebar-badge-refresh.service.ts`, `thumbnail-prefetch.service.ts`, `features/book/components/book-browser/book-dialog-helper.service.ts`, `features/settings/user-management/user.service.ts`, `features/magic-shelf/service/magic-shelf.service.ts`, `features/bookdrop/service/bookdrop-file.service.ts`, `features/settings/task-management/task.service.ts`

---

## 1. Executive Summary

* **Overall Health Rating:** `Needs Attention`
* **Findings Breakdown:** `P0: 2 | P1: 6 | P2: 5 | P3: 1`
* **High-Leverage Quick Wins (`⚡ QUICK WIN`):** `12`
* **Top 3 Takeaways:**
  1. **Cross-user data leaks on soft logout (`forceLogout`):** Unlike `logout()` (which reloads the page), `forceLogout('session_expired' | 'session_revoked')` navigates to `/login` in-place. `PagedBookBrowserStateService`, `PagedGridPilotService`, `ShelfService`, and `CustomReuseStrategy`'s unbounded detached route map (`storedRoutes`) are never cleared on logout — meaning a second user logging into the same browser session can be served the previous user's cached book grids, shelves, and detached `BookBrowserComponent` DOM/state without hitting the API.
  2. **Severe list-vs-paged state corruption & auth refresh deadlocks:** In the default paged grid mode (`books === null`), calling `deleteBooks()` sets `books: []` with `loaded: true`, making the entire library appear empty when switching to search, series, authors, or magic shelves. Meanwhile, `AuthInterceptorService` and `AuthGuard` set `authService.isRefreshing = true` without a `finalize()` guard — if the triggering HTTP request or navigation is cancelled mid-flight, all future auth refreshes and WebSocket reconnects deadlock permanently.
  3. **Major runtime CPU/network waste & 4.67 MB initial bundle bloat:** `ResizableDividerDirective` and `ReadingSessionService` run global `document` `pointermove`/`mousemove` and capture-phase `scroll` listeners inside `NgZone` (60–120Hz change-detection thrashing across the whole app); `SidebarBadgeRefreshService` has zero debouncing and `AppMenuComponent.initMenus()` tears down/recreates all sidebar count streams on every `userState$` emission; and static dialog imports in `DialogLauncherService` (`883 kB` chunk) + `BookDialogHelperService` (`757 kB` chunk, defeating `BookMetadataCenterComponent`'s lazy route) account for ~35–40% of the initial `4.67 MB` raw (`1.13 MB` gzip) JS payload.

---

## 2. Top "Little Changes → Huge Wins" (`⚡ QUICK WIN`)

| ID | Title | Location (`file:line`) | Effort | Risk | Tradeoff | Expected Payoff |
| :--- | :--- | :--- | :---: | :---: | :---: | :--- |
| `C07-QW1` | Reset paged browser caches & `ShelfService` on `authService.token$ === null` | `paged-book-browser-state.service.ts:20`, `paged-grid-pilot.service.ts:53`, `shelf.service.ts:13` | S | Low | Pure Win | Eliminates P0 cross-user book/shelf data leak after soft logout (`forceLogout`). |
| `C07-QW2` | Destroy & clear `CustomReuseStrategy.storedRoutes` on logout + add LRU bound + `useExisting` | `core/custom-reuse-strategy.ts:8-62`, `main.ts:46-49` | S | Low | Tradeoff | Eliminates P0 cross-user detached route reuse and unbounded memory/subscription retention across library navigation. |
| `C07-QW3` | Add `finalize()` to `isRefreshing` lock, remove duplicate `saveInternalTokens()`, preserve session on transient startup error | `auth-interceptor.service.ts:46-73`, `auth.guard.ts:36-57`, `auth-initializer.ts:53-59` | S | Low | Pure Win | Prevents permanent auth/WS deadlock on cancelled requests/navigations and eliminates duplicate `/users/me` fetches. |
| `C07-QW4` | Catch errors inside `BookPatchService.epubProgress$` `exhaustMap` | `book-patch.service.ts:27-66` | S | Low | Pure Win | Stops a single transient network blip from permanently killing EPUB progress saving for the rest of the session. |
| `C07-QW5` | Run `ResizableDividerDirective` & `ReadingSessionService` hot listeners outside `NgZone` | `resizable-divider.directive.ts:106-213`, `reading-session.service.ts:336-352` | S | Low | Pure Win | Eliminates 60–120Hz full-app Angular change detection on every mouse move and scroll event. |
| `C07-QW6` | Gate `LibraryHealthService` on auth token, block 401 refresh without refresh token, scope `MetadataProgressService` poller to live `userState$` | `app.component.ts:96-102`, `auth-interceptor.service.ts:37`, `metadata-progress.service.ts:53-76` | S | Low | Pure Win | Stops unauthenticated `/login` 401 -> `session_expired` redirect loops and fixes leaked 30s pollers after logout. |
| `C07-QW7` | Debounce `SidebarBadgeRefreshService.refresh$` & stop `AppMenuComponent.initMenus()` on unrelated `userState$` edits | `sidebar-badge-refresh.service.ts:9-14`, `app.menu.component.ts:222-241` | S | Low | Tradeoff | Cuts hundreds–thousands of redundant badge count HTTP calls during bulk imports, setting changes, and token refreshes. |
| `C07-QW8` | Recreate `Subscription` in `TabletNavigationGesturesService.start()` & unsubscribe `router.events` in `AppLayoutComponent` | `tablet-navigation-gestures.service.ts:41,171-220`, `app.layout.component.ts:57-61,159-168` | S | Low | Pure Win | Restores tablet navigation gestures after exiting any reader and stops `AppLayoutComponent` leaks on every reader round-trip. |
| `C07-QW9` | Add `filter(s => s.loaded), take(1)` & `createUrlTree` to all 4 broken permission guards | `core/security/guards/{bookdrop,library-stats,manage-library,user-stats}.guard.ts:6-20` | S | Low | Pure Win | Fixes authorized users being bounced to `/dashboard` on every page reload or deep link to `/bookdrop`, `/library-stats`, or `/reading-stats`. |
| `C07-QW10` | Cache `AppMenuitemComponent.isRouteActive` on `NavigationEnd`, filter `AppMenuComponent` router events, pause idle 5s AI status polling | `app.menuitem.component.ts:104-119`, `app.menu.component.ts:199-200`, `app.topbar.component.ts:454-477` | S | Low | Pure Win | Eliminates 30–100+ `router.parseUrl()` calls per CD cycle and stops background 5s polling when tab is hidden. |
| `C07-QW11` | Guard `JSON.parse(msg.body)` in STOMP callbacks & remove duplicate startup `websocketInitializer` | `app.component.ts:174-286`, `library-health.service.ts:22-28`, `auth-initializer.ts:42` | S | Low | Pure Win | Prevents malformed STOMP frames from permanently killing live queues and avoids double STOMP activation on boot. |
| `C07-QW12` | Convert eager non-landing routes in `app.routes.ts` to `loadComponent` & conditionally mount `<app-ai-search-dialog>` | `app.routes.ts:2-21`, `app.topbar.component.html:625` | S | Low | Tradeoff | Immediately trims eager pages (`Author*`, `Series*`, `PhysicalBooks`, `Setup`) and `markdown-it` (when AI search is off) from initial boot. |

### 2b. Speed, Usability & Access Tradeoff Callouts

| Finding ID | Tradeoff Verdict | What Fixing Might Cost (Speed / Clicks / Clutter / Access) | Recommended Sweet Spot / Worthy Sacrifice? |
| :--- | :---: | :--- | :--- |
| `C07-01` | `Pure Win` *(Invisible in single-user LAN)* | Zero active-session cost. Only after a soft session expiry (`forceLogout`) + immediate re-login by the *same* single user, the first post-login view does one fresh ~20–50ms LAN fetch instead of showing stale pre-logout cache. *(Avoid fixing via `window.location.reload()` in `forceLogout`, which would sacrifice smooth `/login?reason=session_expired` SPA navigation.)* | **Clear singletons on `token === null` (Sweet Spot):** Keeps zero-latency active browsing and smooth SPA login redirect while completely closing the P0 multi-user leak. |
| `C07-02` | `Tradeoff — Worth Weighing` | Adding a tight LRU cap on `CustomReuseStrategy.storedRoutes` trades **0ms instant back-navigation & preserved scroll/DOM state** on evicted libraries/shelves for bounded RAM and fewer background subscriptions (~50–150ms re-mount when revisiting an evicted view). *(Note: `clearAll()` on logout + `useExisting` is a Pure Win with zero active-session cost.)* | **Generous tier-aware LRU cap:** Always ship `clearAll()` on logout + `useExisting` + destroying overwritten keys; set LRU cap to **6–8 routes on desktop** (keeping frequent libraries/shelves instant) and **3–4 on mobile/tablet** where memory pressure is real. |
| `C07-08` | `Tradeoff — Worth Weighing` | Coalescing `SidebarBadgeRefreshService.refresh$` introduces up to ~300–400ms badge count update latency during bursts instead of instant per-message ticks. *(Stopping `AppMenuComponent.initMenus()` on unrelated `userState$` edits and redundant `/users/me` fetches is a Pure Win.)* | **`throttleTime(350, asyncScheduler, { leading: true, trailing: true })` (or `auditTime(400)`):** Single book actions still update in **0ms (leading edge)** while 200-book imports collapse from ~3,000 requests down to ~2–3 smooth refreshes/sec. |
| `C07-09` | `Tradeoff — Worth Weighing` | Lazy-loading routes and dialogs trades **0ms instant first-click open** on a warm LAN browser for a one-time ~5–40ms local chunk fetch the first time a lazy route or dialog is opened in a session (and requires async callers for lazy dialogs). | **Split by frequency (Hybrid Sweet Spot):** Lazy-load non-landing routes (`C07-QW12`), `@defer` AI Search dialog when disabled, and lazy-load rare/admin dialogs (`LibraryCreator`, `CreateUser`, `BookUploader`, `VersionChangelog`, `Email*`, `DuplicateMerger`). **Worthy Sacrifice:** Keep the 2–3 highest-frequency daily dialogs eager (or idle-preloaded after first paint) so everyday clicks stay 0ms on LAN. |
| `C07-12` | `Tradeoff — Worth Weighing` | `C07-QW11` (`safeJsonParse` + single STOMP boot) is a Pure Win, **but** triggering full paged-grid resync inside `ConnectionRecoveryService.performResync()` on every short tab-focus change can cause visible grid flicker or scroll jump when switching tabs. | **Gate catalog resync strictly:** Fire grid/catalog resync only on genuine STOMP reconnects (`connected$.pipe(skip(1))`), `online` transitions, or long hidden durations (`> 30–60s`), patching/refreshing in-place without blanking visible cards. |

---

## 3. Detailed Findings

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

### `[C07-02]` `CustomReuseStrategy` Never Clears or Destroys Detached Routes (Cross-User Leak & Unbounded Memory Leak)
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C07-QW2`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/core/custom-reuse-strategy.ts#L5-L62`
  * `fable-ui/src/main.ts#L46-L49`
* **What the User Actually Sees / Feels:**
  In normal single-user browsing, the existing route reuse feels great at first — jumping back from a book detail or switching between libraries/shelves/authors/series snaps back in 0ms with scroll position intact. Over long sessions (especially on tablets/phones after browsing 10+ libraries/shelves), RAM usage climbs and the UI gets progressively heavier because every visited grid stays alive in the background. On shared devices after a soft logout (`forceLogout`), User B can be handed User A's live detached grid DOM, filters, and selection state.
* **Speed / Usability / Access Tradeoff:**
  **Real RAM-vs-instant-access tradeoff on the LRU cap.** Destroying and clearing `storedRoutes` on logout + fixing `useExisting` + destroying overwritten keys is a **Pure Win** with zero active-session cost. Adding an LRU cap, however, trades **0ms instant back-navigation** on evicted routes for bounded memory (~50–150ms re-mount + scroll restore when revisiting an evicted library/shelf). **Sweet spot:** Always ship `clearAll()` on logout + `useExisting` + overwrite cleanup, and use a generous LRU cap of **6–8 routes on desktop** (covering a typical active working set with 0ms snap-back) and **3–4 routes on mobile/tablet** where memory is tighter.
* **Evidence & Failure Mechanism:**
  1. `CustomReuseStrategy` stores every visited `library/:libraryId/books`, `shelf/:shelfId/books`, `magic-shelf/:magicShelfId/books`, `all-books`, `not-shelfed`, `authors`, and `series` route handle in `private storedRoutes = new Map<string, DetachedRouteHandle>()` (`custom-reuse-strategy.ts:9`).
  2. There is **no `clear()` method**, **no logout hook**, **no max-entry cap**, and **no `componentRef.destroy()`** call anywhere. When `store()` overwrites an existing key (`custom-reuse-strategy.ts:41`) or when a user navigates across 15 libraries/shelves, every detached `BookBrowserComponent`, `AuthorBrowserComponent`, and `SeriesBrowserComponent` remains alive indefinitely in memory — along with all of its RxJS subscriptions, PrimeNG overlays, virtualizers, and DOM nodes.
  3. On `AuthService.forceLogout(...)`, detached component trees belonging to User A remain cached in `storedRoutes`. When User B logs in and visits `/all-books`, `/authors`, `/series`, or a shared library, `shouldAttach()` returns `true` and Angular reattaches User A's live component instance (retaining User A's selection state, filters, search input, and DOM).
  4. Additionally, `main.ts:46-49` registers `{ provide: RouteReuseStrategy, useClass: CustomReuseStrategy }` even though `CustomReuseStrategy` is decorated with `@Injectable({ providedIn: 'root' })` (`custom-reuse-strategy.ts:5-7`). Using `useClass` instantiates a **second separate instance** from the root injector, so any service injecting `CustomReuseStrategy` directly would not see the Router's `storedRoutes` map.
* **User / Live-App Impact:**
  Cross-user UI/state leakage after soft logout, plus progressive memory growth and background subscription overhead as users browse multiple libraries and shelves during long sessions (especially impactful on mobile/tablet browsers).
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Change `main.ts:47-48` to `{ provide: RouteReuseStrategy, useExisting: CustomReuseStrategy }`.
  2. Add a `clearAll()` method on `CustomReuseStrategy` that iterates `storedRoutes`, invokes `componentRef.destroy()` on each handle (`(handle as { componentRef?: ComponentRef<unknown> }).componentRef?.destroy()`), and clears the `Map`; invoke it whenever `authService.token$` transitions to `null`.
  3. Enforce a small LRU cap (e.g., max 4–5 cached routes) and destroy evicted/overwritten `ComponentRef` instances so background subscriptions cannot accumulate without bound.
* **Regression & Side-Effect Check:**
  Verify scroll-position restoration (`onRouteReattached` in `AppLayoutComponent`) still works when navigating between a book browser and `/book/:bookId` or a reader. No Phone Mode CSS changes.
* **Suggested Verification:**
  Unit test verifying `clearAll()` destroys stored `ComponentRef`s and empties `storedRoutes`; verify `inject(RouteReuseStrategy) === inject(CustomReuseStrategy)`; verify LRU eviction destroys the oldest handle.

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

### `[C07-04]` List-vs-Paged State Corruption: `deleteBooks()` & `BookPatchService` Poison Legacy State to `books: []` and Fail to Sync Paged Grids
* **Severity:** `P1`
* **Quick Win:** `No` *(spans 4 tightly coupled state/socket services; requires unified mutation contract)*
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/book/service/book.service.ts#L213-L270`, `#L418-L445`
  * `fable-ui/src/app/features/book/service/book-patch.service.ts#L70-L155`, `#L249-L354`
  * `fable-ui/src/app/features/book/service/book-state.service.ts#L39-L45`, `#L171-L228`, `#L461-L471`
  * `fable-ui/src/app/features/book/service/book-socket.service.ts#L35-L56`, `#L115-L120`
* **What the User Actually Sees / Feels:**
  Directly felt in everyday single-user LAN use: delete one book from the default paged library grid, then jump to Search, Series, Authors, or Magic Shelves — the entire library suddenly shows **0 books** until a hard browser refresh. Likewise, toggling read status, personal rating, shelves, or releasing a book from Staging in paged mode can leave stale badges/cards on screen or leave released books lingering in Staging until manual reload.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win — improves both reliability and speed with zero convenience sacrifice.** Fixing `adaptGridSummaryToBook()`'s hardcoded `libraryId: 0` also stops `BookSocketService.affectsSidebarCounts()` from firing false-positive sidebar badge HTTP storms on every reading-progress/book update, and keeping `pagedCache` intact on minor patches avoids unnecessary full grid re-fetches.
* **Evidence & Failure Mechanism:**
  Fable maintains **two** parallel book stores: legacy full-array `BookStateService.books` (null until a legacy consumer subscribes to `bookService.bookState$`) and server-paged `PagedBookBrowserStateService.cache` / `PagedGridPilotService.bookStateSubject`. Four concrete state-corruption bugs occur whenever the user starts in the default paged grid mode (`books === null, loaded === false`):
  1. **Deleting 1 book empties the entire legacy catalog (`book.service.ts:428-437`):**
     ```ts
     const remainingBooks = (currentState.books || []).filter(book => !deletedIds.has(book.id));
     this.bookStateService.updateBookState({ books: remainingBooks, loaded: true, error: null });
     ```
     When `currentState.books` is `null`, `remainingBooks` becomes `[]` and `loaded` becomes `true`! Thereafter, switching to Search, Series Collapse, `/series`, `/authors`, or `/magic-shelf` subscribes to `bookService.bookState$`, sees `loaded: true` and `books: []`, skips `fetchBooks()`, and displays **0 books** across the app until hard reload.
  2. **`BookPatchService` corrupts `books`/`pagedCache` or silently skips paged grids:**
     - `resetProgress` (`:256-274`), `updateBookReadStatus` (`:287-302`), `resetPersonalRating` (`:311-323`), `updatePersonalRating` (`:331-343`), and `updateLastReadTime` (`:347-354`, fired every time a book is opened!) compute `(currentState.books || []).map(...)`, turning `books: null` into `books: []`. Because `nextBooks !== currentState.books` and `state.pagedCache === currentState.pagedCache`, `BookStateService.updateBookState()` (`book-state.service.ts:39-44`) **wipes `bookStateService.pagedCache` to `{}` and sets `totalCount: 0`**, while leaving `PagedBookBrowserStateService` stale with the old status/rating!
     - Conversely, `updateBookShelves` (`:76`), `releaseFromStaging` / `stageForReview` via `applyUpdatedBooksToState` (`:124`), `updateFileType` (`:149`), and `updateDateFinished` (`:236`) guard with `if (currentState.books && ...)` — in paged mode `currentState.books` is `null`, so **none of them update or invalidate the paged grid cache**!
  3. **`adaptGridSummaryToBook()` hardcodes `libraryId: 0` (`book.service.ts:230`):**
     - `BookStateService.collectLibraryIdsForBookIds()` (`:461-471`) inspects `book.libraryId`, finds `0`, and **fails to invalidate `LIBRARY` paged cache entries** on WebSocket `books-remove`.
     - `BookSocketService.affectsSidebarCounts()` (`:53, 115`) compares `existingBook.libraryId !== updatedBook.libraryId` (`0 !== 1`), returning `true` on **every single book update** (even reading-progress updates!), causing unnecessary sidebar badge HTTP storms.
  4. **WebSocket remove/stage transitions diverge in paged grids:**
     - `BookSocketService.handleRemovedBookIds()` (`book-socket.service.ts:41-47`) never calls `this.syncPagedGridPilot()`, and `BookStateService.removeBooksAndInvalidatePagedCaches()` (`:179-184`) omits `SHELF` entries — so remotely deleted books remain rendered in active paged grids.
     - `BookStateService.replaceBookAcrossState()` (`:192-196`) only checks `currentState.books?.find(...)` (not `pagedCache`) to detect `stagedChanged`, so releasing a book from Staging in paged mode never invalidates the `STAGING` paged cache (and even in legacy mode, `ALL_BOOKS`/`LIBRARY`/`SHELF` caches are not invalidated when `staged` flips).
     - `PagedGridPilotService.appendNewBook()` (`:226-245`) prepends to `bookStateSubject` without updating `PagedBookBrowserStateService.cache`, so the next `loadNextPageIfNeeded()` -> `emitCachedState()` silently erases the newly appended book.
* **User / Live-App Impact:**
  Users see empty libraries after deleting a book and using search/series/authors, stale read-status/rating badges on paged cards, released books lingering in Staging, or deleted books remaining visible in paged grids until manual refresh.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Never coerce `currentState.books === null` into `[]` or flip `loaded: true` in mutation helpers (`deleteBooks`, `BookPatchService`, `removeBooksByLibraryId`, `togglePhysicalFlag`, `updateBookCurrentlyReadingStatus`, `BookMetadataManageService.toggleAllLock/toggleFieldLocks`); instead mutate `books` only when `Array.isArray(currentState.books)` and apply patches to `pagedCache` via `BookStateService` patch/invalidation methods + `syncPagedBrowsersAfterStateMutation()`.
  2. Include `libraryId` on `AppBookGridSummary` (or populate it from backend DTO / fallback to `entry.key.entityId` for `LIBRARY` entries) so `adaptGridSummaryToBook()` does not emit `libraryId: 0`.
  3. Call `this.syncPagedGridPilot()` in `BookSocketService.handleRemovedBookIds()`, invalidate `SHELF` caches on remove/shelf-change, and look up `previousBook` via `this.getBookById(updatedBook.id)` in `replaceBookAcrossState()` so `stagedChanged` invalidates both `STAGING` and catalog caches (`ALL_BOOKS`, `LIBRARY`, `NOT_SHELFED`, `SHELF`).
* **Regression & Side-Effect Check:**
  Run `book-state.service.spec.ts`, `book-socket.service.spec.ts`, `book-patch.service.spec.ts`, `book-patch-staging.spec.ts`, and paged grid pilot specs. Verify backend `AppBookGridSummary` already includes or can safely add `libraryId`.
* **Suggested Verification:**
  Add unit tests starting with `{ books: null, loaded: false, pagedCache: { ... } }` and executing `deleteBooks()`, `updateBookReadStatus()`, `releaseFromStaging()`, and `handleRemovedBookIds()` — asserting `books` remains `null`, `loaded` remains `false`, and paged grids immediately reflect the mutation.

---

### `[C07-05]` `BookPatchService.epubProgress$` Permanently Dies on First HTTP Error (Silent EPUB Progress Loss)
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C07-QW4`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-ui/src/app/features/book/service/book-patch.service.ts#L27-L66`
* **What the User Actually Sees / Feels:**
  Completely silent while reading an EPUB: after a single momentary Wi-Fi drop on a tablet/phone or a brief server restart, the reader keeps turning pages normally with no warning, but **every subsequent page turn fails to save** for the rest of the browser session. Reopening the book later snaps the reader back to an old chapter. Rapid page flipping can also leave the saved location behind the final page reached.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win — zero UX, speed, or click cost.** Catching inner HTTP errors keeps the pipeline alive forever, and switching from `exhaustMap` to `debounceTime(300)` + `switchMap` (or `auditTime(500)` + `concatMap`) actually cuts redundant POST requests during fast page skimming while guaranteeing the final reading position is saved.
* **Evidence & Failure Mechanism:**
  `BookPatchService` creates a singleton stream in its constructor:
  ```ts
  private epubProgress$ = this.epubProgressSubject.pipe(
    distinctUntilChanged(...),
    exhaustMap(payload => {
      ...
      return this.http.post<void>(`${this.url}/progress`, body);
    }),
    share()
  );
  constructor() { this.initializeEpubProgressPipeline(); }
  private initializeEpubProgressPipeline(): void { this.epubProgress$.subscribe(); }
  ```
  There is **no `catchError` inside the `exhaustMap` inner observable** and no error/resubscribe handling on `.subscribe()`. Because `POST` requests are not retried by `NetworkRetryInterceptor` (`network-retry.interceptor.ts:18`), **any single failed `POST /api/v1/books/progress`** (e.g., Wi-Fi drop on a tablet, brief 502/503 during NAS/server restart, or timeout) emits an error out of `exhaustMap`, **permanently terminating `epubProgress$`**.
  All subsequent calls to `saveEpubProgress()` push into `epubProgressSubject` with **zero active subscribers** — silently discarding all EPUB reading progress for the remainder of the browser session.
  (Secondary issue: `exhaustMap` also drops newer page positions emitted while a previous save is still in flight, so turning pages rapidly can leave the saved CFI behind the user's actual final page.)
* **User / Live-App Impact:**
  Readers lose their reading position across an entire EPUB session after a single transient Wi-Fi blip, with zero error indication.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Wrap `this.http.post<void>(...)` inside `catchError(err => { console.warn(...); return EMPTY; })` so errors never terminate the outer pipeline, and replace `exhaustMap` with `debounceTime(300)` + `switchMap` (or `auditTime(500)` + `concatMap`) so the latest reading position is never silently dropped while an earlier request is in flight.
* **Regression & Side-Effect Check:**
  Check `book-patch.service.spec.ts` and `ebook-reader` progress save tests. Ensure `distinctUntilChanged` still prevents duplicate writes for unchanged CFI/percentage.
* **Suggested Verification:**
  Unit test in `book-patch.service.spec.ts`: fail the first `POST /api/v1/books/progress` with status `503`, emit a second `saveEpubProgress(...)`, and assert the second HTTP POST is actually sent.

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

### `[C07-08]` Sidebar Badge HTTP Storm: Un-debounced `SidebarBadgeRefreshService` & `AppMenuComponent.initMenus()` Recreating All Streams on Every `userState$` Emission
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C07-QW7`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/features/book/service/sidebar-badge-refresh.service.ts#L1-L15`
  * `fable-ui/src/app/shared/layout/component/layout-menu/app.menu.component.ts#L222-L241`, `#L624-L630`, `#L801-L954`
  * `fable-ui/src/app/shared/service/startup.service.ts#L13-L22`
* **What the User Actually Sees / Feels:**
  During bulk imports or library scans (50–200+ books), the browser's 6-connection HTTP pool floods with hundreds to thousands of sidebar badge count requests, visibly stalling cover thumbnails, grid paging, and clicks. Even in quiet single-user browsing, toggling a routine UI preference (cover size, sort order, sidebar filter) causes the sidebar menu observables to tear down, re-subscribe, and fire a full burst of count requests.
* **Speed / Usability / Access Tradeoff:**
  **Minor badge-freshness latency tradeoff vs. massive speedup during bulk imports.** Fixing `AppMenuComponent.initMenus()` (only rebuilding when user/permissions/sidebar-sort fields change) and `StartupService` (skipping redundant `/users/me` re-fetches) is a **Pure Win** with zero UX cost. Debouncing `SidebarBadgeRefreshService.refresh$` trades instant per-book badge ticking for ~300–400ms coalescing. **Sweet spot:** use `throttleTime(350, asyncScheduler, { leading: true, trailing: true })` (or `auditTime(400)`) so a single manual book add/delete still updates sidebar counts in **0ms (leading edge)** while 200-book imports collapse from ~3,000 HTTP calls down to ~2–3 smooth refreshes per second.
* **Evidence & Failure Mechanism:**
  1. **Zero debouncing on `SidebarBadgeRefreshService`:** `SidebarBadgeRefreshService` (`sidebar-badge-refresh.service.ts:9-14`) exposes a raw `Subject<void>()` with no `debounceTime`/`auditTime`. Every sidebar item (`All Books`, `Physical Books`, `Staging`, `Notebook`, every custom Media Type, every Library, every User Library, every Shelf, `Unshelved`, and every Magic Shelf) wraps its count in `createRefreshableCount$()` (`app.menu.component.ts:624-630`), which fires an individual HTTP request (`GET /api/v1/books/paged?page=0&size=1...` or magic-shelf/notebook count) on **every single emission** of `refresh$`.
     During a bulk library scan or import of 200 books, `/user/queue/book-add` emits 200 times -> `BookSocketService.handleNewlyCreatedBook()` calls `sidebarBadgeRefresh.requestRefresh()` 200 times -> for a user with 15 sidebar items, that fires **~3,000 HTTP count requests** (and in paged mode, `C07-04`'s `libraryId: 0` bug makes every `/user/queue/book-update` fire another full burst!).
  2. **`AppMenuComponent.initMenus()` recreates all menu observables on every `userState$` emission:**
     At `app.menu.component.ts:222-241`, `this.userService.userState$.pipe(filter(s => !!s?.user && s.loaded)).subscribe(...)` calls `this.initMenus()` **unconditionally**.
     `userService.userState$` emits on **every** `userService.updateUserSetting()` call (`user.service.ts:563-572` — changing cover size, toggling sidebar filters, sorting, reader preferences, dashboard layout) **and** on every JWT proactive/401 refresh because `StartupService` (`startup.service.ts:13-22`) re-fetches `GET /api/v1/users/me` and calls `setInitialUser(user)` whenever `token$` emits a new JWT!
     Every `initMenus()` call reassigns `this.libraryMenu$`, `this.usersMenu$`, `this.magicShelfMenu$`, `this.storyArcMenu$`, and `this.shelfMenu$` to brand-new Observables, causing every `async` pipe in `app.menu.component.html` to tear down, re-subscribe, re-mount menu items, and fire a **complete burst of HTTP badge count requests**!
* **User / Live-App Impact:**
  Heavy backend MariaDB load, browser connection-pool saturation (6 concurrent HTTP/1.1 slots per origin), and sluggish UI/grid loading during library imports, metadata refreshes, and normal preference toggles.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Pipe `SidebarBadgeRefreshService.refresh$` through `auditTime(400)` or `debounceTime(300)` + `share()` so bursts of 200 WS messages collapse into 1–2 badge refreshes.
  2. In `AppMenuComponent`, only call `initMenus()` once (or only when `user.id`, `permissions.admin`, or the 3 `sidebar*Sorting` fields actually change via `distinctUntilChanged`), rather than on every `userState$` emission.
  3. In `StartupService`, avoid re-fetching `getMyself()` when `userService.getCurrentUser()` is already loaded for the same session (only fetch on `null -> token` transitions or user switch).
* **Regression & Side-Effect Check:**
  Verify sidebar sort-order changes in Settings still re-sort libraries/shelves/magic shelves immediately, and that badge counts still update promptly (< 0.5s) after creating/deleting/moving books. No Phone Mode layout changes.
* **Suggested Verification:**
  Emit 50 rapid `sidebarBadgeRefresh.requestRefresh()` calls in a unit test -> assert each count factory is called at most once. Call `userService.updateUserSetting(id, 'showSidebarFilter', true)` -> assert `initMenus()` is not re-invoked and zero count HTTP requests fire.

---

### `[C07-09]` Initial Bundle Bloat (`4.67 MB` Raw / `1.13 MB` Gzip): Eager Dialog Services Defeat Lazy Loading
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` *(for route & topbar quick cuts `C07-QW12`; full dialog-launcher dynamic-import refactor is Medium effort)*
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/shared/services/dialog-launcher.service.ts#L6-L27`
  * `fable-ui/src/app/features/book/components/book-browser/book-dialog-helper.service.ts#L4-L25`
  * `fable-ui/src/app/app.routes.ts#L2-L21`, `#L36-L58`
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.ts#L48, #L86`, `app.topbar.component.html#L625`
  * Verified production output: `fable-ui/dist/app/browser/` (`46` initial files: `4.67 MB` raw / `1,130.5 kB` gzip)
* **What the User Actually Sees / Feels:**
  On a fast desktop over Gigabit LAN with a warm browser cache, initial startup feels quick today and every dialog opens in 0ms. On cold loads, after every Fable version update, on tablets/phones (especially Safari/WebKit), or over remote VPN/Tailscale links, users feel a noticeable blank/spinner delay while the browser downloads, parses, and compiles `4.67 MB` of JS before the first book grid renders.
* **Speed / Usability / Access Tradeoff:**
  **Direct tradeoff between cold-boot speed and first-click route/dialog latency.** Lazy-loading non-landing routes (`C07-QW12`), `@defer`-ing `<app-ai-search-dialog>` when AI Search is off, and dynamic-importing rare/admin dialogs (`LibraryCreator`, `CreateUser`, `BookUploader`, `VersionChangelog`, `Email*`, `DuplicateMerger`, `BulkIsbnImport`) cuts ~35–40% of initial JS at the cost of a one-time ~5–30ms LAN chunk fetch the first time those screens are opened in a session. Conversely, lazy-loading *high-frequency daily dialogs* (e.g., quick book metadata/shelf dialogs) risks a perceptible ~10–40ms first-click pause on LAN (more over mobile/VPN) and adds async caller complexity. **Sweet spot (Hybrid):** Lazy-load routes + `@defer` AI Search + lazy-load rare/admin dialogs, while **keeping the 2–3 most frequently clicked daily dialogs eager** (or preloading them during browser idle time after first paint) as a worthy sacrifice for 0ms everyday dialog opens.
* **Evidence & Failure Mechanism:**
  Direct inspection of the built production chunks referenced by `fable-ui/dist/app/browser/index.html` reveals exactly where the initial payload comes from:
  1. **`chunk-LYLB2J3Z.js` — `883.4 kB` raw (`182.0 kB` gzip):** Contains 27 components (`LibraryCreatorComponent`, `MetadataReviewDialogComponent`, `MagicShelfComponent`, `DashboardSettingsComponent`, `BookUploaderComponent`, `VersionChangelogDialogComponent`, `CreateUserDialogComponent`, `CreateEmailProviderDialogComponent`, `CreateEmailRecipientDialogComponent`, `AiScanDirectoryDialogComponent`, `IconPickerComponent`, `DirectoryPickerComponent`, `IsbnDiscoveryDialogComponent`, `BookdropFinalizeResultDialogComponent`, etc.) pulled eagerly into initial boot solely because `DialogLauncherService` (`dialog-launcher.service.ts:6-27`) statically imports all 21 dialogs and is injected by `AppTopBarComponent`/`AppMenuComponent`.
  2. **`chunk-QAIBEK5Y.js` — `757.4 kB` raw (`142.1 kB` gzip):** Contains 31 components — **including `BookMetadataCenterComponent` (`app-book-metadata-center`), even though `app.routes.ts:54` configured it with `loadComponent`!** Because `BookDialogHelperService` (`book-dialog-helper.service.ts:15`) statically imports `BookMetadataCenterComponent` plus 21 other dialogs (`BulkMetadataUpdateComponent`, `MultiBookMetadataEditorComponent`, `DuplicateMergerComponent`, `BulkIsbnImportDialogComponent`, `CoverSearchComponent`, etc.) and is eagerly injected by `AppMenuComponent` (`app.menu.component.ts:76`) and `AppMenuitemComponent` (`app.menuitem.component.ts:135`), the bundler merges the entire metadata center back into the initial bundle.
  3. **`chunk-GBGELO7E.js` — `171.8 kB` raw (`61.8 kB` gzip):** Bundles `markdown-it` and `DOMPurify` eagerly because `VersionChangelogDialogComponent` (via `DialogLauncherService`) and `AiSearchDialogComponent` (statically imported and unconditionally mounted at `app.topbar.component.html:625`, even when `aiSearchEnabled` is `false`) import `MarkdownIt`.
  4. **`main-YSS5RAPV.js` — `1,384.7 kB` raw (`322.8 kB` gzip):** Eagerly bundles 10 non-landing routes statically imported in `app.routes.ts:2-21` (`AuthorBrowserComponent`, `AuthorDetailComponent`, `SeriesBrowserComponent`, `SeriesPageComponent`, `PhysicalBooksPageComponent`, `MainDashboardComponent`, `SetupComponent`, `LoginComponent`, `ChangePasswordComponent`, `OidcCallbackComponent`), plus the `396 kB` `src/i18n/en` dictionary (`transloco-loader.ts:5`).
  *(Note: `angular.json:74-78` had to raise the initial bundle warning budget to `5.75 MB` / `6 MB` error to accommodate this.)*
* **User / Live-App Impact:**
  Slow initial page loads, heavy JS parse/compile time (especially noticeable on mobile/tablet devices and Safari/WebKit), and wasted Service Worker precache bandwidth on every app update.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. **Wave 1 (`⚡ QUICK WIN` — `C07-QW12`):** Convert non-landing routes in `app.routes.ts` (`AuthorBrowserComponent`, `AuthorDetailComponent`, `SeriesBrowserComponent`, `SeriesPageComponent`, `PhysicalBooksPageComponent`, `SetupComponent`, `LoginComponent`, `ChangePasswordComponent`, `OidcCallbackComponent`) to `loadComponent`, and load `<app-ai-search-dialog>` lazily (e.g., `@defer (when aiSearchEnabled)` or dynamic dialog open).
  2. **Wave 2 (Architectural — huge ~1.6 MB raw win):** Add an async `openLazyDialog(loader: () => Promise<Type<object>>, options)` helper to `DialogLauncherService` and convert `DialogLauncherService` + `BookDialogHelperService` methods to dynamic `import(...)` (or split the 2 lightweight menu-used methods out of `BookDialogHelperService` so `AppMenuComponent` doesn't pull `BookMetadataCenterComponent` into initial boot).
* **Regression & Side-Effect Check:**
  Callers of `DialogLauncherService` / `BookDialogHelperService` that synchronously read `const ref = openX(); ref.onClose.subscribe(...)` must be checked before making any dialog method async (`Promise<DynamicDialogRef | null>`). Converting routes in `app.routes.ts` to `loadComponent` is drop-in and does not affect `CustomReuseStrategy` (which matches by `routeConfig.path`).
* **Suggested Verification:**
  Run `npm run build` and compare the Angular CLI Initial Chunk Totals table before/after — target cutting initial raw size from `4.67 MB` to `< 2.8 MB` (`~40%` reduction).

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

### `[C07-12]` WebSocket Reconnect Resync Gaps, Unprotected `JSON.parse()` in Topic Subscriptions, and Double Startup Activation
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C07-QW11`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/shared/service/connection-recovery.service.ts#L68-L77`
  * `fable-ui/src/app/app.component.ts#L174-L286`
  * `fable-ui/src/app/features/book/service/library-health.service.ts#L22-L28`
  * `fable-ui/src/main.ts#L27-L30`, `fable-ui/src/app/core/security/auth-initializer.ts#L42`
* **What the User Actually Sees / Feels:**
  After waking a sleeping laptop/tablet or restarting the Fable Docker container, newly imported books, staging releases, bookdrop arrivals, and library-health warnings stay missing until the user manually refreshes the page. If a single malformed STOMP message ever arrives on a topic, live updates for that topic silently stop working for the rest of the session.
* **Speed / Usability / Access Tradeoff:**
  **Split verdict:** `C07-QW11` (wrapping `JSON.parse()` in `safeJsonParse()` and removing the duplicate `websocketInitializer()` boot call) is a **Pure Win** that speeds up startup slightly with zero UX cost. Expanding `ConnectionRecoveryService.performResync()` to re-fetch active paged grids carries a **minor UX tradeoff** if triggered too eagerly — refreshing the grid on brief 2–5s tab switches can cause momentary card flicker or scroll shifts. **Sweet spot:** gate catalog/grid resync strictly on actual STOMP reconnects (`connected$.pipe(skip(1))`), `online` transitions, or long hidden durations (`> 30–60s`), and update cached pages in-place without clearing visible cards during the fetch.
* **Evidence & Failure Mechanism:**
  1. **Stale catalog state after sleep/wake/disconnect:** `ConnectionRecoveryService.performResync()` (`connection-recovery.service.ts:68-77`) only reconciles `metadataProgressService`, `aiSearchScanProgressService`, and `readingSessionService`. It does **not** invalidate/refresh active paged grids (`PagedGridPilotService`), legacy `BookService` (if loaded), `SidebarBadgeRefreshService`, `BookdropFileService`, `LibraryHealthService`, or `NotificationEventService`. Any `/user/queue/book-*`, `/user/queue/bookdrop-file`, or `/topic/library-health` messages broadcast while a laptop/tablet slept or while the backend restarted are permanently missed.
  2. **Unprotected `JSON.parse(msg.body)` inside STOMP subscriptions:** All 12 payload-parsing `rxStompService.watch(...)` handlers in `AppComponent.setupWebSocketSubscriptions()` (`:176-280`) and `LibraryHealthService` (`:22-28`) call `JSON.parse(msg.body)` directly inside `subscribe()`/`scan()` without `try/catch`. In RxJS 7, an uncaught exception thrown from a `next` callback or operator terminates that subscription permanently — silently severing real-time updates for that queue until page reload.
  3. **Duplicate `websocketInitializer()` call on startup:** `main.ts:27-30` calls `websocketInitializer(authService)()` synchronously in the first `provideAppInitializer`, and `auth-initializer.ts:42` calls `websocketInitializer(authService)()` a **second time** once `/api/v1/public-settings` resolves if a valid token exists — invoking `stompService.updateConfig(config)` and `stompService.activate()` twice during boot.
* **User / Live-App Impact:**
  After waking a tablet/laptop or restarting the Fable container, newly imported books, staging releases, bookdrop files, and library-health warnings do not appear until manual browser refresh; a single malformed STOMP frame can silently kill a queue subscription.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Wrap `JSON.parse(msg.body)` in a small `safeJsonParse<T>(body)` helper (returning `null` and logging a warning on parse failure) inside `AppComponent` and `LibraryHealthService`.
  2. Remove the premature `provideAppInitializer` call to `websocketInitializer` in `main.ts:27-30` (let `auth-initializer.ts` be the single startup owner, or make `initializeWebSocketConnection()` idempotent when `stompService.active` is already `true`).
  3. In `ConnectionRecoveryService.performResync()`, trigger `sidebarBadgeRefresh.requestRefresh()`, invalidate/refresh active `PagedGridPilotService` view (and `BookService.refreshBooks()` only if legacy `books` was already loaded), and refresh `LibraryHealthService` + `BookdropFileService`.
* **Regression & Side-Effect Check:**
  Guard catalog resync in `ConnectionRecoveryService` so brief `< 5s` tab switches don't cause visible grid flicker (only resync catalog on actual STOMP reconnect `connected$.pipe(skip(1))` or `online` / long hidden threshold, e.g. > 30–60s).
* **Suggested Verification:**
  Unit test `AppComponent` sending malformed JSON (`"{bad"`) followed by valid JSON on `/user/queue/book-update` and asserting the valid update is still processed; verify `stompService.activate()` is called once during bootstrap.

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

## 4. Areas Verified Clean (No Issues Found)

* `fable-ui/src/app/core/security/network-retry.interceptor.ts` — checked for unsafe mutation retries and retry storms; confirmed safe because retries are strictly limited to `GET`/`HEAD`, exclude `/api/v1/auth/`, cap at 2 retries with jitter (`600ms`, `1800ms`), and only fire on `isTransientNetworkError` (`0, 502, 503, 504`).
* `fable-ui/src/app/core/util/network-error.util.ts` — confirmed fail-closed design: only `HttpErrorResponse` with status `0`, `502`, `503`, `504` returns `true`; `401`/`403`/`500` and generic `Error` return `false`.
* `fable-ui/src/app/core/security/secure-src.directive.ts` — checked for blob URL and HTTP subscription leaks; confirmed safe because `cleanup()` both unsubscribes in-flight requests and calls `URL.revokeObjectURL(this.currentUrl)` on input change and `ngOnDestroy`.
* `fable-ui/src/app/shared/service/sse-stream.service.ts` — checked for stream/abort leaks and duplicate terminal emissions; confirmed safe because teardown aborts `AbortController`, guards `finished`/`aborted`/`subscriber.closed`, and validates content-type + HTTP status.
* `fable-ui/src/app/shared/websocket/rx-stomp.config.ts` — checked reconnect backoff & fresh-token header injection; confirmed safe with exponential backoff (`2s` -> `30s`), `heartbeatToleranceMultiplier: 2.5`, and async `beforeConnect` refreshing expired access tokens before STOMP handshake.
* `fable-ui/src/app/shared/service/ai-panel-scan-progress.service.ts` & `ai-search-scan-progress.service.ts` — checked disconnect grace timers and `reconcileWithServer()`; confirmed safe (30s grace timer cleared on reconnect, clean error suppression on transient reconcile failures).
* `fable-ui/src/app/shared/directives/long-press.directive.ts` & `touch-swipe.directive.ts` — checked listener cleanup and passive flags; confirmed safe (`{ passive: true }` on touch listeners, matching `removeEventListener` + `clearTimeout` in `ngOnDestroy`).
* `fable-ui/src/app/shared/service/scroll-lock.service.ts` & `local-storage.service.ts` — checked reference counting and storage quota/private-mode exception safety; confirmed safe.
* `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.html#L16-L24` (`<p-popover #mobileSidebarPop><app-sidebar>`) — verified against `node_modules/primeng/fesm2022/primeng-popover.mjs` (`render = false` until opened), confirming `<app-sidebar>` inside the mobile popover is **not** eagerly mounted on desktop.
* `fable-ui/src/app/core/config/transloco-loader.ts` — checked non-English language bundling; confirmed all 18 non-English locales use dynamic `import(...)` chunks (`LAZY_LANG_LOADERS`) and are not bundled into initial JS (only `en` is inline).

---

## 5. Deferred / Out-of-Scope Observations

* **Hardcoded book ID `1` in `BookCoverService.fetchBookCovers()`** (`fable-ui/src/app/shared/services/book-cover.service.ts#L28`): posts to `${this.baseUrl}/1/metadata/covers` regardless of which book is being edited — `→ Hand off to Chunk 08` (verify backend controller / metadata cover search workflow).
* **Debug `console.log` statements & full-library `refreshBooks()` on sidebar drag-drop** (`fable-ui/src/app/shared/layout/component/layout-menu/app.menuitem.component.ts#L540-L579`): `onDrop` leaves verbose `console.log('[OnDrop Menuitem] ...')` calls and invokes `bookService.refreshBooks()` (loading the entire catalog via `GET /api/v1/books`) after every shelf/media-type drop — `→ Hand off to Chunk 08`.
* **Heavy `chart.js` / `ngx-extended-pdf-viewer` / `foliate-js` usage** confirmed cleanly isolated to lazy-loaded routes (`stats.routes.ts` and `readers/*`) — runtime memory/performance inside readers belongs to `→ Chunk 09`.
* **Mobile/tablet popover dismissal & Phone Mode lock verification** (`AppTopBarComponent` popovers, `MobileBackNavigationService`, `TieredMenuViewportService`, `MobileUxService`) — `→ Hand off to Chunk 10` for deep touch/a11y/i18n review (all fixes recommended in this report preserve Phone Mode `layoutMode === 'phone'` / `body.layout-phone` behavior intact).
