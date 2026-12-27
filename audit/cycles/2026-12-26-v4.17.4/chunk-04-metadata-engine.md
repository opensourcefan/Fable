# Audit Report — Chunk 04: Metadata Engine, Scrapers, Cover Pipeline & Writers

* **Cycle ID:** `2026-12-26-v4.17.4`
* **Date:** `2026-12-26`
* **App Version / Commit:** `v4.17.4 / 61408234c`
* **Auditor Model:** `Research Subagent (Chunk 04)`
* **Scope Inspected:**
  * `fable-api/src/main/java/org/fable/service/metadata/` (all top-level services: `BookCoverService`, `BookMetadataService`, `BookMetadataUpdater`, `BookReviewUpdateService`, `CoverImageGenerator`, `DuckDuckGoCoverService`, `IsbnDiscoveryService`, `IsbnDiscoveryStatusService`, `IsbnMetadataFillService`, `MetadataFlushService`, `MetadataManagementService`, `MetadataMatchService`, `MetadataProgressService`, `MetadataRefreshService`, `MetadataTaskContext`, `MetadataTaskService`, `UserPermissionService`)
  * `fable-api/src/main/java/org/fable/service/metadata/parser/` (all parsers & `hardcover/` package: `AmazonBookParser`, `AudibleParser`, `AudnexusAuthorParser`, `ComicvineBookParser`, `DefaultJsoupConnectionFactory`, `DoubanBookParser`, `GoodReadsParser`, `GoogleParser`, `HardcoverParser`, `HardcoverBookSearchService`, `HardcoverMoodFilter`, `LubimyCzytacParser`, `ParserUtils`, `RanobeDbParser`)
  * `fable-api/src/main/java/org/fable/service/metadata/extractor/` (all extractors: `AudiobookMetadataExtractor`, `Azw3MetadataExtractor`, `CbxMetadataExtractor`, `EpubMetadataExtractor`, `Fb2MetadataExtractor`, `MetadataExtractorFactory`, `MobiBaseMetadataExtractor`, `MobiMetadataExtractor`, `PdfMetadataExtractor`)
  * `fable-api/src/main/java/org/fable/service/metadata/writer/` (`AudiobookMetadataWriter`, `CbxMetadataWriter`, `EpubMetadataWriter`, `MetadataCopyHelper`, `MetadataWriter`, `MetadataWriterFactory`, `PdfMetadataWriter`)
  * `fable-api/src/main/java/org/fable/service/metadata/sidecar/` (`SidecarMetadataMapper`, `SidecarMetadataReader`, `SidecarMetadataWriter`, `SidecarPathResolver`, `SidecarService`)
  * `fable-api/src/main/java/org/fable/service/AuthorMetadataService.java`
  * `fable-api/src/main/java/org/fable/service/hardcover/` (`HardcoverSyncService`, `HardcoverSyncSettingsService`)
  * Supporting execution paths & collaborators: `util/FileService.java`, `util/MetadataChangeDetector.java`, `service/network/OutboundHttpSupport.java`, `service/network/NetworkResilienceService.java`, `task/TaskCancellationManager.java`, `task/tasks/IsbnDiscoveryTask.java`, `task/tasks/RefreshMetadataTask.java`, `task/tasks/MetadataFlushTask.java`, `task/tasks/TempFetchedMetadataCleanupTask.java`, `service/library/BookDeletionService.java`, `service/fileprocessor/CbxProcessor.java`, `service/fileprocessor/PdfProcessor.java`, `controller/MetadataController.java`, `controller/MetadataTaskController.java`, `controller/BookCoverController.java`, `controller/AuthorController.java`, `config/HttpClientConfig.java`, `config/RestClientConfig.java`, `config/BeanConfig.java`, `config/security/SecurityConfig.java`.

---

## 1. Executive Summary

* **Overall Health Rating:** `Needs Attention`
* **Findings Breakdown:** `P0: 3 | P1: 7 | P2: 6 | P3: 2`
* **High-Leverage Quick Wins (`⚡ QUICK WIN`):** `14`
* **Top 3 Takeaways:**
  1. **Critical data-loss & file-corruption hazards exist in sidecar backup and file writers:** `SidecarService.backupLibrarySidecars` will hard-delete an entire library (DB rows + covers) if run during a temporary NAS/storage mount drop (`C04-01`); `EpubMetadataWriter`, `PdfMetadataWriter`, `CbxMetadataWriter` (RAR), and `AudiobookMetadataWriter` perform non-atomic deletes/cross-FS moves or in-place mutations without backups (`C04-02`); and `EpubMetadataWriter` has an unvalidated path traversal on OPF `full-path` / cover `href` (`C04-03`).
  2. **Secret leakage, SSRF bypasses, and lock-bypass regressions:** `GoogleParser` logs users' Google Books API keys in plaintext at `INFO` level on every request (`C04-04`); cover URL write-back bypasses `FileService`'s SSRF redirect protections via `OutboundHttpSupport.downloadBytes` and buffers entire responses before enforcing size limits (`C04-05`); `PdfMetadataWriter` erases locked fields from XMP on write (`C04-06`); and `MetadataManagementService` ignores all field locks and crashes on physical/folder books (`C04-07`).
  3. **Long-held DB transactions, temp-file leaks, and scraper/task resilience gaps:** `MetadataFlushService` (`C04-09`) and `BookMetadataUpdater` (`C04-10`) hold MariaDB transactions open across NAS file rewrites and retrying HTTP cover downloads; `CbxMetadataWriter` permanently leaks `/tmp/cbx_rar_*` extracted comics due to a pass-by-value bug (`C04-08`); and scrapers (`GoodReadsParser`, `ComicvineBookParser`, etc.) have swallowed interrupts, non-atomic rate limiters, and an unbounded volume cache (`C04-11`–`C04-13`).

---

## 2. Top "Little Changes → Huge Wins" (`⚡ QUICK WIN`)

| ID | Title | Location (`file:line`) | Effort | Risk | Expected Payoff |
| :--- | :--- | :--- | :---: | :---: | :--- |
| `C04-QW1` | Guard `SidecarService.backupLibrarySidecars` against NAS mount drops before pruning (`C04-01`) | `service/metadata/sidecar/SidecarService.java:160` | S | Low | Eliminates catastrophic full-library hard-deletion during transient NAS disconnects |
| `C04-QW2` | Redact Google Books `key` query param from `INFO` logs (`C04-04`) | `service/metadata/parser/GoogleParser.java:158` | S | Low | Immediately stops plaintext API key leakage into Docker/system logs |
| `C04-QW3` | Add `startsWith(tempDir)` containment check on OPF `full-path` & cover `href` (`C04-03`) | `service/metadata/writer/EpubMetadataWriter.java:456` | S | Low | Closes arbitrary file overwrite vulnerability via crafted EPUBs |
| `C04-QW4` | Make EPUB/PDF/Audiobook file swaps atomic on same filesystem with mandatory backups (`C04-02`) | `service/metadata/writer/EpubMetadataWriter.java:218` | S | Low | Eliminates book file deletion/truncation on crash or cross-FS NAS move |
| `C04-QW5` | Fix `CbxMetadataWriter` `extractDir` pass-by-value temp leak & failed `.bak` cleanup (`C04-08`) | `service/metadata/writer/CbxMetadataWriter.java:657` | S | Low | Stops multi-hundred-MB `/tmp` disk exhaustion and NAS `.bak` clutter |
| `C04-QW6` | Preserve locked fields when `PdfMetadataWriter` rebuilds XMP & Info keywords (`C04-06`) | `service/metadata/writer/PdfMetadataWriter.java:145` | S | Low | Stops PDF metadata writes from silently erasing user-locked fields |
| `C04-QW7` | Pass SSRF-validated cover bytes to writers instead of double-downloading; stream-cap `FileService` (`C04-05`) | `util/FileService.java:312` | S | Low | Closes redirect/link-local SSRF + local-file read fallback, halves cover bandwidth, caps heap |
| `C04-QW8` | Respect field locks & null-check `primaryFile` / folder hash in `MetadataManagementService` (`C04-07`) | `service/metadata/MetadataManagementService.java:65` | S | Low | Prevents locked metadata corruption and NPE rollbacks on physical/folder books |
| `C04-QW9` | Fix `GoodReadsParser` swallowed interrupts, `/book/show/null`, and 5xx classification (`C04-11`) | `service/metadata/parser/GoodReadsParser.java:183` | S | Low | Makes batch cancellation responsive and enables circuit breaking on Goodreads outages |
| `C04-QW10` | Fix `MetadataChangeDetector` comic creator diff & file-write change detection (`C04-14`) | `util/MetadataChangeDetector.java:349` | S | Low | Stops silent drops of comic creator edits and missing file write-backs for tags/moods/comic fields |
| `C04-QW11` | Fix `MetadataRefreshService` blank-string P2–P4 fallback & Audible field/toggle mapping (`C04-15`) | `service/metadata/MetadataRefreshService.java:810` | S | Low | Fixes silent Audible narrator/rating loss and blank P1 values blocking fallback providers |
| `C04-QW12` | Cap PDF/CBX cover decode memory, add missing WS notify in `regenerateCover`, replace 1.92M-call texture loop (`C04-12`) | `service/metadata/extractor/PdfMetadataExtractor.java:53` | S | Low | Eliminates 300-DPI PDF / CBX cover heap spikes, fixes stale UI cover, speeds up custom covers |
| `C04-QW13` | Make scraper rate limiters atomic, bound ComicVine cache & interactive 429 wait, clear `IsbnDiscoveryTask` cancellation (`C04-13`) | `service/metadata/parser/ComicvineBookParser.java:85` | S | Low | Stops 1-hour hung interactive SSE threads, prevents 429 bursts, caps heap growth |
| `C04-QW14` | Protect `IN_PROGRESS` jobs in `TempFetchedMetadataCleanupTask` & whitelist `*Locked` setters in `toggleFieldLocks` (`C04-17`) | `task/tasks/TempFetchedMetadataCleanupTask.java:51` | S | Low | Prevents deleting live jobs/proposals and prevents unintended reflection setter invocation |

