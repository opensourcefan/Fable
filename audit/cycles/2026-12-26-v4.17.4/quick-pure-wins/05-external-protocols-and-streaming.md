# Quick Win + Pure Win Filter — Chunk 05: External Reader Protocols & Streaming

* **Cycle ID:** `2026-12-26-v4.17.4` (`v4.17.4 / 61408234c`)
* **Source Report:** [chunk-05-external-protocols.md](../chunk-05-external-protocols.md)
* **Included:** `10` findings (`P0: 2 | P1: 5 | P2: 3 | P3: 0`)
* **Filter Criteria:** `Quick Win = Yes (Effort S, Risk Low, Payoff High)` **AND** `Tradeoff Verdict = Pure Win` (zero speed, access, or UX sacrifice; deduplicated).

## Quick Index

| ID | Severity | Title |
| :--- | :---: | :--- |
| `C05-01` | `P0` | Mutable `token` Instance Field on Singleton `KoboController` Leaks Cross-User Kobo Auth Tokens |
| `C05-05` | `P0` | Cross-User Data Corruption in `EmailRecipientV2Service` (`findAll()` & `count()` Unscoped by User) |
| `C05-07` | `P1` | Inverted `isPDF` Condition in `KomgaService.getBookPageImage` Breaks 100% of Komga Page Reading |
| `C05-08` | `P1` | `GET /komga/api/v1/collections` Always Fails with HTTP 500 (`IllegalStateException`) |
| `C05-10` | `P1` | Progress Scale Mismatch (`0..1` vs `0..100`) Corrupts `ReadingSessionService` Distributions, Listening Completion & Finish Funnel |
| `C05-12` | `P1` | `KoboSettingsService.getCurrentUserSettings()` Performs DB Writes Inside `@Transactional(readOnly = true)` |
| `C05-13` | `P1` | Multi-Format Progress Overwrites Primary Format Progress & Missing Access/Ownership Validation in `ReadingProgressService` |
| `C05-15` | `P2` | `CbxReaderService.sortNaturally()` Crashes on 10+ Digit Filenames & Retries 20x on Client Disconnect |
| `C05-16` | `P2` | Missing HTTP Caching Headers on External Reader Images, Invalid `Expires` Header Format & Redundant DB/Disk Lookups |
| `C05-19` | `P2` | OPDS Feed Unescaped `<id>` XML Breakage, Full-Table `ORDER BY RAND()` on `/surprise`, Broken Pagination/Sorting & `size <= 0` HTTP 500 |

---

### `[C05-01]` Mutable `token` Instance Field on Singleton `KoboController` Leaks Cross-User Kobo Auth Tokens
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW1)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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

### `[C05-05]` Cross-User Data Corruption in `EmailRecipientV2Service` (`findAll()` & `count()` Unscoped by User)
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW3)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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

### `[C05-07]` Inverted `isPDF` Condition in `KomgaService.getBookPageImage` Breaks 100% of Komga Page Reading
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW4)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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

### `[C05-10]` Progress Scale Mismatch (`0..1` vs `0..100`) Corrupts `ReadingSessionService` Distributions, Listening Completion & Finish Funnel
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW6)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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

### `[C05-12]` `KoboSettingsService.getCurrentUserSettings()` Performs DB Writes Inside `@Transactional(readOnly = true)`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW7)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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

### `[C05-15]` `CbxReaderService.sortNaturally()` Crashes on 10+ Digit Filenames & Retries 20x on Client Disconnect
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW9)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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

### `[C05-19]` OPDS Feed Unescaped `<id>` XML Breakage, Full-Table `ORDER BY RAND()` on `/surprise`, Broken Pagination/Sorting & `size <= 0` HTTP 500
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN — C05-QW11)`
* **Tradeoff Verdict:** `Pure Win` *(backend fix — zero speed/usability/access sacrifice)*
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
