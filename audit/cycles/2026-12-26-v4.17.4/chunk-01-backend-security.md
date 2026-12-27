# Audit Report — Chunk 01: Backend Core, Security, Auth & Multi-User Isolation

* **Cycle ID:** `2026-12-26-v4.17.4`
* **Date:** `2026-12-26`
* **App Version / Commit:** `v4.17.4 / 61408234c`
* **Auditor Model:** `Research Subagent (Chunk 01)`
* **Scope Inspected:**
  * `fable-api/src/main/java/org/fable/config/security/` (all 34 files: `SecurityConfig`, `SecurityUtil`, `JwtUtils`, `ImageCacheConfig`, all 10 filters, `BookAccessAspect`, `LibraryAccessAspect`, `WebSocketAuthInterceptor`, all 8 OIDC classes, all 6 security services, all 3 userdetails classes)
  * `fable-api/src/main/java/org/fable/config/WebSocketConfig.java`, `WebMvcConfig.java`, `LoggingFilter.java`
  * `fable-api/src/main/java/org/fable/controller/` (all 58 controllers audited for `@PreAuthorize`, `@CheckBookAccess`, `@CheckLibraryAccess`, and service-level authorization)
  * `fable-api/src/main/java/org/fable/interceptor/` (all 5 interceptors)
  * `fable-api/src/main/java/org/fable/service/security/JwtSecretService.java`, `service/oidc/*`, `service/user/*`, `service/restriction/ContentRestrictionService.java`, `service/audit/*`, `service/library/LibraryVisibilityService.java`, `service/library/LibraryHealthService.java`, `service/library/LibraryService.java`
  * Supporting services verified for controller call traces: `AppSettingService`, `AiSearchService`, `ComicPanelFlowService`, `AdditionalFileService`, `SendEmailV2Service`, `EmailProviderV2Service`, `EmailRecipientV2Service`, `OpdsUserV2Service`, `OpdsBookService`, `KomgaService`, `KoreaderService`, `BookDownloadService`, `KoboEntitlementService`, `BookService`, `BookQueryService`, `BookUpdateService`, `BookMetadataService`, `BookReviewService`, `AuthorService`, `MagicShelfService`, `ShelfService`, `FileUploadService`, `FileMoveService`, `BookEventBroadcaster`, `NotificationService`, `GoogleParser`, and `docs/user-profiles-and-sandboxing.md`

---

## 1. Executive Summary

* **Overall Health Rating:** `High Risk` (for multi-user / sandboxed deployments; `Solid with Gaps` for single-admin LAN instances)
* **Findings Breakdown:** `P0: 6 | P1: 5 | P2: 4 | P3: 1`
* **High-Leverage Quick Wins (`⚡ QUICK WIN`):** `11`
* **Top 3 Takeaways:**
  1. **Multi-User & Library Sandboxing Can Be Bypassed Through Multiple Direct Vectors (P0):** Sandboxed non-admin users can download/delete arbitrary books across libraries via `AdditionalFileController` (`fileId` not checked against `bookId`), extract and search full text of private books via unprotected `AiSearchController` endpoints, email themselves inaccessible books via `SendEmailV2Controller`, and browse/download other libraries via `KomgaController` and `KoboController` (which also suffers from a cross-user singleton `token` race condition).
  2. **All Global Application Secrets Are Exposed to Every Authenticated User & Logs (P0/P1):** `GET /api/v1/settings` and `GET /api/v1/ai/search/llm-profiles` return plaintext OIDC `clientSecret`, Google/ComicVine/Hardcover `apiKey`, Amazon `cookie`, and AI `llmApiKey`/`embeddingApiKey` to any non-admin user; `/settings/export` fails to redact `llmApiKey`/`embeddingApiKey`; and `GoogleParser` logs the Google Books API key at `INFO` level on every lookup.
  3. **Auth & Session Hardening Gaps Exist in OIDC and JWTs (P0/P1):** `OidcAuthService` has a fallback lookup bug that bypasses `allowLocalAccountLinking = false` when auto-provisioning is enabled (enabling takeover of local `admin`), and `JwtUtils` issues access and refresh tokens with identical claims so revoked 30-day refresh tokens remain accepted as API/WebSocket access tokens after logout.

---

## 2. Top "Little Changes → Huge Wins" (`⚡ QUICK WIN`)

