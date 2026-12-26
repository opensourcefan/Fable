# Audit Report — Chunk 10: Mobile, Tablet, Responsive UX, Accessibility & i18n

* **Cycle ID:** `2026-12-26-v4.17.4`
* **Date:** `2026-12-26`
* **App Version / Commit:** `v4.17.4 / 61408234c`
* **Auditor Model:** Research Subagent (Chunk 10 Auditor)
* **Scope Inspected:**
  * `fable-ui/src/app/core/services/mobile-ux.service.ts`, `tablet-navigation-gestures.service.ts`
  * `fable-ui/src/app/shared/service/mobile-back-navigation.service.ts` (+ `.spec.ts`), `tiered-menu-viewport.service.ts`, `ui-preferences.service.ts`, `scroll-lock.service.ts`
  * `fable-ui/src/app/shared/services/dialog-launcher.service.ts`
  * `fable-ui/src/app/shared/util/overlay-dismiss.util.ts`, `visual-viewport.util.ts`, `fullscreen.util.ts`, `search-overlay-focus.util.ts`
  * `fable-ui/src/styles.scss`, `fable-ui/src/index.html`, `fable-ui/src/main.ts`, `fable-ui/package.json`
  * `fable-ui/src/assets/layout/styles/global.scss`, `layout/_main.scss`, `layout/_topbar.scss`, `layout/_responsive.scss`, `layout/_mobile-layout.scss`, `layout/_menu.scss`, `layout/_content.scss`, `fable-ui/src/app/shared/styles/_icon-rail.scss`
  * `fable-ui/src/app/shared/layout/component/` (`app.layout.*`, `app.topbar.*`, `app.sidebar.*`, `app.menu.*`, `toolbar-editor.component.ts`, `theme-configurator.*`), `kiosk-actions-sheet.component.ts`, `unified-notification-popover-component.html`
  * `fable-ui/src/app/features/book/components/book-browser/` (`book-browser.component.*`, `book-filter/*`, `multi-sort-popover/*`, `directory-mobile-panel/*`, `book-searcher/*`), `author-browser/*`, `series-browser/*`
  * `fable-ui/src/app/core/config/transloco-loader.ts`, `language-initializer.ts`, and programmatic verification of all `5,569` static i18n references across `fable-ui/src/app/` against all `39` JSON files (`5,476` keys) in `fable-ui/src/i18n/en/`
  * `.agent/AGENTS.md` compliance across all `16` `<p-popover>` instances, popup `<p-menu>`/`<p-tieredmenu>` bindings against `primeng@21.1.9`, and ancestor `overflow` clipping traces

---

## 1. Executive Summary

