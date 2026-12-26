# Audit Report — Chunk 05: External Reader Protocols & Streaming Integrations

* **Cycle ID:** `2026-12-26-v4.17.4`
* **Date:** `2026-12-26`
* **App Version / Commit:** `v4.17.4 / 61408234c`
* **Auditor Model:** Audit Subagent (Chunk 05)
* **Scope Inspected:**
  * `fable-api/src/main/java/org/fable/service/kobo/` (all 14 services)
  * `fable-api/src/main/java/org/fable/service/komga/KomgaService.java`, `mapper/komga/KomgaMapper.java`, `config/KomgaCleanBeanPropertyWriter.java`, `context/KomgaCleanContext.java`, `interceptor/KomgaCleanInterceptor.java`, `interceptor/KomgaEnabledInterceptor.java`, `config/security/filter/KomgaCleanContextFilter.java`
  * `fable-api/src/main/java/org/fable/service/koreader/` (`KoreaderService`, `KoreaderUserService`), `config/security/filter/KoreaderAuthFilter.java`
  * `fable-api/src/main/java/org/fable/service/opds/` (`OpdsFeedService`, `OpdsBookService`, `MagicShelfBookService`, `OpdsUserV2Service`), `repository/BookOpdsRepository.java`, `config/security/service/OpdsUserDetailsService.java`
  * `fable-api/src/main/java/org/fable/service/email/` (`SendEmailV2Service`, `EmailProviderV2Service`, `EmailRecipientV2Service`), `mapper/EmailProviderV2Mapper.java`
  * `fable-api/src/main/java/org/fable/service/FileStreamingService.java`, `service/book/BookDownloadService.java`, `service/book/BookService.java` (`streamBookContent`)
  * `fable-api/src/main/java/org/fable/service/reader/` (`CbxReaderService`, `PdfReaderService`, `EpubReaderService`, `AudiobookReaderService`, `AudioFileUtilityService`, `AudioMetadataService`, `FfprobeService`)
  * `fable-api/src/main/java/org/fable/service/progress/ReadingProgressService.java`, `service/ReadingSessionService.java`
  * Controllers: `KoboController`, `KoboSettingsController`, `KomgaController`, `KoreaderController`, `KoreaderUserController`, `OpdsController`, `OpdsUserV2Controller`, `SendEmailV2Controller`, `EmailProviderV2Controller`, `EmailRecipientV2Controller`, `CbxReaderController`, `PdfReaderController`, `EpubReaderController`, `AudiobookReaderController`, `BookMediaController`, `BookController`, `ReadingSessionController`
  * Supporting references: `LibraryVisibilityService`, `BookAccessAspect`, `AuthenticationService`, `MagicShelfService`, `ImageCachingFilter`, `KoboAuthFilter`, `docs/Komga-API.md`, `docs/komga-clean-mode.md`

---

## 1. Executive Summary

* **Overall Health Rating:** `High Risk`
* **Findings Breakdown:** `P0: 6 | P1: 8 | P2: 8 | P3: 1` (Total: `23` findings)
* **High-Leverage Quick Wins (`⚡ QUICK WIN`):** `11`
* **Top 3 Takeaways:**
  1. **Severe multi-user, personal-sandbox, content-restriction, and staging isolation breaches across all external reader protocols and email delivery:** `KoboController` stores each request's Kobo auth token in a mutable singleton instance field (leaking tokens across concurrent users); `KomgaService` exposes every library/series/book in the database with zero user/library/restriction/staging checks; `KoboController`/`KoboAutoShelfService` and `SendEmailV2Controller` allow any permitted user to download/email any book in any library (including other users' personal libraries and unreviewed staged books); `EmailRecipientV2Service.deleteEmailRecipient` mutates random *other* users' recipients via `findAll()`; and OPDS leaks `staged = true` books, ignores library visibility on shelves/magic shelves, and ignores revoked `permissionAccessOpds` on most endpoints.
  2. **Hard functional breakages in live features:** `KomgaService.getBookPageImage` has an inverted `if (isPDF)` branch that sends PDFs to `cbxReaderService` and CBX comics to `pdfReaderService` (breaking 100% of Komga page reading); `GET /komga/api/v1/collections` always throws HTTP 500 (`IllegalStateException` casting `OpdsUserDetails` to `FableUser`); `ReadingSessionService` mixes `0..1` and `0..100` progress scales, misclassifying every book/audiobook with `>= 1%` progress as "Completed (100%)"; and `BookDownloadService.downloadFolderAsZip` buffers entire multi-GB folder audiobooks twice in JVM heap (`ByteArrayOutputStream` + `.toByteArray()`).
  3. **High-payoff low-effort reliability & performance wins:** Fixing the 11 `⚡ QUICK WIN` items eliminates cross-user token leakage, restores Komga page/collection endpoints, fixes stats progress distributions, stops comic reader crashes on 10+ digit filenames, eliminates redundant per-EPUB-resource DB queries and duplicate audiobook cover parses, and fixes OPDS XML escaping + full-table `ORDER BY RAND()` scans.

---

## 2. Top "Little Changes → Huge Wins" (`⚡ QUICK WIN`)

| ID | Title | Location (`file:line`) | Effort | Risk | Expected Payoff |
| :--- | :--- | :--- | :---: | :---: | :--- |
| `C05-QW1` | Remove mutable `token` field on singleton `KoboController` | `KoboController.java:37` | S | Low | Eliminates P0 cross-user Kobo auth token leakage under concurrent syncs (`C05-01`) |
| `C05-QW2` | Add `@CheckBookAccess` & visibility checks on Email Book endpoints | `SendEmailV2Controller.java:26` | S | Low | Closes P0 cross-library/sandbox/restricted-book email exfiltration (`C05-04`) |
| `C05-QW3` | Scope `EmailRecipientV2Service` queries to `user.getId()` | `EmailRecipientV2Service.java:81` | S | Low | Eliminates P0 cross-user default-recipient corruption & multi-default crashes (`C05-05`) |
| `C05-QW4` | Flip inverted `if (isPDF)` branch in `KomgaService.getBookPageImage` | `KomgaService.java:347` | S | Low | Immediately unbreaks 100% of Komga comic & PDF page reading (`C05-07`) |
| `C05-QW5` | Use `getUserShelvesForOpds(opdsUserId)` in `KomgaService.getCollections` | `KomgaService.java:283` | S | Low | Fixes guaranteed HTTP 500 on `GET /komga/api/v1/collections` (`C05-08`) |
| `C05-QW6` | Fix `0..1` vs `0..100` progress scale math in `ReadingSessionService` | `ReadingSessionService.java:438` | S | Low | Fixes broken Book Distributions, Listening Completion & Finish Funnel stats (`C05-10`) |
| `C05-QW7` | Remove `readOnly = true` on `KoboSettingsService.getCurrentUserSettings` | `KoboSettingsService.java:31` | S | Low | Fixes broken first-time Kobo settings/shelf initialization in read-only tx (`C05-12`) |
| `C05-QW8` | Stop overwriting primary format progress when updating alt format + validate `bookFile` ownership | `ReadingProgressService.java:286` | S | Low | Prevents audiobook/alt-format progress from clobbering EPUB/PDF progress & closes IDOR (`C05-13`) |
| `C05-QW9` | Replace `Integer.parseInt` in `CbxReaderService.sortNaturally` & stop retrying on client disconnect | `CbxReaderService.java:490` | S | Low | Eliminates crashes on 10+ digit comic filenames and 20x retry storms on fast page flips (`C05-15`) |
| `C05-QW10` | Add `Cache-Control`/`ETag` to OPDS/Komga/Kobo images, fix `Expires` format, collapse 3x EPUB & 2x audiobook lookups | `EpubReaderController.java:59` | S | Low | Cuts DB queries 3x per EPUB asset, halves audiobook cover disk I/O, enables client image caching (`C05-16`) |
| `C05-QW11` | XML-escape OPDS `<id>`, clamp `size >= 1`, and push `LIMIT` into OPDS `/surprise` query | `OpdsFeedService.java:320` | S | Low | Prevents malformed OPDS XML feeds, `size<=0` HTTP 500s, and full-table `ORDER BY RAND()` scans (`C05-19`) |

---

## 3. Detailed Findings

### `[C05-01]` Mutable `token` Instance Field on Singleton `KoboController` Leaks Cross-User Kobo Auth Tokens
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW1)`
* **Location:** `fable-api/src/main/java/org/fable/controller/KoboController.java#L37-L67`, `#L133-L143`
* **Evidence & Failure Mechanism:**
  `KoboController` is a default Spring singleton `@RestController` that declares a mutable instance field `private String token;` (line 37), mutated on every incoming request by `@ModelAttribute public void captureToken(@PathVariable("token") String token) { this.token = token; }` (lines 50–53). Handlers `initialization()` (line 58), `syncLibrary()` (line 65), and `getBookMetadata()` (line 138) then read `this.token` and embed it directly into returned `image_url_template`, `library_sync`, and book `downloadUrl` strings. When User A and User B sync Kobo devices concurrently, Thread B overwrites `this.token` with User B's token before Thread A builds its response—handing User B's long-lived Kobo bearer token (which authenticates as User B in `KoboAuthFilter`) directly to User A's device.
* **User / Live-App Impact:**
  Cross-user credential disclosure and account hijacking on multi-user Fable instances; User A's Kobo device will subsequently sync/download books using User B's identity and libraries.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Delete the `private String token;` field and `captureToken` `@ModelAttribute` method. Accept `@PathVariable("token") String token` as a method parameter on `initialization`, `syncLibrary`, and `getBookMetadata`.
