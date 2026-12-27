# Quick Win + Pure Win Filter — Chunk 01: Backend Security, Auth & Multi-User Isolation

* **Cycle ID:** `2026-12-26-v4.17.4` (`v4.17.4 / 61408234c`)
* **Source Report:** [chunk-01-backend-security.md](../chunk-01-backend-security.md)
* **Included:** `11` findings (`P0: 4 | P1: 3 | P2: 4 | P3: 0`)
* **Filter Criteria:** `Quick Win = Yes (Effort S, Risk Low, Payoff High)` **AND** `Tradeoff Verdict = Pure Win` (zero speed, access, or UX sacrifice; deduplicated).

## Quick Index

| ID | Severity | Title |
| :--- | :---: | :--- |
| `C01-01` | `P0` | Cross-Library Arbitrary File Download & Deletion IDOR in `AdditionalFileController` / `AdditionalFileService` |
| `C01-02` | `P0` | Plaintext Secret Exposure via `GET /api/v1/settings`, `GET /api/v1/ai/search/llm-profiles`, and Incomplete Redaction in `/settings/export` |
| `C01-04` | `P0` | OIDC `allowLocalAccountLinking = false` Bypass Allows Account Takeover of Local Accounts (Including Local `admin`) |
| `C01-06` | `P0` | Cross-Library Book Exfiltration via Email (`SendEmailV2Controller` / `SendEmailV2Service`) |
| `C01-08` | `P1` | Refresh Tokens Accepted as 30-Day Access Tokens Across All HTTP Filters & WebSockets (Survives Logout and Password Reset) |
| `C01-10` | `P1` | WebSocket Multi-User Isolation Leaks (`BookEventBroadcaster` Batch Broadcast & Global `/topic/library-health`) |
| `C01-11` | `P1` | Google Books API Key Logged in Plaintext at `INFO` Level on Every Lookup |
| `C01-12` | `P2` | Non-Editor Access to `?staged=true` Query, `LibraryAccessAspect` Admin Personal-Library Bypass, and OPDS Revocation Gap |
| `C01-13` | `P2` | Magic Shelf Read IDOR, Non-Admin Public Shelf Escalation, and Cross-User Default Email Recipient Corruption |
| `C01-14` | `P2` | OIDC Group Sync (`ON_LOGIN`) Retains Stale Admin Privileges on Empty Group Match, Non-Atomic OIDC State Check, Refresh Race, and Broken Bearer-Only Logout |
| `C01-15` | `P2` | Missing `AiPanelDetectionEnabledInterceptor` Coverage on `/scan-missing` & Unprotected DuckDuckGo Cover Proxy |

---

### `[C01-01]` Cross-Library Arbitrary File Download & Deletion IDOR in `AdditionalFileController` / `AdditionalFileService`
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW1`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/controller/AdditionalFileController.java#L61-L76`, `fable-api/src/main/java/org/fable/service/file/AdditionalFileService.java#L60-L104`, `fable-api/src/main/java/org/fable/service/file/AdditionalFileService.java#L116-L143`
* **Evidence & Failure Mechanism:**
  `AdditionalFileController.downloadAdditionalFile` (`#L61-L66`) and `deleteAdditionalFile` (`#L70-L76`) annotate the controller method with `@CheckBookAccess(bookIdParam = "bookId")`, which only verifies that the caller can access the URL's `{bookId}`. Neither method passes `bookId` into `AdditionalFileService`:
  * `downloadAdditionalFile(fileId)` (`AdditionalFileService.java#L116-L143`) executes `additionalFileRepository.findById(fileId)` directly and streams the file (or zips a folder-based audiobook) without checking `file.getBook().getId().equals(bookId)`. Furthermore, `GET /{bookId}/files/{fileId}/download` omits `@PreAuthorize("@securityUtil.canDownload() or @securityUtil.isAdmin()")` (unlike `BookController.downloadBook` at `BookController.java#L202`).
  * `deleteAdditionalFile(fileId)` (`AdditionalFileService.java#L60-L104`) likewise deletes `fileId` solely by primary key — deleting physical files on disk when `allowFileDeletion` is enabled (`#L72-L82`) and deleting the owning `BookEntity` if it was the last file (`#L95-L102`).
  Because `BookFileEntity` stores both primary book files (`isBookFormat = true`) and supplementary files in the same table (`book_file`), passing a caller's own `bookId` with another library's `fileId` bypasses `BookAccessAspect` completely.