| ID | Title | Location (`file:line`) | Effort | Risk | Expected Payoff |
| :--- | :--- | :--- | :---: | :---: | :--- |
| `C01-QW1` | Verify `fileId` belongs to `bookId` & require `canDownload()` on additional-file download/delete (`C01-01`) | `AdditionalFileController.java:61`, `AdditionalFileService.java:60` | S | Low | Closes P0 cross-library arbitrary file download & deletion IDOR |
| `C01-QW2` | Redact secrets in `GET /api/v1/settings`, `/llm-profiles`, and `/settings/export` (`C01-02`) | `AppSettingController.java:41`, `AppSettingService.java:341`, `AiSearchController.java:42` | S | Low | Stops leaking OIDC client secret, provider API keys, Amazon cookies, and LLM keys to all users |
| `C01-QW3` | Enforce `allowLocalLinking` inside `OidcAuthService` lock fallback (`C01-04`) | `OidcAuthService.java:231` | S | Low | Prevents OIDC auto-provisioning from hijacking existing local `admin`/user accounts |
| `C01-QW4` | Add `@CheckBookAccess` / library visibility check to `SendEmailV2Controller` & `SendEmailV2Service` (`C01-06`) | `SendEmailV2Controller.java:27`, `SendEmailV2Service.java:48` | S | Low | Closes P0 cross-library book exfiltration via email |
| `C01-QW5` | Add `typ` (`access`/`refresh`) claim to `JwtUtils` and reject refresh tokens in `validateToken()` (`C01-08`) | `JwtUtils.java:40`, `AuthenticationService.java:203` | S | Low | Stops revoked 30-day refresh tokens from authenticating REST & WebSocket calls after logout |
| `C01-QW6` | Filter `BookEventBroadcaster` batch payload per recipient & scope library health to accessible libraries (`C01-10`) | `BookEventBroadcaster.java:71`, `LibraryController.java:43`, `LibraryHealthService.java:85` | S | Low | Eliminates cross-library book metadata & host path leaks over WebSockets and REST |
| `C01-QW7` | Redact `key=` query parameter before logging Google Books API URL (`C01-11`) | `GoogleParser.java:157` | S | Low | Immediately stops plaintext Google Books API key leakage into container logs |
| `C01-QW8` | Gate `?staged=true` to editors, delegate `LibraryAccessAspect` to `LibraryVisibilityService`, check `canAccessOpds` in `OpdsUserDetailsService` (`C01-12`) | `BookService.java:914`, `LibraryAccessAspect.java:40`, `OpdsUserDetailsService.java:20` | S | Low | Closes staging query bypass, admin personal-library bypass, and revoked-OPDS credential persistence |
| `C01-QW9` | Enforce ownership/admin checks on `MagicShelfService` & per-user scope on `EmailRecipientV2Service` (`C01-13`) | `MagicShelfService.java:49,112`, `EmailRecipientV2Service.java:44,83` | S | Low | Fixes private magic-shelf IDOR, non-admin public shelf creation, and cross-user email recipient corruption |
| `C01-QW10` | Strip permissions on empty OIDC group match (`ON_LOGIN`), make `OidcStateService` atomic, remove `/logout` from JWT whitelist (`C01-14`) | `OidcGroupMappingService.java:78`, `OidcStateService.java:35`, `JwtAuthenticationFilter.java:33` | S | Low | Fixes stale OIDC admin privilege retention, state replay race, and broken Bearer-only logout |
| `C01-QW11` | Add `/scan-missing` to `AiPanelDetectionEnabledInterceptor` & guard `BookCoverController.getImages` (`C01-15`) | `WebMvcConfig.java:58`, `BookCoverController.java:149` | S | Low | Enforces global AI panel kill-switch and stops unprivileged outbound DuckDuckGo proxying |

---

## 3. Detailed Findings