* **Regression & Side-Effect Check:**
  Zero schema or API contract change; URL mappings (`/api/kobo/{token}/...`) remain identical.
* **Suggested Verification:**
  Add a unit/MockMvc concurrency test executing `/api/kobo/{tokenA}/v1/initialization` and `/api/kobo/{tokenB}/v1/initialization` concurrently across threads and asserting each response contains exclusively its own token.

---

### `[C05-02]` Complete Multi-User Library, Personal Sandbox, Content Restriction & Staging Isolation Bypass Across Komga API
* **Severity:** `P0`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/komga/KomgaService.java#L45-L278`, `fable-api/src/main/java/org/fable/controller/KomgaController.java#L60-L150`
* **Evidence & Failure Mechanism:**
  Only three binary endpoints in `KomgaController` (`getBookPage`, `downloadBook`, `getBookThumbnail`) call `opdsBookService.validateBookContentAccess(...)`. Every metadata/listing endpoint and `getSeriesThumbnail` completely bypasses `LibraryVisibilityService`, `ContentRestrictionService`, and `staged` filtering:
  * `KomgaService.getAllLibraries()` (L45–49) calls `libraryRepository.findAll()` — returns every library in the DB, including other users' personal libraries (`owner_user_id != null`) and unassigned libraries.
  * `KomgaService.getLibraryById(libraryId)` (L51–55) returns any library by ID without checking visibility.
  * `KomgaService.getAllSeries(...)` (L57–117), `getSeriesById(...)` (L119–138), and `getBooksBySeries(...)` (L140–193) query `bookRepository.findDistinctSeriesNames*` and `findBooksBySeriesName*` across all libraries or any caller-supplied `library_id` / `seriesId` prefix (`<libraryId>-<slug>`), with zero user visibility, content-restriction, or `staged = false` filtering.
  * `KomgaController.getSeriesThumbnail(seriesId)` (L110–122) resolves `firstBookId` from `komgaService.getBooksBySeries(...)` and calls `bookService.getBookThumbnail(firstBookId)` directly **without** calling `opdsBookService.validateBookContentAccess`.
  * `KomgaService.getAllBooks(...)` (L195–214), `getBookById(bookId)` (L254–258), and `getBookPages(bookId)` (L260–278) query `bookRepository` globally without library visibility, content restriction, or `staged` checks.
  * Furthermore, `OpdsUserDetailsService` does not enforce `permissionAccessOpds`, so even users whose OPDS/Komga permission was revoked retain full access.
* **User / Live-App Impact:**
  Any user with an OPDS credential can enumerate every library (including server filesystem paths via `KomgaMapper.toKomgaLibraryDto` L34), list every book/series in other users' personal sandboxed libraries, view restricted adult/age-gated metadata and unreviewed staged books, and download their series thumbnails.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Resolve the authenticated `OpdsUserDetails` user ID in `KomgaService` (and verify `permissionAccessOpds || permissionAdmin`), compute `Set<Long> accessibleLibraryIds = libraryVisibilityService.getAccessibleLibraryIds(user)`, validate requested `libraryId` / `bookId` against `accessibleLibraryIds` + `ContentRestrictionService` + `(staged == false && deleted == false)` across all repository queries and single-item lookups, and call `opdsBookService.validateBookContentAccess` in `getSeriesThumbnail`.
* **Regression & Side-Effect Check:**
  Requires scoping `BookRepository` Komga queries to `libraryIds` and `(b.staged IS NULL OR b.staged = false)`. Verify Komga clients (Tachiyomi/Mihon/Komelia) with both admin and restricted non-admin OPDS accounts.
* **Suggested Verification:**
  Integration tests with User A (assigned Library 1 + Personal Library P1) and User B (assigned Library 2 + restricted tags + staged book) verifying User A cannot list or fetch Library 2, P1 (if admin with `show_in_admin_catalog = false`), restricted books, or staged books via any `/komga/api/**` endpoint.

---

### `[C05-03]` Kobo Download, Metadata, Thumbnail, Snapshot & Auto-Shelf Bypass Library Visibility, Sandboxing, Restrictions & Staging
* **Severity:** `P0`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/controller/KoboController.java#L70-L190`, `fable-api/src/main/java/org/fable/service/kobo/KoboEntitlementService.java#L111-L141, #L276-L282`, `fable-api/src/main/java/org/fable/service/kobo/KoboThumbnailService.java#L17-L31`, `fable-api/src/main/java/org/fable/service/kobo/KoboAutoShelfService.java#L31-L88`, `fable-api/src/main/java/org/fable/service/kobo/KoboLibrarySnapshotService.java#L132-L158`
* **Evidence & Failure Mechanism:**
  1. **Direct IDOR on Download & Metadata:** `KoboController.downloadBook` (L183–185) calls `bookDownloadService.downloadKoboBook(Long.parseLong(bookId), response)` with **no** `@CheckBookAccess`, no `LibraryVisibilityService`, no `ContentRestrictionService`, and no `staged`/`deleted` check. `KoboController.getBookMetadata` (L137–139) → `KoboEntitlementService.getMetadataForBook` (L276–282) similarly loads any book by ID with zero access checks. `KoboThumbnailService.getThumbnail` (L17–31) serves any cover hash without verifying book access.
  2. **Global Auto-Shelf Injection:** `KoboAutoShelfService.autoAddBookToKoboShelves(Long bookId)` (L42–87) queries ALL users with `autoAddToShelf=true && syncEnabled=true` and adds the newly ingested book (which `BookCreatorService:111` creates with `staged = true`) to **every** such user's Kobo shelf without checking library visibility, content restrictions, or whether the book is still staged.
  3. **Snapshot Sandbox & Restriction Gaps:** `KoboLibrarySnapshotService.isBookOwnedByUser` (L149–158) hardcodes `if (user.getPermissions().isAdmin()) return true;` instead of calling `LibraryVisibilityService.isLibraryAccessible` (violating personal library sandboxing), and `mapBooksToKoboSnapshotBook` (L132–147) never filters out `deleted = true`, `staged = true`, or content-restricted books. `KoboEntitlementService.generateTags()` (L111–141) also omits visibility, restriction, and staging checks.
* **User / Live-App Impact:**
  Any user with a Kobo sync token can download any EPUB/CBX in the entire Fable database (including other users' private libraries, age-restricted books, and staged books) by incrementing `bookId`. Whenever auto-add is enabled, newly ingested unreviewed staged books and books from other users' personal libraries are automatically pushed onto users' Kobo shelves and synced to devices.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  * Enforce `LibraryVisibilityService`, `ContentRestrictionService`, `deleted == false`, and `staged == false` (for non-editors or universally for device sync) in `KoboController.downloadBook`, `KoboEntitlementService.getMetadataForBook`, `KoboLibrarySnapshotService.mapBooksToKoboSnapshotBook`, and `KoboEntitlementService.generateTags`.
  * In `KoboAutoShelfService`, only auto-add once a book is released from staging (or skip if `Boolean.TRUE.equals(book.getStaged())`) and filter eligible users to those who pass `libraryVisibilityService.isLibraryAccessible(user, libraryId)` and `contentRestrictionService`.
* **Regression & Side-Effect Check:**
  Check where `KoboAutoShelfService.autoAddBookToKoboShelves` is invoked (ingestion vs `releaseFromStaging`) so books still auto-add when released from staging. Verify Kobo sync still works for valid shelf books.
* **Suggested Verification:**
  Unit tests for `KoboAutoShelfService`, `KoboLibrarySnapshotService`, and MockMvc tests for `GET /api/kobo/{token}/v1/books/{otherUserBookId}/download` expecting `403 Forbidden`.

---

### `[C05-04]` Missing Book Access, Library Visibility & Content Restriction Checks on Email Book Endpoints
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW2)`
* **Location:** `fable-api/src/main/java/org/fable/controller/SendEmailV2Controller.java#L22-L40`, `fable-api/src/main/java/org/fable/service/email/SendEmailV2Service.java#L46-L66`
* **Evidence & Failure Mechanism:**
  `SendEmailV2Controller.sendEmail` (`POST /api/v1/email/book`) and `emailBookQuick` (`POST /api/v1/email/book/{bookId}`) only check `@PreAuthorize("@securityUtil.canEmailBook() or @securityUtil.isAdmin()")` — neither endpoint has `@CheckBookAccess`. In `SendEmailV2Service`, `emailBookQuick` (L46–53) and `emailBook` (L55–66) call `bookRepository.findByIdWithBookFiles(...)` directly and dispatch the file to the user's email address without checking `LibraryVisibilityService.isLibraryAccessible`, `ContentRestrictionService.applyRestrictions`, or `staged` status.
* **User / Live-App Impact:**
  Any non-admin user granted `canEmailBook` can exfiltrate any book file from any unassigned library, any other user's personal sandboxed library, any age/content-restricted book, or any staged book simply by POSTing its `bookId` to `/api/v1/email/book/{bookId}`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add `@CheckBookAccess(bookIdParam = "bookId")` on `emailBookQuick`, and enforce `LibraryVisibilityService.isLibraryAccessible` + `ContentRestrictionService.applyRestrictions` (plus rejecting `staged == true` for non-editors) inside `SendEmailV2Service` for both `emailBookQuick` and `emailBook`.
* **Regression & Side-Effect Check:**
  None for legitimate users emailing books from their accessible libraries.