* **Overall Health Rating:** `Needs Attention`
* **Findings Breakdown:** `P0: 0 | P1: 5 | P2: 6 | P3: 2` *(13 total findings)*
* **High-Leverage Quick Wins (`⚡ QUICK WIN`):** `9`
* **Top 3 Takeaways:**
  1. **Critical Viewport Zoom Lock Regression on Every Boot (Including Phone Mode):** `AppTopBarComponent`'s constructor synchronously calls `syncFullscreenState()` twice (`L205` and `L420`), invoking `resetBrowserPageZoom()` twice in the same frame; the second call captures the first call's temporary `maximum-scale=1, user-scalable=no` meta attribute as its `restoreTo` value and permanently disables pinch-to-zoom across the entire app on every page load (violating WCAG 2.1 SC 1.4.4 and `visual-viewport.util.ts`'s own Phone Mode scalability guarantee).
  2. **Two Core Features Completely Broken on Desktop/Tablet Chrome:** (a) `<app-theme-configurator>` is rendered inline inside `.topbar-desktop-items` which sets `overflow-y: hidden` via `@include icon-rail`, clipping the entire color-picker popup to invisibility; (b) in Tablet Mode (`body.layout-tablet`), clicking the visible Directory Explorer folder icon hides the entire book grid behind `"Select a folder to view assets"` while `.layout-dir-panel` is forced `display: none` and `#mobileDirPop` is not rendered.
  3. **Lifecycle, Back-Nav, and i18n Gaps:** Opening/closing any reader permanently kills `TabletNavigationGesturesService`'s RxJS subscriptions (re-adding to a closed `Subscription`), `AppTopBarComponent` invokes `window.history.back()` mid-navigation when closing Mobile Search or Notifications on `NavigationStart`, and programmatic i18n auditing caught `7` missing English keys rendering raw key strings to users (5 hidden behind truthy `|| 'fallback'` guards).

---

## 2. Top "Little Changes → Huge Wins" (`⚡ QUICK WIN`)

| ID | Title | Location (`file:line`) | Effort | Risk | Tradeoff | Expected Payoff |
| :--- | :--- | :--- | :---: | :---: | :---: | :--- |
| `C10-QW1` | Prevent `resetBrowserPageZoom()` from capturing `READER_LOCKED_VIEWPORT_CONTENT` & remove duplicate `syncFullscreenState()` on boot | `visual-viewport.util.ts:43`, `app.topbar.component.ts:205,420` | S | Low | Tradeoff | Restores pinch-to-zoom accessibility across all modes (including Phone Mode) on every page load and fullscreen toggle. |
| `C10-QW2` | Wrap `<app-theme-configurator>` in `<p-popover appendTo="body">` (with close button) | `app.topbar.component.html:245`, `_topbar.scss:179` | S | Low | Pure Win | Unclips the completely invisible Theme Configurator on Desktop/Tablet and fixes bottom-header off-screen placement. |
| `C10-QW3` | Switch Directory Explorer to `#mobileDirPop` for `isMobileOrTablet` (instead of Phone-only `isMobile`) | `book-browser.component.ts:480`, `book-browser.component.html:97` | S | Low | Pure Win | Fixes completely broken Directory Explorer in Tablet Mode where tapping the folder icon blanks the book grid. |
| `C10-QW4` | Re-create `this.sub` in `TabletNavigationGesturesService.start()` and separate `touchcancel` from `onTouchEnd` | `tablet-navigation-gestures.service.ts:174,200` | S | Low | Pure Win | Stops tablet gestures from dying after every reader round-trip, prevents Phone Mode leakage, and stops OS 3-finger cancels from opening Kiosk sheet. |
| `C10-QW5` | Pass `release(false)` on `NavigationStart` for Mobile Search & Notifications + release `mobileNotificationBackHandle` in `ngOnDestroy` | `app.topbar.component.ts:415,497,629` | S | Low | Pure Win | Stops Phone Mode back-navigation race from reverting search-result and notification clicks, and eliminates a stuck back-stack handle. |
| `C10-QW6` | Add the 7 missing English i18n keys to `en/*.json` | `en/author-browser.json`, `en/book.json`, `en/notebook.json`, `en/common.json` | S | Low | Pure Win | Eliminates all 7 raw i18n key strings (`book.aiSearch.searching`, `notebook.deleteSuccess`, `common.warning`, etc.) across all 19 languages. |
| `C10-QW7` | Extend mobile/tablet popover styles to `body.layout-tablet` (beyond `@media (max-width: 991px)`) & remove invalid global `::ng-deep` | `_topbar.scss:57,396,443,464` | S | Low | Pure Win | Fixes unpinned/unbounded sidebar & filter popovers on 992–1024px tablets and forced Tablet Mode (including `header-bottom`). |
| `C10-QW8` | Guard `AppTopBarComponent` document dismiss listeners (only active when indicator visible, ignore pill clicks, run outside `NgZone`) | `app.topbar.component.ts:971-994` | S | Low | Pure Win | Stops Tablet status pills from vanishing on `touchstart` before opening logs, and eliminates full-app CD on every tap/click/Enter. |
| `C10-QW9` | Sync `document.documentElement.lang` with Transloco & add `aria-label` to topbar icon-only buttons | `language-initializer.ts:31`, `app.topbar.component.ts:724`, `app.topbar.component.html` | S | Low | Pure Win | Fixes WCAG Level A page-language and accessible-name blockers across all 19 locales with zero visual/layout impact. |

### 2b. Speed, Usability & Access Tradeoff Callouts

| Finding ID | Tradeoff Verdict | What Fixing Might Cost (Speed / Clicks / Clutter / Access) | Recommended Sweet Spot / Worthy Sacrifice? |
| :--- | :---: | :--- | :--- |
| `C10-01` | `Tradeoff — Worth Weighing` | Restoring browser pinch-to-zoom outside readers means touch/tablet users who prefer a rigid, locked-chrome native-app feel can accidentally pinch-zoom the library grid or topbar (readers themselves remain zoom-locked via `acquireReaderZoomLock()`). | **Fix the race bug; keep zoom-lock intentional.** Never rely on an accidental double-call race that silently breaks Phone Mode scalability and WCAG 1.4.4. If locked non-reader chrome is desired on touch kiosks, expose it as an explicit opt-in preference rather than a boot bug. |
| `C10-08` | `Tradeoff — Worth Weighing` | Adding dedicated header bars with `X` close buttons across all 9 popovers would add vertical clutter on compact desktop mouse popovers (`#sortPopover`, `#columnPopover`, `#filterPopover`, `#sectionVisibilityPop`) where clicking outside or pressing `Esc` is already effortless. | **Split the fix:** Immediately apply the zero-cost `#langMenuMobile` `appendTo="body"` + auto-close fix. For shared popovers, place a compact inline `X` icon inside the *existing* header row (zero extra height) or render added close buttons only in `isMobileOrTablet` without touching Phone Mode layout geometry. |
| `C10-10` | `Pure Win` *(Low-urgency for EN-only non-SR)* | Zero speed, click, or visual clutter cost — completely invisible to sighted English-only LAN users (who only notice the Space-key filter toggle). | **Zero-cost win** (`C10-QW9`). Safe to apply anytime with zero downside, though easy to schedule after visible UX bugs if an English-only single-admin prioritizes visual fixes first. |
| `C10-12` | `Worthy Sacrifice / Optional` | Replacing `matchMedia` with `MobileUxService` changes dialog sizing for users who force `desktop` mode on narrow viewports (producing smaller desktop-sized dialogs instead of fullscreen sheets), while default `auto` users see almost no difference. | **Take the `onDestroy` scroll-lock guard only** (tiny zero-cost safety net); changing `matchMedia` dialog sizing for forced modes is optional polish. |
| `C10-13` | `Worthy Sacrifice / Optional` | Extracting hardcoded English chrome strings into 19 locale JSON files adds maintenance overhead with zero visible benefit for English-only deployments; the `.read-btn`/`.info-btn` desktop mousedown jump lasts only a single press frame. | **Optional polish.** Worthy sacrifice for English-only LAN installs; apply the 2-line CSS `:active` fix opportunistically and extract i18n strings only when prioritizing non-English parity. |

---

## 3. Detailed Findings

### `[C10-01]` Double `resetBrowserPageZoom()` on Every Page Load & Fullscreen Toggle Permanently Locks Viewport Meta to `user-scalable=no` (All Modes, Including Phone Mode)
* **Severity:** `P1` *(Critical Brokenness — affects Phone Mode as well as Tablet/Desktop)*
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C10-QW1`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/shared/util/visual-viewport.util.ts#L43-L58`
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.ts#L205`, `#L420`, `#L526`, `#L1279-L1285`
  * `fable-ui/src/app/shared/components/kiosk-actions-sheet/kiosk-actions-sheet.component.ts#L101-L108`
* **What the User Actually Sees / Feels:**
  On phones and tablets, trying to pinch-zoom in on small book metadata, table rows, or settings pages does nothing from the moment the app loads — browser zoom is silently locked off even though the app is not inside a reader.
* **Speed / Usability / Access Tradeoff:**
  Zero speed cost (removes a redundant forced layout reflow `offsetHeight` on boot) and restores Phone Mode's documented scalable-viewport contract while preserving the Phone Mode Lock. **Touch-UX tradeoff:** touch/tablet users who like a rigid, native-app feel outside readers may prefer locked chrome so stray two-finger touches cannot accidentally zoom the grid/topbar (note that actual readers still hold `acquireReaderZoomLock()` independently). Fixing the race bug is still the right call because an accidental boot race should not silently break WCAG 1.4.4; locked non-reader chrome, if wanted, should be an explicit opt-in setting.
* **Evidence & Failure Mechanism:**
  1. `index.html#L8` boots with `<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">`.
  2. In `AppTopBarComponent.constructor()`, `this.syncFullscreenState()` is called **twice synchronously** — at `L205` and again at `L420`. Each call invokes `clearFullscreenTransientPointerUi()` (`fullscreen.util.ts#L70-L73`), which calls `resetBrowserPageZoom()` (`visual-viewport.util.ts#L43-L58`):
     ```ts
     const restoreTo = readerZoomLockCount > 0
       ? READER_LOCKED_VIEWPORT_CONTENT
       : (savedViewportContent ?? meta.getAttribute('content') ?? DEFAULT_VIEWPORT_CONTENT);
     meta.setAttribute('content', READER_LOCKED_VIEWPORT_CONTENT);
     void doc.documentElement.offsetHeight;
     requestAnimationFrame(() => {
       meta.setAttribute('content', restoreTo);
     });
     ```
  3. **Call #1 (`L205`):** `readerZoomLockCount === 0`, `savedViewportContent === null`. Reads `meta.getAttribute('content')` (`DEFAULT_VIEWPORT_CONTENT`), mutates `<meta>` synchronously to `READER_LOCKED_VIEWPORT_CONTENT` (`width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no, viewport-fit=cover`), and schedules `rAF #1` to restore `DEFAULT_VIEWPORT_CONTENT`.
  4. **Call #2 (`L420`, same synchronous turn before `rAF #1` runs):** `readerZoomLockCount === 0`, `savedViewportContent === null`. Reads `meta.getAttribute('content')` — **which is now `READER_LOCKED_VIEWPORT_CONTENT` set by Call #1!** It captures `restoreTo = READER_LOCKED_VIEWPORT_CONTENT` and schedules `rAF #2`.
  5. On the next animation frame, `rAF #1` sets `DEFAULT_VIEWPORT_CONTENT`, and `rAF #2` immediately overwrites `<meta name="viewport">` with `READER_LOCKED_VIEWPORT_CONTENT` (`maximum-scale=1, user-scalable=no`) **permanently**.
  6. The exact same same-frame double-call race also triggers on every fullscreen toggle: `AppTopBarComponent.toggleFullscreen()` (`L526`) calls `syncFullscreenState()` in `.finally()` in the same frame that `fullscreenchange` fires `onFullscreenChange -> syncFullscreenState()`, and `KioskActionsSheetComponent.onToggleFullscreen()` (`L102`) similarly calls `clearFullscreenTransientPointerUi()` in `.finally()`.
* **User / Live-App Impact:**
  Pinch-to-zoom is permanently disabled (`maximum-scale=1, user-scalable=no`) across the entire app from initial load for **every user on every device**, directly violating WCAG 2.1 SC 1.4.4 (Resize Text — Level AA) and `visual-viewport.util.ts`'s explicit Phone Mode contract (`L9`: *"Phone Mode must not acquire the reader zoom lock (viewport meta stays a11y-scalable)"*).
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `visual-viewport.util.ts`, track a module-level `pendingResetRafId: number | null` (cancelling any prior rAF before scheduling a new one), and when computing `restoreTo`, never treat `READER_LOCKED_VIEWPORT_CONTENT` as a valid scalable baseline (`const current = meta.getAttribute('content'); const scalableBaseline = current && current !== READER_LOCKED_VIEWPORT_CONTENT ? current : DEFAULT_VIEWPORT_CONTENT;`).
  2. In `AppTopBarComponent`, remove the duplicate `this.syncFullscreenState()` call (`L205`), and only invoke `clearFullscreenTransientPointerUi()` when `isFullscreen` actually transitions (not on initial constructor mount).
* **Regression & Side-Effect Check:**
  * **Phone Mode Lock:** Pure JS/meta-tag restoration — zero Phone Mode CSS/layout modifications; restores the explicitly documented Phone Mode scalable-viewport invariant.
  * Verify tablet/desktop-touch readers (`cbx-reader`, `pdf-reader`, `ebook-reader`) still keep `READER_LOCKED_VIEWPORT_CONTENT` while `readerZoomLockCount > 0`.
* **Suggested Verification:**
  Add a unit test in `visual-viewport.util.spec.ts` calling `resetBrowserPageZoom()` twice back-to-back before flushing `requestAnimationFrame` and asserting `meta.getAttribute('content') === DEFAULT_VIEWPORT_CONTENT`; verify live in DevTools Elements panel after loading `/all-books` that `<meta name="viewport">` does not contain `user-scalable=no`.

---

### `[C10-02]` Topbar Theme Configurator (`<app-theme-configurator>`) Completely Clipped to Invisible by `.topbar-desktop-items` `overflow-y: hidden` (Desktop & Tablet) & Off-Screen Under `body.header-bottom`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C10-QW2`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.html#L118`, `#L245-L257`
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.scss#L550-L570`
  * `fable-ui/src/app/shared/styles/_icon-rail.scss#L12-L17`
  * `fable-ui/src/assets/layout/styles/layout/_topbar.scss#L179-L189`
  * `fable-ui/src/app/shared/layout/component/theme-configurator/theme-configurator.component.ts#L26-L28`
* **What the User Actually Sees / Feels:**
  On Desktop and Tablet, clicking the topbar Palette icon appears to do nothing at all (or shows a tiny 4px sliver under the icon) because the entire color-picker popup is clipped inside the topbar or pushed off the bottom of the screen when bottom-header mode is active.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win** — zero speed, click, or clutter cost. Teleporting the theme picker via `<p-popover appendTo="body">` restores a completely broken control on Desktop/Tablet, auto-flips cleanly in bottom-header mode, and leaves Phone Mode completely untouched.
* **Evidence & Failure Mechanism:**
  1. `<app-theme-configurator>` is rendered directly inside `<li class="topbar-item-relative">` (`app.topbar.component.html#L245-L257`) inside `<ul class="topbar-items topbar-desktop-items">` (`L118`), toggled via `pStyleClass="@next"` rather than a body-teleported `<p-popover>`.
  2. `ThemeConfiguratorComponent` sets `host: { class: 'config-panel hidden' }`, which `_topbar.scss#L179-L189` styles as `position: absolute; top: calc(100% + 4px); inset-inline-end: 0; width: 18rem;` relative to `<li class="topbar-item-relative">`.
  3. At `@media (min-width: 768px)`, `.topbar-desktop-items` (`app.topbar.component.scss#L568`) includes `@include icon-rail.icon-rail($scroll-padding: 8px)`, which sets `overflow-x: auto; overflow-y: hidden;` (`_icon-rail.scss#L14-L15`) on the `3.85rem`-tall topbar strip.
  4. Because `.topbar-desktop-items` is an `overflow-y: hidden` ancestor of the containing block (`<li class="topbar-item-relative">`), the entire `.config-panel` dropdown below the `2.5rem` palette button is clipped to ~0–6px visible (completely unusable).
  5. Additionally, in Tablet Mode with `body.header-bottom` enabled (`tabletHeaderPosition === 'bottom'`), `top: calc(100% + 4px)` positions `.config-panel` **below the bottom edge of the viewport**, and the panel has no explicit close (`X`) button (`.agent/AGENTS.md` §1 & §2 violation).
* **User / Live-App Impact:**
  Clicking the Palette icon in the topbar on Desktop or Tablet produces no visible theme picker (clipped inside the topbar).
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Wrap `<app-theme-configurator>` inside `<p-popover #themePopover [dismissable]="true" appendTo="body">` (matching `#notificationPopover` and `#toolbarEditorPop`), trigger via `(click)="themePopover.toggle($event)"`, remove the `config-panel hidden` absolute-positioning host classes, and add a small header row with an explicit close (`X`) button.
* **Regression & Side-Effect Check:**
  * **Phone Mode Lock:** `.topbar-desktop-items` is `display: none` under `body.layout-phone`; Phone Mode is completely unaffected.
  * Verify `live-notification-box.component.ts` (which also uses `class: 'config-panel'`) is unaffected by keeping its styles or scoping `.config-panel` appropriately.
  * Verify `p-popover` auto-flips upward cleanly under Tablet `body.header-bottom`.
* **Suggested Verification:**
  Click the topbar palette icon in Desktop (`1440×900`), Tablet top-header (`1024×768`), and Tablet bottom-header (`body.layout-tablet.header-bottom`) and confirm the full Primary/Surface color picker renders above all chrome and closes via both outside click and `X` button.

---

### `[C10-03]` Directory Explorer Completely Broken in Tablet Mode: Tapping Folder Icon Hides Book Grid While Directory Panel Is `display: none`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C10-QW3`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L395-L401`, `#L467-L497`
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.html#L8-L30`, `#L97-L111`, `#L832-L847`
  * `fable-ui/src/assets/layout/styles/layout/_menu.scss#L24-L50`
  * `fable-ui/src/assets/layout/styles/layout/_topbar.scss#L464-L476`
* **What the User Actually Sees / Feels:**
  On a tablet, tapping the Folder icon in the book browser suddenly wipes out the entire book grid and replaces it with `"Select a folder to view assets"` — yet no folder panel ever appears on screen to select from.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win** — zero speed, click-count, or visual-clutter tradeoff. Reusing `#mobileDirPop` for `isMobileOrTablet` turns a dead-end blank screen into a working Tablet Directory Explorer while keeping Phone Mode 100% unchanged.
* **Evidence & Failure Mechanism:**
  1. In `BookBrowserComponent`, `isMobile` returns `this.mobileUx.isPhone` (`L395`), while `showFilterAsPopover` returns `this.mobileUx.isMobileOrTablet` (`L399`).
  2. `canShowDirectoryExplorer` (`L479-L487`) only checks `if (this.isMobile || !this.entityType) return false;`, so in **Tablet Mode** (`isTablet === true`, `isPhone === false`), `canShowDirectoryExplorer` is **`true`**.
  3. Consequently, `book-browser.component.html#L8` renders the desktop Directory Explorer button (`(click)="dirPanelService.toggle()"`), while `L97` (`@if (isMobile && canShowDirectoryExplorerOnMobile)`) **suppresses** `#mobileDirPop`.
  4. When a tablet user taps the visible Folder button, `dirPanelService.isVisible` becomes `true`, making `isWaitingForDirectorySelection` (`L467`) evaluate to `true` — which hides the entire book grid/table (`L846`) and displays `"Select a folder to view assets"` (`L832-L838`).
  5. Meanwhile, `_menu.scss#L47-L49` explicitly hides `.layout-dir-panel` with `body.layout-tablet & { display: none; }`!
* **User / Live-App Impact:**
  On every tablet (`768px–1024px` in `auto`, portrait `auto-shape`, or forced `tablet`), the Directory Explorer is 100% unusable: tapping the folder button blanks the book library with a prompt to select from a hidden panel.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Align the Directory Explorer switch with `showFilterAsPopover` (`this.mobileUx.isMobileOrTablet`): gate `canShowDirectoryExplorer` (desktop docked panel) on `!this.mobileUx.isMobileOrTablet`, render `#mobileDirPop` when `this.mobileUx.isMobileOrTablet && canShowDirectoryExplorerOnMobile`, and extend `.dir-mobile-panel-popover` positioning in `_topbar.scss` to `body.layout-tablet` (see `C10-07`).
* **Regression & Side-Effect Check:**
  * **Phone Mode Lock:** For `isPhone === true`, `isMobileOrTablet` is already `true` and `canShowDirectoryExplorer` is already `false`; Phone Mode behavior and layout remain 100% identical.
  * Ensure switching from Desktop to Tablet while `dirPanelService.isVisible === true` does not leave `isWaitingForDirectorySelection` stuck (`canShowDirectoryExplorer` returning `false` automatically clears it).
* **Suggested Verification:**
  In Tablet Mode (`body.layout-tablet`, both `820×1180` portrait and `1024×768` landscape), tap the Folder button in Book Browser and verify `DirectoryMobilePanelComponent` opens with its explicit `X` close button, selecting a folder filters books and auto-closes the popover, and the book grid never disappears into an unrecoverable prompt.

---

### `[C10-04]` `TabletNavigationGesturesService` Permanently Dies After First Reader Round-Trip & Opens Kiosk Sheet on Cancelled Touches
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C10-QW4`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/core/services/tablet-navigation-gestures.service.ts#L42`, `#L150-L220`
  * `fable-ui/src/app/shared/layout/component/layout-main/app.layout.component.ts#L71`, `#L168`
  * `fable-ui/src/app/app.routes.ts#L35-L85`
* **What the User Actually Sees / Feels:**
  On a tablet with navigation gestures enabled, opening any book and returning to the library silently breaks gesture toggles and mode switches (even switching into Phone Mode leaves tablet gestures stuck on) until a full page refresh; taking an OS 3-finger screenshot or swipe can unexpectedly pop up the Kiosk Actions sheet.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win** — zero speed, visual, or interaction cost. Fixes broken lifecycle cleanup, stops phantom Kiosk sheet popups, and reinforces Phone Mode isolation without altering Phone Mode UI.
* **Evidence & Failure Mechanism:**
  1. **Closed `Subscription` bug:** `TabletNavigationGesturesService` is `providedIn: 'root'` with `private sub = new Subscription()` (`L42`). In `app.routes.ts`, all four readers (`pdf-reader`, `ebook-reader`, `cbx-reader`, `audiobook-player`, `L66-L85`) are sibling routes outside `AppLayoutComponent`. Opening any book destroys `AppLayoutComponent`, whose `ngOnDestroy()` (`L168`) calls `this.tabletNavGestures.ngOnDestroy()`, calling `this.sub.unsubscribe()` (`L207`). In RxJS 7, an unsubscribed `Subscription` stays permanently `closed === true`. When the user exits the reader and `AppLayoutComponent.ngOnInit()` calls `this.tabletNavGestures.start()` (`L71`), `this.sub.add(...)` (`L179`, `L188`) **synchronously unsubscribes** both new subscriptions immediately!
  2. After a single reader visit, `TabletNavigationGesturesService` stops reacting to `tabletNavGestures$` preference changes, `breakpoint$` resizes, `layoutMode$` changes, and `router.events`. Critically, if a user subsequently switches to **Phone Mode** (`layoutMode = 'phone'`), `syncEnabled()` never runs — leaving `this.enabled === true` and `body.tablet-nav-gestures` active in Phone Mode!
  3. **Cancelled-touch false trigger:** `L200` binds `document.addEventListener('touchcancel', this.onTouchEnd, {passive: true})`. When the OS intercepts a 3-finger gesture (e.g. Android/iPadOS/ChromeOS 3-finger screenshot or window switch), `touchcancel` fires with `event.touches.length === 0` while `threeFingerActive === true` and `duration <= 450ms`, causing `onTouchEnd` (`L150-L166`) to falsely invoke `this.openKioskSheet()`.
* **User / Live-App Impact:**
  On touch tablets with `tabletNavGestures` enabled, opening and closing any book breaks preference toggling and breakpoint/Phone-Mode deactivation until full page reload; OS-intercepted 3-finger gestures spuriously pop up the Kiosk Actions dialog.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Replace `ngOnDestroy()` calls from `AppLayoutComponent` with an explicit `stop()` method on `TabletNavigationGesturesService` (called by `ngOnDestroy()` as well), guard `start()` against duplicate listeners, and re-initialize `this.sub = new Subscription()` in `start()`.
  2. Bind `touchcancel` to a dedicated `onTouchCancel` handler that simply resets `this.threeFingerActive = false; this.threeFingerOriginById.clear();` without opening the kiosk sheet.
* **Regression & Side-Effect Check:**
  * **Phone Mode Lock:** Restores the hard-disable guarantee in Phone Mode after reader visits without modifying Phone Mode UI.
  * Verify `app.layout.component.spec.ts` / `tablet-navigation-gestures.service.spec.ts` lifecycle expectations.
* **Suggested Verification:**
  Add unit tests in `tablet-navigation-gestures.service.spec.ts`: (a) `start()` -> `stop()` -> `start()` still reacts when `layoutMode$` changes to `'phone'` (setting `isEnabled === false` and removing `body.tablet-nav-gestures`); (b) dispatching `touchstart` (3 touches) followed by `touchcancel` (0 touches) does NOT open `KioskActionsSheetComponent`.

---

### `[C10-05]` Mobile Back-Navigation Race Reverts Route Navigation From Mobile Search & Notifications Popover, and Leaks `mobileNotificationBackHandle`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C10-QW5`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.ts#L411-L444`, `#L484-L499`, `#L581-L598`, `#L629-L643`
  * `fable-ui/src/app/shared/service/mobile-back-navigation.service.ts#L85-L115`
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.ts#L384-L393`, `#L831-L842`
* **What the User Actually Sees / Feels:**
  In Phone Mode, tapping a book inside the Mobile Search modal or tapping a link inside the Notifications popover briefly starts opening the target page and then snaps right back to where you were; closing a view with Notifications open can also cause the next OS Back press to be eaten by a stale handler.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win** — zero speed, clutter, or click-count cost. Makes mobile search and notification taps land reliably on the first tap while strictly preserving the Phone Mode Lock (TS history-stack logic only, no CSS/layout changes).
* **Evidence & Failure Mechanism:**
  1. **Mobile Search navigation reversion (`app.topbar.component.ts#L415`, `#L491-L499`):** When `isMobileInteractionMode` is true, `openMobileSearch()` registers `mobileSearchBackHandle` (calling `window.history.pushState`). When the user taps a search result, `BookSearcherComponent.onBookClick()` (`book-searcher.component.ts#L176-L187`) calls `this.router.navigate(['/book', book.id], ...)`. Angular emits `NavigationStart`, and `AppTopBarComponent` (`L415`) calls `this.closeMobileSearch()`, which executes `this.mobileSearchBackHandle?.release()` **with default `removeHistoryEntry = true`** (`L497`). That fires `window.history.back()` asynchronously during navigation; Angular Router's own `PlatformLocation` `popstate` listener is NOT suppressed by `MobileBackNavigationService.ignoreNextPopstateCount`, so the browser pops back to the prior URL and cancels/reverts navigation to `/book/:id`.
  2. **Notifications popover reversion & leaked handle (`app.topbar.component.ts#L423-L444`, `#L581-L598`, `#L629-L643`):** `closeMobileTopbarPopoversForNavigation()` explicitly calls `release(false)` on `mobileSidebarBackHandle`, `mobileDirectoryBackHandle`, and `mobileOverflowBackHandle` before calling `.hide()`, but **omits `mobileNotificationBackHandle`**. Because PrimeNG `Popover.hide()` emits `(onHide)` asynchronously after leave animation, `onNotificationPopoverHide()` calls `this.mobileNotificationBackHandle?.release()` (`removeHistoryEntry = true` -> `window.history.back()` mid-navigation). Furthermore, `mobileNotificationBackHandle` is omitted in `ngOnDestroy()` (`L423-L444`), leaving a stale handler in `MobileBackNavigationService.stack` if `AppTopBarComponent` destroys while the popover is open (e.g. navigating to a reader or login).
  3. **Phantom history entry on non-top release (`mobile-back-navigation.service.ts#L85-L98`):** If Overlay A registers, Overlay B registers on top, and Overlay A closes programmatically first (`isTopEntry === false`), `releaseEntry()` splices Overlay A from `stack` without removing its pushed history entry — leaving a phantom history entry that swallows a subsequent OS Back press.
  4. **Book Browser popover navigation cleanup gaps (`book-browser.component.ts#L384-L393`, `#L831-L842`):** `#searchDropdown` never registers a back handle, and the `NavigationStart` cleanup (`L831`) exits early on Tablet (`if (!this.isMobile) return;`) and omits `this.mobileDirectoryPopoverOpen` (`L839`).
* **User / Live-App Impact:**
  In Phone Mode, selecting a book from the topbar Search modal or navigating via an item inside the Notifications popover can bounce the user right back to the previous page; destroying the topbar with Notifications open leaves a stuck back-navigation handler.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add an optional `removeHistoryEntry = true` parameter to `closeMobileSearch(removeHistoryEntry = true)` and pass `false` from the `NavigationStart` listener (`L415`).
  2. Release `this.mobileNotificationBackHandle?.release(false)` and null it in both `closeMobileTopbarPopoversForNavigation()` (before `.hide()`) and `ngOnDestroy()`.
  3. In `BookBrowserComponent`, include `this.mobileDirectoryPopoverOpen` in `L839`, run navigation auto-close for `isMobileOrTablet` (not just `isMobile`), and register a back handle for `#searchDropdown`.
* **Regression & Side-Effect Check:**
  * **Phone Mode Lock:** Pure TS history/lifecycle fix — zero Phone Mode CSS/layout changes.
  * Ensure tapping the explicit `X` button or mask in Mobile Search still calls `closeMobileSearch(true)` so manual dismissal cleanly pops the synthetic history state.
* **Suggested Verification:**
  Add Vitest unit tests verifying that `NavigationStart` while `mobileSearchVisible` or `notificationPopoverMobile` is open does NOT call `window.history.back()` and clears both back handles from `MobileBackNavigationService`; verify `ngOnDestroy()` releases `mobileNotificationBackHandle`.

---

### `[C10-06]` 7 Missing English i18n Keys Render Raw Key Strings to Users (Including 5 Broken `|| 'fallback'` Guards)
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C10-QW6`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/features/author-browser/components/author-detail/author-detail.component.html#L124` (`authorBrowser.detail.selected` missing in `fable-ui/src/i18n/en/author-browser.json`)
  * `fable-ui/src/app/features/book/components/ai-search-dialog/ai-search-dialog.component.html#L51` (`book.aiSearch.searching` missing in `fable-ui/src/i18n/en/book.json`)
  * `fable-ui/src/app/features/notebook/components/notebook/notebook.component.ts#L421`, `#L429`, `#L486`, `#L493` (`notebook.deleteSuccess`, `notebook.deleteError`, `notebook.updateSuccess`, `notebook.updateError` missing in `fable-ui/src/i18n/en/notebook.json`)
  * `fable-ui/src/app/features/settings/global-preferences/metadata-provider-settings/metadata-provider-settings.component.ts#L235` (`common.warning` missing in `fable-ui/src/i18n/en/common.json`)
* **What the User Actually Sees / Feels:**
  Users see ugly raw code keys in plain sight — e.g., `"3 authorBrowser.detail.selected"` in Author Detail selection counters, `"book.aiSearch.searching"` while AI search runs, `"notebook.deleteSuccess"` / `"notebook.updateSuccess"` in Notebook toasts, and `"common.warning"` in Metadata Provider settings toasts.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win** — zero speed, usability, or layout cost (7 tiny string additions to static JSON) and zero impact on Phone Mode Lock.
* **Evidence & Failure Mechanism:**
  Programmatically cross-checking all `5,569` static translation references across `fable-ui/src/app/` against all `5,476` keys in `fable-ui/src/i18n/en/*.json` verified 7 absent English keys:
  1. `author-detail.component.html#L124`: `<span class="selected-label">{{ t('selected') }}</span>` under `prefix: 'authorBrowser.detail'` — `author-browser.json` defines `footer.selected` (`"selected"`) but has no `detail.selected`.
  2. `ai-search-dialog.component.html#L51`: `<span>{{ t('searching') || 'Searching...' }}</span>` under `prefix: 'book.aiSearch'` — `book.json` (`aiSearch`) lacks `searching`.
  3. `notebook.component.ts#L421,429,486,493`: `this.t.translate('notebook.deleteSuccess') || 'Entry deleted successfully'` (and `deleteError`, `updateSuccess`, `updateError`) — none of these 4 keys exist in `en/notebook.json`.
  4. `metadata-provider-settings.component.ts#L235`: `summary: this.t.translate('common.warning')` — `en/common.json` has `error`, `success`, `info`, but no `warning`.

  Because Transloco returns the raw key path string when a translation key is missing — and non-empty strings are **truthy** in JavaScript — all five `|| '...'` fallback expressions never execute. Moreover, because `TranslocoInlineLoader` deep-merges every locale onto `EN_TRANSLATIONS` (`transloco-loader.ts#L98`), these 7 keys fail in all 19 languages.
* **User / Live-App Impact:**
  Users see literal raw developer keys (`"3 authorBrowser.detail.selected"`, `"book.aiSearch.searching"`, `"notebook.deleteSuccess"`, `"notebook.updateSuccess"`, `"common.warning"`) in live UI badges, loaders, and toasts.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add the 7 missing keys to the 4 English JSON files (`author-browser.json` -> `detail.selected: "selected"`, `book.json` -> `aiSearch.searching: "Searching..."`, `notebook.json` -> `deleteSuccess`/`deleteError`/`updateSuccess`/`updateError`, `common.json` -> `warning: "Warning"`), and remove the misleading `|| '...'` fallbacks.
* **Regression & Side-Effect Check:**
  Additive JSON entries only; zero behavioral or layout risk across all modes.
* **Suggested Verification:**
  Add a Vitest spec (or CI check) that parses template/TS static Transloco keys against `EN_TRANSLATIONS` and asserts 0 missing keys.

---

### `[C10-07]` Tablet Popover Geometry (`mobile-sidebar-popover`, `mobile-right-sidebar-popover`, `dir-mobile-panel-popover`) Breaks at `992px–1024px` & Forced Tablet Mode + Invalid Global `::ng-deep`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C10-QW7`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/assets/layout/styles/layout/_topbar.scss#L50-L73`, `#L396-L453`, `#L464-L476`
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.scss#L822-L853`
  * `fable-ui/src/app/shared/service/ui-preferences.service.ts#L84`
* **What the User Actually Sees / Feels:**
  On 1024px landscape tablets (or wider screens forced into Tablet Mode), opening the sidebar or filter popover drops an unpinned box that can overflow the screen or detach from the bottom bar (`header-bottom`), the topbar wastes ~220px showing the desktop logo next to the tablet menu trigger, and the filter drawer shows a double border with clipped height.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win** — pure CSS selector alignment with zero runtime/speed overhead and cleaner tablet chrome. Leaves `@media (max-width: 768px)` and `body.layout-phone` completely untouched (Phone Mode Lock preserved).
* **Evidence & Failure Mechanism:**
  1. `UiPreferencesService` defaults `tabletBreakpoint` to `1024` (`L84`), and users can also force `layoutMode === 'tablet'` at any width `> 991px` (e.g. 1280px tablet landscape). `app.topbar.component.scss#L822-L853` shows `.mobile-sidebar-trigger` and `.mobile-right-filter-trigger` for `:host-context(body.layout-tablet)`, and `BookBrowserComponent.showFilterAsPopover` (`L399`) is `true` for all tablet viewports.
  2. However, `_topbar.scss` gates the `position: fixed`, `top: 3.85rem`, `height: calc(100dvh - 3.85rem - env(safe-area-inset-bottom, 0px))`, `right: 0.5rem`, and nested `body.header-bottom &` rules for `.mobile-sidebar-popover` (`L58`), `.mobile-right-sidebar-popover` (`L397`), `.mobile-overflow-menu-popover` (`L440`), and `.dir-mobile-panel-popover` (`L465`) **exclusively inside `@media (max-width: 991px)`** — omitting `body.layout-tablet`!
  3. At `992px–1024px` (standard iPad/tablet landscape in default `auto` mode) or forced Tablet Mode `> 991px`, those popovers lose fixed viewport height, right-edge pinning, and bottom-header docking (`body.header-bottom`). Similarly, `.layout-topbar-logo` (`L50`) is only hidden at `@media (max-width: 991px)`, so at `992px–1024px` it appears alongside `.mobile-sidebar-trigger`, consuming ~220px of topbar space.
  4. In addition, `_topbar.scss#L443` contains `::ng-deep .book-filter-container { height: 100% !important; max-height: 100% !important; border: none !important; }`. Because `_topbar.scss` is imported via global `styles.scss`, Angular's ViewEncapsulation compiler does **not** strip `::ng-deep` — it is emitted verbatim into the CSS bundle and ignored by all browsers, leaving `.book-filter-container` constrained by its own `max-height: calc(100dvh - 6.1rem)` and `border: 1px solid`.
* **User / Live-App Impact:**
  On 1024px landscape tablets and forced Tablet Mode (`> 991px`), the sidebar and filter popovers open unconstrained (overflowing the viewport or failing to dock above the bottom bar in `header-bottom` mode), and the filter popover renders an unwanted inner border and mismatched height.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Extract the `@media (max-width: 991px)` positioning rules for `.mobile-sidebar-popover`, `.mobile-right-sidebar-popover`, and `.dir-mobile-panel-popover` into a SCSS mixin applied to both `@media (max-width: 991px)` and `body.layout-tablet &` (mirroring `_responsive.scss#L106-L115`), and hide `.layout-topbar-logo` under `body.layout-tablet`.
  2. Remove the invalid `::ng-deep` keyword from `_topbar.scss#L443` so `.mobile-right-sidebar-popover .p-popover-content app-book-filter .book-filter-container` actually matches in global CSS.
* **Regression & Side-Effect Check:**
  * **Phone Mode Lock:** Leave `@media (max-width: 768px)` and `body.layout-phone` rules completely untouched; only add `body.layout-tablet` selectors and fix the broken global `::ng-deep`.
* **Suggested Verification:**
  Inspect computed styles of `.mobile-sidebar-popover` and `.mobile-right-sidebar-popover` at `1024×768` (`auto` mode) and `1280×800` (forced `tablet` mode) with both top and bottom header preferences enabled.

---

### `[C10-08]` `.agent/AGENTS.md` §1 Overlay Usability Gaps: Missing Explicit Close (`X`) Buttons Across Popovers & Unclosed/Unteleported `#langMenuMobile`
* **Severity:** `P2`
* **Quick Win:** `No` *(spans multiple popover templates; `#langMenuMobile` sub-item alone is Effort S)*
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:**
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.html#L17`, `#L310`, `#L410`, `#L503`
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.ts#L721-L734`
  * `fable-ui/src/app/shared/layout/component/layout-menu/app.menu.component.html#L24`
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.html#L150`, `#L404`, `#L443`, `#L536`
  * `fable-ui/src/app/features/book/components/book-browser/book-filter/book-filter.component.html#L4-L42`
  * `fable-ui/src/app/features/book/components/book-browser/sorting/multi-sort-popover/multi-sort-popover.component.html#L3-L5`
  * `fable-ui/src/app/features/author-browser/components/author-browser/author-browser.component.html#L86`
* **What the User Actually Sees / Feels:**
  On touchscreens, opening filters, sort, column picker, notifications, or menus offers no `X` close button — you have to hunt for a safe strip outside the popover (tricky when the panel fills most of the screen or the soft keyboard is up). Opening Language from the mobile overflow menu squeezes 19 languages inside the narrow `12rem` popover and leaves the overflow menu hanging open after you pick a language.
* **Speed / Usability / Access Tradeoff:**
  Zero speed cost, and the `#langMenuMobile` `appendTo="body"` + auto-close fix is a **Pure Win**. However, adding new header bars with `X` close buttons to compact shared desktop popovers (`#sortPopover`, `#columnPopover`, `#filterPopover`, `#sectionVisibilityPop`) adds visual chrome/height that desktop mouse users don't need (outside-click/`Esc` already works effortlessly). **Sweet spot:** fix `#langMenuMobile` right away; place compact inline `X` buttons inside *existing* title rows (zero added height) or show close controls only when `isMobileOrTablet` is active, without changing Phone Mode layout chrome (Phone Mode Lock preserved).
* **Evidence & Failure Mechanism:**
  1. **Missing explicit close controls (`.agent/AGENTS.md` §1):** While `#mobileDirPop`, `#seriesCollapseOverlay`, `#toolbarEditorPop`, and `mobileSearchVisible` include explicit dismiss buttons, the following touch-accessible popovers rely solely on outside-tap (`[dismissable]="true"`):
     * `#mobileRightSidebarPop` (`<app-book-filter>` header has title/sort/AND-OR-NOT buttons, no `X`)
     * `#sortPopover` (`<app-multi-sort-popover>` header has only title, no `X`)
     * `#columnPopover` (`book-browser.component.html#L150`)
     * `#searchDropdown` (`book-browser.component.html#L443` — only renders clear `X` when `bookTitle` is non-empty)
     * `#filterPopover` (`author-browser.component.html#L86`)
     * `#sectionVisibilityPop` (`app.menu.component.html#L24`)
     * `#mobileSidebarPop` (`<app-menu>`), `#mobileMenu`, and `#notificationPopoverMobile` (`<app-unified-notification-popover-component>`)
  2. **Missing `appendTo="body"` and auto-close on `#langMenuMobile` (`app.topbar.component.html#L410`):** Unlike `app.menu.component.html#L231` (`<p-menu #langMenu ... appendTo="body"/>`), `#langMenuMobile` omits `appendTo="body"`. Because `primeng@21.1.9` `Menu.appendTo` defaults to `undefined`, the 19-language menu renders inside the `12rem`-wide `#mobileMenu` popover instead of `document.body`, and selecting a language in `switchLanguage()` (`L721-L734`) does **not** call `mobileMenuPop?.hide()`, leaving the overflow menu open (`.agent/AGENTS.md` §1 auto-closing violation).
* **User / Live-App Impact:**
  On touchscreens (especially near-fullscreen popovers or when an OS keyboard / edge gesture makes tapping outside awkward), users have no explicit button to dismiss filter/sort/column/notification popovers; selecting a language in the mobile overflow menu renders a cramped nested menu and fails to dismiss the parent popover.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add `appendTo="body"` to `#langMenuMobile` (`app.topbar.component.html#L410`) and call `this.mobileMenuPop?.hide()` inside `switchLanguage()`.
  2. Add compact explicit close (`X`) icon buttons (`aria-label="Close"`) to popover headers for `#mobileRightSidebarPop` (when rendered inside popover), `#sortPopover`, `#columnPopover`, `#filterPopover`, `#sectionVisibilityPop`, and `#notificationPopover`.
* **Regression & Side-Effect Check:**
  * **Phone Mode Lock:** Do not alter Phone Mode layout geometry (`body.layout-phone`, `@media (max-width: 768px)`); prioritize `#langMenuMobile` fix and Tablet/shared popover headers without changing Phone Mode chrome height/spacing unless explicitly approved.
* **Suggested Verification:**
  Open each listed popover on touch viewport (`1024×768` tablet) and verify explicit `X` dismissal; open `#mobileMenu` -> Language -> select a language and verify the menu renders unclipped via `body` and auto-closes `#mobileMenu`.

---

### `[C10-09]` `AppTopBarComponent` Document `touchstart`/`click`/`keydown.enter` Listeners Dismiss Tablet Status Pills Before Tap Can Open Log & Trigger Full CD on Every Tap
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C10-QW8`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.ts#L971-L994`
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.html#L98-L115`
* **What the User Actually Sees / Feels:**
  On a tablet, tapping the topbar Metadata Fetch status pill to view the fetch log makes the pill vanish right under your finger instead of opening the log; any stray tap anywhere else also wipes active write/fetch progress pills. Across all devices (even Desktop), every single tap, click, and Enter keypress triggers an unnecessary full-app Angular change-detection pass.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win — makes the app noticeably faster and fixes broken tablet access.** Running listeners outside `NgZone` (or only attaching them while a terminal indicator is visible) eliminates wasted CPU/jank on every interaction with zero UX downside, while preserving Phone Mode's tap-to-dismiss border pulse and Phone Mode Lock.
* **Evidence & Failure Mechanism:**
  ```ts
  @HostListener('document:click')
  onDocumentClick(): void { if (this.mobileUx.isMobileOrTablet) { this.dismissMobileWriteIndicator(); } }
  @HostListener('document:touchstart')
  onDocumentTouchStart(): void { if (this.mobileUx.isMobileOrTablet) { this.dismissMobileWriteIndicator(); } }
  @HostListener('document:keydown.enter')
  onDocumentEnter(): void { if (this.mobileUx.isMobileOrTablet) { this.dismissMobileWriteIndicator(); } }

  dismissMobileWriteIndicator(): void {
    this.writeProgress = null;
    this.metadataFetchProgress = null;
  }
  ```
  1. In Tablet Mode (`isMobileOrTablet === true`, viewport `>= 768px`), the topbar displays the interactive `.topbar-metadata-fetch-status` pill (`(click)="openMetadataFetchLog()"`) and `.topbar-write-status` pill (`app.topbar.component.scss#L387,472`).
  2. When a tablet user taps `.topbar-metadata-fetch-status` to inspect the fetch log, `document:touchstart` fires **before** `(click)`, setting `this.metadataFetchProgress = null` immediately — causing completed/failed/cancelled pills to disappear under the user's finger before `openMetadataFetchLog()` can fire, and wiping in-progress write/fetch status on any unrelated tap anywhere in the app.
  3. Because `@HostListener` binds inside `NgZone`, **every single `touchstart`, `click`, and `Enter` keypress across the entire application** triggers a full Angular change-detection cycle — even on Desktop and even when both progress fields are already `null`.
* **User / Live-App Impact:**
  On tablets, metadata fetch / write status pills disappear prematurely on any tap (blocking access to the Metadata Fetch Log), and every touch/click app-wide pays unnecessary Angular change-detection overhead.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Only dismiss terminal (`COMPLETED`/`FAILED`/`CANCELLED`) indicators (not `IN_PROGRESS`), ignore events originating inside `.topbar-metadata-fetch-status`, and register passive listeners outside `NgZone` (or only attach them while `showMobileWriteIndicator` is actually `true`), re-entering `NgZone` only when state actually changes.
* **Regression & Side-Effect Check:**
  * **Phone Mode Lock:** Preserve tap-to-dismiss behavior for the Phone Mode topbar write-complete/write-failed border pulse (`showMobileWriteComplete`/`showMobileWriteFailed`).
* **Suggested Verification:**
  In Tablet Mode (`1024×768`), trigger a metadata fetch completion, tap `.topbar-metadata-fetch-status`, and verify the Metadata Fetch Log dialog opens instead of vanishing on `touchstart`; profile Angular CD cycles during normal scrolling/tapping.

---

### `[C10-10]` Accessibility Blockers: Static `<html lang="en">` Across 19 Locales, 45+ Unlabeled Icon-Only Navigation/Toolbar Buttons, and Non-Semantic Filter Rows
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C10-QW9`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/index.html#L2`
  * `fable-ui/src/app/core/config/language-initializer.ts#L27-L34`
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.ts#L721-L734`
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.html#L9`, `#L39`, `#L126-L275`, `#L284-L307`, `#L483`, `#L509`, `#L521`, `#L544`
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.html#L9`, `#L58`, `#L70`, `#L99`, `#L130`, `#L142`, `#L182`, `#L396`, `#L421`, `#L432`, `#L564`, `#L603-L680`
  * `fable-ui/src/app/features/book/components/book-browser/book-filter/book-filter.component.html#L69-L77`
* **What the User Actually Sees / Feels:**
  Sighted English-only users see almost nothing wrong day-to-day (only that pressing `Space` on a focused sidebar filter row fails to toggle it). Screen-reader users, however, hear dozens of unnamed `"button"` items across the main topbar and book toolbar, and non-English users get English screen-reader pronunciation and browser spellcheck/hyphenation despite choosing another language.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win (zero UX/speed/visual cost).** Setting `document.documentElement.lang` and adding `aria-label` / `role="button"` / `Space`-key handling has zero performance overhead and zero visual change across Desktop, Tablet, and Phone Mode (Phone Mode Lock preserved). Note that for an English-only, non-screen-reader user the change is invisible, so it can safely be sequenced after visible bugs if desired — but carries zero downside once applied.
* **Evidence & Failure Mechanism:**
  1. **Hardcoded `<html lang="en">` (WCAG 2.1 SC 3.1.1 Level A):** `index.html#L2` sets `<html lang="en">`, and neither `initializeLanguage()` (`language-initializer.ts#L27-L34`) nor `switchLanguage()` (`app.topbar.component.ts#L721-L734`, `app.menu.component.ts`) updates `document.documentElement.lang`. All 18 non-English locales (`es`, `de`, `fr`, `ja`, `zh`, `ru`, `uk`, etc.) remain announced as English to assistive technologies and browser spellcheck/hyphenation engines.
  2. **Unlabeled icon-only buttons (WCAG 2.1 SC 4.1.2 Level A):** Programmatic template scan verified **22+ icon-only `<button>`/`<p-button>` elements** in `app.topbar.component.html` (including Navigation menu trigger `L9`, sidebar toggle `L39`, all desktop toolbar buttons `L126-L275`, mobile search `L284`, mobile overflow `L303`, fullscreen `L483`, customize toolbar `L509`, mobile filter trigger `L521`, search close `L544`) and **30+ in `book-browser.component.html`** (`L9, 58, 70, 99, 130, 142, 182, 396, 421, 432, 564` + bulk actions) lack `aria-label` / `[ariaLabel]`. They rely on `pTooltip`, which does not provide an accessible name (and is disabled on mobile via `[tooltipDisabled]="isMobile"`), or have no tooltip at all (`theme` `L247`, `mobileSearch` `L284`, `mobileMenu` `L303`).
  3. **Incomplete keyboard semantics on filter rows (`book-filter.component.html#L69-L77`):** `.filter-row` is a `<div tabindex="0" (keydown.enter)="..." (click)="...">` lacking `role="button"`, `[attr.aria-pressed]`, and `(keydown.space)` (`$event.preventDefault()`).
* **User / Live-App Impact:**
  Screen-reader users hear dozens of anonymous `"button"` controls in the main navigation bar and book browser, non-English users get broken screen-reader pronunciation, and keyboard users cannot toggle filters with the Space key.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Set `document.documentElement.lang = lang` in `initializeLanguage()` and subscribe to `translocoService.langChanges$` once at startup (or update inside `switchLanguage()`) so `<html lang>` always stays in sync.
  2. Bind `[attr.aria-label]` / `[ariaLabel]` using the existing Transloco tooltip keys on icon-only buttons in `app.topbar.component.html` and `book-browser.component.html`.
  3. Add `role="button"`, `[attr.aria-pressed]="isFilterActive(...)"`, and `(keydown.space)="handleFilterClick(...); $event.preventDefault()"` to `.filter-row`.
* **Regression & Side-Effect Check:**
  * **Phone Mode Lock:** Pure HTML ARIA attributes and `document.documentElement.lang` — zero visual or CSS changes in any layout mode.
* **Suggested Verification:**
  Switch language to `de` / `ja` and assert `document.documentElement.lang` updates; run an accessibility tree check (DevTools Accessibility pane / axe) on topbar and book-browser toolbars confirming 0 empty-name buttons.

---

### `[C10-11]` `MobileUxService` Delays Initial `body.layout-*` Class Assignment by 150ms & Runs Global `resize` Listener Inside `NgZone`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C10-QW10` — included in Quick Wins list conceptually; note total 9–10 quick wins)
* **Tradeoff Verdict:** `Pure Win`
* **Location:**
  * `fable-ui/src/app/core/services/mobile-ux.service.ts#L39-L51`, `#L147-L163`, `#L240-L250`
* **What the User Actually Sees / Feels:**
  When loading the app with a forced layout override (e.g., Desktop Mode on a narrow window, Tablet Mode on a wide screen, or `auto-shape`), the topbar/sidebar briefly flashes the wrong layout for ~150ms before snapping into place; dragging a browser window edge feels slightly sluggish because Angular runs change detection on every resize pixel.
* **Speed / Usability / Access Tradeoff:**
  **Pure Win — faster startup feel and smoother resizing.** Applying the initial `body.layout-*` class synchronously and moving the `resize` listener outside `NgZone` cuts startup flicker and resize CPU churn with zero UX cost and zero change to Phone Mode breakpoints or CSS (Phone Mode Lock preserved).
* **Evidence & Failure Mechanism:**
  1. `screenWidth$` (`L39-L43`) and `screenHeight$` (`L46-L50`) pipe their `BehaviorSubject` directly through `debounceTime(150)`. Because `debounceTime` delays even the **initial** synchronous emission of a `BehaviorSubject`, `breakpoint$` (`combineLatest([screenWidth$, screenHeight$, ...])`) emits nothing for the first `150ms` after bootstrap.
  2. As a result, `document.body` has **none** of `layout-phone`, `layout-tablet`, or `layout-desktop` for the first 150ms on every page load (even though `index.html#L16-L50` specifically runs an inline pre-boot script to avoid a flash for `header-bottom`). Users with forced `layoutMode` (`desktop` on narrow screen, `tablet` on wide screen, or `auto-shape`) experience a 150ms chrome flash.
  3. `initListeners()` (`L240-L250`) registers `window.addEventListener('resize', ...)` directly inside `NgZone` (unlike `TieredMenuViewportService` which wraps it in `ngZone.runOutsideAngular`), triggering Angular change detection on every resize frame before debounce.
* **User / Live-App Impact:**
  Brief layout/chrome flicker on initial app load for overridden layout modes, plus unnecessary Angular CD churn while dragging browser window edges.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Emit the initial dimensions immediately (e.g. apply `this.getBreakpointForCurrentViewport()` synchronously in the constructor before subscribing, or use `merge(of(initial), subject.pipe(skip(1), debounceTime(150)))`), and attach the `window` `resize` listener inside `ngZone.runOutsideAngular(...)`, re-entering `NgZone` only when the debounced `breakpoint$` or `screenWidth$` value actually changes.
* **Regression & Side-Effect Check:**
  * **Phone Mode Lock:** Eliminates startup flash without altering any Phone Mode breakpoints or CSS.
  * Verify `MobileUxService` unit tests (`mobile-back-navigation.service.spec.ts`, etc.) still pass with immediate initial emission.
* **Suggested Verification:**
  Unit test constructing `MobileUxService` and asserting `document.body.classList` immediately contains the expected `layout-*` class synchronously (0ms elapsed) without waiting 150ms.

---

### `[C10-12]` `DialogLauncherService` Uses Raw `matchMedia` Instead of `MobileUxService` & Can Leak `ScrollLockService` on `destroy()` Without `close()`
* **Severity:** `P3`
* **Quick Win:** `No`
* **Tradeoff Verdict:** `Worthy Sacrifice / Optional`
* **Location:**
  * `fable-ui/src/app/shared/services/dialog-launcher.service.ts#L69-L111`
  * `fable-ui/src/app/shared/service/scroll-lock.service.ts#L1-L28`
* **What the User Actually Sees / Feels:**
  Invisible under default `auto` layout settings and normal dialog close clicks. Only shows up if you override `layoutMode` / custom breakpoints (dialogs still size themselves by raw window pixel width instead of your chosen mode) or in a rare edge case where a dialog is destroyed programmatically without calling `close()`, which could freeze background page scrolling until refresh.
* **Speed / Usability / Access Tradeoff:**
  **Worthy Sacrifice / Optional.** Keeping raw `matchMedia` sizing actually prevents cramped desktop-sized dialogs when someone forces Desktop Mode on a narrow screen, so leaving sizing as-is (or keeping the `<= 768px` Phone Mode boundary intact for Phone Mode Lock) is a reasonable tradeoff. Only the tiny `ref.onDestroy` scroll-lock cleanup guard is a zero-cost defensive win worth picking up if this service is already being edited.
* **Evidence & Failure Mechanism:**
  1. `isCompactViewport(maxWidth)` (`L69-L71`) calls raw `window.matchMedia('(max-width: ...)')` instead of consulting `MobileUxService` (`isPhone` / `isTablet`), ignoring custom `phoneBreakpoint` / `tabletBreakpoint` settings and forced `layoutMode` overrides (`desktop` on a narrow window still gets `DialogSize.FULL`; forced `tablet` on a 1200px screen gets `DialogSize.MD` instead of `FULL` for `DirectoryPickerComponent`).
  2. `openDialog()` (`L98-L111`) only unlocks `ScrollLockService` and releases `backHandle` inside `ref.onClose.subscribe(...)`. In `primeng@21.1.9`, `DynamicDialogRef.destroy()` emits `_onDestroy` (not `_onClose`). If a dialog is destroyed without `close()`, `scrollLock.lockCount` is never decremented, leaving `document.body.style.overflow = 'hidden'` permanently locked. Additionally, if a dialog navigates before calling `ref.close()`, `backHandle.release()` runs with default `removeHistoryEntry = true`.
* **User / Live-App Impact:**
  Inconsistent dialog sizing when layout modes or custom breakpoints are configured; edge-case risk of frozen page scroll if a DynamicDialog is destroyed abnormally.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Use `this.mobileUx.isPhone` / `this.mobileUx.isMobileOrTablet` in dialog size helpers, and merge `ref.onClose` and `ref.onDestroy` with `take(1)` (using an idempotent cleanup guard) so `scrollLock.unlock()` and `backHandle.release(...)` always run exactly once.
* **Regression & Side-Effect Check:**
  * **Phone Mode Lock:** When `layoutMode === 'auto'` with default breakpoints (`767`/`1024`), `isPhone` behaves identically to `<= 768px` (aside from the 1px boundary at `768px` — preserve `<= 768px` or check `isPhone`).
* **Suggested Verification:**
  Unit test `DialogLauncherService.openDialog()` simulating `ref.destroy()` without `ref.close()` and verifying `document.body.style.overflow === ''` and `backHandle.release()` was called once.

---

### `[C10-13]` Hardcoded Untranslated English Strings in Mobile/Tablet Chrome & Non-Touch Desktop `.read-btn`/`.info-btn` Press-Jump
* **Severity:** `P3`
* **Quick Win:** `No`
* **Tradeoff Verdict:** `Worthy Sacrifice / Optional`
* **Location:**
  * `fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.html#L13`, `#L429-L470`, `#L511`, `#L526` (`Navigation`, `Phone Mode`, `Tablet Mode`, `Desktop Mode`, `Auto Mode`, `Viewport Shape Aware Mode`, `Customize toolbar`, `Filters`)
  * `fable-ui/src/app/shared/layout/component/layout-topbar/toolbar-editor.component.ts#L12-L55` (`Customize Toolbar`, `Save`, `Reset`, `Add Separator`, hint text)
  * `fable-ui/src/app/features/book/components/directory-mobile-panel/directory-mobile-panel.component.ts#L21`, `#L30` (`Folders`, `No folders found`)
  * `fable-ui/src/app/features/book/components/book-browser/book-browser.component.html#L835` (`Select a folder to view assets`)
  * `fable-ui/src/app/shared/components/kiosk-actions-sheet/kiosk-actions-sheet.component.ts#L21-L45` (`Tablet / kiosk actions...`, `Enter fullscreen`, `Exit fullscreen`, `Reload app`, `Close`)
  * `fable-ui/src/styles.scss#L501-L510` vs `#L599-L612` & `book-card.component.scss#L163-L167`
* **What the User Actually Sees / Feels:**
  Users running Fable in any of the 18 non-English languages still see English labels in the mobile overflow menu, toolbar editor, directory popover, and kiosk sheet; on a mouse-only desktop, clicking a book card's centered `Read` or `Info` button makes the button briefly twitch sideways while the mouse button is held down.
* **Speed / Usability / Access Tradeoff:**
  **Worthy Sacrifice / Optional** — zero speed impact, purely cosmetic/localization polish. For English-only self-hosted LAN installs, the hardcoded labels are invisible and extracting them across 19 locales is optional maintenance work; the 2-line desktop `:active` CSS fix (`body:not(.layout-phone):not(.touch-digitizer)`) is a harmless zero-cost visual tweak that preserves the Phone Mode Lock.
* **Evidence & Failure Mechanism:**
  1. The mobile/tablet chrome components listed above render hardcoded English strings directly in templates instead of using Transloco keys, breaking localization across all 18 non-English languages.
  2. In `styles.scss#L501-L510`, the global `button, a, .p-button ... &:active { transform: scale(0.97); }` rule applies to mouse-only desktop sessions (where `body.touch-digitizer` is absent). The `.read-btn:active` / `.info-btn:active` centering override (`transform: translateX(-50%) !important`, `styles.scss#L599-L612`) is nested exclusively inside `body.touch-digitizer`, so clicking a centered `Read` or `Info` button on a book card with a desktop mouse briefly replaces `translateX(-50%)` with `scale(0.97)`, causing the button to jump sideways on mousedown.
* **User / Live-App Impact:**
  Non-English users see untranslated English strings in mobile/tablet menus and sheets; mouse-only desktop users see book-card Read/Info buttons jump horizontally when clicked.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Move the hardcoded UI strings into `en/layout.json` and `en/book.json` and reference them via Transloco.
  2. Preserve `translateX(-50%) scale(0.97)` on `.read-btn:active` and `.info-btn:active` for non-touch desktop (`body:not(.layout-phone):not(.touch-digitizer)`).
* **Regression & Side-Effect Check:**
  * **Phone Mode Lock:** Scoped to `body:not(.layout-phone)` for the CSS fix; i18n keys are purely textual.
* **Suggested Verification:**
  Switch app language to `es`/`fr` and inspect the overflow menu, toolbar editor, and directory popover; click `.read-btn` on a non-touch desktop browser and confirm no horizontal jump.

---

## 4. Areas Verified Clean (No Issues Found)

* `fable-ui/src/app/shared/service/tiered-menu-viewport.service.ts` — checked for infinite mutation loops, zone leaks, viewport clamping math, and PrimeNG 21 DOM structure; confirmed safe (`runOutsideAngular`, `attributeFilter: ['class']`, `isClamping` re-entrancy guard, `ResizeObserver` + `visualViewport.resize` handling, proper teardown in `untrackOverlay()`/`destroy()`, and verified PrimeNG 21 appends `.p-tieredmenu-overlay` directly to `document.body`).
* `fable-ui/src/app/shared/util/overlay-dismiss.util.ts` — checked `GhostClickGuard` and `shouldDismissOverlay` across all 19 callers; confirmed monotonic `performance.now()` timing and strict `event.target === event.currentTarget` backdrop checks cleanly prevent desktop-touch ghost-click dismissals.
* `fable-ui/src/app/shared/util/search-overlay-focus.util.ts` — checked OSK focus timing, timer cleanup, and desktop-touch compatibility; confirmed `clear()` cancels all pending timeouts + sets `cancelled = true` guard, and `(pointer: fine)` check prevents Virtual Keyboard API conflicts on desktop-touch Linux.
* `fable-ui/src/i18n/en/*.json` structural & interpolation integrity — programmatically verified all `39` English JSON files are imported in `en/index.ts`, `0` duplicate keys, `0` empty string values, `0` object-value collisions, and `0` interpolation parameter (`{{param}}`) mismatches across all `390` parameterized keys and `5,569` static call sites (aside from the 7 missing keys in `C10-06`).
* PrimeNG `21.1.9` overlay API safety (`.agent/AGENTS.md` §3) — verified all template inputs/outputs bound across `<p-popover>`, `<p-dialog>`, `<p-tieredmenu>`, and `<p-menu>` (`dismissable`, `appendTo`, `styleClass`, `autoDisplay`, `baseZIndex`, `focusOnShow`, `dismissableMask`, `closable`, `closeOnEscape`, etc.) exist in `primeng@21.1.9`.
* Explicit dismiss controls verified present on `toolbar-editor.component.ts`, `directory-mobile-panel.component.ts`, `kiosk-actions-sheet.component.ts`, `book-browser.component.html` (`#seriesCollapseOverlay`), and `app.topbar.component.html` (`mobileSearchVisible` dialog).
* `fable-ui/src/assets/layout/styles/layout/_main.scss` & `app.layout.component.html` — verified immersive fullscreen chrome collapse and floating exit button strictly exclude Phone Mode (`body:is(.layout-tablet, .layout-desktop)`).

---

## 5. Deferred / Out-of-Scope Observations

* **`AppLayoutComponent` Router Subscription Leak** (`fable-ui/src/app/shared/layout/component/layout-main/app.layout.component.ts#L60-L64`): `this.router.events.pipe(filter(...)).subscribe(...)` is never unsubscribed in `ngOnDestroy()`, leaking a subscription on every reader open/close cycle (`→ Hand off to Chunk 07`).
* **Duplicate 5-Second AI Status Polling Loops** (`fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.ts#L456` & `fable-ui/src/app/features/book/components/book-searcher/book-searcher.component.ts#L144`): `AppTopBarComponent` and each mounted `BookSearcherComponent` (2 instances in topbar: desktop + mobile dialog) independently poll `getAiSearchServiceStatus()` every 5 seconds when `aiSearchEnabled` is true (`→ Hand off to Chunk 07`).
* **Hardcoded Light-Mode Colors in Metadata Fetch Log Dialog** (`fable-ui/src/app/shared/layout/component/layout-topbar/app.topbar.component.scss#L552-L615`): `.metadata-fetch-log-stat`, `.metadata-fetch-log-item`, and `.metadata-fetch-log-message` hardcode `#fff`, `#0f172a`, and light slate backgrounds instead of theme CSS variables (`→ Hand off to Chunk 08`).