### `[C01-01]` Cross-Library Arbitrary File Download & Deletion IDOR in `AdditionalFileController` / `AdditionalFileService`
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW1`)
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

### `[C01-03]` Complete Cross-Library Content Exfiltration & Unauthorized Admin Actions in `AiSearchController`, `AiController`, and `ComicPanelFlowController`
* **Severity:** `P0`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/controller/AiSearchController.java#L42-L214`, `fable-api/src/main/java/org/fable/service/ai/AiSearchService.java#L144-L289`, `fable-api/src/main/java/org/fable/service/ai/AiSearchService.java#L304-L530`, `fable-api/src/main/java/org/fable/controller/AiController.java#L26-L28`, `fable-api/src/main/java/org/fable/controller/ComicPanelFlowController.java#L92-L122`, `fable-api/src/main/java/org/fable/service/ai/ComicPanelFlowService.java#L164-L272`
* **Evidence & Failure Mechanism:**
  None of the 20 endpoints in `AiSearchController` have `@PreAuthorize`, `@CheckBookAccess`, or `@CheckLibraryAccess`, and `AiSearchService` never injects or calls `LibraryVisibilityService` or `ContentRestrictionService`:
  * **Full-Text Exfiltration of Private Books:** A sandboxed user calls `POST /api/v1/ai/search/extract-and-embed/{bookId}` (`AiSearchController.java#L124-L129`) for an inaccessible `bookId`. `AiSearchService.extractAndEmbedBookInternal()` (`#L504-L535`) loads `bookRepository.findByIdWithBookFiles(bookId)` without checking access, extracts all text from the EPUB/PDF/CBX on disk, and embeds the chunks under the **attacker's `userId`**. The attacker then calls `POST /api/v1/ai/search/query` (`#L87-L110`) with `bookIds: [bookId]` and retrieves verbatim passages and LLM answers from the private book.
  * **Arbitrary Library Path Scanning:** `POST /api/v1/ai/search/scan-missing` (`#L132-L145`) accepts arbitrary `libraryPathIds` and embeds every book in those paths under the caller's `userId` while streaming private book titles over WebSocket (`#L190-L194`). `POST /api/v1/ai/search/scan-marked` (`#L148-L155`) similarly embeds all globally marked books across all libraries under the caller's `userId`.
  * **Cross-Library Enumeration & Global Mutation:** `GET /api/v1/ai/search/marked` (`#L179-L186`) calls `bookRepository.findMarkedBooksInfo()` directly and returns book IDs, titles, and library names across all libraries. `POST /api/v1/ai/search/mark` (`#L164-L176`) mutates `marked_for_ai_search` globally on arbitrary `bookIds`. `GET /stats` and `GET /stats/summary?libraryId=` (`#L189-L201`) accept any `libraryId` without access checks.
  * **Unrestricted Sidecar Control:** `POST /api/v1/ai/reload` (`AiController.java#L26`), `POST /api/v1/ai/search/reload` (`AiSearchController.java#L65`), `POST /api/v1/ai/search/stop-scan` (`#L158`), and `POST /api/v1/ai/panel-flow/stop-scan` (`ComicPanelFlowController.java#L119`) allow any non-admin user to reload global AI sidecars or abort another user's/admin's active batch scan.
  * **Panel Flow Path IDOR:** Unlike `ComicPanelFlowService.startScanBooksPanelFlow()` (`#L299-L316`, which properly filters via `libraryVisibilityService`), `ComicPanelFlowService.startScanMissingPanelFlow()` (`#L215-L272`) queries `bookRepository.findAllBookIdsByLibraryPathIdInAndBookType(deduplicatedPathIds, BookFileType.CBX)` without checking if `libraryPathIds` belong to accessible libraries, streaming private comic titles to the caller's WebSocket. `GET /api/v1/ai/panel-flow/directory-scan-status?libraryId=` (`ComicPanelFlowController.java#L97`) also lacks `@CheckLibraryAccess`.
* **User / Live-App Impact:**
  Complete breakdown of multi-user library isolation and parental content restrictions whenever AI Search or AI Panel Detection is enabled; any user can read the contents of other users' private books, enumerate titles across all libraries, and disrupt/reload shared AI sidecars.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add `@CheckBookAccess(bookIdParam = "bookId")` to `/extract-and-embed/{bookId}` and `/book-embeddings/{bookId}`.
  2. Enforce `libraryVisibilityService.getAccessibleLibraryIds(user)` + `contentRestrictionService` in `AiSearchService` for `embedBook`, `search`, `startScanMissingAiSearchEmbeddings` (validate `libraryPathIds` belong to accessible libraries), `startScanMarkedAiSearchEmbeddings`, `markBooksForAiSearch`, `getMarkedBooks`, `getEmbeddingStats`, `getAiSearchStatsSummary`, and `deleteBookEmbeddings`.
  3. Add `@PreAuthorize("@securityUtil.isAdmin()")` (or `canManageGlobalPreferences`) to `POST /api/v1/ai/reload`, `POST /api/v1/ai/search/reload`, and LLM profile management endpoints; restrict `/stop-scan` (both AI Search and Panel Flow) to admin or the user who initiated the active scan.
  4. In `ComicPanelFlowController` / `ComicPanelFlowService`, add `@CheckLibraryAccess` to `directory-scan-status` and filter `libraryPathIds` against `libraryVisibilityService.getAccessibleLibraryIds(currentUser)` in `startScanMissingPanelFlow`.
* **Regression & Side-Effect Check:**
  Ensure scheduled/system AI tasks (invoked via `TaskService`) still pass a valid user/system context when calling `scanMarkedAiSearchEmbeddings`. Check frontend AI Search modal error handling on `403`.
* **Suggested Verification:**
  Integration tests with two sandboxed users (User A in Library 1, User B in Library 2): assert User B gets `403` on `/extract-and-embed/{bookA}`, `/mark` with `[bookA]`, `/scan-missing` with `[pathA]`, `/ai/reload`, and receives empty results from `/marked` and `/query` for Library 1 books.

---