* **Suggested Verification:**
  MockMvc / service unit tests verifying `403 Forbidden` when a `canEmailBook` user attempts to email a book from an unassigned library, another user's personal library, or a content-restricted book.

---

### `[C05-05]` Cross-User Data Corruption in `EmailRecipientV2Service` (`findAll()` & `count()` Unscoped by User)
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW3)`
* **Location:** `fable-api/src/main/java/org/fable/service/email/EmailRecipientV2Service.java#L44-L53`, `#L75-L92`
* **Evidence & Failure Mechanism:**
  1. In `deleteEmailRecipient(Long id)` (L81–89), when a user deletes their own default recipient, the service executes:
     ```java
     List<EmailRecipientV2Entity> allRecipients = repository.findAll();
     if (allRecipients.size() > 1) {
         allRecipients.remove(emailRecipientToDelete);
         int randomIndex = ThreadLocalRandom.current().nextInt(allRecipients.size());
         EmailRecipientV2Entity newDefaultRecipient = allRecipients.get(randomIndex);
         newDefaultRecipient.setDefaultRecipient(true);
         repository.save(newDefaultRecipient);
     }
     ```
     `repository.findAll()` returns recipients belonging to **all users**. It picks a random recipient from *another user* and sets `defaultRecipient = true` on it. That victim user now has **two** rows with `defaultRecipient = true`, causing `emailRecipientRepository.findDefaultEmailRecipientByUserId(victimUserId)` (which returns `Optional<EmailRecipientV2Entity>`) to throw `IncorrectResultSizeDataAccessException` on every future Quick Send! Meanwhile, the deleting user is left with no default recipient.
  2. In `createEmailRecipient` (L44), `boolean isFirstRecipient = repository.count() == 0;` checks the global table count instead of the current user's recipients, so the second user's first recipient is never auto-marked as default.
* **User / Live-App Impact:**
  Deleting a default email recipient corrupts another user's recipient configuration and permanently breaks their Quick Send Email feature until manually fixed.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Replace `repository.findAll()` (L81) with `new ArrayList<>(repository.findAllByUserId(user.getId()))`, and replace `repository.count() == 0` (L44) with `repository.findAllByUserId(user.getId()).isEmpty()`.
* **Regression & Side-Effect Check:**
  Isolated to `EmailRecipientV2Service`; zero DB schema change.
* **Suggested Verification:**
  Unit test with two users (each with 2 recipients): User A deletes their default recipient; assert only User A's remaining recipient becomes default and User B's recipients remain untouched.

---

### `[C05-06]` OPDS Staged Books Leak, Shelf & Magic Shelf Sandbox Bypass, and Revoked-Permission Bypass
* **Severity:** `P0`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/repository/BookOpdsRepository.java#L24-L246`, `fable-api/src/main/java/org/fable/service/opds/OpdsBookService.java#L78-L85, #L101-L234, #L379-L403`, `fable-api/src/main/java/org/fable/service/opds/MagicShelfBookService.java#L100-L143`, `fable-api/src/main/java/org/fable/config/security/service/OpdsUserDetailsService.java#L21-L27`
* **Evidence & Failure Mechanism:**
  Four distinct isolation gaps exist across the OPDS stack:
  1. **Staged Books Leak to Non-Editors & Devices:** None of the JPQL queries in `BookOpdsRepository` (L24–246), `BookRuleEvaluatorService` (used by `MagicShelfBookService`), or `OpdsBookService.validateBookContentAccess` (L379–403) filter `(b.staged IS NULL OR b.staged = false)`. Newly ingested unreviewed books (`staged = true`) immediately appear in OPDS catalog, recent, surprise, author, series, shelf, and magic-shelf feeds and can be downloaded by any OPDS user. Additionally, `validateBookContentAccess` does not check `Boolean.TRUE.equals(book.getDeleted())`, allowing OPDS downloads/covers of soft-deleted books.
  2. **Magic Shelf Personal-Library Sandbox Bypass & Null Crash:** `MagicShelfBookService.createLibraryFilterSpecification(Long userId)` (L128–143) does **not** use `LibraryVisibilityService`. For admins it returns `cb.conjunction()`, leaking other users' personal libraries (`show_in_admin_catalog = false`). For non-admins with empty `assignedLibraries`, `.in(emptySet)` risks invalid SQL (`IN ()`). If `userId == null` on a public magic shelf (explicitly allowed at L103–107), `userRepository.findById(null)` throws `IllegalArgumentException`.
  3. **Shelf Feed Bypasses Library Visibility:** In `OpdsBookService.getBooksPage` (L78–84), when `shelfIds` is provided, `getBooksByShelfIdsPageInternal` queries `bookOpdsRepository.findBookIdsByShelfIds(shelfIds, pageable)` without intersecting `b.library.id IN :libraryIds`. If a user was later removed from a library (or an admin accesses another user's shelf via `validateShelfAccess` L361), books from inaccessible/personal libraries leak.
  4. **Revoked `permissionAccessOpds` Bypass:** `OpdsUserDetailsService.loadUserByUsername` (L21–27) never checks whether the owning `FableUserEntity` still has `permissionAccessOpds || permissionAdmin`. `OpdsBookService` only checks that permission inside `getBooksPage` (L70–73), NOT in `getRecentBooksPage`, `getRandomBooks`, `getDistinctAuthors`, `getBooksByAuthorName`, `getDistinctSeries`, `getBooksBySeriesName`, `getAccessibleLibraries`, or `validateBookContentAccess`.
* **User / Live-App Impact:**
  Non-editor OPDS readers see/download unreviewed staged books; admins leak other users' private libraries through magic shelves and shelves; users whose OPDS access was revoked can still browse `/recent`, `/surprise`, `/authors`, `/series`, and download books/covers directly.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  * Add `AND (b.staged IS NULL OR b.staged = false)` to `BookOpdsRepository` queries, `MagicShelfBookService` spec, and `OpdsBookService.validateBookContentAccess` (plus reject `deleted == true`).
  * Replace `MagicShelfBookService.createLibraryFilterSpecification` with `LibraryVisibilityService.getAccessibleLibraryIds(user)` + `AppBookSpecification.inLibraries(...)` (and disallow `userId == null` or return `cb.disjunction()`).
  * Pass `userLibraryIds` into `findBookIdsByShelfIds` / `findBookIdsByMetadataSearchAndShelfIds`.
  * Enforce `permissionAccessOpds || permissionAdmin` centrally in `OpdsUserDetailsService` (or in `OpdsBookService` for all entry points).
* **Regression & Side-Effect Check:**
  Check if `MagicShelfBookService` is also used by web UI magic shelves (if so, verify whether staged books should remain hidden from non-editors in magic shelves too).
* **Suggested Verification:**
  Repository + service tests verifying staged books, deleted books, unassigned-library shelf books, personal-library magic-shelf books, and revoked-OPDS users are all blocked across every `/api/v1/opds/**` endpoint.

---

### `[C05-07]` Inverted `isPDF` Condition in `KomgaService.getBookPageImage` Breaks 100% of Komga Page Reading
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW4)`
* **Location:** `fable-api/src/main/java/org/fable/service/komga/KomgaService.java#L337-L356`
* **Evidence & Failure Mechanism:**
  ```java
  boolean isPDF = book.getPrimaryBookFile().getBookType() == BookFileType.PDF;
  ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
  if (isPDF) {
      cbxReaderService.getAvailablePages(bookId);
      cbxReaderService.streamPageImage(bookId, pageNumber, outputStream);
  } else {
      pdfReaderService.getAvailablePages(bookId);
      pdfReaderService.streamPageImage(bookId, pageNumber, outputStream);
  }
  ```
  The `if (isPDF)` branches are completely inverted: PDF books are sent to `cbxReaderService` (which throws `Unsupported archive format: ...pdf`), while CBZ/CBR/CB7 comics—the primary format used by Komga clients like Tachiyomi/Mihon/Komelia—are sent to `pdfReaderService` (which fails in `Loader.loadPDF`). `KomgaController.getBookPage` (L167–169) catches all exceptions and returns `404 Not Found`. Additionally, `book.getPrimaryBookFile()` is not null-checked (NPE on physical books).
* **User / Live-App Impact:**
  Page reading via the Komga API is completely broken for both CBX comics and PDFs—every page request returns 404.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Swap the two branches (`if (isPDF)` → `pdfReaderService`, `else if (bookType == CBX)` → `cbxReaderService`), guard against `primaryBookFile == null` and unsupported file types, and avoid double-scanning (`getAvailablePages` right before `streamPageImage`, since `streamPageImage` already populates the metadata cache).
* **Regression & Side-Effect Check:**
  Zero risk; directly fixes a clear logic inversion. Also note `docs/Komga-API.md:94` still claims "Individual page extraction is not yet implemented; page requests return the book cover" — update docs alongside.
* **Suggested Verification:**
  Unit test for `KomgaService.getBookPageImage` with a `CBX` book verifying `cbxReaderService.streamPageImage` is invoked and with a `PDF` book verifying `pdfReaderService.streamPageImage` is invoked.

---

### `[C05-08]` `GET /komga/api/v1/collections` Always Fails with HTTP 500 (`IllegalStateException`)
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW5)`
* **Location:** `fable-api/src/main/java/org/fable/service/komga/KomgaService.java#L280-L285`, `fable-api/src/main/java/org/fable/service/MagicShelfService.java#L23-L26`, `fable-api/src/main/java/org/fable/config/security/service/AuthenticationService.java#L81-L92`
* **Evidence & Failure Mechanism:**
  `KomgaService.getCollections` (L283) calls `magicShelfService.getUserShelves()`, which calls `authenticationService.getAuthenticatedUser().getId()`. However, requests under `/komga/api/**` authenticate via HTTP Basic Auth using `OpdsUserDetailsService`, placing an `OpdsUserDetails` principal in `SecurityContextHolder`—not a `FableUser`. `AuthenticationService.getAuthenticatedUser()` (L91) throws `IllegalStateException("Authenticated principal is not of type FableUser")` on every single call.