---

## 3. Detailed Findings

### `[C04-01]` `SidecarService.backupLibrarySidecars` Hard-Deletes Every Book in a Library During a Temporary NAS/Mount Outage
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW1`
* **Location:** `fable-api/src/main/java/org/fable/service/metadata/sidecar/SidecarService.java#L160-L197`, `fable-api/src/main/java/org/fable/service/metadata/sidecar/SidecarMetadataWriter.java#L78-L93`
* **Evidence & Failure Mechanism:**
  In `SidecarService.backupLibrarySidecars(Long libraryId)` (L160–197), every book in the library is passed to `sidecarWriter.writeSidecarMetadataWithResult(book, true)`. Inside `SidecarMetadataWriter` (L78–92), if `!physicalDirectorySidecar` and `bookPath == null || !Files.exists(bookPath)`, it deletes any existing sidecar and returns `SidecarWriteResult.missingSource(...)`. `SidecarService` appends every such book ID to `orphanedBookIds` (L174) and then unconditionally calls `bookDeletionService.deleteRemovedBooks(orphanedBookIds)` (L194). `BookDeletionService.deleteRemovedBooks` (`BookDeletionService.java#L92-L108`) performs a **hard delete**: recursively deleting `images/<bookId>`, `metadata_backup/<bookId>`, and executing `bookRepository.deleteAll(books)`. Neither `SidecarService` nor `SidecarMetadataWriter` checks whether the library's root mount directory exists, is readable, or contains any files before treating missing files as deleted books.
* **User / Live-App Impact:**
  If a user triggers a Sidecar Backup while a Docker/NAS SMB or NFS volume is temporarily unmounted or remounting slowly, Fable immediately **hard-deletes the entire library** from MariaDB along with all reading progress, shelves, notes, bookmarks, custom covers, and metadata history.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Never hard-delete books as a silent side effect of a **backup** operation (or gate pruning behind an explicit opt-in flag).
  2. Before classifying any book as missing, verify every `LibraryPathEntity` root exists, is a readable directory, and is non-empty, and abort pruning if a safety threshold (e.g., all books or >25% of a non-trivial library) appears simultaneously missing.
* **Regression & Side-Effect Check:**
  Check UI expectations for the `pruned` field in `SidecarBatchResult` and `SidecarBackupHistoryEntry` (`BACKUP_COUNTS_PATTERN` already treats `, pruned=(\d+)` as optional). No DB migration required.
* **Suggested Verification:**
  Unit test `SidecarService.backupLibrarySidecars` with a library whose root directory is missing/empty (simulating an unmounted NAS share) asserting `bookDeletionService.deleteRemovedBooks` is **never** invoked.

---

### `[C04-02]` Non-Atomic File Replacement & Missing Backups in EPUB, PDF, CBX-RAR, and Audiobook Writers Risk Permanent Book Corruption/Loss
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW4`
* **Location:**
  * `fable-api/src/main/java/org/fable/service/metadata/writer/EpubMetadataWriter.java#L218-L221`, `#L337-L380`
  * `fable-api/src/main/java/org/fable/service/metadata/writer/PdfMetadataWriter.java#L57-L84`
  * `fable-api/src/main/java/org/fable/service/metadata/writer/CbxMetadataWriter.java#L656-L686`
  * `fable-api/src/main/java/org/fable/service/metadata/writer/AudiobookMetadataWriter.java#L136`, `#L252-L266`
* **Evidence & Failure Mechanism:**
  1. **EPUB (`EpubMetadataWriter`):** `saveMetadataToFile` (L218–221) executes `if (!epubFile.delete()) ...; if (!tempEpub.renameTo(epubFile)) ...;` rather than an atomic `Files.move`. Worse, `replaceCoverImageInternal` (L337–380) runs the exact same `epubFile.delete()` followed by `tempEpub.renameTo(epubFile)` (L369–370) **with zero backup file created beforehand**: any failure, container kill, or NAS hiccup between `delete()` and `renameTo()` permanently deletes the user's EPUB.
  2. **PDF (`PdfMetadataWriter`):** Creates both `backupPath` (L63) and `tempFile` (L74) via `Files.createTempFile(...)` in the JVM's `/tmp` directory rather than `file.getParentFile()`. In Docker deployments where `/tmp` is on the container overlay FS and books live on a mounted NAS volume, `Files.move(tempFile.toPath(), filePath, StandardCopyOption.REPLACE_EXISTING)` (L77, without `ATOMIC_MOVE`) performs a **non-atomic cross-filesystem copy + overwrite**. Worse, if creating the backup fails (L66–68), `backupCreated` stays `false` and the method **still proceeds** to overwrite the original PDF!
  3. **CBX-RAR (`CbxMetadataWriter`):** `updateRarWithCommand` (L665) runs `rar a -idq -ep1 -ma5 <targetRar> .`, mutating `originalRar` directly in-place rather than packing into a sibling temp `.cbr` and swapping atomically.
  4. **Audiobook (`AudiobookMetadataWriter`):** `replaceCoverImageInternal` (L252–266) calls `f.commit()` directly on the live audio file **without creating a `.bak` backup** (unlike `saveMetadataToFile` at L52–59).
* **User / Live-App Impact:**
  A container restart, OOM kill, disk-full condition, or transient NAS I/O error during metadata write-back or cover replacement can permanently delete or truncate users' original book files.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Create temp output files in `originalFile.toPath().getParent()` (same filesystem as target), swap via `Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)` with fallback only on `AtomicMoveNotSupportedException`, abort write-back if backup creation fails, and add backup+restore protection to `EpubMetadataWriter.replaceCoverImageInternal` and `AudiobookMetadataWriter.replaceCoverImageInternal`.
* **Regression & Side-Effect Check:**
  Ensure temporary hidden filenames (e.g., `.fable_tmp_*.epub`) are ignored by `LibraryWatchService` (coordinate with Chunk 03) so file watchers do not ingest transient temp files.
* **Suggested Verification:**
  Unit tests verifying: (a) `PdfMetadataWriter` creates temp file in the target's parent directory and aborts if backup fails; (b) `EpubMetadataWriter.replaceCoverImageFromBytes` preserves original file on simulated write/zip failure; (c) `AudiobookMetadataWriter.replaceCoverImageFromBytes` restores from backup on commit failure.

---

### `[C04-03]` Path Traversal (Arbitrary File Overwrite) in `EpubMetadataWriter` via Crafted OPF `full-path` and Cover `href`
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW3`
* **Location:** `fable-api/src/main/java/org/fable/service/metadata/writer/EpubMetadataWriter.java#L444-L478`
* **Evidence & Failure Mechanism:**
  1. `findOpfPath(Path tempDir)` (L462–478) reads `full-path` from untrusted `META-INF/container.xml` and returns `tempDir.resolve(opfPath).normalize()` with **no** check that the result stays inside `tempDir`.
  2. `applyCoverImageToEpub(Path tempDir, Document opfDoc, byte[] coverData)` (L444–459) URL-decodes the untrusted manifest `<item href="...">` and executes:
     ```java
     Path opfDir = opfPath.getParent();
     Path coverFilePath = opfDir.resolve(decodedCoverHref).normalize();
     Files.createDirectories(coverFilePath.getParent());
     Files.write(coverFilePath, coverData);
     ```
     There is **no containment check** (`coverFilePath.startsWith(normalizedTempDir)`). A crafted EPUB containing `href="../../../../app/config/..."` (or absolute path `/app/config/...`) escapes `tempDir` and writes `coverData` (and creates arbitrary directories) anywhere writable by the Fable container user.