### `[C01-04]` OIDC `allowLocalAccountLinking = false` Bypass Allows Account Takeover of Local Accounts (Including Local `admin`)
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW3`)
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

### `[C01-05]` Cross-Library Isolation & Content-Restriction Bypass in Komga API + Kobo Book IDOR & Singleton Token Race
* **Severity:** `P0`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/controller/KomgaController.java#L65-L189`, `fable-api/src/main/java/org/fable/service/komga/KomgaService.java#L46-L280`, `fable-api/src/main/java/org/fable/controller/KoboController.java#L39,L50-L54,L73-L188`, `fable-api/src/main/java/org/fable/service/book/BookDownloadService.java#L236-L265`, `fable-api/src/main/java/org/fable/service/kobo/KoboEntitlementService.java#L275-L281`
* **Evidence & Failure Mechanism:**
  1. **Komga API Completely Unscoped (`KomgaService.java#L46-L280`):**
     * `getAllLibraries()` (`#L46`) calls `libraryRepository.findAll()`; `getLibraryById()` (`#L52`), `getAllSeries()` (`#L58`), `getSeriesById()` (`#L123`), `getBooksBySeries()` (`#L143`), `getAllBooks()` (`#L201`), `getBookById()` (`#L254`), and `getBookPages()` (`#L260`) perform **zero** `LibraryVisibilityService` or `ContentRestrictionService` checks.
     * `KomgaController.getSeriesThumbnail()` (`#L109-L121`) fetches the thumbnail of the first book in any `seriesId` without calling `opdsBookService.validateBookContentAccess()`.
     * *(Bonus crash bug)* `KomgaService.getCollections()` (`#L280`) calls `magicShelfService.getUserShelves()`, which calls `authenticationService.getAuthenticatedUser()` — throwing `IllegalStateException("Authenticated principal is not of type FableUser")` on every `/komga/api/v1/collections` request because Komga authenticates `OpdsUserDetails`.
  2. **Kobo Book Download, Metadata & Thumbnail IDOR (`KoboController.java#L73-L188`):**
     * `GET /api/kobo/{token}/v1/books/{bookId}/download` (`#L181-L187`) calls `bookDownloadService.downloadKoboBook(bookId, response)` (`BookDownloadService.java#L236-L265`), which loads `bookRepository.findById(bookId)` with **no `@CheckBookAccess`, no `LibraryVisibilityService`, and no `ContentRestrictionService` check**.
     * `GET /api/kobo/{token}/v1/library/{bookId}/metadata` (`#L136-L142`) calls `koboEntitlementService.getMetadataForBook(bookId, token)` (`KoboEntitlementService.java#L275-L281`) and thumbnail routes (`#L73-L120`) call `koboThumbnailService.getThumbnail(imageId)` with no library/content-restriction check.
  3. **Kobo Singleton Controller Mutable `token` Race (`KoboController.java#L39,L50-L54`):**
     * `KoboController` is a singleton `@RestController` with mutable instance state `private String token;` (`#L39`) mutated on every request via `@ModelAttribute public void captureToken(@PathVariable("token") String token) { this.token = token; }` (`#L50-L54`).
     * Under concurrent Kobo requests from User A and User B, Thread B overwrites `this.token` before Thread A finishes `initialization()`, `syncLibrary()`, or `getBookMetadata()`, causing User A's response payload to embed **User B's secret Kobo token** inside sync/download/cover URLs!
* **User / Live-App Impact:**
  * Any user with an OPDS/Komga credential can enumerate every library, series, and book across all users (including restricted/personal libraries) and fetch series covers.
  * Any user with `canSyncKobo` can download any EPUB/CBX book or fetch metadata from any inaccessible library simply by requesting `/api/kobo/{ownToken}/v1/books/{targetBookId}/download`.
  * Concurrent Kobo syncs between two users can leak User B's long-lived Kobo bearer token directly into User A's Kobo device configuration.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Remove `private String token;` and `@ModelAttribute captureToken` from `KoboController`; bind `@PathVariable("token") String token` as a method parameter on each handler that needs it.
  2. Add `@CheckBookAccess(bookIdParam = "bookId")` (or explicit `LibraryVisibilityService` + `ContentRestrictionService` checks for numeric `bookId` / `BL-{id}`) on Kobo download, metadata, reading-state, and thumbnail endpoints.
  3. In `KomgaService`, resolve the authenticated `OpdsUserDetails` → `FableUser`, filter all library/series/book queries through `LibraryVisibilityService.getAccessibleLibraryIds()` and `ContentRestrictionService`, call `validateBookContentAccess` on `getSeriesThumbnail`, and switch `getCollections()` to `magicShelfService.getUserShelvesForOpds(opdsUserId)`.
* **Regression & Side-Effect Check:**
  Verify Kobo proxy passthrough for non-numeric Kobo store UUIDs (only enforce `@CheckBookAccess` / local visibility when `StringUtils.isNumeric(bookId)` or `imageId.startsWith("BL-")`). Verify Komga Clean Mode (`?clean=true`) serialization remains intact.
* **Suggested Verification:**
  Concurrency test on `KoboController` with two tokens confirming no cross-contamination; integration tests asserting `403` for cross-library Kobo download/metadata and verifying Komga `/v1/libraries`, `/v1/series`, `/v1/books`, `/v1/collections` only return the OPDS user's accessible, unrestricted books.

---