* **User / Live-App Impact:**
  `GET /komga/api/v1/collections` fails 100% of the time with HTTP 500 for Komga clients that fetch collections.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Resolve `Long userId = authenticationService.getOpdsUser().getOpdsUserV2().getUserId()` and call `magicShelfService.getUserShelvesForOpds(userId)` (the method already built for OPDS).
* **Regression & Side-Effect Check:**
  No impact on web UI (`MagicShelfService.getUserShelves()` remains unchanged).
* **Suggested Verification:**
  Unit/MockMvc test invoking `GET /komga/api/v1/collections` authenticated as `OpdsUserDetails` and asserting HTTP 200 with the user's magic shelves.

---

### `[C05-09]` `BookDownloadService.downloadFolderAsZip` Buffers Entire Folder Audiobook Twice in Heap (OOM) & Leaks `Files.list()` DirectoryStreams
* **Severity:** `P1`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/book/BookDownloadService.java#L197-L200`, `#L327-L361`
* **Evidence & Failure Mechanism:**
  1. When downloading a folder-based audiobook via `downloadBook` (L68) or `downloadBookFile` (L112), `downloadFolderAsZip` (L327–361) creates an in-memory `ByteArrayOutputStream`, zips **every audio file in the folder into RAM**, and then calls `byte[] zipBytes = baos.toByteArray()` (L345)—simultaneously holding two full copies of the ZIP in JVM heap! A typical 1–2 GB folder-based audiobook allocates 2–4 GB of heap in a single request, triggering `OutOfMemoryError` and crashing the backend container.
  2. Both `downloadAllBookFiles` (L197) and `downloadFolderAsZip` (L332) call `Files.list(...)` without try-with-resources, leaking an open OS directory file descriptor on every invocation until GC finalization.
* **User / Live-App Impact:**
  Downloading any large folder-based audiobook can OOM-crash the entire live Fable server for all users; repeated downloads leak file descriptors.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Return `ResponseEntity<StreamingResponseBody>` (streaming `ZipOutputStream` directly to the HTTP `OutputStream`, with `ZipEntry.STORED` or low compression since MP3/M4B/OPUS are already compressed—huge CPU win too!) instead of `ByteArrayOutputStream` + `ByteArrayResource`. Wrap both `Files.list(...)` calls in `try (Stream<Path> stream = Files.list(...))`.
* **Regression & Side-Effect Check:**
  Streaming ZIPs omit `Content-Length` (chunked transfer encoding), which all modern browsers and download clients support cleanly. Verify callers (`BookController`, `OpdsController`, `KomgaController`) handle `StreamingResponseBody` or stream directly via `HttpServletResponse`.
* **Suggested Verification:**
  Unit test verifying `downloadFolderAsZip` streams without materializing a `byte[]` and closes the `Files.list` stream; test downloading a multi-track folder audiobook and verifying the resulting ZIP opens cleanly.

---

### `[C05-10]` Progress Scale Mismatch (`0..1` vs `0..100`) Corrupts `ReadingSessionService` Distributions, Listening Completion & Finish Funnel
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW6)`
* **Location:** `fable-api/src/main/java/org/fable/service/ReadingSessionService.java#L436-L464`, `#L631-L645`, `#L707-L716`
* **Evidence & Failure Mechanism:**
  1. **`getBookDistributions()` (L436–464):** In `UserBookProgressEntity`, `epubProgressPercent`, `pdfProgressPercent`, `cbxProgressPercent`, and `koboProgressPercent` are stored on a **`0..100`** scale (confirmed in `ReadingProgressService.java:120–133`), whereas only `koreaderProgressPercent` is stored on a **`0..1`** fraction scale. `ReadingSessionService.maxProgress(row)` (L468–475) takes the raw `Math.max` across both scales, and then L438 executes `int pct = Math.round(maxPercent * 100);`. Any book read in the Fable web reader or Kobo to even `1%` (`maxPercent = 1.0f`) produces `pct = 100` and is dumped into `bucketCounts[5]` (`"Completed"`).
  2. **`getListeningCompletion()` (L631–645) & `getListeningFinishFunnel()` (L707–716):** `reading_sessions.end_progress` is sent and stored on a **`0..100`** scale (confirmed in `book-reading-sessions.component.html:48` and `completion-race-chart.component.ts:178`). Yet L632 checks `if (maxProg >= 0.98f)` (completed!) and L710–713 check `>= 0.25f`, `>= 0.50f`, `>= 0.75f`, `>= 0.98f`. Every audiobook listened to `>= 0.98%` (under 1%!) is misclassified as 100% completed in both endpoints!
* **User / Live-App Impact:**
  User reading/listening statistics charts (Book Progress Distribution, Listening Completion, Listening Finish Funnel) display wildly inflated "Completed" counts and near-zero "In Progress" counts.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  * In `maxProgress(row)`: normalize `koreaderProgressPercent` by multiplying by `100f` (when `<= 1.0f`), then use `int pct = Math.round(maxPercent);` (without the extra `* 100`).
  * In `getListeningCompletion()` and `getListeningFinishFunnel()`: compare `maxProg` against `98f` / `25f` / `50f` / `75f` (or normalize values `<= 1.0f` only if legacy fractional rows exist, checking DB data first).
* **Regression & Side-Effect Check:**
  Verify whether any historical `reading_sessions` rows for `AUDIOBOOK` ever stored `0..1` fractions before choosing fixed `98f` vs scale detection. Zero DB migration required.
* **Suggested Verification:**
  Unit tests for `getBookDistributions`, `getListeningCompletion`, and `getListeningFinishFunnel` covering `epubProgressPercent = 15.0f`, `koreaderProgressPercent = 0.50f`, and audiobook `endProgress = 30.0f` / `99.0f`.

---

### `[C05-11]` `KoboController.downloadBook` Drops Proxied Store Downloads, `KoboLibrarySyncService` Leaks `KoboDeletedBookProgressEntity` Rows & Drops CBX Metadata Updates
* **Severity:** `P1`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/controller/KoboController.java#L183-L189`, `fable-api/src/main/java/org/fable/service/kobo/KoboLibrarySyncService.java#L135-L147`, `fable-api/src/main/java/org/fable/service/kobo/KoboEntitlementService.java#L84-L93`
* **Evidence & Failure Mechanism:**
  1. **Broken Kobo Store Book Downloads:** `KoboController.downloadBook` (L183–189) returns `void`. When `bookId` is non-numeric (a Kobo Store book), L187 calls `koboServerProxy.proxyCurrentRequest(null, false)` and **discards the returned `ResponseEntity`** (which would also fail JSON parsing because `proxyCurrentRequest` calls `objectMapper.readTree` on binary EPUB bytes!). The Kobo device receives an empty 200 OK response instead of the store book.
  2. **Leaked `KoboDeletedBookProgressEntity` Rows:** In `KoboLibrarySyncService.syncLibrary` (L135–147), `syncToken` is reassigned on L136 from the upstream Kobo response header, and on single-page syncs `syncToken.getOngoingSyncPointId()` is `null`. L145 then calls `koboDeletedBookProgressRepository.deleteBySnapshotIdAndUserId(syncToken.getOngoingSyncPointId(), user.getId())` — passing `null` instead of `currSnapshot.getId()`, so deleted-book tracking rows created in `KoboLibrarySnapshotService.getRemovedBooks` (L92) are never cleaned up and accumulate indefinitely in the DB.
  3. **CBX Metadata Changes Ignored on Kobo Sync:** `KoboEntitlementService.generateChangedEntitlements(..., removed=false)` (L85) filters strictly for `BookFileType.EPUB`, unlike `generateNewEntitlements` (L49) and `removed=true` (L63) which use `koboCompatibilityService::isBookSupportedForKobo`. Edited metadata on CBX comics never syncs to Kobo devices.
* **User / Live-App Impact:**
  Kobo users cannot download purchased Kobo Store books through the proxy, deleted-book sync rows leak permanently in MariaDB, and CBX metadata updates never propagate to Kobo devices.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  * For non-numeric `bookId` in `KoboController.downloadBook`, redirect or stream raw bytes via a binary-safe proxy method instead of `proxyCurrentRequest` (which expects JSON).
  * In `KoboLibrarySyncService:145`, pass `currSnapshot.getId()` to `deleteBySnapshotIdAndUserId(...)`.
  * In `KoboEntitlementService:85`, replace the `EPUB`-only filter with `koboCompatibilityService::isBookSupportedForKobo`.
* **Regression & Side-Effect Check:**
  Check `KoboDeletedBookProgressRepository.deleteBySnapshotIdAndUserId` query to confirm `currSnapshot.getId()` matches what `getRemovedBooks` wrote (`snapshotId(currentSnapshotId)` at `KoboLibrarySnapshotService.java:97` — verified exact match!).
* **Suggested Verification:**
  Unit tests for `KoboLibrarySyncService` asserting `deleteBySnapshotIdAndUserId(currSnapshot.getId(), userId)` is called on sync completion, and for `KoboEntitlementService.generateChangedEntitlements` with a CBX book.