* **User / Live-App Impact:**
  Uploading/importing a malicious EPUB and triggering cover replacement or metadata refresh with cover write-back allows arbitrary file overwrite inside the container or mounted library/config volumes.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Normalize `Path root = tempDir.toAbsolutePath().normalize()` and assert `opfPath.toAbsolutePath().normalize().startsWith(root)` in `findOpfPath` and `coverFilePath.toAbsolutePath().normalize().startsWith(root)` in `applyCoverImageToEpub`, throwing `IOException` on violation.
* **Regression & Side-Effect Check:**
  Legitimate EPUBs with relative paths like `../Images/cover.jpg` where `opfDir` is `tempDir/OEBPS/Text` still normalize inside `tempDir/OEBPS/Images/cover.jpg` and pass the `startsWith(root)` check.
* **Suggested Verification:**
  Unit test with a crafted EPUB whose OPF cover `href` is `../../../../tmp/escape.jpg` (and one with URL-encoded `%2e%2e%2f`) confirming `EpubMetadataWriter` rejects the traversal and never writes outside `tempDir`.

---

### `[C04-04]` Google Books API Key Logged in Plaintext at `INFO` Level on Every Request
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW2`
* **Location:** `fable-api/src/main/java/org/fable/service/metadata/parser/GoogleParser.java#L150-L158`, `#L592-L609`
* **Evidence & Failure Mechanism:**
  `getApiUrl()` (L604–606) embeds the secret key directly in the query string:
  ```java
  if (apiKey != null && !apiKey.isBlank()) {
      builder.queryParam("key", apiKey);
  }
  ```
  `fetchFromApi()` (L150–158) builds `URI uri` from `getApiUrl()` and logs it verbatim at `INFO` level:
  ```java
  log.info("Google Books API URL: {}", uri);
  ```
  Every single Google Books ISBN, Title+Author, and Title search dumps the user's secret `key=...` into container stdout logs. (By contrast, `ComicvineBookParser` specifically added `extractEndpointFromUri(uri)` at L1116 to avoid logging its `api_key`.)
* **User / Live-App Impact:**
  Exposes users' Google Cloud / Google Books API keys in Docker logs, log aggregators, and diagnostic logs shared in GitHub issues.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Replace `log.info("Google Books API URL: {}", uri)` with `log.debug("Google Books API query: q={}, maxResults={}", query, maxResults)` or redact `key=[^&]+` before logging.
* **Regression & Side-Effect Check:**
  Zero functional impact; check unit tests asserting log output if any exist.
* **Suggested Verification:**
  Unit test `GoogleParser` with a configured API key and a Logback `ListAppender` asserting the API key string never appears in any logged message.

---

### `[C04-05]` SSRF Bypasses, Local-File Read Fallback, Duplicate Downloads, and Unbounded Heap Buffering in Cover URL Downloaders
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW7`
* **Location:**
  * `fable-api/src/main/java/org/fable/service/network/OutboundHttpSupport.java#L50-L72`
  * `fable-api/src/main/java/org/fable/service/metadata/writer/EpubMetadataWriter.java#L543-L558`
  * `fable-api/src/main/java/org/fable/service/metadata/writer/AudiobookMetadataWriter.java#L329-L344`
  * `fable-api/src/main/java/org/fable/service/metadata/BookMetadataUpdater.java#L168`, `#L811-L833`
  * `fable-api/src/main/java/org/fable/service/metadata/BookCoverService.java#L106-L119`, `#L145-L158`
  * `fable-api/src/main/java/org/fable/util/FileService.java#L312-L325`