### `[C01-06]` Cross-Library Book Exfiltration via Email (`SendEmailV2Controller` / `SendEmailV2Service`)
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW4`)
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

### `[C01-07]` Content Restrictions Bypassed on Paginated Grid (`GET /api/v1/books/paged`), Library Book Endpoints, Batch Endpoint, and Public Shelves (`GET /api/v1/shelves/{shelfId}/books`)
* **Severity:** `P1`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/book/BookService.java#L173-L199`, `fable-api/src/main/java/org/fable/service/book/BookService.java#L791-L843`, `fable-api/src/main/java/org/fable/service/book/BookQueryService.java#L108-L166`, `fable-api/src/main/java/org/fable/service/library/LibraryService.java#L398-L408`, `fable-api/src/main/java/org/fable/service/ShelfService.java#L127-L132`
* **Evidence & Failure Mechanism:**
  1. **Paginated Grid Skips Content Restrictions:** While `BookQueryService.getAllBooksByLibraryIds()` (`#L90`) applies `contentRestrictionService.applyRestrictions(books, userId)`, `BookService.getBooksPaged()` (`#L791-L843`) and `BookQueryService.findAllPagedCustom()` (`#L108-L166`) **never apply content restrictions** (neither as JPA `Specification` predicates nor post-query).
  2. **Batch & Library Endpoints Skip Content Restrictions:** `BookService.getBooksByIds()` (`GET /api/v1/books/batch`, `#L173-L199`) and `LibraryService.getBook()` / `getBooks()` (`GET /api/v1/libraries/{libraryId}/book[/{bookId}]`, `#L398-L408`) never call `contentRestrictionService.applyRestrictions(...)`.
  3. **Public Shelf Leaks Cross-Library & Restricted Books (`ShelfService.java#L127-L132`):** `GET /api/v1/shelves/{shelfId}/books` is gated by `@PreAuthorize("@securityUtil.canReadShelf(#shelfId)")`, which grants access to any authenticated user when `shelf.isPublic() == true`. `ShelfService.getShelfBooks(shelfId)` immediately returns `bookRepository.findAllWithMetadataByShelfId(shelfId)` without filtering by `libraryVisibilityService.getAccessibleLibraryIds(user)` or `contentRestrictionService`.
* **User / Live-App Impact:**
  Users with parental/content restrictions (age rating, excluded tags/categories/moods/ratings, or allow-only lists) can see all restricted books in the main paginated library browser (`/api/v1/books/paged`), `/api/v1/libraries/{id}/book`, `/api/v1/books/batch`, and public shelves. Additionally, any public shelf containing books from a restricted/admin library leaks those books' full metadata to sandboxed users who cannot access that library.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. *(Immediate S-effort)* Filter `ShelfService.getShelfBooks()`, `LibraryService.getBook()`/`getBooks()`, and `BookService.getBooksByIds()` through `libraryVisibilityService` (for shelves) and `contentRestrictionService.applyRestrictions(...)`.
  2. Build a `Specification<BookEntity>` helper in `ContentRestrictionService` (or `AppBookSpecification`) for `EXCLUDE`/`ALLOW_ONLY`/`AGE_RATING` rules and combine it in `BookService.getBooksPaged()` so both page results and `totalElements` accurately exclude restricted books.
* **Regression & Side-Effect Check:**
  When a user has zero `UserContentRestrictionEntity` rows (the common case), the specification builder must short-circuit to `null` (no extra JOINs, zero query overhead). Verify `BookAccessAspect` and `ContentRestrictionService` agree on age-rating boundary semantics (`ageRating < maxAgeRating`).
* **Suggested Verification:**
  Integration tests with a user having an `EXCLUDE` tag/category/age restriction: verify `/api/v1/books/paged`, `/api/v1/books/batch`, `/api/v1/libraries/{id}/book`, and `/api/v1/shelves/{publicShelfId}/books` omit restricted books and books from unassigned libraries.

---