---

### `[C05-12]` `KoboSettingsService.getCurrentUserSettings()` Performs DB Writes Inside `@Transactional(readOnly = true)`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW7)`
* **Location:** `fable-api/src/main/java/org/fable/service/kobo/KoboSettingsService.java#L31-L37`, `#L92-L110`
* **Evidence & Failure Mechanism:**
  `getCurrentUserSettings()` is annotated `@Transactional(readOnly = true)` (L31), yet on a user's first call it executes `.orElseGet(() -> initDefaultSettings(user.getId()))` (L35), which invokes `shelfService.createShelf(...)` and `repository.save(entity)` (L92–110). Under Hibernate + MariaDB with `readOnly = true`, Spring configures the JDBC connection read-only and sets Hibernate `FlushMode.MANUAL`, causing either a MariaDB `SQLException: Connection is read-only` or silently unpersisted entities that break subsequent requests.
* **User / Live-App Impact:**
  First-time access to Kobo settings or Kobo reading-state sync for a user without a pre-existing `kobo_user_settings` row can fail with a transaction error or repeatedly re-attempt shelf/token creation.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Change `@Transactional(readOnly = true)` on `getCurrentUserSettings()` to `@Transactional` (or split read-only lookup from lazy initialization).
* **Regression & Side-Effect Check:**
  Also check callers like `KoboReadingStateService` and `KoboLibrarySyncService` that invoke `getCurrentUserSettings()` inside their own `@Transactional` methods (which will inherit the outer read-write tx, whereas standalone `GET /api/v1/kobo-settings` hits the bug directly).
* **Suggested Verification:**
  Integration test calling `GET /api/v1/kobo-settings` for a brand-new user with no `kobo_user_settings` row and verifying both the settings row and Kobo shelf persist in MariaDB.

---

### `[C05-13]` Multi-Format Progress Overwrites Primary Format Progress & Missing Access/Ownership Validation in `ReadingProgressService`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW8)`
* **Location:** `fable-api/src/main/java/org/fable/service/progress/ReadingProgressService.java#L244-L298`, `#L317-L333`, `#L460-L476`, `#L517-L526`, `fable-api/src/main/java/org/fable/controller/BookController.java#L275-L279`
* **Evidence & Failure Mechanism:**
  1. **Primary Format Clobbering:** In `updateReadProgress` (L268–290), when a client sends `request.getFileProgress()` for an alternative format (e.g., an `AUDIOBOOK` or `PDF` attached to a book whose primary file is `EPUB`), L275 updates the alternative format's progress, **and then L286–290 unconditionally call `setProgressPercent(progress, primaryFile.getBookType(), percentage)`** — overwriting `epubProgressPercent` with the audiobook's percentage!
  2. **Missing Book Access & File Ownership Check:** `BookController.addBookToProgress` (`POST /api/v1/books/progress`, L275) has no `@CheckBookAccess`, and `saveToUserBookFileProgress` (L317–333) never verifies that `fileProgress.bookFileId()` actually belongs to `request.getBookId()` (and queries `bookFileRepository.findById` twice back-to-back at L322 and L273).
  3. **Read-Status Regression & Missing `dateFinished`:** `calculateReadStatus` (L460–476) only guards against downgrading to `UNREAD`, so re-opening a finished (`READ`) book at 2% silently downgrades `READ` → `READING` (and overwrites `RE_READING` → `READING`). Furthermore, reaching `>= 99.5%` sets `ReadStatus.READ` without setting `progress.setDateFinished(now)` (unlike Kobo and KOReader), leaving completion heatmaps empty for web-reader finishes unless the client explicitly passes `dateFinished`.
  4. **Missing Bulk Reset Guard for Kobo:** `validateResetPermission` (L518–522) checks permissions for `FABLE` and `KOREADER`, but `KOBO` falls into `default -> null` with no bulk-reset permission check.
* **User / Live-App Impact:**
  Listening to an audiobook attached to an ebook corrupts the ebook's displayed reading percentage; reopening a finished book loses its `READ`/`RE_READING` status; web-reader finishes miss `dateFinished`; and users can write progress rows against inaccessible book/file IDs.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  * Only call `setProgressPercent` using the updated `bookFile.getBookType()` (already handled by `updateProgressFromFileProgress` for `fileProgress != null`; only needed in the legacy `else` branch).
  * Validate `LibraryVisibilityService` + `ContentRestrictionService` on `book` and verify `bookFile.getBook().getId().equals(book.getId())` (reusing the single `bookFile` lookup).
  * Preserve `READ` and `RE_READING` in `calculateReadStatus` when `newStatus == READING`, and set `dateFinished = now` when transitioning to `READ` and `dateFinished == null`.
* **Regression & Side-Effect Check:**
  Verify ebook/PDF/CBX/audiobook readers in `fable-ui` still show accurate card progress badges and continue-reading sorting.
* **Suggested Verification:**
  Unit tests in `ReadingProgressServiceTest` for: (a) updating `AUDIOBOOK` `fileProgress` on an `EPUB`-primary book leaves `epubProgressPercent` unchanged; (b) mismatched `bookFileId` throws 404/400; (c) 2% update on a `READ` book preserves `READ`; (d) 99.8% update sets `dateFinished`.

---

### `[C05-14]` `FfprobeService` Downloads Executable Binary Without SHA-256 Verification or Atomic Rename (Plus `KepubConversionService` First-Run Race)
* **Severity:** `P1`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/reader/FfprobeService.java#L37-L64`, `fable-api/src/main/java/org/fable/service/kobo/KepubConversionService.java#L78-L103`, `#L180-L185`
* **Evidence & Failure Mechanism:**
  1. `FfprobeService.setupFfprobeBinary()` (L44–56) downloads an executable binary from GitHub directly to the final `binaryPath` (`Files.copy(in, binaryPath, REPLACE_EXISTING)`) with **no SHA-256 integrity check** (unlike `KepubConversionService`, which explicitly cites OWASP A08 and verifies `KNOWN_SHA256`), **no temp-file + atomic move**, and **no concurrency lock**. If the download drops mid-transfer or two audiobook scans run concurrently on first startup, a truncated/corrupt file is left at `binaryPath` and permanently passes `Files.exists(binaryPath)` on all future calls—permanently breaking ffprobe chapter extraction until manual intervention.
  2. In `KepubConversionService.setupKepubifyBinary()` (L78–100), two concurrent first-time Kobo EPUB downloads race on the exact same `toolsDir.resolve(binaryName + ".tmp")` file, corrupting each other's download and triggering SHA-256 deletion failures. Also at L181–182, `outputFuture.getNow("")` and `errorFuture.getNow("")` read immediately after `process.waitFor()` without waiting briefly for the async stream-draining futures to finish, potentially dropping stderr diagnostics on failure.
* **User / Live-App Impact:**
  A transient network blip or concurrent startup scan permanently breaks audiobook chapter extraction via `ffprobe`; concurrent first-time Kobo downloads fail kepub conversion.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Synchronize binary setup in both services, download to a unique temp file (`Files.createTempFile(toolsDir, binaryName, ".tmp")`), verify known SHA-256 digests in `FfprobeService` matching `KepubConversionService`, and atomically move into place (`StandardCopyOption.ATOMIC_MOVE`, fallback `REPLACE_EXISTING`). In `KepubConversionService:181`, wait briefly (`outputFuture.get(5, TimeUnit.SECONDS)` with catch) before logging/throwing.
* **Regression & Side-Effect Check:**
  Ensure pinned SHA-256 digests match the exact binaries hosted in `fable-app/fable-tools/raw/main/ffprobe/`.
* **Suggested Verification:**
  Unit tests verifying corrupt/partial downloads do not leave a file at `binaryPath` and concurrent calls only download once.

---

### `[C05-15]` `CbxReaderService.sortNaturally()` Crashes on 10+ Digit Filenames & Retries 20x on Client Disconnect
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW9)`
* **Location:** `fable-api/src/main/java/org/fable/service/reader/CbxReaderService.java#L294-L320`, `#L483-L501`, `fable-api/src/main/java/org/fable/service/reader/AudioFileUtilityService.java#L94-L115`
* **Evidence & Failure Mechanism:**
  1. `CbxReaderService.sortNaturally` (L489–492) calls `Integer.parseInt(part1)` and `Integer.parseInt(part2)` on every contiguous run of digits in comic archive entry names. Any comic page named with a 10+ digit number exceeding `2,147,483,647` (common for timestamp-named scans like `202607251200.jpg` or Pixiv/booru IDs) throws `NumberFormatException`, making the **entire comic unreadable** (HTTP 500 on `/pages`, `/page-info`, and every page image). `AudioFileUtilityService.naturalCompare` (L105) has the same risk with `Long.parseLong` for 20+ digit sequences.
  2. `CbxReaderService.streamEntryFromZip` / `tryStreamEntry` (L294–320) catches `Exception e` broadly—including client disconnect `IOException` (`Broken pipe` / `ClientAbortException`) during fast page flipping—and retries **up to 20 times** across all 5 charsets × 4 ZIP strategies, repeatedly re-opening the ZIP and writing into a dead socket.
* **User / Live-App Impact:**
  Comics with timestamped image filenames completely fail to open; rapid flipping in the CBX reader triggers 20x redundant archive reads and log noise on cancelled page requests.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  * Replace `Integer.parseInt` / `Long.parseLong` in natural sort with arbitrary-length string numeric comparison (strip leading zeros, compare lengths, then lexicographical compare).
  * Distinguish entry-lookup failure from `outputStream` write failure (rethrow `IOException` once streaming to `outputStream` has started; ignore/debug-log client disconnect errors in `BookMediaController.getCbxPage`).
