# Quick Win + Pure Win Filter — Chunk 10: Mobile, Tablet, Responsive UX, Accessibility & i18n

* **Cycle ID:** `2026-12-26-v4.17.4` (`v4.17.4 / 61408234c`)
* **Source Report:** [chunk-10-mobile-responsive-i18n.md](../chunk-10-mobile-responsive-i18n.md)
* **Included:** `9` findings (`P0: 0 | P1: 4 | P2: 5 | P3: 0`)
* **Filter Criteria:** `Quick Win = Yes (Effort S, Risk Low, Payoff High)` **AND** `Tradeoff Verdict = Pure Win` (zero speed, access, or UX sacrifice; deduplicated).

## Quick Index

| ID | Severity | Title |
| :--- | :---: | :--- |
| `C10-02` | `P1` | Topbar Theme Configurator (`<app-theme-configurator>`) Completely Clipped to Invisible by `.topbar-desktop-items` `overflow-y: hidden` (Desktop & Tablet) & Off-Screen Under `body.header-bottom` |
| `C10-03` | `P1` | Directory Explorer Completely Broken in Tablet Mode: Tapping Folder Icon Hides Book Grid While Directory Panel Is `display: none` |
| `C10-04` | `P1` | `TabletNavigationGesturesService` Permanently Dies After First Reader Round-Trip & Opens Kiosk Sheet on Cancelled Touches |
| `C10-05` | `P1` | Mobile Back-Navigation Race Reverts Route Navigation From Mobile Search & Notifications Popover, and Leaks `mobileNotificationBackHandle` |
| `C10-06` | `P2` | 7 Missing English i18n Keys Render Raw Key Strings to Users (Including 5 Broken `|| 'fallback'` Guards) |
| `C10-07` | `P2` | Tablet Popover Geometry (`mobile-sidebar-popover`, `mobile-right-sidebar-popover`, `dir-mobile-panel-popover`) Breaks at `992px–1024px` & Forced Tablet Mode + Invalid Global `::ng-deep` |
| `C10-09` | `P2` | `AppTopBarComponent` Document `touchstart`/`click`/`keydown.enter` Listeners Dismiss Tablet Status Pills Before Tap Can Open Log & Trigger Full CD on Every Tap |
| `C10-10` | `P2` | Accessibility Blockers: Static `<html lang="en">` Across 19 Locales, 45+ Unlabeled Icon-Only Navigation/Toolbar Buttons, and Non-Semantic Filter Rows |
| `C10-11` | `P2` | `MobileUxService` Delays Initial `body.layout-*` Class Assignment by 150ms & Runs Global `resize` Listener Inside `NgZone` |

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

## Excluded From This Chunk (Quick Wins With Tradeoffs / Optional)

* `C10-01` (`P1`, `Tradeoff — Worth Weighing`) — Double `resetBrowserPageZoom()` on Every Page Load & Fullscreen Toggle Permanently Locks Viewport Meta to `user-scalable=no` (All Modes, Including Phone Mode) *(see [chunk-10-mobile-responsive-i18n.md](../chunk-10-mobile-responsive-i18n.md))*