### `[C01-08]` Refresh Tokens Accepted as 30-Day Access Tokens Across All HTTP Filters & WebSockets (Survives Logout and Password Reset)
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW5`)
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

### `[C01-09]` Cross-Library IDOR on File Metadata, Book Reviews, Book Authors, Bookdrop Covers, File Upload, Sidecars, and Bulk Metadata/Cover/Move Operations
* **Severity:** `P1`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/controller/BookController.java#L166-L178`, `fable-api/src/main/java/org/fable/controller/BookReviewController.java#L32-L68`, `fable-api/src/main/java/org/fable/controller/AuthorController.java#L55-L59`, `fable-api/src/main/java/org/fable/controller/BookMediaController.java#L120-L130`, `fable-api/src/main/java/org/fable/controller/FileUploadController.java#L33-L42`, `fable-api/src/main/java/org/fable/controller/SidecarController.java#L88-L140`, `fable-api/src/main/java/org/fable/controller/MetadataController.java#L81-L139`, `fable-api/src/main/java/org/fable/controller/BookCoverController.java#L98-L145`, `fable-api/src/main/java/org/fable/service/book/BookUpdateService.java#L126-L143`, `fable-api/src/main/java/org/fable/controller/FileMoveController.java#L30`
* **Evidence & Failure Mechanism:**
  Multiple endpoints lack `@CheckBookAccess`, `@CheckLibraryAccess`, or `LibraryVisibilityService` scoping, enabling cross-library reads (for any authenticated user) or cross-library mutations (for non-admin users who hold a feature permission such as `canUpload`, `canEditMetadata`, `canBulkEditMetadata`, or `canManageLibrary`):
  * **Any authenticated user (cross-library read):**
    * `GET /api/v1/books/{bookId}/cbx/metadata/comicinfo` & `GET /api/v1/books/{bookId}/file-metadata` (`BookController.java#L166-L178` → `BookMetadataService.java#L214-L233`): reads embedded file metadata directly from disk for any `bookId`.
    * `GET /api/v1/reviews/book/{bookId}` (`BookReviewController.java#L32-L40` → `BookReviewService.java#L39-L74`): returns reviews of any `bookId`.
    * `GET /api/v1/authors/book/{bookId}` (`AuthorController.java#L55-L59` → `AuthorService.java#L21-L25`): returns authors of any `bookId`.
    * `GET /api/v1/media/bookdrop/{bookdropId}/cover` (`BookMediaController.java#L120-L130`): missing `@PreAuthorize("@securityUtil.canAccessBookdrop() or @securityUtil.isAdmin()")`.
  * **Non-admin users with a specific permission (cross-library write):**
    * `POST /api/v1/files/upload` (`FileUploadController.java#L33-L42` → `FileUploadService.java#L69-L100`): lacks `@CheckLibraryAccess(libraryIdParam = "libraryId")`; any user with `canUpload` can upload files directly into another user's personal library or admin library.
    * `POST/GET /api/v1/libraries/{libraryId}/sidecar/{export-all,backup,backup-history,import-all}` (`SidecarController.java#L88-L140`): lacks `@CheckLibraryAccess(libraryIdParam = "libraryId")`; `SidecarService` performs no library visibility check.
    * `POST/DELETE /api/v1/reviews/...` (`BookReviewController.java#L45-L68`): lacks `@CheckBookAccess` / book-library check.
    * Bulk metadata & cover endpoints (`MetadataController.java#L81-L139`, `BookCoverController.java#L98-L145`), `BookUpdateService.assignFileTypeToBooks()` (`#L126-L143`), `FileMoveController.moveFiles()` (`FileMoveService.java#L55-L84`), `BookController.attachBookFiles()` (`#L385`), `BookController.createPhysicalBook()` (`#L134`), and `BookController.findDuplicates()` (`#L344`) accept `bookIds` / `libraryId` without verifying membership in `libraryVisibilityService.getAccessibleLibraryIds(user)`.
* **User / Live-App Impact:**
  Sandboxed users can probe private books' embedded metadata, authors, reviews, and bookdrop covers. Non-admin users granted `canUpload` or `canEditMetadata` for their own personal library can inject files, overwrite/wipe metadata/covers, or trigger sidecar imports on libraries they are not assigned to.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add `@CheckBookAccess(bookIdParam = "bookId")` to `getComicInfoMetadata`, `getFileMetadata`, `BookReviewController` (`listByBook`, `refreshReviews`, `deleteAllByBookId`), and `AuthorController.getAuthorsByBookId`.
  2. Add `@PreAuthorize("@securityUtil.canAccessBookdrop() or @securityUtil.isAdmin()")` to `BookMediaController.getBookdropCover`.
  3. Add `@CheckLibraryAccess(libraryIdParam = "libraryId")` to `FileUploadController.uploadFile` and the four library-level endpoints in `SidecarController`.
  4. Introduce a small shared helper (e.g. `libraryVisibilityService.assertBooksAccessible(user, bookIds)` / `assertLibraryAccessible(user, libraryId)`) and invoke it in bulk metadata/cover/move/file-type/attachment/physical-book/duplicate services (matching the existing pattern in `BookUpdateService.releaseFromStaging()` at `BookUpdateService.java#L155-L157`).
* **Regression & Side-Effect Check:**
  In `BookUpdateService.assignFileTypeToBooks()` (`#L128`), note it currently checks only `CAN_MANAGE_LIBRARY` without `isAdmin()`; aligning it to `isAdmin() || CAN_MANAGE_LIBRARY` avoids breaking admins lacking that explicit bit. Ensure background/system callers of bulk cover/metadata services handle `system` user (`id = -1L`) cleanly.
* **Suggested Verification:**
  Add controller/service security tests verifying `403` for cross-library calls on each listed endpoint when authenticated as a non-admin user restricted to Library B.

---