* **Regression & Side-Effect Check:**
  None; preserves identical ordering for all valid integers while eliminating overflow crashes.
* **Suggested Verification:**
  Unit test in `CbxReaderServiceTest` sorting `["202607250001.jpg", "202607250002.jpg", "99999999999999.jpg"]` and asserting no `NumberFormatException` and correct natural order.

---

### `[C05-16]` Missing HTTP Caching Headers on External Reader Images, Invalid `Expires` Header Format & Redundant DB/Disk Lookups
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW10)`
* **Location:** `fable-api/src/main/java/org/fable/controller/OpdsController.java#L65-L75`, `fable-api/src/main/java/org/fable/controller/KomgaController.java#L110-L195`, `fable-api/src/main/java/org/fable/service/kobo/KoboThumbnailService.java#L22-L31`, `fable-api/src/main/java/org/fable/config/security/filter/ImageCachingFilter.java#L20-L21`, `fable-api/src/main/java/org/fable/controller/EpubReaderController.java#L54-L77`, `fable-api/src/main/java/org/fable/controller/AudiobookReaderController.java#L85-L98`
* **Evidence & Failure Mechanism:**
  1. **Missing `Cache-Control` / `ETag`:** `OpdsController.getBookCover` (L65–75, even though `OpdsFeedService:467` appends `?<coverUpdatedOn>`), `KomgaController.getBookPage` / `getBookThumbnail` / `getSeriesThumbnail`, and `KoboThumbnailService.getThumbnail` (even on versioned URLs) set **no** `Cache-Control` or `ETag` headers, causing clients to re-download covers and comic pages repeatedly.
  2. **Invalid `Expires` Header Value:** `ImageCachingFilter.java:21` sets `response.setHeader(HttpHeaders.EXPIRES, String.valueOf(System.currentTimeMillis() + 3600_000));` — a raw integer millisecond timestamp instead of an RFC 7231 HTTP-date (should use `response.setDateHeader(HttpHeaders.EXPIRES, ...)`). Also `BookMediaController.getCbxPage` (L91) hardcodes `image/jpeg` even when the archive page is PNG/WebP/AVIF.
  3. **3x Redundant DB + Stat Lookups per EPUB Asset & `+` Corruption:** `EpubReaderController.getFile` (L57–77) calls `epubReaderService.getContentType`, `getFileSize`, and `streamFile` separately—triggering **3 `bookRepository.findById` queries + 3 `Files.getLastModifiedTime` syscalls** for every single HTML/CSS/font/image file in an EPUB! Additionally, L57 uses `URLDecoder.decode(filePath, UTF_8)`, which turns literal `+` characters in EPUB filenames (e.g., `fig+1.png`) into spaces (`fig 1.png`) → 404.
  4. **2x Audio File Parse on Cover Endpoint:** `AudiobookReaderController.getEmbeddedCover` (L86–98) calls `getEmbeddedCoverArt` and then `getCoverArtMimeType`, executing 2 DB queries and 2 full `AudioFileIO.read(...)` disk parses on the same audio file.
* **User / Live-App Impact:**
  Unnecessary DB load and disk I/O while reading EPUBs/audiobooks/comics; external readers re-fetch covers and pages instead of caching; EPUB internal resources containing `+` fail with 404.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  * Add `Cache-Control: private, max-age=86400` (or `7d` for versioned cover URLs) + `ETag` on OPDS/Komga/Kobo image responses; replace `setHeader(EXPIRES, ...)` with `setDateHeader(EXPIRES, ...)` in `ImageCachingFilter`; derive actual image MIME type from entry extension in `BookMediaController.getCbxPage`.
  * Add a single `resolveFile(bookId, bookType, filePath)` helper in `EpubReaderService` returning `(path, contentType, size, encoding)` in one DB/cache lookup, and decode URI path segments via `UriUtils.decode(filePath, UTF_8)` instead of `URLDecoder.decode`.
  * Return a `(byte[] data, String mimeType)` record from a single `AudioMetadataService.getEmbeddedCover(audioPath)` call.
* **Regression & Side-Effect Check:**
  Check that `EpubReaderController` still sets `Content-Security-Policy: script-src 'none'` and font CORS headers.
* **Suggested Verification:**
  Unit tests verifying `EpubReaderController.getFile` invokes `bookRepository` once per request and resolves `ch+1.xhtml`, and `AudiobookReaderController.getEmbeddedCover` reads the file once.

---

### `[C05-17]` `CbxConversionService` Silently Drops Multi-Chapter Pages on Filename Collisions & Leaks AWT `Graphics`
* **Severity:** `P2`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/kobo/CbxConversionService.java#L217-L221`, `#L246-L249`, `#L267-L270`, `#L293-L299`, `#L309-L311`, `#L459-L463`
* **Evidence & Failure Mechanism:**
  1. **Silent Page Loss on Multi-Chapter Comics:** `extractFileName(entryPath)` (L309–311) strips all directory prefixes (`ch01/001.jpg` and `ch02/001.jpg` both map to `001.jpg`). All three extractors (`ZIP` L219, `RAR` L248, `7Z` L295) copy to `extractedImagesDir.resolve(extractFileName(...))`. For ZIP and RAR, `Files.copy(inputStream, outputPath)` without `REPLACE_EXISTING` throws `FileAlreadyExistsException`, which is caught and logged as a warning—**silently dropping every colliding page in Chapters 2..N**! For 7Z (`Files.newOutputStream`) and RAR CLI (`Files.write`), later chapters silently overwrite Chapter 1's pages! Sorting by flattened filename also scrambles chapter order.
  2. **AWT `Graphics` Leak:** In `writeJpegImage` (L460–462):
     ```java
     rgbImage.getGraphics().drawImage(image, 0, 0, null);
     rgbImage.getGraphics().dispose();
     ```
     `BufferedImage.getGraphics()` allocates a **new** `Graphics2D` context on each call; L461 leaks the context used to draw, while L462 allocates and immediately disposes a second unused context.
  3. **Unchecked Unknown ZIP Entry Size:** `validateImageSize(entry.getName(), entry.getSize())` can be bypassed when `entry.getSize() == -1` (unknown size) or spoofed in the archive header, as the copy stream is not byte-bounded.
* **User / Live-App Impact:**
  Converting multi-chapter CBZ/CBR/CB7 manga volumes for Kobo produces EPUBs missing most of their chapters/pages; converting large PNG/WebP comics leaks native AWT graphics handles.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Sort archive entries naturally by their normalized full entry path *before* extracting, and extract them using deterministic sequential filenames (`String.format("%05d%s", idx, ext)`) with a bounded counting `InputStream` enforcing `MAX_IMAGE_SIZE_BYTES`. In `writeJpegImage`, store `Graphics2D g = rgbImage.createGraphics(); try { g.drawImage(...); } finally { g.dispose(); }`.
* **Regression & Side-Effect Check:**
  No API or schema impact; only affects Kobo CBX→EPUB conversion output quality.
* **Suggested Verification:**
  Unit test converting a CBZ containing `vol1/ch1/001.jpg`, `vol1/ch1/002.jpg`, `vol1/ch2/001.jpg`, `vol1/ch2/002.jpg` and asserting the generated EPUB contains all 4 pages in exact chapter order.

---

### `[C05-18]` Archive/PDF Page Extraction Re-Opens Solid Archives O(N²) & Suffers Cache-Miss Thundering Herd
* **Severity:** `P2`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/reader/CbxReaderService.java#L165-L179`, `#L342-L437`, `fable-api/src/main/java/org/fable/service/reader/PdfReaderService.java#L127-L141`, `#L231-L249`, `fable-api/src/main/java/org/fable/service/reader/AudioMetadataService.java#L108-L162`
* **Evidence & Failure Mechanism:**
  1. **Thundering Herd on Open:** `CbxReaderService.getCachedMetadata` (L165–179), `PdfReaderService.getCachedMetadata` (L127–141), and `EpubReaderService.getCachedMetadata` (L219–234) perform a non-atomic `map.get` → scan → `map.put`. When the UI opens a comic/PDF and immediately preloads pages 1–5 in parallel, all 5 threads miss the cache and scan the full archive/PDF simultaneously.
  2. **O(N²) Decompression on Solid CBR/CB7 & Uncached PDF Page Renders:** `CbxReaderService.streamEntryFrom7z` (L375–385) and `streamEntryFromRar` (L420–436) re-open the archive from entry 0 and scan linearly to `entryName` on every single page request (on solid `.cb7`/`.cbr`, reading page 150 decompresses pages 1–149 all over again). Similarly, `PdfReaderService.renderPageToStream` (L231–249) calls `Loader.loadPDF(...)` and renders at `200 DPI` on every page request with zero page-image caching.
  3. **Uncached Folder-Audiobook Track Scans:** `AudioMetadataService.buildFolderBasedAudiobookInfo` (L108–162) runs `AudioFileIO.read(...)` on every track file in the directory on every `GET /api/v1/audiobooks/{bookId}/info` call.
* **User / Live-App Impact:**
  Severe CPU/disk thrashing and multi-second page-turn stalls when reading large `.cbr`/`.cb7` comics, Komga PDFs, or multi-track folder audiobooks (especially over NAS mounts).
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  * Use `archiveCache.compute(cacheKey, ...)` (or per-key striped locking) in CBX/PDF/EPUB metadata caches to coalesce concurrent misses.
  * Add a bounded disk/temp LRU cache (or Caffeine byte cache) for extracted solid-CBR/CB7 pages and rendered PDF pages keyed by `(bookId, lastModified, page)`, and cache folder-based `AudiobookInfo` keyed by `(bookFileId, folderLastModified)`.