* **User / Live-App Impact:**
  Any sandboxed non-admin user with access to even one book (and even with `canDownload = false`) can iterate sequential `fileId`s (`1, 2, 3...`) to download every book and audiobook across all libraries (including admin libraries, other users' personal libraries, and content-restricted books). Any non-admin user with `canDeleteBook` can permanently delete other users' books and files across libraries.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Pass `bookId` to `additionalFileService.downloadAdditionalFile(bookId, fileId)` and `additionalFileService.deleteAdditionalFile(bookId, fileId)` and verify `file.getBook() != null && Objects.equals(file.getBook().getId(), bookId)`, throwing `ApiError.FILE_NOT_FOUND` or `ApiError.FORBIDDEN` on mismatch.
  2. Add `@PreAuthorize("@securityUtil.canDownload() or @securityUtil.isAdmin()")` to `AdditionalFileController.downloadAdditionalFile`.
* **Regression & Side-Effect Check:**
  Check UI callers of `/api/v1/books/{bookId}/files/{fileId}/download` to ensure users who legitimately download attachments have `canDownload` enabled (consistent with `GET /api/v1/books/{bookId}/download`). No DB migrations required.
* **Suggested Verification:**
  Add MockMvc/unit tests verifying that requesting `/api/v1/books/{ownBookId}/files/{otherLibraryFileId}/download` and `DELETE /api/v1/books/{ownBookId}/files/{otherLibraryFileId}` return `403`/`404`, and that download without `canDownload` returns `403`.

---

### `[C01-02]` Plaintext Secret Exposure via `GET /api/v1/settings`, `GET /api/v1/ai/search/llm-profiles`, and Incomplete Redaction in `/settings/export`
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW2`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/controller/AppSettingController.java#L41-L43`, `fable-api/src/main/java/org/fable/service/appsettings/AppSettingService.java#L341-L355`, `fable-api/src/main/java/org/fable/service/appsettings/AppSettingService.java#L389-L456`, `fable-api/src/main/java/org/fable/controller/AiSearchController.java#L42-L44`
* **Evidence & Failure Mechanism:**
  1. `AppSettingController.getAppSettings()` (`#L41-L43`) has no `@PreAuthorize` and returns the cached `AppSettings` singleton directly (`AppSettingService.java#L125-L136`). Unlike `buildPublicSetting()` (`#L381-L383`, which strips `clientSecret`) and `exportSettings()` (`#L84`, which calls `redactSensitiveData`), `GET /api/v1/settings` returns **all secrets in plaintext** to every authenticated user:
     * `oidcProviderDetails.clientSecret`
     * `metadataProviderSettings.google.apiKey`, `.hardcover.apiKey`, `.comicvine.apiKey`, `.amazon.cookie` (`MetadataProviderSettings.java#L22-L46`)
     * `aiSearchSettings.llmApiKey`, `.embeddingApiKey` (`AiSearchSettings.java#L66-L75`)
     * `aiLlmProfiles[*].llmApiKey` (`AiLlmProfile.java#L19`)
  2. `AiSearchController.getLlmProfiles()` (`#L42-L44`) has no `@PreAuthorize` and returns `List<AiLlmProfile>` containing plaintext `llmApiKey` to any authenticated user.
  3. `AppSettingService.redactSensitiveNode()` (`#L341-L351`) only nulls out JSON keys literally named `clientSecret`, `apiKey`, and `cookie`. It misses `llmApiKey` and `embeddingApiKey`, so `GET /api/v1/settings/export` writes AI provider API keys into exported JSON files in plaintext.
* **User / Live-App Impact:**
  Any unprivileged user account (including a demo or restricted profile) can invoke `GET /api/v1/settings` to harvest the instance's OIDC client secret, paid OpenAI/LLM API keys, Hardcover/ComicVine/Google API keys, and the admin's Amazon session cookie. Admin settings exports shared for troubleshooting also leak OpenAI/embedding keys.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `AppSettingController.getAppSettings()` (or a new `AppSettingService.getAppSettingsForCurrentUser()`), return a shallow-copied/redacted view where secret fields are nulled out unless the caller holds the corresponding admin/config permission (`ADMIN` for `oidcProviderDetails.clientSecret`, `ADMIN`/`MANAGE_METADATA_CONFIG` for `metadataProviderSettings` keys/cookies, `ADMIN`/`MANAGE_GLOBAL_PREFERENCES` for `aiSearchSettings`/`aiLlmProfiles` keys).
  2. Gate `GET /api/v1/ai/search/llm-profiles` (and POST/DELETE/activate) with `@PreAuthorize("@securityUtil.isAdmin() or @securityUtil.canManageGlobalPreferences()")` (or mask `llmApiKey` for non-managers).
  3. Expand `AppSettingService.redactSensitiveNode()` to also redact `llmApiKey` and `embeddingApiKey` (or any key matching `(?i).*(secret|apikey|token|cookie|password).*`).
* **Regression & Side-Effect Check:**
  Verify frontend `AppSettingsService` consumers on non-admin login (e.g., feature toggles like `aiSearchEnabled`, `similarBookRecommendation`, `opdsServerEnabled`) still receive all non-secret flags while secret fields are redacted. Never mutate the cached `appSettings` singleton in place when redacting!
* **Suggested Verification:**
  Unit test `GET /api/v1/settings` as a non-admin user asserting `oidcProviderDetails.clientSecret`, `metadataProviderSettings.*.apiKey`, `amazon.cookie`, `aiSearchSettings.llmApiKey`, `aiSearchSettings.embeddingApiKey`, and `aiLlmProfiles[*].llmApiKey` are `null`; unit test `exportSettings()` asserting `llmApiKey` and `embeddingApiKey` are `null`.

---

### `[C01-04]` OIDC `allowLocalAccountLinking = false` Bypass Allows Account Takeover of Local Accounts (Including Local `admin`)
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW3`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/config/security/oidc/OidcAuthService.java#L213-L255`
* **Evidence & Failure Mechanism:**
  In `OidcAuthService.findOrProvisionUser()` (`#L213-L255`), when an OIDC login arrives:
  1. Line 218 checks `userRepository.findByOidcIssuerAndOidcSubject(issuerUri, userClaims.subject())` (empty for a new OIDC login).
  2. Lines 220–222 check `userRepository.findByUsername(userClaims.username())`, applying `.filter(user -> user.getProvisioningMethod() == ProvisioningMethod.OIDC || allowLocalLinking)`. When a `LOCAL` user (such as `admin`) exists with that username and `allowLocalAccountLinking == false`, this filter intentionally rejects the match and returns `Optional.empty()`.
  3. Execution therefore falls through to `.orElseGet(...)` (`#L223`).
  4. When `enableAutoProvisioning == true`, lines 229–232 acquire a per-username lock and perform a double-checked lookup:
     ```java
     return userRepository.findByOidcIssuerAndOidcSubject(issuerUri, userClaims.subject())
             .or(() -> userRepository.findByUsername(userClaims.username()))
             .orElseGet(() -> { ... });
     ```
     Line 231 **omits the `ProvisioningMethod.OIDC || allowLocalLinking` check**! It finds the existing `LOCAL` user and returns it directly from `findOrProvisionUser()`, after which `exchangeCodeForTokens()` (`#L94-L108`) persists an OIDC session and calls `authenticationService.loginUser(user)`, issuing a full JWT session as the local user (including local `admin`) without even invoking `linkExistingUser()` or logging `AuditAction.OIDC_ACCOUNT_LINKED`.
* **User / Live-App Impact:**
  On any instance with OIDC auto-provisioning enabled and `allowLocalAccountLinking` explicitly disabled to protect local admin/accounts, any OIDC user whose username claim matches an existing local username (e.g., `admin`) silently takes over that local account and gains full admin privileges.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Inside the lock at `OidcAuthService.java#L230-L232`, check `findByUsername(userClaims.username())`: if present and `user.getProvisioningMethod() != ProvisioningMethod.OIDC && !allowLocalLinking`, throw `ApiError.USERNAME_ALREADY_TAKEN` (or `ApiError.FORBIDDEN` with a clear message that local account linking is disabled) instead of returning the local user. Also guard line 221 against linking an existing `OIDC`-provisioned user whose `oidcSubject` is already non-blank and differs from `userClaims.subject()`.
* **Regression & Side-Effect Check:**
  Verify concurrent first-time OIDC logins for a brand-new username still deduplicate safely via `findByOidcIssuerAndOidcSubject`, and verify `allowLocalAccountLinking = true` still runs `linkExistingUser()` and emits `OIDC_ACCOUNT_LINKED`.
* **Suggested Verification:**
  Unit test `OidcAuthService.exchangeCodeForTokens()` with an existing `LOCAL` `admin` user, `enableAutoProvisioning = true`, `allowLocalAccountLinking = false`, and an OIDC token claiming `preferred_username = "admin"` — assert it rejects with `403`/`409` and never issues tokens for `admin`.

---

### `[C01-06]` Cross-Library Book Exfiltration via Email (`SendEmailV2Controller` / `SendEmailV2Service`)
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW4`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/controller/SendEmailV2Controller.java#L27-L41`, `fable-api/src/main/java/org/fable/service/email/SendEmailV2Service.java#L48-L67`
* **Evidence & Failure Mechanism:**
  `POST /api/v1/email/book` (`SendEmailV2Controller.java#L27-L32`) and `POST /api/v1/email/book/{bookId}` (`#L37-L41`) check only `@PreAuthorize("@securityUtil.canEmailBook() or @securityUtil.isAdmin()")`. Neither applies `@CheckBookAccess`, and `SendEmailV2Service.emailBookQuick()` (`#L48-L55`) and `emailBook()` (`#L57-L67`) fetch `bookRepository.findByIdWithBookFiles(bookId)` directly, resolve the file path on disk (`#L106`), and attach the full book binary to an outbound email to the caller's configured recipient — with zero `LibraryVisibilityService` or `ContentRestrictionService` validation.
* **User / Live-App Impact:**
  Any sandboxed non-admin user with `canEmailBook` permission can exfiltrate the complete file of any book in any library (including other users' personal libraries, admin libraries, and age/content-restricted books) directly to their email inbox by supplying its `bookId`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add `@CheckBookAccess(bookIdParam = "bookId")` to `emailBookQuick`, and validate `libraryVisibilityService.isLibraryAccessible(user, book.getLibrary().getId())` + `contentRestrictionService.applyRestrictions(List.of(book), user.getId())` inside both `SendEmailV2Service.emailBook()` and `emailBookQuick()` before spawning the virtual thread.
* **Regression & Side-Effect Check:**
  No breaking changes for legitimate sends; confirm `emailBook` still throws `403` synchronously in the HTTP request thread (not swallowed inside `SecurityContextVirtualThread`).
* **Suggested Verification:**
  Unit test `SendEmailV2Service.emailBook()` and `emailBookQuick()` with a book from an unassigned library and with a content-restricted book, asserting `ApiError.FORBIDDEN` is thrown and no mail is dispatched.

---

### `[C01-08]` Refresh Tokens Accepted as 30-Day Access Tokens Across All HTTP Filters & WebSockets (Survives Logout and Password Reset)
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW5`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/config/security/JwtUtils.java#L40-L69`, `fable-api/src/main/java/org/fable/config/security/filter/JwtAuthenticationFilter.java#L58-L78`, `fable-api/src/main/java/org/fable/config/security/filter/AbstractQueryParameterJwtFilter.java#L39-L59`, `fable-api/src/main/java/org/fable/config/security/interceptor/WebSocketAuthInterceptor.java#L97-L112`, `fable-api/src/main/java/org/fable/service/user/UserService.java#L107-L148`
* **Evidence & Failure Mechanism:**
  1. `JwtUtils.generateToken(FableUserEntity user, boolean isRefreshToken)` (`#L40-L52`) builds both 10-hour access tokens and 30-day refresh tokens with the **exact same claims** (`sub`, `userId`, `isDefaultPassword`, `jti`, `iat`, `exp`) and the exact same HMAC-SHA256 key — there is no `tokenType` / `typ` claim distinguishing access tokens from refresh tokens.
  2. `JwtAuthenticationFilter`, `CoverJwtFilter`, `CustomFontJwtFilter`, `EpubStreamingJwtFilter`, `AudiobookStreamingJwtFilter`, and `WebSocketAuthInterceptor` all validate bearer/query tokens solely via `jwtUtils.validateToken(token)`.
  3. When a user logs out (`LogoutService.revokeRefreshToken`, `#L65-L71`) or rotates a refresh token (`AuthenticationService.refreshToken`, `#L213-L215`), the `RefreshTokenEntity` row is marked `revoked = true` in MariaDB, **but** the revoked JWT string still passes `jwtUtils.validateToken(token)` and authenticates every REST and WebSocket endpoint for the remaining **30 days**.
  4. Additionally, `UserService.changePassword()` (`#L107-L137`) and `changeUserPassword()` (`#L139-L148`) do not revoke active `RefreshTokenEntity` records for that user, and `WebSocketAuthInterceptor.authenticateToken()` (`#L97-L112`) trusts the JWT `sub` claim without checking that the user still exists in `UserRepository`.
* **User / Live-App Impact:**
  A stolen or previously rotated refresh token (including after explicit logout or OIDC back-channel logout) grants full authenticated API and WebSocket access for up to 30 days. Changing a compromised user's password as an admin does not invalidate their existing refresh sessions.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add `.claim("tokenType", isRefreshToken ? "refresh" : "access")` in `JwtUtils.generateToken()`.
  2. Make `JwtUtils.validateToken(String token)` reject any token where `"refresh".equals(claims.get("tokenType"))` (accepting `"access"` or absent claim during a brief rolling transition if desired, or strictly `"access"`), and add `JwtUtils.validateRefreshToken(String token)` called exclusively by `AuthenticationService.refreshToken()`.
  3. Revoke all active `RefreshTokenEntity` rows in `UserService.changePassword()` and `changeUserPassword()`.
* **Regression & Side-Effect Check:**
  Existing logged-in clients holding pre-upgrade access tokens (without `tokenType` claim) will stay logged in if `"refresh".equals(tokenType)` is explicitly rejected rather than requiring `"access"` immediately; after 10 hours all access tokens rotate to include `"tokenType": "access"`.
* **Suggested Verification:**
  Unit test `JwtUtils` + `JwtAuthenticationFilter` + `WebSocketAuthInterceptor` confirming a generated refresh token is rejected with `401`/STOMP error on `/api/v1/users/me` and `/ws`, while `POST /api/v1/auth/refresh` still succeeds with a valid unrevoked refresh token.

---

### `[C01-10]` WebSocket Multi-User Isolation Leaks (`BookEventBroadcaster` Batch Broadcast & Global `/topic/library-health`)
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW6`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/event/BookEventBroadcaster.java#L60-L78`, `fable-api/src/main/java/org/fable/service/library/LibraryHealthService.java#L85-L96`, `fable-api/src/main/java/org/fable/controller/LibraryController.java#L43-L52`, `fable-api/src/main/java/org/fable/config/security/interceptor/WebSocketAuthInterceptor.java#L29,L71-L84`
* **Evidence & Failure Mechanism:**
  1. **Cross-Library Batch Broadcast Leak (`BookEventBroadcaster.java#L60-L78`):** When `broadcastBookBatchUpdateEvent(Collection<Book> books)` receives books spanning multiple libraries, line 67 filters recipients by `libraryIds.stream().anyMatch(accessible::contains)` — and then lines 71–76 serialize and send **the entire unfiltered `books` collection** to every matching user via `/user/queue/book-metadata-batch-update`! Any user who has access to at least one book's library receives full `Book` DTOs for all other libraries' books in that batch.
  2. **Content Restrictions Omitted on Realtime Book Events:** `broadcastBookAddEvent` (`#L34-L45`) and `broadcastBookUpdateEvent` (`#L47-L57`) push full `Book` DTOs to users with access to the library without checking `ContentRestrictionService`.
  3. **Global Library Health & Host Path Disclosure (`LibraryHealthService.java#L85-L96`, `LibraryController.java#L43-L52`):** `LibraryHealthService.refreshAndBroadcast()` broadcasts all libraries' IDs and inaccessible container/host directory paths to the shared `/topic/library-health` topic (open to all authenticated WebSocket clients via `WebSocketAuthInterceptor.ALLOWED_DEST_PREFIXES`), and `GET /api/v1/libraries/health` + `GET /api/v1/libraries/health/inaccessible-paths` return all libraries' health maps and filesystem paths without filtering by `LibraryVisibilityService`.
* **User / Live-App Impact:**
  During bulk metadata/cover/AI operations spanning multiple libraries, sandboxed users receive real-time `Book` DTOs for other users' private books in their browser WebSocket stream. Any authenticated user can also see the library IDs and host directory paths of all other users' personal libraries via `/api/v1/libraries/health/inaccessible-paths` and `/topic/library-health`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `BookEventBroadcaster.broadcastBookBatchUpdateEvent`, filter `books` per recipient (`b -> accessible.contains(b.getLibraryId())`) before cloning, enriching, and sending; skip sending if the filtered list is empty.
  2. Filter `GET /api/v1/libraries/health` and `/health/inaccessible-paths` by `libraryVisibilityService.getAccessibleLibraryIds(user)` (and either filter/send per-user on `/queue/library-health` or omit filesystem paths for non-admins/non-library-managers).
* **Regression & Side-Effect Check:**
  If changing `/topic/library-health` to per-user `/user/queue/library-health`, update the frontend subscription in `library-health` service simultaneously; as a zero-frontend-change first step, filtering the two REST endpoints and per-user filtering `broadcastBookBatchUpdateEvent` has zero UI impact.
* **Suggested Verification:**
  Unit test `BookEventBroadcaster.broadcastBookBatchUpdateEvent` with books from Library 1 and Library 2 and a user assigned only to Library 2 — assert the message sent to that user contains only the Library 2 book(s).

---

### `[C01-11]` Google Books API Key Logged in Plaintext at `INFO` Level on Every Lookup
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW7`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/metadata/parser/GoogleParser.java#L151-L157`, `fable-api/src/main/java/org/fable/service/metadata/parser/GoogleParser.java#L590-L608`
* **Evidence & Failure Mechanism:**
  `GoogleParser.getApiUrl()` (`#L590-L608`) constructs the Google Books request URL and appends `.queryParam("key", apiKey)` (`#L604`). `fetchFromApi()` (`#L151-L157`) then immediately logs the full URI at `INFO` level:
  ```java
  URI uri = uriBuilder.build().toUri();
  log.info("Google Books API URL: {}", uri);
  ```
* **User / Live-App Impact:**
  Every Google Books metadata lookup writes the administrator's plaintext Google Books API key (`?key=AIza...`) into Docker stdout, log files, and any attached log aggregator or shared bug-report log dump.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Replace `log.info("Google Books API URL: {}", uri);` with a redacted string (e.g., `uri.toString().replaceAll("([?&]key=)[^&]+", "$1[REDACTED]")`) or build the logged URL without the `key` query param.
* **Regression & Side-Effect Check:**
  Pure logging change; zero functional impact on outbound requests or tests.
* **Suggested Verification:**
  Unit test or log-appender assertion on `GoogleParser` confirming `"AIzaTestSecretKey"` does not appear in log output when `apiKey` is configured.

---

### `[C01-12]` Non-Editor Access to `?staged=true` Query, `LibraryAccessAspect` Admin Personal-Library Bypass, and OPDS Revocation Gap
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW8`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/book/BookService.java#L899-L916`, `fable-api/src/main/java/org/fable/config/security/aspect/LibraryAccessAspect.java#L40-L46`, `fable-api/src/main/java/org/fable/config/security/service/OpdsUserDetailsService.java#L20-L26`
* **Evidence & Failure Mechanism:**
  1. **Staging Filter Not Gated to Editors (`BookService.java#L914-L916`):** While the UI gates `/staging` behind `EditMetadataGuard` and the backend gates `/staging/release`, `/staging/stage`, and `/api/metadata/tasks/staging-triage` to `canEditMetadata() || isAdmin()`, `BookService.buildFilterSpec()` honors `staged=true` on `GET /api/v1/books/paged?staged=true` for **any** authenticated user without checking editor permissions.
  2. **`LibraryAccessAspect` Bypasses `LibraryVisibilityService` (`LibraryAccessAspect.java#L40-L46`):** Unlike `BookAccessAspect` (`BookAccessAspect.java#L52-L55`), which explicitly delegates to `libraryVisibilityService.isLibraryAccessible(user, libraryId)` so admins do not bypass personal-library isolation (`show_in_admin_catalog = false`), `LibraryAccessAspect` short-circuits with `if (user.getPermissions().isAdmin()) return;` (`#L40`). It also calls `user.getAssignedLibraries().stream()` (`#L42`) without a null check.
  3. **Revoking `canAccessOpds` Does Not Block Existing OPDS/Komga Credentials (`OpdsUserDetailsService.java#L20-L26`):** `loadUserByUsername()` loads `OpdsUserV2Entity` and returns `OpdsUserDetails` without checking whether the owning `FableUserEntity` still has `permissionAccessOpds` or `permissionAdmin`.
* **User / Live-App Impact:**
  Non-editor users can directly query the staging triage list via API; admins can access hidden personal libraries via `/api/v1/libraries/{id}/*` endpoints despite `show_in_admin_catalog = false`; and revoking a user's `canAccessOpds` permission in User Management fails to cut off their existing OPDS/Komga reader apps unless the admin also manually deletes their OPDS credentials.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `BookService.buildFilterSpec()`, if `staged` is `true` and the caller lacks `isAdmin() || isCanEditMetadata()`, throw `ApiError.FORBIDDEN` (or return an empty specification).
  2. In `LibraryAccessAspect`, replace lines 40–46 with `if (!libraryVisibilityService.isLibraryAccessible(user, libraryId)) throw ApiError.FORBIDDEN...` (keeping a deliberate exception only if an admin-management endpoint needs to manage hidden personal libraries, e.g. via an annotation attribute `allowAdminManagement = true` on `PUT/DELETE /libraries/{id}`).
  3. In `OpdsUserDetailsService.loadUserByUsername()`, verify `owner.getPermissions() != null && (owner.getPermissions().isPermissionAdmin() || owner.getPermissions().isPermissionAccessOpds())`, throwing `DisabledException` / `UsernameNotFoundException` otherwise.
* **Regression & Side-Effect Check:**
  Check whether admins manage hidden personal libraries via `PUT /api/v1/libraries/{id}` or `DELETE /api/v1/libraries/{id}` in Settings → Library Management; if so, preserve admin access specifically on library-management routes while using `LibraryVisibilityService` on catalog routes (`getLibrary`, `getBooks`, `getBook`, `getDirectoryTree`, `getBookCountsByFormat`).
* **Suggested Verification:**
  Unit tests for `BookService.getBooksPaged(..., staged=true)` as non-editor, `LibraryAccessAspect` against a hidden personal library, and `OpdsUserDetailsService` with `permissionAccessOpds = false`.

---

### `[C01-13]` Magic Shelf Read IDOR, Non-Admin Public Shelf Escalation, and Cross-User Default Email Recipient Corruption
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW9`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/MagicShelfService.java#L49-L75`, `fable-api/src/main/java/org/fable/service/MagicShelfService.java#L112-L115`, `fable-api/src/main/java/org/fable/service/email/EmailRecipientV2Service.java#L44,L79-L91`
* **Evidence & Failure Mechanism:**
  1. **`MagicShelfService.getShelf(Long id)` (`#L112-L115`):** Loads `magicShelfRepository.findById(id)` and returns the DTO with **no ownership or `isPublic` check**, allowing any authenticated user to read another user's private magic shelf definition (`GET /api/magic-shelves/{id}`).
  2. **`MagicShelfService.createOrUpdateShelf()` (`#L49-L75`):** When `dto.getId() == null` (create), `toEntity()` sets `entity.setPublic(dto.getIsPublic())` without checking `isAdmin()`. When updating an existing non-public shelf, line 57 only checks `if (existing.isPublic() && !isAdmin)` — allowing a non-admin to flip `isPublic` from `false` to `true`, publishing their shelf to every user on the server.
  3. **`EmailRecipientV2Service.deleteEmailRecipient()` (`#L79-L91`) & `createEmailRecipient()` (`#L44`):** When a user deletes their default email recipient, line 83 executes `List<EmailRecipientV2Entity> allRecipients = repository.findAll();` (across **all users** instead of `findAllByUserId(user.getId())`), picks a random recipient belonging to another user, and sets `defaultRecipient = true` on it. Similarly, `createEmailRecipient()` line 44 checks global `repository.count() == 0` instead of per-user count, so only the very first user on the server gets an automatic default recipient.
* **User / Live-App Impact:**
  Private magic shelves are readable across users; non-admins can inject arbitrary public magic shelves into all other users' sidebars; deleting a default email recipient randomly corrupts another user's default email recipient state (creating duplicate defaults and causing `findDefaultEmailRecipientByUserId` to fail with `IncorrectResultSizeDataAccessException`).
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `MagicShelfService.getShelf(id)`, enforce `shelf.isPublic() || shelf.getUserId().equals(currentUserId)` (else throw `ApiError.FORBIDDEN`).
  2. In `MagicShelfService.createOrUpdateShelf()`, force `isPublic = false` (or throw `ApiError.FORBIDDEN`) if `Boolean.TRUE.equals(dto.getIsPublic()) && !user.getPermissions().isAdmin()`.
  3. In `EmailRecipientV2Service`, replace `repository.findAll()` with `repository.findAllByUserId(user.getId())` (`#L83`) and `repository.count() == 0` with `repository.findAllByUserId(user.getId()).isEmpty()` (`#L44`).
* **Regression & Side-Effect Check:**
  Verify `MagicShelfController` callers only expect admins to toggle `isPublic`. No schema changes.
* **Suggested Verification:**
  Unit tests for `MagicShelfService` (cross-user `getShelf` → 403, non-admin `isPublic=true` → 403/false) and `EmailRecipientV2Service` (User A deleting default recipient does not touch User B's rows).

---

### `[C01-14]` OIDC Group Sync (`ON_LOGIN`) Retains Stale Admin Privileges on Empty Group Match, Non-Atomic OIDC State Check, Refresh Race, and Broken Bearer-Only Logout
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW10`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/service/oidc/OidcGroupMappingService.java#L77-L84`, `fable-api/src/main/java/org/fable/config/security/oidc/OidcStateService.java#L31-L39`, `fable-api/src/main/java/org/fable/config/security/filter/JwtAuthenticationFilter.java#L33`, `fable-api/src/main/java/org/fable/config/security/service/AuthenticationService.java#L194-L237`
* **Evidence & Failure Mechanism:**
  1. **OIDC `ON_LOGIN` Fails to Revoke Permissions When User Leaves All Mapped Groups (`OidcGroupMappingService.java#L77-L84`):**
     ```java
     if (groups == null || groups.isEmpty()) return;
     ...
     List<OidcGroupMappingEntity> matchingMappings = repository.findByOidcGroupClaimIn(groups);
     if (matchingMappings.isEmpty()) return;
     ```
     In `ON_LOGIN` (authoritative sync) mode, if an admin removes a user from the `fable-admins` group in their IdP so the user's `groups` claim is now empty (or contains only unmapped groups), both early returns exit **without clearing `permissionAdmin`, permissions, or library assignments** — leaving former admins with permanent admin access.
  2. **Non-Atomic OIDC State Consumption (`OidcStateService.java#L31-L39`):** `getIfPresent(state)` followed by `invalidate(state)` is a check-then-act race; concurrent callbacks with the same `state` can both pass validation.
  3. **Bearer-Only Logout Always Returns 401 (`JwtAuthenticationFilter.java#L33`, `LogoutService.java#L50-L63`):** Because `"/api/v1/auth/logout"` is in `JwtAuthenticationFilter.WHITELISTED_PATHS`, `JwtAuthenticationFilter` never authenticates `Authorization: Bearer ...` on `/api/v1/auth/logout`. `LogoutController` receives `AnonymousAuthenticationToken`, so `LogoutService.resolveUser()` fails with `401` whenever a client calls `/logout` with a Bearer header and omits `refreshToken` in the body.
  4. **Non-Transactional Refresh Token Rotation (`AuthenticationService.java#L194-L237`):** `refreshToken()` lacks `@Transactional`, allowing concurrent refresh requests with the same token to both observe `storedToken.isRevoked() == false` and mint multiple valid refresh token chains.
* **User / Live-App Impact:**
  Revoking a user's admin/group membership in Keycloak/Authentik does not strip their Fable privileges in `ON_LOGIN` mode; API/mobile clients logging out with a Bearer token fail with 401; concurrent refresh calls can bypass single-use token rotation.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `OidcGroupMappingService.syncUserGroups()`, when `"ON_LOGIN".equals(syncMode)` and `groups != null` (i.e. the IdP delivered the groups claim, even if empty or no mappings matched), proceed to `applyPermissions(perms, Set.of(), false, false)` and clear `user.setLibraries(new ArrayList<>())` (keeping early-return only when `groups == null` so missing claims don't accidentally wipe users).
  2. In `OidcStateService.validateAndConsume()`, replace `getIfPresent` + `invalidate` with atomic `if (STATE_CACHE.asMap().remove(state) == null) throw ...`.
  3. Remove `"/api/v1/auth/logout"` from `JwtAuthenticationFilter.WHITELISTED_PATHS` (and ignore invalid/expired Bearer tokens on `/api/v1/auth/logout` so refresh-token-only logout still succeeds when the access token has expired).
  4. Annotate `AuthenticationService.refreshToken()` with `@Transactional` (ideally with an atomic conditional update `UPDATE refresh_tokens SET revoked = true WHERE id = :id AND revoked = false`).
* **Regression & Side-Effect Check:**
  For `/api/v1/auth/logout`, ensure that if a client sends an **expired** `Authorization: Bearer` header alongside a valid `refreshToken` in the body, `JwtAuthenticationFilter` does not block the request with 401 before `LogoutService` can revoke the refresh token.
* **Suggested Verification:**
  Unit tests for `OidcGroupMappingService` (`ON_LOGIN` with empty/unmapped groups strips admin), `OidcStateService` (second concurrent consume throws), `LogoutController` (Bearer-only and expired-Bearer+refreshToken both return 200), and `AuthenticationService.refreshToken()`.

---

### `[C01-15]` Missing `AiPanelDetectionEnabledInterceptor` Coverage on `/scan-missing` & Unprotected DuckDuckGo Cover Proxy
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW11`)
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
* **Location:** `fable-api/src/main/java/org/fable/config/WebMvcConfig.java#L58-L59`, `fable-api/src/main/java/org/fable/controller/BookCoverController.java#L149-L151`
* **Evidence & Failure Mechanism:**
  1. `WebMvcConfig.addInterceptors()` (`#L58-L59`) registers `aiPanelDetectionEnabledInterceptor` only on `"/api/v1/ai/panel-flow/book/*/scan"` and `"/api/v1/ai/panel-flow/scan-books"`, omitting `"/api/v1/ai/panel-flow/scan-missing"`. Even when an admin disables AI Panel Detection globally (`ai_panel_detection_enabled = false`), `POST /api/v1/ai/panel-flow/scan-missing` bypasses the interceptor and launches a full background panel scan.
  2. `BookCoverController.getImages()` (`POST /api/v1/books/{bookId}/metadata/covers`, `#L149-L151`) has neither `@PreAuthorize("@securityUtil.canEditMetadata() or @securityUtil.isAdmin()")` nor `@CheckBookAccess(bookIdParam = "bookId")` (unlike every other endpoint in `BookCoverController`), allowing any unprivileged user to trigger outbound DuckDuckGo HTTP requests from the server.
* **User / Live-App Impact:**
  Admin feature-disable toggle for AI panel detection is bypassed on bulk missing scans; non-editor users can invoke server-side DuckDuckGo scraping.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add `"/api/v1/ai/panel-flow/scan-missing"` to `aiPanelDetectionEnabledInterceptor` path patterns in `WebMvcConfig.java#L59`.
  2. Add `@PreAuthorize("@securityUtil.canEditMetadata() or @securityUtil.isAdmin()")` and `@CheckBookAccess(bookIdParam = "bookId")` to `BookCoverController.getImages()`.
* **Regression & Side-Effect Check:**
  Verify UI only calls `POST /{bookId}/metadata/covers` inside the metadata/cover editor (which already requires `canEditMetadata` or `isAdmin`).
* **Suggested Verification:**
  MockMvc test asserting `403` on `POST /api/v1/ai/panel-flow/scan-missing` when `aiPanelDetectionEnabled = false`, and `403` on `POST /api/v1/books/{id}/metadata/covers` for a non-editor user.

---