* **Evidence & Failure Mechanism:**
  1. **Unvalidated redirects & SSRF in `OutboundHttpSupport.downloadBytes`:** `openBoundedUrlStream` (L51) opens a raw `URI.create(url).toURL().openConnection()` which has **no** internal/private IP check and follows HTTP redirects automatically. Both `EpubMetadataWriter.loadImage` (L545) and `AudiobookMetadataWriter.loadImage` (L331) call it directly. Furthermore, if `pathOrUrl` does not start with `"http"`, both `loadImage` methods fall through to `new FileInputStream(pathOrUrl)` (arbitrary local file read if a non-HTTP string reaches `saveMetadataToFile` or `replaceCoverImageFromUrl`).
  2. **Double-download & SSRF bypass in `BookCoverService`:** `updateCoverFromUrl` (L114–115) and `updateAudiobookCoverFromUrl` (L153–154) first download and SSRF-validate the URL via `FileService.createThumbnailFromUrl`, then immediately call `writer.replaceCoverImageFromUrl(book, url)` which re-downloads the **same URL a second time** through `OutboundHttpSupport.downloadBytes` without SSRF checks (vulnerable to DNS rebinding / redirect-based SSRF, wastes double bandwidth, and enforces a 20 MB cap instead of `FileService`'s 5 MB cap).
  3. **Incomplete SSRF check in `BookMetadataUpdater.isLocalOrPrivateUrlStrict` (L811–824):** Uses `InetAddress.getByName(host)` (checks only the first DNS A/AAAA record rather than `getAllByName`), checks only `isLoopbackAddress() || isSiteLocalAddress()` (missing `isLinkLocalAddress()` `169.254.0.0/16`, `isAnyLocalAddress()` `0.0.0.0`, IPv6 ULA `fc00::/7`, and IPv4-mapped IPv6 `::ffff:127.0.0.1`), and only validates the initial URL before passing it to `writer.saveMetadataToFile` (which follows redirects unvalidated).
  4. **Unbounded heap allocation before size check in `FileService.downloadImageFromUrlInternal` (L312–325):** Calls `noRedirectRestTemplate.exchange(currentUrl, HttpMethod.GET, entity, byte[].class)`, which allocates the **entire HTTP response into a `byte[]` on heap** before checking `if (body.length > MAX_FILE_SIZE_BYTES)`.
* **User / Live-App Impact:**
  A user with `canEditMetadata` (or a malicious metadata provider / redirect) can probe internal LAN services or Docker sidecars (`ai-panel`, `ai-search`, NAS admin UI), trigger OOM via an oversized cover URL, and every URL cover update unnecessarily downloads the cover image twice.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Refactor `FileService.downloadImageFromUrlInternal` to use `noRedirectRestTemplate.execute(...)` with a `ResponseExtractor` that reads at most `MAX_FILE_SIZE_BYTES + 1` bytes from the response `InputStream`, aborting immediately on overflow.
  2. Return/reuse the already-downloaded & validated cover `byte[]` from `FileService` and pass it to `writer.replaceCoverImageFromBytes(...)` (and in `BookMetadataUpdater` pass the saved cover file / validated bytes) instead of re-fetching via `OutboundHttpSupport.downloadBytes`.
  3. Remove the `new FileInputStream(pathOrUrl)` fallback in `EpubMetadataWriter.loadImage` / `AudiobookMetadataWriter.loadImage` and centralize SSRF validation using `FileService.isInternalAddress` + `InetAddress.getAllByName`.
* **Regression & Side-Effect Check:**
  Verify `BookMetadataUpdater` cover write-back tests and `BookCoverService` URL cover upload tests. Ensure `MetadataWriter.saveMetadataToFile` still works when `thumbnailUrl` is `null`.
* **Suggested Verification:**
  Unit tests with a mock HTTP server verifying: (a) 302 redirect to `127.0.0.1` / `169.254.169.254` / `[fc00::1]` is blocked across both `FileService` and writers; (b) a >5 MB streaming response aborts without reading the full stream; (c) `updateCoverFromUrl` makes only 1 outbound HTTP GET.

---

### `[C04-06]` `PdfMetadataWriter` Silently Wipes All Locked Metadata Fields from PDF XMP and Info Dictionary on Any Metadata Write
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW6`
* **Location:** `fable-api/src/main/java/org/fable/service/metadata/writer/PdfMetadataWriter.java#L121-L216`, `#L249-L363`, `#L474-L485`, `fable-api/src/main/java/org/fable/service/metadata/writer/MetadataCopyHelper.java#L21-L263`
* **Evidence & Failure Mechanism:**
  Unlike `EpubMetadataWriter` (which mutates existing OPF nodes in place), `PdfMetadataWriter.applyMetadataToDocument` creates a **brand-new empty** `XMPMetadata.createXMPMetadata()` (L148) and overwrites the entire PDF XMP catalog entry via `pdf.getDocumentCatalog().setMetadata(pdMetadata)` (L210). However, it populates that fresh XMP packet through `MetadataCopyHelper.copy*` methods (L151–194, L266–360) and `hasValidSeries` (L474–485). Every `MetadataCopyHelper.copy*` method skips calling its consumer whenever `isLocked(fieldLocked)` is `true`, and `hasValidSeries` explicitly returns `false` if `seriesNameLocked || seriesNumberLocked` (L479). Similarly, for the PDF Info Dictionary `keywords` (L123–145), if `categoriesLocked` is `true`, `keywordsBuilder` stays empty and L145 unconditionally calls `info.setKeywords("")`, erasing existing PDF keywords.
* **User / Live-App Impact:**
  Whenever a user locks any field on a PDF (e.g., locking `title`, `authors`, `isbn13`, `seriesName`, or `categories`) and edits any other field or runs `MetadataFlushService`, `PdfMetadataWriter` **omits every locked field** from the rebuilt XMP packet and wipes `Keywords` from the Info Dictionary—destroying the exact metadata the user locked to protect!
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Field locks control whether incoming updates may overwrite the database entity—not whether authoritative database metadata should be serialized when rebuilding a file's XMP packet from scratch. When writing the authoritative `BookMetadataEntity` to a new XMP packet in `PdfMetadataWriter`, emit all non-null DB fields regardless of lock status (and only skip/preserve `info.setKeywords` when `categoriesLocked` is false or write the DB categories).
* **Regression & Side-Effect Check:**
  Check existing `PdfMetadataWriterTest` cases to see if any test mistakenly asserted that locked fields were omitted from XMP. Also check `MetadataFlushService` (which passes `clear = null`).
* **Suggested Verification:**
  Unit test locking `title`, `authors`, `seriesName`, `isbn13`, and `categories` on a `BookMetadataEntity`, calling `PdfMetadataWriter.saveMetadataToFile`, re-reading with `PdfMetadataExtractor.extractMetadata`, and asserting all locked fields are preserved intact in both XMP and Info Dictionary.

---

### `[C04-07]` `MetadataManagementService` Bypasses All Metadata Field Locks, Crashes on Physical/Folder Books, and Holds DB TX Across Disk I/O
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW8`
* **Location:** `fable-api/src/main/java/org/fable/service/metadata/MetadataManagementService.java#L42-L90`, `#L108-L120`, `#L147-L157`, `#L186-L195`, `#L226-L235`, `#L252-L304`, `#L312-L462`
* **Evidence & Failure Mechanism:**
  1. **Complete Field Lock Bypass:** Every `consolidate*` and `delete*` method directly mutates `BookMetadataEntity` (`metadata.getAuthors().remove/addAll`, `metadata.setSeriesName(...)`, `metadata.setPublisher(...)`, `metadata.setLanguage(...)`, etc.) without checking `getAuthorsLocked()`, `getCategoriesLocked()`, `getMoodsLocked()`, `getTagsLocked()`, `getSeriesNameLocked()`, `getPublisherLocked()`, `getLanguageLocked()`, or `areAllFieldsLocked()`.
  2. **Crash on Physical Books & Folder Audiobooks:** `writeMetadataToFile` (L66–77) executes:
     ```java
     var primaryFile = book.getPrimaryBookFile();
     BookFileType bookType = primaryFile.getBookType();
     ```
     If any affected book is a physical book (`primaryFile == null`), this throws a `NullPointerException`, aborting and rolling back the entire `@Transactional` consolidation/delete! For folder-based audiobooks, L73 calls `FileFingerprint.generateHash(book.getFullFilePath())` instead of `FileFingerprint.generateFolderHash(...)` (failing on a directory), and it never calls `updateFileNameIfConverted` if a CBR/CB7 was converted to CBZ.
  3. **Stale `searchText` on Author Deletion:** `deleteAuthors` (L334) removes the author from `metadata.getAuthors()` without calling `metadata.updateSearchText()` (unlike `consolidateAuthors` at L114).
  4. **DB Connection Starvation:** Both `consolidateMetadata` (L42) and `deleteMetadata` (L312) are `@Transactional` while `writeMetadataToFile` rewrites and re-hashes every affected file on disk inside the same DB transaction.
* **User / Live-App Impact:**
  Merging or deleting authors/tags/genres/series silently overwrites locked books, fails completely with 500 NPE if any matching book is a physical book or folder audiobook, leaves stale author names in search indexes, and holds DB connections/locks during potentially large NAS file rewrites.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Skip modifying fields where the corresponding `*Locked` flag is `true` (and only delete the orphaned `AuthorEntity`/`TagEntity`/etc. if no locked books still reference it), guard `primaryFile == null`, use `file.isDirectory() ? generateFolderHash : generateHash` + `updateFileNameIfConverted`, call `metadata.updateSearchText()` in `deleteAuthors`, and move file writes/moves after committing DB changes (or per-book `TransactionTemplate`).
* **Regression & Side-Effect Check:**
  Check UI behavior when a merged/deleted entity cannot be removed from DB because a locked book still references it (return clean count/warning or skip deletion safely rather than violating FK constraints).
* **Suggested Verification:**
  Unit tests for `consolidateAuthors`, `deleteAuthors`, and `consolidateSeries` with (a) a locked book, (b) a physical book (`primaryFile == null`), and (c) a folder-based audiobook.

---

### `[C04-08]` `CbxMetadataWriter` Leaks Extracted RAR Temp Directories Forever (Pass-by-Value Bug) and Leaks `.bak` Files in Library Folder on Write Failure
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW5`
* **Location:** `fable-api/src/main/java/org/fable/service/metadata/writer/CbxMetadataWriter.java#L89-L122`, `#L141-L148`, `#L642-L660`, `#L745-L767`
* **Evidence & Failure Mechanism:**
  1. **Permanent `/tmp` leak on every RAR write:** At L89, `Path extractDir = null;` is passed by value into `updateRarArchive(file, xmlContent, extractDir)` (L113) → `updateRarWithCommand(..., extractDir)` (L656). At L657:
     ```java
     extractDir = Files.createTempDirectory("cbx_rar_");
     ```
     This reassigns only the local parameter inside `updateRarWithCommand`; the caller's `extractDir` in `saveMetadataToFile` remains `null`. In `finally` (L121), `cleanupTempFiles(tempArchive, extractDir, backupPath, writeSucceeded)` sees `extractDir == null` and **never deletes `/tmp/cbx_rar_*`**. Every single `.cbr` metadata write leaks an entire uncompressed comic archive (often 50–500 MB) into `/tmp` until the container runs out of disk space.
  2. **Leaked `.bak` files in user library folder:** `createBackupFile` (L142) creates `cbx_backup_*.bak` directly inside the user's library directory (`file.getParentFile().toPath()`). On any exception, `restoreOriginalFile` (L117) restores the original file, but `cleanupTempFiles` (L759) checks `if (writeSucceeded && backupPath != null)`. Because `writeSucceeded` is `false`, the `.bak` file is **never deleted**, permanently cluttering the library folder on NAS.
* **User / Live-App Impact:**
  Container `/tmp` disk exhaustion after bulk metadata writes on `.cbr` comics, causing all subsequent EPUB/PDF/CBX operations to fail; permanent orphaned `.bak` files left inside users' library folders after any failed CBX write.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Manage `extractDir` strictly inside `updateRarWithCommand` with a local `try { ... } finally { deleteDirectoryRecursively(localExtractDir); }`. In `restoreOriginalFile`, return `boolean restored` and delete `backupPath` in `finally` whenever `writeSucceeded || restored` (only preserving the backup if restoration itself failed).
* **Regression & Side-Effect Check:**
  None — purely resource cleanup fix.
* **Suggested Verification:**
  Unit test `CbxMetadataWriter` asserting (a) no `cbx_rar_*` directories remain in `java.io.tmpdir` after RAR write/fallback, and (b) no `cbx_backup_*.bak` file remains in the library directory after a simulated write failure that successfully restores the original file.

---

### `[C04-09]` `MetadataFlushService.flushMetadataToFiles` Holds a Single `@Transactional` Across Full-Library Disk Rewrites and Misreports Cancelled Tasks as `COMPLETED`
* **Severity:** `P1`
* **Quick Win:** `No` (requires refactoring transaction boundary to per-book `TransactionTemplate`)
* **Location:** `fable-api/src/main/java/org/fable/service/metadata/MetadataFlushService.java#L47-L115`, `fable-api/src/main/java/org/fable/task/tasks/MetadataFlushTask.java#L41-L50`
* **Evidence & Failure Mechanism:**
  1. `flushMetadataToFiles(Long libraryId, String taskId)` is annotated `@Transactional` (L47). It loads every book in the library or all libraries (`findAllForMetadataFlush()`) into a single Hibernate session and loops through them (L80–106), rewriting EPUB/PDF/CBZ/Audiobook files on disk, hashing them, calling `bookRepository.saveAndFlush(book)` (L161), and writing sidecars—all inside **one giant database transaction**. On a 5,000–20,000 book library, this holds a HikariCP connection and InnoDB locks open for hours, pins every loaded `BookEntity` graph in the 1st-level persistence context, and risks MariaDB lock-wait timeouts and OOM.
  2. When cancelled at L81–85:
     ```java
     if (cancellationManager.isTaskCancelled(taskId)) {
         sendProgress(taskId, calcProgress(processed, total), "Flush cancelled.", TaskStatus.COMPLETED, lastNotificationTime, true);
         return;
     }
     ```
     It broadcasts `TaskStatus.COMPLETED` instead of `TaskStatus.CANCELLED`, never calls `cancellationManager.clearCancellation(taskId)` (leaking `taskId` forever in `TaskCancellationManager.cancelledTasks`), and `MetadataFlushTask.execute` (L47–50) hardcodes `.status(TaskStatus.COMPLETED)`.
* **User / Live-App Impact:**
  Flushing metadata on large libraries can starve the DB connection pool, stall concurrent reads/writes, spike heap usage, and misreport cancelled flush jobs as completed while leaking cancellation entries.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Remove `@Transactional` from `flushMetadataToFiles`; query only book IDs upfront, then process each book individually (read needed data in short TX → write file/sidecar outside TX → persist new hash/timestamp/converted filename in a tiny `TransactionTemplate`). Return `boolean cancelled` or `TaskStatus` from `flushMetadataToFiles` so both WebSocket progress and `MetadataFlushTask` report `TaskStatus.CANCELLED`, and clear cancellation in `finally`.
* **Regression & Side-Effect Check:**
  Verify `BookRepository` has an ID-only query or paged fetch for flush, and confirm `Hibernate.initialize` on lazy metadata/comic collections needed by writers/sidecar before leaving the read TX.
* **Suggested Verification:**
  Unit test cancelling `flushMetadataToFiles` mid-batch asserting `TaskStatus.CANCELLED` is sent, `MetadataFlushTask` returns `TaskStatus.CANCELLED`, and `cancellationManager.isTaskCancelled(taskId)` is `false` afterward.

---

### `[C04-10]` `BookMetadataUpdater.setBookMetadata` Holds DB Transactions Open Across Outbound Cover Downloads (With Retry Sleeps) and File Rewrites
* **Severity:** `P1`
* **Quick Win:** `No` (requires separating network/disk I/O from the DB transaction in `BookMetadataUpdater` and `MetadataRefreshService.applyFetchedMetadata`)
* **Location:** `fable-api/src/main/java/org/fable/service/metadata/BookMetadataUpdater.java#L65-L218`, `#L539-L576`, `fable-api/src/main/java/org/fable/service/metadata/MetadataRefreshService.java#L353-L400`
* **Evidence & Failure Mechanism:**
  `BookMetadataUpdater.setBookMetadata` is `@Transactional` (L65) and is also invoked inside `MetadataRefreshService.applyFetchedMetadata`'s `txTemplate.executeWithoutResult` (L363). Inside this active DB transaction, it performs:
  1. Up to 3 outbound HTTP cover download attempts (`updateThumbnailIfNeeded`, L539–576) with 30s read timeouts and `Thread.sleep(1000L)` / `Thread.sleep(2500L)` retry waits (up to ~93s holding the DB connection on a flaky CDN).
  2. Full file extraction/repacking/writing (`writer.saveMetadataToFile`, L171) + a second outbound cover download + file hashing on NAS storage.
  3. Sidecar JSON & cover file writes (`sidecarMetadataWriter.writeSidecarMetadata`, L193) and file moves (`fileMoveService.moveSingleFile`, L205).
* **User / Live-App Impact:**
  Every metadata edit, bulk edit, ISBN fill, or batch metadata refresh holds a MariaDB transaction and row locks on `book` / `book_metadata` open across slow external HTTP requests and NAS disk I/O, causing HikariCP pool pressure and MariaDB lock contention during batch refreshes.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Pre-download and validate the cover image bytes *before* starting the DB transaction; commit DB metadata changes in a short transaction; run file write-back, sidecar write, and file move outside the DB transaction, followed by a tiny transaction updating `currentHash`, `fileName`, `fileSubPath`, and `metadataForWriteUpdatedAt`.
* **Regression & Side-Effect Check:**
  Check all callers of `BookMetadataUpdater.setBookMetadata` (`BookMetadataService`, `MetadataRefreshService`, `IsbnMetadataFillService`, `SidecarService`) that currently wrap it in an outer `@Transactional`—either make file write-back an explicit post-commit step or register a `TransactionSynchronization.afterCommit()` callback.
* **Suggested Verification:**
  Integration test verifying no active JDBC connection/transaction is held during mock slow cover HTTP download or mock `MetadataWriter.saveMetadataToFile`.

---

### `[C04-11]` `GoodReadsParser` Swallows `InterruptedException` (Breaking Task Cancellation), Fetches `/book/show/null`, Sends Amazon Headers, and Misses HTTP 5xx Classification
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW9`
* **Location:** `fable-api/src/main/java/org/fable/service/metadata/parser/GoodReadsParser.java#L172-L191`, `#L584-L595`, `#L657-L686`
* **Evidence & Failure Mechanism:**
  1. **Swallowed cancellation interrupts:** Both `fetchMetadataUsingPreviews` (L183: `Thread.sleep(500..1500)`) and `fetchMetadataPreviews` (L592: `Thread.sleep(Duration.ofSeconds(1))`) sit inside `catch (Exception e)` blocks that log the error and continue without restoring `Thread.currentThread().interrupt()` or throwing `CancellationException`. When `TaskCancellationManager` interrupts the worker thread during Goodreads throttling, cancellation is swallowed.
  2. **Spurious `/book/show/null` requests:** At L585, `.goodreadsId(String.valueOf(extractGoodReadsIdPreview(previewBook)))` converts a `null` ID into the literal string `"null"`, causing `fetchMetadataUsingPreviews` (L177) to request `https://www.goodreads.com/book/show/null`.
  3. **Broken 5xx transient classification & mismatched headers:** `fetchDoc` (L657–686) sends Amazon-copied CORS/XHR headers (`origin: https://www.amazon.com`, `content-type: application/json`, `x-requested-with: XMLHttpRequest`, `x-amz-amabot-click-attributes: disable`) on Goodreads HTML document GETs, relies on Jsoup's default 20-hop redirect following without loop guard, and catches `HttpStatusException` inside `catch (IOException e)` without checking `NetworkErrorClassifier.isTransientHttpStatus(e.getStatusCode())`—so HTTP 502/503/504/429 responses never throw `TransientProviderException` and never trigger `NetworkResilienceService` circuit breaking.
* **User / Live-App Impact:**
  Delayed/ignored cancellation on Goodreads batch jobs, wasted HTTP requests to `/book/show/null`, higher rate of Goodreads bot/redirect failures, and inability to circuit-break Goodreads during upstream 5xx outages.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Explicitly catch `InterruptedException`, restore interrupt status, and throw `CancellationException`; skip preview rows where `extractGoodReadsIdPreview` returns `null`; catch `HttpStatusException` in `fetchDoc` and throw `TransientProviderException.upstreamStatus(...)` when `NetworkErrorClassifier.isTransientHttpStatus` is true; replace Amazon CORS headers with standard browser navigation headers and bound redirects cleanly.
* **Regression & Side-Effect Check:**
  Verify `GoodReadsParserTest` mock responses still match updated headers/error paths.
* **Suggested Verification:**
  Unit tests verifying: (a) interrupting a Goodreads fetch throws `CancellationException`; (b) missing `a.bookTitle` href skips the row instead of creating `goodreadsId="null"`; (c) HTTP 503 throws `TransientProviderException`.

---

### `[C04-12]` Cover Pipeline Memory, Concurrency & Notification Gaps (Unbounded Bulk Virtual Threads, 300-DPI PDF OOM, Unbounded CBX Cover Decode, 1.92M-Call Texture Loop, Missing WS Notify)
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW12`
* **Location:**
  * `fable-api/src/main/java/org/fable/service/metadata/BookCoverService.java#L211-L245`, `#L275-L331`
  * `fable-api/src/main/java/org/fable/service/metadata/extractor/PdfMetadataExtractor.java#L52-L54`
  * `fable-api/src/main/java/org/fable/service/metadata/extractor/CbxMetadataExtractor.java#L636-L756`
  * `fable-api/src/main/java/org/fable/service/metadata/CoverImageGenerator.java#L55-L60`, `#L214-L227`
* **Evidence & Failure Mechanism:**
  1. **Unbounded concurrent bulk cover jobs:** `regenerateCovers`, `regenerateCoversForBooks`, `generateCustomCoversForBooks`, and `updateCoverFromFileForBooks` (`BookCoverService.java#L215`, `#L277`, `#L285`, `#L293`) each spawn an untracked fire-and-forget virtual thread with no deduplication lock or cancellation hook. Double-clicking or running two bulk regenerations decodes full-library covers concurrently in heap.
  2. **300-DPI PDF cover OOM risk:** `PdfMetadataExtractor.extractCover` (L53) renders page 0 at **300 DPI** (`renderImageWithDPI(0, 300, ImageType.RGB)`) with no OOM catch (unlike `PdfProcessor.java#L214` which uses 150 DPI and catches `OutOfMemoryError`). Large artbooks/posters/comics at 300 DPI allocate 150–400+ MB per image.
  3. **Double-decoded CBX covers without pixel-bomb check:** `CbxMetadataExtractor.extractCover` (L636–738) calls `is.readAllBytes()` without a size cap, then `canDecode(bytes)` (L747–756) performs a full `ImageIO.read(bais)` bypassing `FileService.readImage`'s `MAX_IMAGE_PIXELS` bomb check and never calls `img.flush()`, before returning the raw `byte[]` to be decoded a **second time** by the caller.
  4. **CPU-heavy custom cover generation:** `CoverImageGenerator.renderTexture` (L214–227) executes `1200 × 1600 = 1,920,000` individual `g.fillRect(x, y, 1, 1)` calls on a `2400×3200` (~31 MB) canvas per generated cover.
  5. **Missing WebSocket notification on single cover regeneration:** `BookCoverService.regenerateCover(long bookId)` (L224–245) saves the book without calling `notifyBookCoverUpdate(bookEntity)` (unlike `regenerateAudiobookCover`, `generateCustomCover`, `updateCoverFromFile`, and `updateCoverFromUrl`).
* **User / Live-App Impact:**
  Heap spikes or JVM crashes when extracting covers from large PDFs or high-res comic pages, sluggish CPU usage during bulk custom cover generation, duplicate bulk cover threads if triggered twice, and stale UI cover cache after clicking "Regenerate Cover" on a single book.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Guard `regenerateCovers` with an `AtomicBoolean` (or register with `TaskService`); lower `PdfMetadataExtractor.extractCover` to 150 DPI (matching `PdfProcessor`) and catch `OutOfMemoryError`; replace `CbxMetadataExtractor.canDecode` with a header-only `ImageReader` check that enforces `MAX_IMAGE_PIXELS` and byte limits; pre-build a small `29×29` `TexturePaint` tile in `CoverImageGenerator.renderTexture`; add `notifyBookCoverUpdate(bookEntity)` to `BookCoverService.regenerateCover`.
* **Regression & Side-Effect Check:**
  Verify regenerated covers still meet `MAX_ORIGINAL_WIDTH=1000` / `MAX_ORIGINAL_HEIGHT=1500` quality at 150 DPI (an 8.5×11" page at 150 DPI is 1275×1650 px, already larger than the 1000×1500 cap!).
* **Suggested Verification:**
  Unit tests verifying `regenerateCover` broadcasts `Topic.BOOKS_COVER_UPDATE`, `CbxMetadataExtractor.canDecode` rejects >20 MP image headers without full pixel allocation, and `CoverImageGenerator` output dimensions/visual validity remain unchanged while cutting CPU time drastically.

---

### `[C04-13]` Non-Atomic Scraper Rate Limiters, 1-Hour Blocking on Interactive ComicVine 429s, Unbounded `volumeCache`, and `TaskCancellationManager` Leaks in `IsbnDiscoveryTask`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW13`
* **Location:**
  * `fable-api/src/main/java/org/fable/service/metadata/parser/GoogleParser.java#L611-L621`
  * `fable-api/src/main/java/org/fable/service/metadata/parser/hardcover/HardcoverBookSearchService.java#L206-L220`
  * `fable-api/src/main/java/org/fable/service/metadata/parser/AudibleParser.java#L622-L635`
  * `fable-api/src/main/java/org/fable/service/metadata/parser/AudnexusAuthorParser.java#L168-L179`
  * `fable-api/src/main/java/org/fable/service/metadata/parser/ComicvineBookParser.java#L85`, `#L662-L699`, `#L958-L984`, `#L1062-L1086`
  * `fable-api/src/main/java/org/fable/task/tasks/IsbnDiscoveryTask.java#L180-L240`
* **Evidence & Failure Mechanism:**
  1. **Check-then-act rate limiter race:** `GoogleParser`, `HardcoverBookSearchService`, `AudibleParser`, `AudnexusAuthorParser`, and `ComicvineBookParser` all read `lastRequestTime.get()`, sleep the remaining interval, and then call `lastRequestTime.set(now)`. Concurrent callers (e.g., interactive searches or multi-user lookups) all wake up at the same instant and fire in a simultaneous burst.
  2. **1-hour hung interactive SSE requests on ComicVine rate limit:** In `ComicvineBookParser.sendRequestWithRetry` (L979–984), receiving HTTP 420/429 calls `handleRateLimit` (default `resetDelayMs = 3600000` = 1 hour at L1065) and blocks in `waitForRateLimitReset(waitMs)`. When triggered from an interactive `BookMetadataService.getProspectiveMetadataListForBookId` SSE call, `MetadataTaskContext.get()` is `null`, so `throwIfTaskCancelled()` is a no-op and the `Schedulers.boundedElastic()` worker thread hangs for up to 1 hour.
  3. **Unbounded `volumeCache`:** `ComicvineBookParser.volumeCache` (L85) is a `ConcurrentHashMap<String, CachedVolumes>` that only checks `isExpired()` on cache hit; expired keys that are never searched again remain in heap permanently.
  4. **Leaked `TaskCancellationManager` entries:** `IsbnDiscoveryTask.execute` (L180–240) only calls `cancellationManager.clearCancellation(taskId)` on early cancellation returns (L105, L174), never on `NetworkOutageExhaustedException` or normal completion.
* **User / Live-App Impact:**
  Bursty 429 errors under concurrent searches, interactive metadata search UI spinning for an hour if ComicVine rate-limits, gradual unbounded heap retention in `ComicvineBookParser`, and stale `taskId` entries retained in `TaskCancellationManager.cancelledTasks`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Use an atomic slot-reservation helper (`long scheduled = nextAllowedTime.accumulateAndGet(now, (prev, curr) -> Math.max(prev, curr) + intervalMs); sleep(scheduled - intervalMs - now);`); replace `volumeCache` with a bounded Caffeine cache (`maximumSize(500)`, `expireAfterWrite(10m)`); in `ComicvineBookParser.waitForRateLimitReset`, fail fast (return `false`) when `MetadataTaskContext.get() == null` (interactive request); wrap `IsbnDiscoveryTask.execute` with `finally { cancellationManager.clearCancellation(taskId); }`.
* **Regression & Side-Effect Check:**
  Batch ComicVine tasks (where `MetadataTaskContext.get() != null`) retain their 1-hour pause/resume behavior with 1s cancellation polling.
* **Suggested Verification:**
  Unit tests verifying: (a) 5 concurrent threads calling the rate limiter are spaced by `MIN_REQUEST_INTERVAL_MS`; (b) interactive ComicVine 429 returns immediately without sleeping; (c) `IsbnDiscoveryTask` clears cancellation state on all exit paths.

---

### `[C04-14]` `MetadataChangeDetector` Silently Drops Comic Creator Replacements of Equal Count and Skips File Write-Back for Comic Metadata, Tags, Moods, PageCount, and Narrator
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW10`
* **Location:** `fable-api/src/main/java/org/fable/util/MetadataChangeDetector.java#L190`, `#L234`, `#L259`, `#L263`, `#L349-L361`, `#L557-L580`
* **Evidence & Failure Mechanism:**
  1. **Silent drop of comic creator edits:** `hasCreatorChanges(ComicMetadata dto, ComicMetadataEntity entity)` (L557–580) only compares total creator **counts** (`dtoCount != entity.getCreatorMappings().size()`), never comparing actual creator names or roles! If a user replaces Penciller `"Jim Lee"` with `"Todd McFarlane"` (1 creator → 1 creator) without changing other fields, `MetadataChangeDetector.isDifferent` returns `false`, and `BookMetadataUpdater.setBookMetadata` (L98) logs `"No changes in metadata... Skipping update"` and **silently discards the edit**!
  2. **Missing file write-back trigger:** `hasValueChangesForFileWrite` (L349–361) only checks `SIMPLE_FIELDS` and `COLLECTION_FIELDS` marked `includedInFileWrite == true`. It omits `hasComicMetadataChanges(newMeta, existingMeta)` completely and marks `moods` (L259), `tags` (L263), `pageCount` (L190), and `narrator` (L234) as `includedInFileWrite = false`—even though `CbxMetadataWriter`, `EpubMetadataWriter`, `PdfMetadataWriter`, and `AudiobookMetadataWriter` explicitly write those fields to disk! Editing only comic metadata, tags, moods, pageCount, or narrator updates the DB but skips file write-back (`BookMetadataUpdater.java#L163`).
* **User / Live-App Impact:**
  Replacing a comic penciller/inker/colorist/etc. with another person of the same count silently fails to save; editing tags, moods, narrator, page count, or comic fields fails to persist into embedded EPUB/PDF/CBZ/M4B metadata when "Save to original file" is enabled.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Compare per-role creator name sets in `hasCreatorChanges` (matching `ComicCreatorRole` to each DTO set); set `includedInFileWrite = true` for `moods`, `tags`, `pageCount`, and `narrator`; and include `|| hasComicMetadataChanges(newMeta, existingMeta)` in `hasValueChangesForFileWrite`.
* **Regression & Side-Effect Check:**
  Enabling `includedInFileWrite = true` for `moods`/`tags`/`pageCount`/`narrator` means edits to those fields will trigger file write-back when the format's writer is enabled (desired behavior; note `PdfMetadataWriter` and `EpubMetadataWriter` already skip writes if the generated XML/XMP is unchanged).
* **Suggested Verification:**
  Unit tests in `MetadataChangeDetectorTest` verifying: (a) changing Penciller `"A"` → `"B"` returns `isDifferent == true`; (b) changing only `tags`, `narrator`, or `comicMetadata.characters` returns `hasValueChangesForFileWrite == true`.

---

### `[C04-15]` `MetadataRefreshService` Drops Audible-Specific Fields, Ignores Audible Provider Enabled Toggle, and Lets Blank P1 Strings Block P2–P4 Fallback
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW11`
* **Location:** `fable-api/src/main/java/org/fable/service/metadata/MetadataRefreshService.java#L810-L828`, `#L1045-L1220`, `#L1239-L1241`
* **Evidence & Failure Mechanism:**
  1. **Audible provider toggle ignored:** `isProviderEnabled` (L810–828) switches on `Amazon`, `Google`, `GoodReads`, `Hardcover`, `Comicvine`, `Ranobedb`, `Douban`, `Lubimyczytac`, then falls through to `default -> true;`—never checking `settings.getAudible().isEnabled()`.
  2. **Audible fields silently dropped during batch refresh:** `buildFetchMetadata` (L1045–1220) never copies `narrator`, `abridged`, `audibleId`, `audibleRating`, `audibleReviewCount`, or `audiobookMetadata` from `metadataMap.get(Audible)` (nor `doubanId`/`doubanRating`/`doubanReviewCount` from `Douban`). When a batch metadata refresh fetches from Audible, all audiobook-specific metadata parsed by `AudibleParser` is discarded before applying or saving proposals.
  3. **Empty string blocks fallback providers:** `resolveFieldAsString` (L1239) passes `Objects::nonNull` instead of `StringUtils::hasText` to `resolveFieldWithProviders`. If P1 returns `""` or whitespace for `description`, `publisher`, `isbn13`, `thumbnailUrl`, etc., `resolveFieldAsString` accepts the blank string and never falls back to P2/P3/P4.
* **User / Live-App Impact:**
  Batch metadata refresh on audiobooks using Audible drops narrator, abridged status, and ratings; disabling Audible in provider settings is ignored during refresh; and providers returning empty strings suppress valid fallback data from secondary providers.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add `case Audible -> settings.getAudible() != null && settings.getAudible().isEnabled();` in `isProviderEnabled`; copy Audible (and Douban) fields when present in `metadataMap` in `buildFetchMetadata`; and change `resolveFieldAsString` predicate from `Objects::nonNull` to `s -> s != null && !s.isBlank()`.
* **Regression & Side-Effect Check:**
  Check `MetadataRefreshServiceTest` for any assertions expecting empty strings or defaulting `Audible` enabled when `settings.getAudible() == null`.
* **Suggested Verification:**
  Unit tests verifying: (a) P1 returning `""` falls back to P2's non-blank string; (b) `metadataMap` containing `Audible` propagates `narrator`, `abridged`, `audibleId`, `audibleRating`, and `audibleReviewCount`; (c) disabled Audible setting excludes `Audible` from `prepareProviders`.

---

### `[C04-16]` `AuthorMetadataService` Lacks Library-Access Checks on Mutating Endpoints, Bypasses Author Locks, and Mutates Lazy `@ManyToMany` State Outside `@Transactional`
* **Severity:** `P2`
* **Quick Win:** `No` (touches multi-user authorization checks, `@Transactional` boundary, and SSE context propagation)
* **Location:** `fable-api/src/main/java/org/fable/service/AuthorMetadataService.java#L92-L268`, `fable-api/src/main/java/org/fable/controller/AuthorController.java#L69-L171`
* **Evidence & Failure Mechanism:**
  1. **Missing library-visibility checks on mutating endpoints:** `getAuthorByName` (L270) and `getAuthorDetails` (L277) call `verifyAuthorAccess(authorId)`, but `updateAuthor`, `uploadAuthorPhoto`, `uploadAuthorPhotoFromUrl`, `matchAuthor`, `quickMatchAuthor`, `autoMatchAuthors`, `unmatchAuthors`, and `deleteAuthors` never call `verifyAuthorAccess`. A non-admin user with `canEditMetadata` or `canDeleteBook` assigned only to Library A can modify or delete an author belonging exclusively to Library B.
  2. **Lock bypasses & unvalidated photo upload:** `uploadAuthorPhoto` (L207–221) and `uploadAuthorPhotoFromUrl` (L263–268) never check `author.isPhotoLocked()` (unlike `matchAuthor` L110 / `quickMatchAuthor` L132), and `uploadAuthorPhoto` performs no file-size or MIME validation before calling `FileService.readImage(file.getInputStream())` (which calls `readAllBytes()`). `unmatchAuthors` (L171–184) clears `description`, `asin`, and photos without checking `descriptionLocked`, `asinLocked`, or `photoLocked`.
  3. **Non-transactional `deleteAuthors` & lost `SecurityContext` in `autoMatchAuthors`:** `deleteAuthors` (L186–205) lacks `@Transactional`, so `metadata.getAuthors().remove(author)` mutates the owning side of the `@ManyToMany` outside a write transaction (relying on OSIV to avoid `LazyInitializationException`, never saving `BookMetadataEntity`, and never calling `metadata.updateSearchText()`). In `autoMatchAuthors` (L146–169), `quickMatchAuthor` runs on `Schedulers.boundedElastic()` without propagating `SecurityContext`, so `auditService.log(...)` records no authenticated user.
* **User / Live-App Impact:**
  Cross-library author tampering/deletion by restricted editors, locked author photos/bios overwritten by unmatch/upload, potential FK constraint errors or stale `searchText` on author deletion, and missing audit user attribution on auto-match.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Call `verifyAuthorAccess(authorId)` on all mutating author operations (capturing allowed library IDs / user before entering `Schedulers.boundedElastic()` in `autoMatchAuthors`); enforce `isPhotoLocked()` / field locks in `uploadAuthorPhoto*` and `unmatchAuthors`; validate uploaded photo size/MIME (reusing 5 MB JPEG/PNG validation); and mark `deleteAuthors` `@Transactional`, saving modified `BookMetadataEntity` records and calling `updateSearchText()`.
* **Regression & Side-Effect Check:**
  Coordinate with Chunk 01 on multi-user author access policy (note: shared authors appearing in both Library A and Library B may warrant admin-only deletion).
* **Suggested Verification:**
  Unit/controller tests verifying restricted non-admin users receive 404 when mutating an author outside their assigned libraries, locked author photos reject uploads, and `deleteAuthors` cleanly updates `book_metadata_author_mapping` and `searchText` inside a transaction.

---

### `[C04-17]` `TempFetchedMetadataCleanupTask` Deletes Live `IN_PROGRESS` Jobs On-Demand; `BookMetadataService.toggleFieldLocks` Allows Arbitrary Single-`Boolean` Reflection Setter Invocation
* **Severity:** `P3`
* **Quick Win:** `Yes (⚡ QUICK WIN)` — `C04-QW14`
* **Location:** `fable-api/src/main/java/org/fable/task/tasks/TempFetchedMetadataCleanupTask.java#L44-L53`, `fable-api/src/main/java/org/fable/service/metadata/BookMetadataService.java#L171-L194`
* **Evidence & Failure Mechanism:**
  1. When `TempFetchedMetadataCleanupTask.execute` runs on-demand (`!request.isTriggeredByCron()`, L50–52), it executes `metadataFetchJobRepository.deleteAllRecords()` (`DELETE FROM MetadataFetchJobEntity`), deleting even currently running `IN_PROGRESS` metadata fetch / ISBN discovery jobs and unreviewed `FETCHED` proposals. Any in-flight `MetadataRefreshService` or `IsbnDiscoveryTask` then saves detached/deleted job records or fails mid-batch.
  2. `BookMetadataService.toggleFieldLocks` (L181–187) constructs `"set" + capitalize(entityField)` and invokes `BookMetadataEntity.class.getMethod(setterName, Boolean.class)` on arbitrary keys from the request map without validating that `entityField` ends with `"Locked"` (or belongs to an explicit whitelist). This allows callers to invoke non-lock `Boolean` setters like `setIsbnVerified`, `setIsbnWrittenToFile`, or `setAbridged` via the lock-toggling endpoint.
* **User / Live-App Impact:**
  Running the cleanup task while a batch metadata refresh is active breaks the running job's progress/proposals; unvalidated reflection in `toggleFieldLocks` permits unintended mutation of non-lock boolean metadata columns.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Filter `deleteAllRecords()` in `TempFetchedMetadataCleanupTask` to `WHERE status <> MetadataFetchTaskStatus.IN_PROGRESS` (and optionally preserve jobs with pending `FETCHED` proposals unless forced); replace raw reflection in `toggleFieldLocks` with an explicit `Map<String, BiConsumer<BookMetadataEntity, Boolean>>` whitelist of valid lock fields.
* **Regression & Side-Effect Check:**
  Ensure the whitelist in `toggleFieldLocks` includes `"thumbnailLocked"` → `setCoverLocked` and all lock fields used by the UI.
* **Suggested Verification:**
  Unit tests verifying (a) on-demand cleanup leaves `IN_PROGRESS` jobs untouched, and (b) `toggleFieldLocks` rejects `"isbnVerified"` / `"abridged"` with `INVALID_INPUT`.

---

### `[C04-18]` Minor Cleanup: Dead Stub Classes, `RanobeDbParser` `ERROR`-Level Info Logging, and `AudiobookMetadataWriter` Ignoring `narratorLocked`
* **Severity:** `P3`
* **Quick Win:** `Yes (⚡ QUICK WIN)`
* **Location:**
  * `fable-api/src/main/java/org/fable/service/metadata/MetadataProgressService.java#L1` (0-byte empty file)
  * `fable-api/src/main/java/org/fable/service/metadata/UserPermissionService.java#L1-L4` (empty stub class)
  * `fable-api/src/main/java/org/fable/service/metadata/parser/RanobeDbParser.java#L139`
  * `fable-api/src/main/java/org/fable/service/metadata/writer/AudiobookMetadataWriter.java#L76-L78`
* **Evidence & Failure Mechanism:**
  1. `MetadataProgressService.java` is a 0-byte empty file and `UserPermissionService.java` is an unused empty class.
  2. `RanobeDbParser.java#L139` logs successful search counts at `ERROR` level: `log.error("Ranobedb: Found {} results for term: '{}'", metadataList.size(), term);`.
  3. `AudiobookMetadataWriter.java#L76-L78` writes `metadata.getNarrator()` directly to `FieldKey.COMPOSER` without using `MetadataCopyHelper` or checking `clear.isNarrator()` / `narratorLocked`, so clearing a narrator on an audiobook never removes the embedded `COMPOSER` tag.
* **User / Live-App Impact:**
  Noisy false `ERROR` entries in logs during normal RanobeDB lookups, stale `COMPOSER` tag after clearing narrator on an audiobook, and dead files in `service/metadata/`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Remove the two empty files, change `RanobeDbParser.java#L139` to `log.info(...)`, and add `copyNarrator` to `MetadataCopyHelper` for `AudiobookMetadataWriter`.
* **Regression & Side-Effect Check:**
  Verify no imports reference `UserPermissionService` or `MetadataProgressService`.
* **Suggested Verification:**
  Compile/test (`./gradlew test`) after removing empty files and verify narrator clear removes `FieldKey.COMPOSER` in `AudiobookMetadataWriter`.

---

## 4. Areas Verified Clean (No Issues Found)

* `fable-api/src/main/java/org/fable/service/network/NetworkResilienceService.java` — verified per-provider circuit breaker synchronization, jittered micro-retries, TCP connectivity probing, 1-second cancellation polling via `TaskCancellationManager.setInterruptible`, and bounded outage wait budget; clean.
* `fable-api/src/main/java/org/fable/service/hardcover/HardcoverSyncService.java` & `HardcoverSyncSettingsService.java` — verified `ThreadLocal<String> currentApiToken` is always cleared in a `finally` block (L155), DB book lookup runs eagerly outside HTTP calls (no open DB TX across GraphQL calls), and `RestClient` uses explicit connect/read timeouts via `OutboundHttpSupport`.
* `fable-api/src/main/java/org/fable/service/metadata/MetadataTaskContext.java` — verified `ThreadLocal` is properly cleared in `finally` blocks in both `MetadataRefreshService.java#L283` and `IsbnDiscoveryTask.java#L209`.
* `fable-api/src/main/java/org/fable/service/metadata/extractor/EpubMetadataExtractor.java`, `PdfMetadataExtractor.java`, `Fb2MetadataExtractor.java`, `CbxMetadataExtractor.java`, `CbxMetadataWriter.java` — verified XXE protections (`SecureXmlUtils` / explicit `disallow-doctype-decl` + `ACCESS_EXTERNAL_DTD=""` + `SAXSource` in JAXB) are consistently applied across all XML/OPF/XMP/FB2/ComicInfo parsers.
* `fable-api/src/main/java/org/fable/service/metadata/IsbnDiscoveryService.java` & `IsbnMetadataFillService.java` — verified ISBN checksum validation, safe `clearUnlockedMetadata` pre-wipe (never unlocks locked fields, never clears on network outage), OCR soft-fail with bounded connect/read timeouts, and Staging triage handoff (`stageBookForReview` for `NEEDS_REVIEW`, `stagingCompletedAt` stamped on apply).
* `fable-api/src/main/java/org/fable/service/metadata/MetadataTaskService.java` (`getPendingReviews`, `getStagingTriage`, `updateProposalStatus`, `shiftIssueRangeForResume`) — verified exclusive Staging/Completed/Review triage bucketing, library visibility scoping on `getPendingReviews` and `getStagingTriage`, `stagingCompletedAt` stamping on proposal `ACCEPTED`, and orphaned `IN_PROGRESS` task reconciliation on restart.
* `fable-api/src/main/java/org/fable/service/metadata/parser/ParserUtils.java` & `HardcoverMoodFilter.java` — verified ISBN-10/ISBN-13 checksum and conversion math, OCR confusion mapping, and bounded mood/genre/tag filtering.
* `fable-api/src/main/java/org/fable/config/HttpClientConfig.java`, `RestClientConfig.java`, `BeanConfig.java`, `SecurityConfig.java#L250-L259` — verified shared `HttpClient`, `RestClient`, `RestTemplate`, and `noRedirectRestTemplate` all configure explicit connect & read timeouts (10s connect, 10–30s read) and `Redirect.NEVER` on `noRedirectRestTemplate`.

---

## 5. Deferred / Out-of-Scope Observations

* **`→ Hand off to Chunk 01 (Security & Multi-User Isolation)`:**
  * `MetadataTaskService.getActiveTasks()` (`MetadataTaskService.java#L418`), `getTaskWithProposals(taskId)`, `getTaskLog(taskId)`, `deleteTaskAndProposals(taskId)`, `cancelMetadataTask(taskId)`, `resumeMetadataTask(taskId)`, and `updateProposalStatus(taskId, proposalId, status)` do **not** filter by the requesting user or `libraryVisibilityService.getAccessibleLibraryIds(user)`—any non-admin user with `canEditMetadata` can view, cancel, resume, or delete another user's metadata fetch tasks and proposals.
  * `BookCoverController.getImages` (`POST /api/v1/books/{bookId}/metadata/covers`, `BookCoverController.java#L148-L151`) has **no `@PreAuthorize`** and **no `@CheckBookAccess`** annotation, allowing any authenticated user to trigger outbound DuckDuckGo scraping through the server.
  * `MetadataController` bulk endpoints (`bulkEditMetadata`, `wipeMetadataBulk`, `restoreTitlesFromFilenames`, `toggleAllMetadata`, `toggleFieldLocks`) and `BookCoverController` bulk endpoints (`regenerateCoversForBooks`, `generateCustomCoversForBooks`, `bulkUploadCover`) accept arbitrary `bookIds` sets without `@CheckBookAccess` / `libraryVisibilityService` filtering for non-admin editors.
* **`→ Hand off to Chunk 02 (DB / JPA Performance)`:**
  * `MetadataRefreshService.loadBookForRefresh` and `BookMetadataUpdater.setBookMetadata` issue `comicCharacterRepository.deleteOrphaned()` / `comicTeamRepository.deleteOrphaned()` / `comicLocationRepository.deleteOrphaned()` / `comicCreatorRepository.deleteOrphaned()` (`BookMetadataUpdater.java#L419-L422`) on **every single comic book update**, which can cause heavy table scans / InnoDB lock contention during batch comic refreshes.
* **`→ Hand off to Chunk 03 (Ingestion & Watchers)`:**
  * When `EpubMetadataWriter`, `PdfMetadataWriter`, and `CbxMetadataWriter` create sibling `.bak` / `.tmp` / `.cbx_edit_*` files inside watched library directories, confirm `LibraryWatchService` ignores these temp/backup suffixes cleanly so write-back never triggers spurious ingestion or duplicate events.
* **`→ Hand off to Chunk 06 (AI Stack)`:**
  * `IsbnDiscoveryService.softOcrPdfPage` (`IsbnDiscoveryService.java#L376-L407`) creates a fresh `RestClient` + `SimpleClientHttpRequestFactory` per PDF page OCR call and renders at 220 DPI PNG; reusing a shared `RestClient` bean and capping rendered dimensions would reduce overhead and heap spikes on scanned large-format PDFs.