### `[C01-10]` WebSocket Multi-User Isolation Leaks (`BookEventBroadcaster` Batch Broadcast & Global `/topic/library-health`)
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C01-QW6`)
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

### `[C01-16]` Security Filter Chain Hygiene, Dead Code & Pre-Rate-Limit Admin Enumeration (`SecurityConfig`, `CoverJwtFilter`, `ImageCacheConfig`, `LoginRateLimitService`, `AuthenticationService`)
* **Severity:** `P3`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/config/security/SecurityConfig.java#L54,L113,L124,L148-L149`, `fable-api/src/main/java/org/fable/config/security/ImageCacheConfig.java#L12-L23`, `fable-api/src/main/java/org/fable/config/security/filter/ImageCachingFilter.java#L12`, `fable-api/src/main/java/org/fable/config/security/service/LoginRateLimitService.java#L16-L44`, `fable-api/src/main/java/org/fable/config/security/service/AuthenticationService.java#L125-L135`
* **Evidence & Failure Mechanism:**
  1. `SecurityConfig.COMMON_PUBLIC_ENDPOINTS` (`#L54`) lists `"/kobo/**"` (dead path; actual Kobo controller is `/api/kobo/**` matched by `koboSecurityChain`), and both `koreaderSecurityChain` (`#L113`) and `koboSecurityChain` (`#L124`) share `@Order(3)`.
  2. `coverJwtApiSecurityChain` (`#L148-L149`) registers `dualJwtAuthenticationFilter` after `coverJwtFilter`, but `CoverJwtFilter` (`AbstractQueryParameterJwtFilter.java#L33-L36`) terminates with 401 whenever `?token=` is missing, making `dualJwtAuthenticationFilter` unreachable dead wiring on `/api/v1/media/**`.
  3. `ImageCachingFilter` is annotated `@Component` (auto-registered by Spring Boot on `/*`) **and** instantiated a second time via `new ImageCachingFilter()` in `ImageCacheConfig.java#L15`, causing double filter registration; it also emits `Cache-Control: public` (shared-proxy cacheable) on authenticated book/CBX page URLs.
  4. `LoginRateLimitService.java` is completely unused dead code superseded by `AuthRateLimitService` (and has an unbounded Caffeine cache without `.maximumSize()`).
  5. `AuthenticationService.loginUser()` (`#L125-L135`) evaluates `isOidcForceOnlyMode()` and looks up `userRepository.findByUsername(username)` **before** calling `authRateLimitService.checkLoginRateLimit()`, allowing un-rate-limited enumeration of admin usernames via the `OIDC_ONLY_MODE` vs `INVALID_CREDENTIALS` error distinction when OIDC-only mode is enabled.
* **User / Live-App Impact:**
  Maintainability confusion in security configuration, redundant servlet filter invocation on every request, shared-cache header on private media, and minor admin-username oracle in OIDC-only mode.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Remove dead `"/kobo/**"` from `COMMON_PUBLIC_ENDPOINTS`, assign distinct `@Order` values to all filter chains, remove dead `dualJwtAuthenticationFilter` from `coverJwtApiSecurityChain` (or allow Bearer fallback in `AbstractQueryParameterJwtFilter` like `EpubStreamingJwtFilter`), remove `@Component` from `ImageCachingFilter` (or delete `ImageCacheConfig`) and switch `Cache-Control` to `private`, delete unused `LoginRateLimitService`, and move the rate-limit check in `AuthenticationService.loginUser()` above the OIDC-only check.
* **Regression & Side-Effect Check:**
  Confirm browser caching of covers/thumbnails still works identically with `Cache-Control: private, max-age=3600` (browsers cache `private` responses; only shared proxies/CDNs skip them).
* **Suggested Verification:**
  Application startup test verifying distinct `SecurityFilterChain` order and single `ImageCachingFilter` registration; login rate-limit test with OIDC-only mode enabled.

---

## 4. Areas Verified Clean (No Issues Found)