* **Regression & Side-Effect Check:**
  Ensure any temp disk cache is bounded in size, cleaned up on shutdown/eviction, and invalidated when `lastModified` changes.
* **Suggested Verification:**
  Benchmark/unit test opening a 50-page `.cb7` or PDF with 5 concurrent page requests verifying the archive is scanned once and repeated page reads hit cache.

---

### `[C05-19]` OPDS Feed Unescaped `<id>` XML Breakage, Full-Table `ORDER BY RAND()` on `/surprise`, Broken Pagination/Sorting & `size <= 0` HTTP 500
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW11)`
* **Location:** `fable-api/src/main/java/org/fable/service/opds/OpdsFeedService.java#L292-L329`, `#L344-L345`, `#L493-L511`, `fable-api/src/main/java/org/fable/service/opds/OpdsBookService.java#L162`, `#L460-L548`, `fable-api/src/main/java/org/fable/repository/BookOpdsRepository.java#L156-L160`
* **Evidence & Failure Mechanism:**
  1. **Malformed OPDS XML:** `OpdsFeedService.generateCatalogFeed` (L320) interpolates `feedId` directly into `<id>%s</id>` without calling `escapeXml(feedId)`. When browsing an author or series containing `&`, `<`, or `>` (e.g., `?author=Dungeons & Dragons` or `?series=Tom & Jerry`), `determineFeedId` returns `urn:fable:author:Dungeons & Dragons`, emitting invalid XML that crashes OPDS clients (KOReader, Thorium, Moon+ Reader).
  2. **`size <= 0` HTTP 500:** `generateCatalogFeed` (L293) and `generateRecentFeed` (L345) clamp `size` only on the upper bound (`Math.min(..., MAX_PAGE_SIZE)`), not the lower bound (`Math.max(1, ...)`). Passing `?size=0` or `?size=-1` throws `IllegalArgumentException` in `PageRequest.of`.
  3. **Full-Table `ORDER BY RAND()` Without Limit:** `OpdsBookService.getRandomBooks` (L162) calls `bookOpdsRepository.findRandomBookIdsByLibraryIds(libraryIds)` which executes `SELECT b.id FROM BookEntity b WHERE ... ORDER BY function('RAND')` with **no `Pageable`/`LIMIT`**, returning every book ID in the database to Java and only then running `.stream().limit(25)`!
  4. **In-Memory Page-Only Sorting:** `OpdsBookService.applySortOrder` (L460–548) sorts *only the current 50-item page* in Java after SQL paginated by `ORDER BY b.addedOn DESC`. When an OPDS user selects `TITLE_ASC` or `AUTHOR_ASC`, page 1 contains the 50 most recently added books sorted A–Z rather than the first 50 books alphabetically in the library.
* **User / Live-App Impact:**
  OPDS clients fail to parse feeds for authors/series with `&`; `/surprise` triggers expensive full-table filesorts on large libraries; non-`RECENT` OPDS sort orders produce broken pagination.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Wrap `feedId` in `escapeXml(feedId)` at L320; clamp `size = Math.clamp(rawSize, 1, MAX_PAGE_SIZE)`; pass `PageRequest.of(0, count)` to `findRandomBookIdsByLibraryIds` (or sample random offsets); and move OPDS sort orders into repository `Pageable` `Sort` clauses.
* **Regression & Side-Effect Check:**
  Escaping `<id>` and clamping `size` are strictly safe; moving `Sort` to JPQL requires verifying `ORDER BY` compatibility with `SELECT DISTINCT b.id` in MariaDB `ONLY_FULL_GROUP_BY`.
* **Suggested Verification:**
  Unit tests for `OpdsFeedService` with `?author=A & B` (validating XML parses with `DocumentBuilder`), `?size=0`, and `/surprise` passing a `Pageable` limit of 25.

---

### `[C05-20]` KOReader Sync Gaps: Missing Library Visibility Check, Password Logged in `/users/create`, Nullable `percentage` NPE & `READ` Downgrade
* **Severity:** `P2`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/koreader/KoreaderService.java#L50-L176`, `#L221-L224`, `fable-api/src/main/java/org/fable/controller/KoreaderController.java#L36-L40`
* **Evidence & Failure Mechanism:**
  1. **No Library/Staging/Restriction Validation + Duplicate Hash Crash:** `KoreaderService.findBookByHash(bookHash)` (L221–224) calls `bookRepository.findByCurrentHash(bookHash)` globally without verifying the user has access via `LibraryVisibilityService`, `ContentRestrictionService`, or `staged == false`. Additionally, because `findByCurrentHash` returns `Optional<BookEntity>`, if the same file exists in two libraries (e.g., a shared library and a personal library), Spring Data JPA throws `IncorrectResultSizeDataAccessException` (HTTP 500).
  2. **Credential Leakage in Logs:** `KoreaderController.createUser` (L37) logs `log.warn("Attempt to register user via Koreader blocked: {}", userData);` — writing the raw JSON payload (including `password`) into application logs.
  3. **Progress Sync Edge Cases:** `updateProgressData` (L149, L163) unboxes nullable `Float koProgress.getPercentage()` (`* 100f` and `updateReadStatus(..., double)`), throwing NPE if a client omits `percentage`. `updateReadStatus` (L166–175) unconditionally downgrades `READ` books to `UNREAD`/`READING` if reopened at page 1 (`0%`). And `saveToFileProgress` (L104–138) runs unconditionally even when `syncWithFableReader == false`, overwriting `UserBookFileProgressEntity.lastReadTime` and stale positions.
* **User / Live-App Impact:**
  Duplicate books across libraries break KOReader sync completely; failed registration attempts leak credentials to logs; reopening a finished book on KOReader resets its Fable `READ` status to `UNREAD`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Query `findAllByCurrentHash` scoped to `libraryVisibilityService.getAccessibleLibraryIds(user)` + `ContentRestrictionService` + `staged == false`; log only `userData.get("username")` in `KoreaderController.createUser`; guard `koProgress.getPercentage() == null`; preserve `READ` status in `updateReadStatus`; and only invoke `saveToFileProgress` when `syncWithFableReader == true`.
* **Regression & Side-Effect Check:**
  Verify KOReader clients still receive expected HTTP 200 JSON responses on `GET/PUT /api/koreader/syncs/progress`.
* **Suggested Verification:**
  Unit tests in `KoreaderServiceTest` for duplicate-hash books across two libraries, null `percentage`, reopening a `READ` book at `0.0f`, and `syncWithFableReader = false`.

---

### `[C05-21]` `SendEmailV2Service` Silently Fails After 204 on Physical Books / Folder Audiobooks & Misconfigures Port-465 `smtps` Properties
* **Severity:** `P2`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/email/SendEmailV2Service.java#L46-L176`
* **Evidence & Failure Mechanism:**
  1. **Late Validation After `204 No Content`:** `emailBookQuick` (L51) and `emailBook` (L64) hand `book` and `bookFile` directly to `sendEmailInVirtualThread` and immediately return `204 No Content` to the client without checking `bookFile != null` (physical book), `!bookFile.isFolderBased()` (directory on disk — cannot be attached as a file), or `Files.isRegularFile(path)`. Failures only happen asynchronously inside the virtual thread (NPE on `book.getMetadata().getTitle()` if metadata is null, or JavaMail `IOException` trying to attach a directory).
  2. **Detached Entity Passed Across Virtual Thread:** `BookEntity` and `BookFileEntity` are passed into `SecurityContextVirtualThread` and accessed inside `sendEmail` (L109–111), where `FileUtils.getBookFullPath(book, bookFileEntity)` and `book.getMetadata().getTitle()` execute after the servlet thread finishes (safe only if `libraryPath` and `metadata` were eagerly fetched; resolving `Path` and `title` synchronously before spawning the virtual thread eliminates any detachment risk).
  3. **Port 465 `smtps` Property Mismatch & Disabled Hostname Check:** For port 465 (`ConnectionType.SSL`, L155–163), `mail.transport.protocol` is set to `"smtps"`, yet auth (`L131`) and SSL settings (`L156–163`) are written under `mail.smtp.*` instead of `mail.smtps.*` (so `mail.smtps.ssl.protocols` is ignored by Jakarta Mail), and `mail.smtp.ssl.checkserveridentity` is hardcoded `"false"`.
* **User / Live-App Impact:**
  Users emailing physical books or folder-based audiobooks receive a misleading success response followed by an asynchronous failure error; port 465 SSL configurations ignore TLS protocol pinning.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Validate `bookFile != null`, `!bookFile.isFolderBased()`, and `Files.isRegularFile(bookPath)` synchronously before spawning the virtual thread (returning 400 Bad Request immediately), extract immutable `(bookId, title, Path)` values prior to async dispatch, and mirror `mail.smtps.*` properties (with `checkserveridentity` enabled unless explicitly opted out).
* **Regression & Side-Effect Check:**
  Some self-hosted LAN SMTP relays use self-signed certs; if `checkserveridentity` is tightened, ensure existing self-signed LAN relays have a clear setting or trust option.
* **Suggested Verification:**
  Unit tests verifying `emailBookQuick` rejects physical books and folder-based audiobooks synchronously with 400 before spawning a thread.

---