* `fable-api/src/main/java/org/fable/config/security/SecurityConfig.java#L261-L310` & `WebSocketConfig.java#L50-L71` — checked CORS and WebSocket origin configuration; confirmed safe default (same-origin only when `ALLOWED_ORIGINS` is empty) and `allowCredentials(false)` enforced when `*` wildcard is configured.
* `fable-api/src/main/java/org/fable/config/LoggingFilter.java` — checked dev-profile request logging; confirmed `@Profile("dev")` only and sensitive headers (`authorization`, `cookie`, `x-auth-token`, `x-api-key`, `proxy-authorization`) are redacted.
* `fable-api/src/main/java/org/fable/config/security/filter/KoboAuthFilter.java` — checked Kobo token logging & permission check; confirmed invalid tokens are masked (`substring(0, 6) + "…[REDACTED]"`) and `permissionSyncKobo` is enforced.
* `fable-api/src/main/java/org/fable/config/security/filter/KoreaderAuthFilter.java` — checked password comparison; confirmed constant-time hex comparison via `Md5Util.constantTimeEqualsHex`.
* `fable-api/src/main/java/org/fable/config/security/filter/KomgaCleanContextFilter.java` & `interceptor/KomgaCleanInterceptor.java` — checked `ThreadLocal` lifecycle; confirmed `KomgaCleanContext.clear()` is guaranteed in `finally` even on filter exceptions or async dispatch.
* `fable-api/src/main/java/org/fable/config/security/oidc/OidcTokenValidator.java` & `BackchannelLogoutService.java` — checked JWT/OIDC signature & claim verification; confirmed RSA/EC algorithm whitelist (blocks `none` and HS256 key-confusion), `iss`/`aud`/`azp`/`exp`/`iat`/`nonce`/`at_hash` verification, backchannel-logout `events` + no-`nonce` + bounded JTI replay cache.
* `fable-api/src/main/java/org/fable/config/security/service/AuthenticationService.java#L139-L147` — checked login timing oracle; confirmed constant-time dummy BCrypt verification for unknown usernames plus IP and per-username Caffeine-bounded rate limiting in `AuthRateLimitService`.
* `fable-api/src/main/java/org/fable/service/security/JwtSecretService.java` — checked secret generation; confirmed 256-bit `SecureRandom` secret persisted once with double-checked `ReentrantLock`.
* `fable-api/src/main/java/org/fable/service/audit/AuditService.java` & `GeoIpService.java` — checked audit logging & privacy; confirmed GeoIP is disabled by default (`app.geo-ip.enabled=false`), uses HTTPS with 2s timeout, skips private/loopback IPs, and uses a bounded Caffeine cache (`maximumSize(5_000)`).
* `fable-api/src/main/java/org/fable/controller/AuditLogController.java`, `ContentRestrictionController.java`, `OidcGroupMappingController.java`, `UserController.java`, `UserService.java#L47-L95`, `TaskController.java`, `PathController.java`, `IconController.java`, `BookdropFileController.java`, `CustomFontController.java`, `HardcoverSyncSettingsController.java`, `KoboSettingsController.java`, `KoreaderUserController.java`, `OpdsUserV2Controller.java`, `EmailProviderV2Controller.java`, `UserStatsController.java`, `MetadataTaskController.java`, `LogNotificationController.java`, `SetupController.java`, `PublicAppSettingController.java`, `HealthcheckController.java`, `VersionController.java` — checked endpoint `@PreAuthorize` gates and self/owner scoping; confirmed proper admin/permission guards and user-ID scoping (e.g. `UserService.updateUser` guards `permissions`, `assignedLibraries`, and `showLibrary` with `actorIsAdmin`; `CustomFontController`, `OpdsUserV2Service`, `EmailProviderV2Service` all scope by authenticated `userId`).
* `fable-api/src/main/java/org/fable/controller/AnnotationController.java`, `BookMarkController.java`, `BookNoteController.java`, `BookNotesV2Controller.java`, `NotebookController.java`, `ReadingSessionController.java` — checked backing services; confirmed all CRUD queries strictly scope by `authenticatedUser.getId()` (`findByIdAndUserId` / `findByBookIdAndUserId`).
* `fable-api/src/main/java/org/fable/controller/AudiobookReaderController.java`, `CbxReaderController.java`, `EpubReaderController.java`, `PdfReaderController.java`, `PdfAnnotationController.java` — confirmed every book-scoped endpoint carries `@CheckBookAccess(bookIdParam = "bookId")`.
* `fable-api/src/main/java/org/fable/service/opds/OpdsBookService.java` — checked OPDS feed and `validateBookContentAccess()`; confirmed `LibraryVisibilityService` and `ContentRestrictionService` are consistently applied across OPDS catalog, download, and cover routes.

---

## 5. Deferred / Out-of-Scope Observations

* **`→ Hand off to Chunk 02 (DB/JPA & Performance)`:** `BookAccessAspect.checkBookAccess()` (`BookAccessAspect.java#L48-L61`) runs outside a transaction before non-`@Transactional` controller methods, loads `BookEntity` via `bookRepository.findById(bookId)`, and passes it to `contentRestrictionService.applyRestrictions()`, which accesses lazy collections `metadata.getCategories()`, `getTags()`, and `getMoods()` (`ContentRestrictionService.java#L166-L185`). Verify `spring.jpa.open-in-view` / `@EntityGraph` behavior so this never triggers `LazyInitializationException` or N+1 queries when content restrictions are configured.
* **`→ Hand off to Chunk 05 (External Reader Protocols)`:** `KomgaService.getCollections()` (`KomgaService.java#L280`) currently crashes with `IllegalStateException` on every call because `magicShelfService.getUserShelves()` expects `FableUser` instead of `OpdsUserDetails`; also verify whether staged books (`staged = true`) should be excluded from OPDS, Kobo, Komga, and KOReader feeds.
* **`→ Hand off to Chunk 06 (AI Stack)`:** `AiSearchService.scanInProgress` and `ComicPanelFlowService.batchScanRunning` are process-wide singletons (`AtomicBoolean`), meaning one user's scan blocks all other users from scanning and shares a global `stopRequested` flag; also verify `AiSearchService` sidecar `/v1/search` and `/v1/embed-status/{jobId}` ownership enforcement inside `docker/ai-search`.