### `[C05-22]` `FileStreamingService` Returns `206 Partial Content` on Unranged `HEAD` Requests & Invalid `Content-Range` on 0-Byte Files
* **Severity:** `P2`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/service/FileStreamingService.java#L42-L50`
* **Evidence & Failure Mechanism:**
  ```java
  if ("HEAD".equalsIgnoreCase(request.getMethod())) {
      response.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
      response.setHeader("Content-Range", "bytes 0-" + (fileSize - 1) + "/" + fileSize);
      response.setContentLengthLong(fileSize);
      return;
  }
  ```
  Per RFC 7233, `HEAD` without a `Range` header must return `200 OK` with `Accept-Ranges: bytes` and `Content-Length: <fileSize>` (no `Content-Range`). Returning `206 Partial Content` on an unranged `HEAD` confuses strict HTTP media players/proxies, and if `fileSize == 0`, it emits the malformed header `Content-Range: bytes 0--1/0`.
* **User / Live-App Impact:**
  Strict audio/PDF streaming clients (e.g. Safari/iOS AVPlayer or reverse proxies validating `HEAD` probes) can reject or mishandle `206` responses when they did not send a `Range` header.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  For `HEAD` without `Range`, return `SC_OK` + `Content-Length: fileSize` (without `Content-Range`). If a `Range` header is present on `HEAD`, parse it via `parseRange` and return `206` (or `416` if unsatisfiable/0-byte).
* **Regression & Side-Effect Check:**
  Verify HTML5 `<audio>` seeking in `audiobook-player` and PDF.js range-streaming (`GET /api/v1/books/{bookId}/content`) in Chrome/Firefox/Safari.
* **Suggested Verification:**
  Unit tests in `FileStreamingServiceTest` covering `HEAD` without `Range` (expects `200`), `HEAD` with `Range: bytes=0-10` (expects `206`), and 0-byte file `HEAD`/`GET`.

---

### `[C05-23]` Minor Protocol & Hygiene Gaps (Komga Clean Mode / Physical Book NPE / Kobo Proxy / ReadingSession Access / Hibernate List Mutation)
* **Severity:** `P3`
* **Quick Win:** `No`
* **Location:** `fable-api/src/main/java/org/fable/mapper/komga/KomgaMapper.java#L30-L68`, `fable-api/src/main/java/org/fable/config/KomgaCleanBeanPropertyWriter.java#L22-L43`, `fable-api/src/main/java/org/fable/service/kobo/KoboServerProxy.java#L100-L108`, `fable-api/src/main/java/org/fable/service/kobo/KoboDeviceAuthService.java#L27`, `fable-api/src/main/java/org/fable/controller/ReadingSessionController.java#L31-L49`, `fable-api/src/main/java/org/fable/service/book/BookDownloadService.java#L168`
* **Evidence & Failure Mechanism:**
  1. `KomgaMapper.toKomgaBookDto` (L41–67) dereferences `book.getPrimaryBookFile()` without a null check → NPE if a library contains a physical book; `toKomgaLibraryDto` (L34) exposes server filesystem paths in `root`.
  2. `KomgaService` throws raw `RuntimeException("Book/Library/Series not found")` (HTTP 500 instead of 404) and does not guard `size <= 0` or `page < 0` in manual `subList` pagination (L83, L174, L306).
  3. `KomgaCleanBeanPropertyWriter` (L22–43) filters `*Lock`, `null`, and empty `Collection`, but not empty strings (`""`) or empty Java arrays (contradicting `docs/komga-clean-mode.md:57`).
  4. `KoboServerProxy.executeProxyRequest` (L100–108) sends JSON body `"{}"` with `Content-Type: application/json` even on `GET` requests, and checks `HEADERS_OUT_INCLUDE.contains(headerName)` case-sensitively (dropping lowercase HTTP/2 `user-agent`/`accept`/`accept-language`). Also `KoboController.getThumbnail`/`getGreyThumbnail` (L91, L121) interpolate unvalidated `imageId` directly into `https://cdn.kobo.com/book-images/%s/...` without path-segment encoding/validation.
  5. `KoboDeviceAuthService.authenticateDevice` (L27) logs the full `requestBody` (including `UserKey`) at `INFO` level.
  6. `ReadingSessionController` (`POST /api/v1/reading-sessions` and `GET /api/v1/reading-sessions/book/{bookId}`) lacks `@CheckBookAccess`, allowing users to record/query sessions for inaccessible `bookId`s.
  7. `BookDownloadService.downloadAllBookFiles` (L168) calls `allFiles.sort(...)` directly on `bookEntity.getBookFiles()`, mutating a Hibernate-managed collection in place instead of copying first.
* **User / Live-App Impact:**
  Physical books crash Komga listings; Komga clients get 500 instead of 404 on missing items; minor log sensitivity (`UserKey`) and HTTP proxy spec friction.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Filter out physical books (or null-guard `primaryBookFile`) in Komga; throw `ApiError.*_NOT_FOUND`; sanitize `imageId` before CDN URL formatting; omit body on GET in `KoboServerProxy` and lowercase header matching; mask `UserKey` in logs; add `@CheckBookAccess` to `ReadingSessionController.getReadingSessionsForBook` and library check in `recordSession`; copy `allFiles` before sorting in `BookDownloadService`.
* **Regression & Side-Effect Check:**
  Low risk across all sub-items.
* **Suggested Verification:**
  Targeted unit tests for each sub-item (physical book in `KomgaMapper`, `GET` proxy request without body, `BookDownloadService` immutable list).

---

## 4. Areas Verified Clean (No Issues Found)

* `fable-api/src/main/java/org/fable/config/security/filter/KomgaCleanContextFilter.java` & `interceptor/KomgaCleanInterceptor.java` — verified ThreadLocal cleanup in both `afterCompletion()` and servlet filter `finally` block; safe against ThreadLocal leaks across thread-pool reuse.
* `fable-api/src/main/java/org/fable/config/security/filter/KoboAuthFilter.java` — verified masked Kobo token logging (L55–57), `permissionSyncKobo` enforcement (L67), and proper `401`/`403` termination before `filterChain.doFilter`.
* `fable-api/src/main/java/org/fable/config/security/filter/KoreaderAuthFilter.java` — verified constant-time MD5 comparison via `Md5Util.constantTimeEqualsHex` (L41).
* `fable-api/src/main/java/org/fable/service/reader/CbxReaderService.java#L449-L473` (`isContentEntry`) — verified path-traversal protection rejecting `..` path components, `__MACOSX`, dot-files, and system files.
* `fable-api/src/main/java/org/fable/service/reader/EpubReaderService.java#L46-L52, #L525-L530, #L717-L722` — verified XXE-safe `SecureXmlUtils.createSecureDocumentBuilder`, `..` rejection in `isValidPath`, strict manifest allowlist lookup, and `Content-Security-Policy: script-src 'none'` on `EpubReaderController:71`.
* `fable-api/src/main/java/org/fable/model/dto/EmailProviderV2.java` & `mapper/EmailProviderV2Mapper.java` — verified SMTP `password` is **not** included in `EmailProviderV2` DTO, so shared admin SMTP credentials are not exposed in API responses to non-admin users.
* `fable-api/src/main/java/org/fable/service/kobo/KepubConversionService.java#L45-L60, #L110-L135, #L165-L179` — verified SHA-256 supply-chain verification (`KNOWN_SHA256`), 10-minute subprocess timeout with `destroyForcibly()`, and concurrent stdout/stderr draining to prevent pipe deadlock.
* `fable-api/src/main/java/org/fable/controller/CbxReaderController.java`, `PdfReaderController.java`, `EpubReaderController.java`, `AudiobookReaderController.java`, `BookMediaController.java` (book endpoints), and `BookController.java` (`getBookContent`, `downloadBook`, `downloadAllBookFiles`) — verified all carry `@CheckBookAccess(bookIdParam = "bookId")` which enforces both `LibraryVisibilityService` and `ContentRestrictionService` via `BookAccessAspect`.

---

## 5. Deferred / Out-of-Scope Observations

* **→ Hand off to Chunk 01 (Security/Auth):**
  * `KoreaderUserService.java#L45` stores the user's raw plaintext password in `koreader_users.password` alongside `passwordMD5` (confirm whether plaintext storage is required by UI display or should be dropped/masked).
  * `BookController.java#L166-L180` (`getComicInfoMetadata` and `getFileMetadata`) and `BookMediaController.java#L99-L133` (`getAuthorPhoto`, `getAuthorThumbnail`, `getBookdropCover`) lack `@CheckBookAccess` / permission annotations.
  * `BookAccessAspect.java` does not distinguish `staged = true` books for non-editors — verify whether direct web reader/download access to staged books for non-editors should also be gated centrally in `BookAccessAspect`.
* **→ Hand off to Chunk 02 (DB/JPA):**
  * `PdfReaderService.getBookPath` (`L108`) and `EpubReaderService.getBookPath` (`L206`) call `bookRepository.findById(bookId)` without `JOIN FETCH bookFiles` (unlike `CbxReaderService` and `AudiobookReaderService`, which use `findByIdWithBookFiles`), relying on `open-in-view` when `bookType != null` triggers `bookEntity.getBookFiles()`.
  * `KomgaService.getAllSeries` (`L90–102`) executes an N+1 query (`findSeriesBooks` inside a per-series loop for each page).
  * `EmailProviderV2Service.deleteEmailProvider` (`L107`) executes `preferenceRepository.findAll()` and filters in Java instead of a `findByDefaultProviderId(id)` query.
