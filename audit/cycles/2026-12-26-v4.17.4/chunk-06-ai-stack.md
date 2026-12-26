# Audit Report — Chunk 06: AI Stack: Panel Detection & Semantic Search (Backend + Docker Sidecars)

* **Cycle ID:** `2026-12-26-v4.17.4`
* **Date:** `2026-12-26`
* **App Version / Commit:** `v4.17.4 / 61408234c`
* **Auditor Model:** `Research Subagent`
* **Scope Inspected:**
  * `fable-api/src/main/java/org/fable/service/ai/` (`AiPanelDetectionService.java`, `ComicPanelFlowService.java`, `AiServiceHealthService.java`, `AiServiceEndpointResolver.java`, `AiSearchService.java`, `AiSearchHealthService.java`, `AiSearchAuthHeaders.java`)
  * `fable-api/src/main/java/org/fable/controller/` (`ComicPanelFlowController.java`, `AiSearchController.java`, `AiController.java`, `AppSettingController.java`)
  * `fable-api/src/main/java/org/fable/interceptor/` (`AiPanelDetectionEnabledInterceptor.java`, `AiSearchEnabledInterceptor.java`), `config/WebMvcConfig.java`, `config/AppProperties.java`, `config/security/SecurityConfig.java`, `config/security/service/AuthenticationService.java`
  * `fable-api/src/main/java/org/fable/repository/` (`ComicPanelFlowRepository.java`, `BookRepository.java`), `model/entity/ComicPanelFlowEntity.java`, `model/dto/settings/` (`AiSearchSettings.java`, `AiPanelSettings.java`, `AiLlmProfile.java`, `AppSettingKey.java`)
  * `fable-api/src/main/java/org/fable/service/book/BookService.java`, `service/book/BookCreatorService.java`, `service/event/BookEventBroadcaster.java`, `service/appsettings/AppSettingService.java`, `service/network/NetworkResilienceService.java`, `service/network/NetworkErrorClassifier.java`
  * `fable-api/src/main/java/org/fable/task/tasks/AiSearchEmbedMarkedTask.java`, `task/tasks/DeletedBooksCleanupTask.java`, `service/task/TaskService.java`
  * `fable-api/src/main/resources/db/migration/` (`V134`, `V145`, `V146`, `V147`, `V148`, `V149`, `V159`), `application.yaml`, `dev.docker-compose.yml`, `example-docker/docker-compose.yml`
  * `docker/ai-panel/` (`app.py`, `Dockerfile`, `requirements.txt`)
  * `docker/ai-search/` (`app.py`, `retrieval.py`, `pipeline.py`, `synthesis.py`, `vector_codec.py`, `models.py`, `query_parser.py`, `chunk_filter.py`, `citation.py`, `disclaimer.py`, `adaptive_routing.py`, `hyde.py`, `multi_query.py`, `decomposition.py`, `reflection.py`, `compression.py`, `start.sh`, `Dockerfile`, `requirements.txt`)
  * `docs/AI-Search-Configuration.md`, `docs/ai_search_sequence.md`

---

## 1. Executive Summary

* **Overall Health Rating:** `High Risk`
* **Findings Breakdown:** `P0: 3 | P1: 5 | P2: 6 | P3: 1`
* **High-Leverage Quick Wins (`⚡ QUICK WIN`):** `11`
* **Top 3 Takeaways:**
  1. **Critical multi-user/library isolation bypasses & secret leaks across AI Search and Panel Flow (`C06-01`, `C06-03`):** Multiple `AiSearchController` endpoints (`extract-and-embed/{bookId}`, `scan-missing`, `mark`, `marked`, `scan-marked`) and `ComicPanelFlowController` (`/scan-missing`) lack `@CheckBookAccess` and `LibraryVisibilityService` filtering, allowing any authenticated sandboxed user to extract, embed, and read the full text of books in restricted libraries or unreviewed staging. `GET /api/v1/ai/search/llm-profiles` returns plaintext `llmApiKey` to any non-admin user, and `docker/ai-search`'s `DELETE /v1/models/embedding/{namespace}/{model_name:path}` has a directory traversal allowing arbitrary `shutil.rmtree` inside the container.
  2. **App-wide UI freeze during AI Search model load/outage (`C06-02`) & silent HTTP error swallowing (`C06-04`):** `docker/ai-search/app.py` holds `_load_lock` across the entire multi-minute HuggingFace model download/load while `/health` blocks on `_load_lock`, AND Java's `BookService.applyAiSearchFlags*` calls uncached `aiSearchHealthService.getStatus()` **twice per book-list load** (and twice per user on every WebSocket book event!) with a 600s read timeout—freezing the entire Fable UI whenever AI Search is warming up or slow. Simultaneously, `AiSearchService.postForMap`/`getForMap` ignore HTTP status codes, silently treating FastAPI HTTP 401/500 JSON error responses as successful embeds and clearing `marked_for_ai_search`.
  3. **High-payoff sidecar reliability and accuracy bugs (`C06-05`–`C06-12`, `C06-14`):** Scheduled `AI_SEARCH_EMBED_MARKED` fails MariaDB FK checks when run as System User (`user_id = -1`); soft-deleted and access-revoked books remain searchable; `mysql-connector-python`'s pool never reconnects dropped DB connections; `docker/ai-panel` runs `YOLO.predict` concurrently without a lock; contextual compression drops the matching sentences due to a post-sort index bug; self-reflection never passes its stricter prompt to retry synthesis; and CBX OCR page attribution permanently stalls on the first textless page (typically the cover).

---

## 2. Top "Little Changes → Huge Wins" (`⚡ QUICK WIN`)

| ID | Title | Location (`file:line`) | Effort | Risk | Expected Payoff |
| :--- | :--- | :--- | :---: | :---: | :--- |
| `C06-QW1` | Release `_load_lock` during HF download/load + cache `AiSearchHealthService.getStatus()` (TTL 15–30s, 3s read timeout) + fix double call in `BookService` | `docker/ai-search/app.py:206`, `BookService.java:287,327`, `AiSearchHealthService.java:23` | S | Low | Eliminates app-wide library freeze during AI Search startup/restarts and cuts hundreds of redundant `/health` HTTP calls per minute |
| `C06-QW2` | Check HTTP status codes in `AiSearchService.postForMap`/`getForMap` and `AiSearchHealthService` | `AiSearchService.java:1335-1365`, `AiSearchHealthService.java:194-220` | S | Low | Stops silent data loss on 401/500 sidecar failures and enables `NetworkResilienceService` retry/outage recovery |
| `C06-QW3` | Fix path traversal & HF hub cache directory in `docker/ai-search` model management | `docker/ai-search/app.py:1579-1617` | S | Low | Closes container directory wipe vulnerability and fixes broken embedding model listing/deletion |
| `C06-QW4` | Reconnect stale pooled MariaDB connections (`conn.ping(reconnect=True)`) in `docker/ai-search` | `docker/ai-search/app.py:171-174` | S | Low | Eliminates `MySQL server has gone away` failures after idle timeout or MariaDB restart |
| `C06-QW5` | Filter soft-deleted books (`b.deleted`) in `retrieval.py` and AI stats queries | `docker/ai-search/retrieval.py:359-378`, `BookRepository.java:628-643`, `ComicPanelFlowRepository.java:36-63` | S | Low | Immediately stops deleted books from appearing in AI Search results and inflating stats |
| `C06-QW6` | Add inference lock around `YOLO.predict()`, guard `_loading` in `update_config`, fix `reload_model` for `MODEL_ID` | `docker/ai-panel/app.py:207,221,253` | S | Low | Prevents concurrent Ultralytics predictor crashes/corruption and allows HF reload recovery |
| `C06-QW7` | Avoid fetching unused `embedding_vector` JSON when `embedding_blob` is populated + batch-encode local embeddings | `docker/ai-search/retrieval.py:351-357`, `docker/ai-search/app.py:849-895` | S | Low | Cuts search DB bandwidth/RAM by ~80% and speeds up local CPU embedding 3–10× |
| `C06-QW8` | Remove useless page-number-only fallback POST in `AiPanelDetectionService` | `AiPanelDetectionService.java:96-147` | S | Low | Eliminates redundant HTTP POST on every cover/blank/splash page and halves error wait time |
| `C06-QW9` | Fix post-sort index bug in `compression.py` and pass `strict_system_prompt` in `pipeline.py` | `docker/ai-search/compression.py:60-85`, `pipeline.py:239-256` | S | Low | Fixes contextual compression keeping the wrong sentences and makes self-reflection retry actually apply critique |
| `C06-QW10` | Fix CBX OCR page-number attribution stalling on first textless page | `AiSearchService.java:824-847` | S | Low | Fixes every chunk in comics with textless covers being misattributed to Page 1 |
| `C06-QW11` | Avoid duplicate `/health` call in `AiServiceHealthService` + add `timeout` to `pytesseract` | `AiServiceHealthService.java:42-48`, `docker/ai-search/app.py:801` | S | Low | Halves panel-health latency and prevents malformed OCR images from hanging Uvicorn workers |

---

## 3. Detailed Findings

### `[C06-01]` Multi-User & Library Isolation Bypass Across AI Search and Panel-Flow Endpoints (IDOR + Full Book Text Exfiltration + Plaintext API Key Disclosure)
* **Severity:** `P0`
* **Quick Win:** `No` (touches multiple controllers/services and requires explicit policy for global `marked_for_ai_search` vs per-user embeddings)
* **Location:**
  * `fable-api/src/main/java/org/fable/controller/AiSearchController.java#L41-L214`
  * `fable-api/src/main/java/org/fable/service/ai/AiSearchService.java#L140-L165`, `#L304-L395`, `#L504-L535`
  * `fable-api/src/main/java/org/fable/controller/ComicPanelFlowController.java#L101-L107`, `#L118-L122`
  * `fable-api/src/main/java/org/fable/service/ai/ComicPanelFlowService.java#L217-L263`
  * `fable-api/src/main/java/org/fable/controller/AiController.java#L25-L28`
  * `fable-api/src/main/java/org/fable/service/appsettings/AppSettingService.java#L346-L356`, `#L517-L521`
* **Evidence & Failure Mechanism:**
  1. **Direct unauthorized book text extraction & exfiltration (`extract-and-embed` / `embed`):**
     * `POST /api/v1/ai/search/extract-and-embed/{bookId}` (`AiSearchController.java#L123-L129`) has **no `@CheckBookAccess`** and **no `@PreAuthorize`**.
     * It calls `aiSearchService.extractAndEmbedBook(bookId, userId, username)` → `extractAndEmbedBookInternal` (`AiSearchService.java#L504-L535`), which loads `bookRepository.findByIdWithBookFiles(bookId)` directly without checking `LibraryVisibilityService` or `book.staged`.
     * Any authenticated user (including a sandboxed user restricted to a single library) can pass an arbitrary `bookId` belonging to another library (or an unreviewed staged book). The server extracts the book's full text and inserts it into `book_embeddings` under the attacker's `user_id`. The attacker then calls `POST /api/v1/ai/search/query` (`localOnly: true`, `bookIds: [bookId]`) and reads the book's text chunks.
     * `POST /api/v1/ai/search/embed` (`AiSearchController.java#L69-L83`) and `GET /api/v1/ai/search/book-embeddings/{bookId}` (`#L112-L116`) similarly lack `@CheckBookAccess`.
  2. **Unauthorized library-path bulk scanning (`scan-missing` in both AI Search and Panel Flow):**
     * `POST /api/v1/ai/search/scan-missing` (`AiSearchController.java#L131-L144`) passes client-supplied `libraryPathIds` straight to `bookRepository.findAllBookIdsByLibraryPathIdInAndBookType(libraryPathIds, ...)` (`AiSearchService.java#L149-L151`) with **zero `LibraryVisibilityService` filtering**—embedding all books in restricted libraries under the attacker's `user_id` and streaming book titles via WebSocket.
     * `POST /api/v1/ai/panel-flow/scan-missing` (`ComicPanelFlowController.java#L101-L107` → `ComicPanelFlowService.java#L233`) has the exact same omission—unlike `startScanBooksPanelFlow` (`ComicPanelFlowService.java#L283-L300`), which properly filters by `libraryVisibilityService.getAccessibleLibraryIds(currentUser)`.
  3. **Global `marked_for_ai_search` cross-library leakage & tampering:**
     * `GET /api/v1/ai/search/marked` (`AiSearchController.java#L179-L186`) runs `bookRepository.findMarkedBooksInfo()` with no library visibility filter, returning titles and library names of marked books in libraries the caller cannot access.
     * `POST /api/v1/ai/search/mark` (`#L163-L176`) lets any authenticated user mark/unmark ANY `bookId` globally.
     * `POST /api/v1/ai/search/scan-marked` (`#L146-L154`) embeds ALL globally marked books across ALL libraries into the caller's `user_id` and clears the global flag.
  4. **Plaintext LLM API Key exposure to non-admin users & settings export:**
     * `GET /api/v1/ai/search/llm-profiles` (`AiSearchController.java#L41-L44` → `AppSettingService.java#L517-L521`) has **no `@PreAuthorize`** and returns `List<AiLlmProfile>` containing plaintext `llmApiKey` (`AiLlmProfile.java#L20`) to any authenticated user.
     * Furthermore, `AppSettingService.redactSensitiveNode` (`AppSettingService.java#L346-L356`) redacts `clientSecret`, `apiKey`, and `cookie`, but misses `llmApiKey` and `embeddingApiKey`, leaking them in settings exports.
  5. **Unrestricted global control endpoints:**
     * `POST /api/v1/ai/reload` (`AiController.java#L25`), `POST /api/v1/ai/search/reload` (`AiSearchController.java#L63`), `POST /api/v1/ai/search/stop-scan` (`AiSearchController.java#L156`), and `POST /api/v1/ai/panel-flow/stop-scan` (`ComicPanelFlowController.java#L118`) have no `@PreAuthorize` or scan-owner checks, allowing any standard user to reload sidecar models or terminate an admin's/other user's active batch scan.
* **User / Live-App Impact:**
  Complete bypass of Fable's multi-user library sandboxing and staging isolation (exfiltration of full book contents from forbidden libraries), disclosure of paid external OpenAI/LLM API keys to non-admin users, and cross-user denial-of-service on batch AI jobs.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add `@CheckBookAccess(bookIdParam = "bookId")` to `/extract-and-embed/{bookId}`, `/book-embeddings/{bookId}`, and verify `libraryVisibilityService` + staging visibility inside `AiSearchService` and `ComicPanelFlowService` for `embed`, `scan-missing`, `mark`, `marked`, `scan-marked`, and `query` (`bookIds`).
  2. Add `@PreAuthorize("@securityUtil.isAdmin() or @securityUtil.canManageGlobalPreferences()")` to `GET/POST/DELETE /api/v1/ai/search/llm-profiles*`, `POST /api/v1/ai/search/reload`, `POST /api/v1/ai/reload`, and `POST /api/v1/ai/search/scan-marked` (or filter `marked`/`scan-marked` strictly by accessible libraries and non-staged books).
  3. Add `"llmApiKey"` and `"embeddingApiKey"` to `AppSettingService.redactSensitiveNode` (and mask/omit `llmApiKey` from non-admin responses).
  4. Track `activeScanOwnerUserId` on `AiSearchService` and `ComicPanelFlowService` so `/stop-scan` only permits the scan owner or an admin to stop an active scan.
* **Regression & Side-Effect Check:**
  * Verify non-admin users with library access can still run `/query`, `/extract-and-embed/{bookId}` (for books they can access), and per-book panel scan.
  * Verify UI Settings → AI Search (admin-only) still receives LLM profiles when admin is logged in.
* **Suggested Verification:**
  * Add Spring `@WebMvcTest` / integration tests with a sandboxed non-admin user (access to Library 1 only) attempting `extract-and-embed`, `scan-missing`, `marked`, `scan-marked`, `panel-flow/scan-missing`, and `GET /llm-profiles` against Library 2 books—assert HTTP `403` / empty filtered result and zero embeddings inserted.

---

### `[C06-02]` Lock Inversion Freeze in `docker/ai-search/app.py` Amplified by Uncached Double `/health` Calls on Every Library Page Load
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C06-QW1`)
* **Location:**
  * `docker/ai-search/app.py#L206-L234`, `#L284-L294`, `#L302-L327`, `#L662-L664`
  * `fable-api/src/main/java/org/fable/service/book/BookService.java#L287-L289`, `#L327-L329`
  * `fable-api/src/main/java/org/fable/service/event/BookEventBroadcaster.java#L38-L77`
  * `fable-api/src/main/java/org/fable/service/ai/AiSearchHealthService.java#L23-L45`, `#L221-L233`
  * `fable-api/src/main/java/org/fable/config/AppProperties.java#L57-L58`
* **Evidence & Failure Mechanism:**
  1. **Python sidecar `/health` blocks for minutes during model load:**
     * In `docker/ai-search/app.py`, `_do_load()` (`L206`) and `_do_reranker_load()` (`L284`) wrap the entire HuggingFace download and PyTorch `SentenceTransformer(...)` / `CrossEncoder(...)` initialization inside `with _load_lock:`.
     * Every call to `GET /health` (`L662-L664`) calls `_ensure_loading()` (`L302-L303`), which executes `with _load_lock:`.
     * Consequently, while a model is downloading or loading (30s–5+ min), `GET /health` **cannot return `{"status": "warming"}`**—it hangs waiting for `_load_lock` to release. Docker's healthcheck (`dev.docker-compose.yml#L122`, `timeout: 5s`) times out and marks the container unhealthy.
  2. **Java makes TWO uncached HTTP `/health` calls (with a 600s read timeout!) on every book query & WebSocket broadcast:**
     * `BookService.applyAiSearchFlags` (`L287-L289`) and `applyAiSearchFlagsToGridSummaries` (`L327-L329`) execute:
       ```java
       final String activeModel = (aiSearchHealthService != null && aiSearchHealthService.getStatus() != null)
           ? aiSearchHealthService.getStatus().getEmbeddingModel()
           : null;
       ```
       Calling `getStatus()` **twice back-to-back** on every single `getBookDTOs`, `getBooksByIds`, `getBook`, and `getBooksPage` request!
     * `AiSearchHealthService.buildRestClient()` (`L221-L225`) uses `appProperties.getAiSearch().getReadTimeoutMs()` = **`600_000` ms (10 minutes!)**, with zero response caching.
     * `BookEventBroadcaster` (`L38-L77`) calls `bookService.enrichBooksWithAiFlags(..., u.getId())` inside a `forEach` over **every user in the system** on every `BOOK_ADD`, `BOOK_UPDATE`, and `BOOK_METADATA_BATCH_UPDATE`. With 5 users and 50 books scanned, that triggers `50 × 5 × 2 = 500` synchronous HTTP `/health` calls.
* **User / Live-App Impact:**
  Whenever `aiSearchEnabled = true` and `fable-ai-search` starts up, reloads a model, or experiences a brief hang/outage, **every library browse, paged grid load, book detail open, and background book scan in Fable stalls**—up to 2 × 600s when `/health` is blocked on `_load_lock`, or 2 × 3s per request/user when the container is offline.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `docker/ai-search/app.py`, do NOT hold `_load_lock` during `SentenceTransformer(...)` / `CrossEncoder(...)` download/instantiation (follow the pattern already used in `docker/ai-panel/app.py#L84-L107`): load into a local variable outside the lock, then acquire `_load_lock` briefly only to publish `_embedding_model` / `_reranker_model` and clear `_loading`.
  2. In `AiSearchHealthService`:
     * Use a dedicated short read timeout (e.g., `3000–5000 ms`) for `/health` probes (never the 600s embedding timeout).
     * Cache `AiServiceStatus` (e.g., 15–30s TTL via `AtomicReference` or Caffeine, invalidated on `triggerReload()` / config update), and expose a fast `getActiveEmbeddingModel()` helper that reads the cached status or falls back to `appSettingService.getAppSettings().getAiSearchSettings().getEmbeddingModel()` without blocking book queries.
  3. In `BookService.java` (`L287`, `L327`), call `getStatus()` / `getActiveEmbeddingModel()` at most once (not twice in a ternary) and avoid hitting HTTP `/health` inside `BookEventBroadcaster`'s per-user loop.
* **Regression & Side-Effect Check:**
  * Verify Settings → AI Search status refresh button can still bypass or force-refresh the short TTL cache if needed (e.g., `getStatus(boolean forceRefresh)`).
  * Verify mismatched embedding badges still update promptly after model switch.
* **Suggested Verification:**
  * Unit test `AiSearchHealthService` verifying `/health` uses ≤5s read timeout and serves repeated calls within TTL from cache.
  * Python test in `docker/ai-search/tests/` mocking slow `SentenceTransformer` load and asserting `GET /health` returns `{"status": "warming"}` in <100ms while `_do_load()` is in flight.

---

### `[C06-03]` Path Traversal (`shutil.rmtree`) & Wrong Cache Directory in `docker/ai-search` Model Management
* **Severity:** `P0`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C06-QW3`)
* **Location:**
  * `docker/ai-search/app.py#L1579-L1617`
  * `docker/ai-search/Dockerfile#L6`
  * `fable-api/src/main/java/org/fable/controller/AppSettingController.java#L137-L148`
* **Evidence & Failure Mechanism:**
  1. **Arbitrary directory deletion via path traversal:**
     ```python
     @app.delete("/v1/models/embedding/{namespace}/{model_name:path}")
     def delete_embedding_model(namespace: str, model_name: str) -> dict[str, Any]:
         dir_name = f"models--{namespace}--{model_name}"
         path = os.path.join("/models", dir_name)
         if os.path.exists(path) and os.path.isdir(path):
             shutil.rmtree(path)
             return {"status": "deleted"}
         return {"status": "not_found"}
     ```
     `{model_name:path}` accepts `/` and `..` segments. Neither `namespace` nor `model_name` is validated or canonicalized (`os.path.realpath` / `Path.resolve().is_relative_to(...)`). A request to `/v1/models/embedding/x/..%2Follama` or `/v1/models/embedding/x/..%2F..%2Fapp` resolves outside the model folder and passes the result directly to `shutil.rmtree(path)`. Because `AI_SEARCH_SHARED_SECRET` is blank by default (`AppProperties.java#L66`, `app.py#L118`) and port `8081:8080` is published in `dev.docker-compose.yml#L120`, any process on the LAN/Docker network (or an attacker exploiting SSRF / admin parameter injection via `AppSettingController.java#L139`) can wipe `/models/ollama`, `/models/hf`, or `/app`.
  2. **Wrong directory scanned vs where HuggingFace caches models:**
     * `docker/ai-search/Dockerfile#L6` sets `HF_HOME=/models/hf`, and `_do_load()` (`app.py#L208-L209`) looks in `os.path.join(os.getenv("HF_HOME", "/models/hf"), "hub")` (`/models/hf/hub/models--...`, or `/models/hub` when `HF_HOME=/models`).
     * However, `list_embedding_models()` (`L1580`) and `delete_embedding_model()` (`L1614`) hardcode `models_dir = "/models"`, missing the `/hf/hub` (or `/hub`) subdirectory entirely. As a result, downloaded HuggingFace models are never listed or deletable via the Settings UI.
* **User / Live-App Impact:**
  Unauthenticated LAN/Docker callers (when shared secret is unset) can recursively wipe container directories including Ollama models and `/app`; legitimate admins cannot list or delete cached HuggingFace embedding models from Settings.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Resolve the cache root consistently via `hf_cache_dir = Path(os.getenv("HF_HOME", "/models/hf")) / "hub"`.
  2. Validate `namespace` and `model_name` against a strict allowlist regex (e.g., `^[A-Za-z0-9._-]+$`, no `/` or `..`), construct `target = (hf_cache_dir / f"models--{namespace}--{model_name}").resolve()`, and assert `target.parent == hf_cache_dir.resolve()` before calling `shutil.rmtree(target)`.
  3. Also validate `namespace` and `modelName` in `AppSettingController.deleteEmbeddingModel` (`L139`) before forwarding.
* **Regression & Side-Effect Check:**
  * Verify `dev.docker-compose.yml` (`HF_HOME=/models` → `/models/hub`) and production `Dockerfile` (`HF_HOME=/models/hf` → `/models/hf/hub`) both resolve consistently via `os.getenv("HF_HOME", "/models/hf")`.
* **Suggested Verification:**
  * Add pytest cases in `docker/ai-search/tests/` asserting traversal payloads (`../ollama`, `../../app`, URL-encoded `%2e%2e`) return HTTP `400`, and valid `models--BAAI--bge-small-en-v1.5` inside `HF_HOME/hub` is listed and deleted cleanly.

---

### `[C06-04]` `AiSearchService` & `AiSearchHealthService` Silently Swallow All HTTP 4xx/5xx Errors from Python Sidecar
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C06-QW2`)
* **Location:**
  * `fable-api/src/main/java/org/fable/service/ai/AiSearchService.java#L1335-L1365`
  * `fable-api/src/main/java/org/fable/service/ai/AiSearchHealthService.java#L194-L220`
* **Evidence & Failure Mechanism:**
  * Both services implement `postForMap` and `getForMap` using:
    ```java
    byte[] bytes = restClient.post()
            .uri(uri)
            .body(body)
            .exchange((request, response) -> response.getBody().readAllBytes());
    ```
  * Unlike `.retrieve()`, Spring's `.exchange(...)` does **not** throw `RestClientResponseException` on 4xx/5xx status codes—it delegates status inspection to the callback, which completely ignores `response.getStatusCode()`.
  * Because FastAPI formats HTTP 400, 401 (`{"detail": "Unauthorized"}`), 404, 500 (`{"detail": "..."}`), and 503 errors as valid JSON objects, `objectMapper.readValue(bytes, Map.class)` returns the error body as a normal `Map` without throwing.
  * Downstream consequences:
    1. **Silent embedding loss:** If `AI_SEARCH_SHARED_SECRET` is mismatched (401), MariaDB fails (500), or the embedding model is still warming (500), `embedBook()` returns `{"detail": "..."}` without throwing. `extractAndEmbedBookInternal` (`L539-L560`) finishes cleanly, reports `COMPLETED`, and `scanMarkedAiSearchEmbeddings` (`L392`) **clears `marked_for_ai_search = false`** even though 0 chunks were persisted.
    2. **Broken outage recovery:** `NetworkResilienceService` (`AiSearchService.java#L369-L386`) never catches 502/503/500 sidecar responses because no exception is raised.
    3. **Silent CBX/PDF OCR skipping:** `extractCbxChunks` (`L768-L786`) gets `{"detail": "..."}` from `/v1/ocr`, reads `ocrResult.getOrDefault("text", "")` → `""`, resets `ocrFailures = 0`, and silently skips OCR on every page.
    4. **Malformed search responses:** `search()` (`L467`) returns raw `{"detail": "Unauthorized"}` to the Angular UI without the expected `error`/`results`/`answer` fields.
* **User / Live-App Impact:**
  Books silently fail to embed while marked "Completed" and unmarked from the queue; OCR silently produces zero text on sidecar errors; shared-secret mismatches are invisible and manifest as empty data instead of actionable 401 errors.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Inside the `.exchange(...)` lambda in both `AiSearchService` and `AiSearchHealthService`, inspect `HttpStatusCode status = response.getStatusCode();`—if `status.isError()`, read the body and throw `RestClientResponseException` (or a dedicated exception preserving HTTP status + body detail), or switch to `.retrieve().body(byte[].class)` (note: `NetworkErrorClassifier.isTransientFailure` already recognizes `RestClientResponseException` for 408/502/503/504!).
* **Regression & Side-Effect Check:**
  * Ensure `AiSearchHealthService.getStatus()` catches the thrown exception in its existing `try/catch` (`L46`) and maps it cleanly to `UNAVAILABLE` / `ERROR` with the HTTP status detail.
  * Ensure `AiSearchService.search()` catches it (`L469`) and returns the user-friendly error map.
* **Suggested Verification:**
  * Unit test `AiSearchService.embedBook`, `search`, and `extractCbxChunks` against a mock HTTP server returning `401 {"detail":"Unauthorized"}` and `500 {"detail":"DB error"}`, verifying exceptions are thrown and `marked_for_ai_search` is NOT cleared.

---

### `[C06-05]` Scheduled `AI_SEARCH_EMBED_MARKED` Cron Fails with FK Violation (`user_id = -1`) & Multi-User Visibility Mismatch
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (for fixing the `-1L` FK crash; architectural decision optional for shared vs per-user embeddings)
* **Location:**
  * `fable-api/src/main/java/org/fable/task/tasks/AiSearchEmbedMarkedTask.java#L47-L50`
  * `fable-api/src/main/java/org/fable/service/task/TaskService.java#L187-L197`
  * `fable-api/src/main/resources/db/migration/V145__Create_book_embeddings_table.sql#L15`
  * `docker/ai-search/app.py#L815-L890`
* **Evidence & Failure Mechanism:**
  * In `TaskService.executeCronTask(TaskType.AI_SEARCH_EMBED_MARKED)` (`TaskService.java#L187-L197`), `executionUser` defaults to `authenticationService.getSystemUser()` whose ID is **`-1L`** (`AuthenticationService.java#L106`) whenever `cronConfig.getCreatedBy()` is null, `-1L`, or references a deleted user. `AiSearchEmbedMarkedTask.java#L48` likewise falls back to `-1L` when `user == null`.
  * `book_embeddings` enforces `FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE` (`V145__Create_book_embeddings_table.sql#L15`). There is no user row with `id = -1`.
  * When `docker/ai-search/app.py#L866` runs `INSERT INTO book_embeddings (... user_id ...)` with `user_id = -1`, MariaDB fails with `1452: Cannot add or update a child row: a foreign key constraint fails`. (Currently masked into silent data loss by `C06-04`!)
  * Furthermore, even when `createdBy` resolves to an admin user (e.g., `user_id = 1`), `book_embeddings` is queried strictly with `WHERE be.user_id = %s` (`retrieval.py#L365, L373`) and `BookService.applyAiSearchFlags` (`BookRepository.java#L615`), while `book.marked_for_ai_search` is cleared globally (`AiSearchService.java#L392`). Thus auto-embedded books (via `autoEmbedLibraryIds` + scheduled task) only show embeddings for the single configuring admin user and never for any other user.
* **User / Live-App Impact:**
  Scheduled AI Search embedding fails completely whenever executed as System User (`-1L`), and in multi-user setups auto-embedded books are invisible to non-configuring users while their `marked_for_ai_search` flag is cleared.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Immediate surgical fix: In `AiSearchEmbedMarkedTask.execute`, when `user == null || user.getId() <= 0`, resolve an active admin user ID (e.g., first admin from `UserRepository`) instead of `-1L`, or log a clear actionable error and refuse to send `-1L` to the sidecar.
  2. Longer-term / architectural note: Consider whether `book_embeddings` (pure book text chunks + vectors, identical across users) should be keyed by `book_id` globally with per-query `LibraryVisibilityService` filtering in Java/SQL, eliminating duplicate multi-user storage/re-embedding and fixing scheduled auto-embed visibility for all users.
* **Regression & Side-Effect Check:**
  * Check `TaskCronConfiguration` seeding for `AI_SEARCH_EMBED_MARKED` to see if `createdBy` is null by default.
  * Ensure manual task execution from Task Manager (which has a real authenticated user) continues to work unchanged.
* **Suggested Verification:**
  * Unit test `AiSearchEmbedMarkedTask.execute` with `SecurityContext` holding `System User (id=-1L)` and with `null` authentication, asserting `scanMarkedAiSearchEmbeddings` is never invoked with `userId <= 0`.

---

### `[C06-06]` Soft-Deleted, Staged, and Access-Revoked Books Leak Into AI Search Results and Inflate AI Stats
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C06-QW5`)
* **Location:**
  * `docker/ai-search/retrieval.py#L351-L378`
  * `fable-api/src/main/java/org/fable/controller/AiSearchController.java#L85-L110`
  * `fable-api/src/main/java/org/fable/service/book/BookService.java#L634-L642`
  * `fable-api/src/main/java/org/fable/service/book/BookCreatorService.java#L97-L112`
  * `fable-api/src/main/java/org/fable/repository/BookRepository.java#L628-L644`
  * `fable-api/src/main/java/org/fable/repository/ComicPanelFlowRepository.java#L36-L63`
* **Evidence & Failure Mechanism:**
  1. **Soft-deleted books remain searchable for 7+ days (or indefinitely):**
     * Fable soft-deletes books (`book.setDeleted(true)` in `BookService.java#L638`, `BookFilePersistenceService.java#L104,129`, `PendingDeletionPool.java#L230`). Rows remain in `book` until `DeletedBooksCleanupTask` purges them 7 days later (or forever if cron is off), so `ON DELETE CASCADE` on `book_embeddings` and `comic_panel_flow` does not fire.
     * `docker/ai-search/retrieval.py#L359-L378` joins ONLY `book_metadata` (`FROM book_embeddings be JOIN book_metadata b ON b.book_id = be.book_id WHERE be.user_id = %s`)—it never joins `book` and never filters `(bk.deleted IS NULL OR bk.deleted = false)`.
     * `BookRepository` embedding stats queries (`L628-L644`) and `ComicPanelFlowRepository` stats/directory queries (`L36-L63`) also omit `deleted = false`, so deleted books inflate counts, stored bytes, and "most pages/panels" highlights.
  2. **Access-revoked / moved books remain searchable:**
     * `AiSearchController.search` (`L85-L110`) forwards `bookIds` (or `null` = all user embeddings) to `AiSearchService.search` without intersecting against `libraryVisibilityService.getAccessibleLibraryIds(currentUser)` or checking `book.staged`. If an admin revokes a user's access to a library or moves a book out of an accessible library, any previously embedded chunks under `(book_id, user_id)` remain searchable and readable.
  3. **Staged books auto-marked before release & stale embeddings on file replacement:**
     * `BookCreatorService.java#L97-L111` sets `.markedForAiSearch(autoEmbed)` and `.staged(true)` simultaneously on ingestion, causing `AI_SEARCH_EMBED_MARKED` to embed unreviewed staged books prior to release (wasting CPU/OCR on rejected uploads and potentially exposing staged content).
     * When a book's primary file is replaced/re-uploaded, no hook deletes stale `book_embeddings` or `comic_panel_flow` rows or re-marks `marked_for_ai_search = true`.
* **User / Live-App Impact:**
  Deleted books continue appearing in AI Search answers (with broken reader links); users whose library access was revoked can still read previously embedded books via AI Search; stats pages show ghost counts; unreviewed staged files burn OCR/embedding CPU.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `docker/ai-search/retrieval.py#_load_embedding_rows`, `JOIN book bk ON bk.id = be.book_id` and add `AND (bk.deleted IS NULL OR bk.deleted = 0)`.
  2. In `AiSearchService.search`, resolve the current user's accessible `libraryIds` (and staging visibility via `LibraryVisibilityService`), pass `allowedLibraryIds` (and `includeStaged`) to `/v1/search`, and filter `AND bk.library_id IN (...)` in `retrieval.py` (and intersect client-supplied `bookIds` in Java before calling Python).
  3. Add `AND (b.deleted IS NULL OR b.deleted = false)` to `BookRepository` (`L628-L644`) and `ComicPanelFlowRepository` (`L36-L63`) queries.
  4. Defer setting `markedForAiSearch = autoEmbed` until staging release (or filter `b.staged = false` in `findBookIdsByMarkedForAiSearchTrue()`).
* **Regression & Side-Effect Check:**
  * Verify `retrieval.py` tests (mocked cursors) are updated for the `JOIN book bk` SQL.
  * Ensure users with `CAN_EDIT_METADATA` / staging editor roles behave as intended for staged books.
* **Suggested Verification:**
  * Soft-delete an embedded book and verify `/api/v1/ai/search/query` no longer returns chunks from it and `/stats/summary` decrements immediately.
  * Revoke a user's access to Library A and verify `/api/v1/ai/search/query` returns 0 results from Library A books previously embedded by that user.

---

### `[C06-07]` `docker/ai-search` MariaDB Pool Never Reconnects Stale/Dropped Connections After Idle Timeout or DB Restart
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C06-QW4`)
* **Location:** `docker/ai-search/app.py#L158-L174`
* **Evidence & Failure Mechanism:**
  ```python
  def _get_db_connection():
      _init_db_pool()
      return _db_pool.get_connection()
  ```
  `mysql.connector.pooling.MySQLConnectionPool(pool_size=5, ...)` does not automatically test or reconnect idle connections on checkout. When MariaDB closes idle connections after `wait_timeout` or when the `mariadb` container restarts, all 5 pooled sockets become dead. Every subsequent call to `/v1/embed`, `/v1/search`, and `/v1/book-embeddings/{book_id}` receives a broken connection and fails with `2006: MySQL server has gone away` or `2013: Lost connection to MySQL server during query`.
* **User / Live-App Impact:**
  After overnight idle periods or a MariaDB container restart, AI Search silently stops working (failing all searches and embeddings) until the `fable-ai-search` container is manually restarted.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  In `_get_db_connection()`, call `conn.ping(reconnect=True, attempts=2, delay=1)` before returning `conn` (and if `ping` still raises, reset/recreate the pool or close and open a fresh connection).
* **Regression & Side-Effect Check:**
  * `conn.ping(reconnect=True)` adds <1ms on local Docker bridge and safely re-establishes session charset (`utf8mb4`).
* **Suggested Verification:**
  * Restart the `mariadb` container while `fable-ai-search` stays running, then immediately run `/v1/search` and `/v1/book-embeddings/{id}` and verify HTTP `200` with no `2006` error.

---

### `[C06-08]` Concurrent `YOLO.predict()` Not Thread-Safe + Unsynchronized Reload Races in `docker/ai-panel/app.py`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C06-QW6`)
* **Location:** `docker/ai-panel/app.py#L70-L107`, `#L140-L145`, `#L196-L234`, `#L237-L289`
* **Evidence & Failure Mechanism:**
  1. **Unsynchronized concurrent `YOLO.predict()`:** `panel_scan` (`L237`) is a synchronous `def` FastAPI route, so Uvicorn executes concurrent requests in parallel across AnyIO's 40-thread pool. Multiple simultaneous callers (e.g., an active background batch scan plus a user opening a comic and clicking "Scan Panel Flow", or two users scanning) call `model.predict(...)` (`L253`) concurrently on the same shared `_model` (`YOLO`) instance. Ultralytics `YOLO` mutates internal state on `model.predictor` (`self.batch`, `self.results`, `self.imgsz`, `self.model`) during inference, leading to race-condition crashes (`AttributeError`/`RuntimeError`) or cross-request box contamination. Worse, `L280` has a bare `except Exception:` that silently swallows the crash and returns `panels: []` without even logging!
  2. **Concurrent `_do_load()` race in `update_config`:** Lines `207-210` check `if MODEL_ID != new_model_id:` and immediately call `_start_load_thread_locked()` **without checking `if _loading:`**. Rapid config saves spawn overlapping `_do_load()` threads that concurrently execute `shutil.rmtree(folder_path)` (`L76`) on the HuggingFace cache and race on `_model`, `_loading`, and `_load_error` (an older thread can overwrite `_model` with the old model or clear `_loading = False` prematurely).
  3. **Broken `/v1/reload` for HuggingFace `MODEL_ID`:** `reload_model()` (`L221-L223`) checks `model_available = os.path.exists(MODEL_PATH) or os.path.exists(MODEL_SEED_PATH)` and refuses to reload if neither local file exists—ignoring `MODEL_ID`! If an initial HuggingFace download failed due to a transient network outage and no seed file exists, the manual Reload button can never retry.
  4. **Resource hygiene:** `_decode_image` (`L140-L144`) never closes the `PIL.Image` via `with Image.open(...)`.
* **User / Live-App Impact:**
  Concurrent panel scans randomly return empty panels or crash silently; rapid model changes in Settings can corrupt the HF cache or leave the wrong model loaded; Reload fails to recover failed HF downloads.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Guard `model.predict(...)` with a dedicated `_predict_lock = threading.Lock()` (CPU inference is already thread-saturated by PyTorch/OpenMP, so serializing `predict()` avoids both thread-safety bugs and CPU thrashing).
  2. Log exceptions in `panel_scan` (`logger.warning("Panel detection failed for page %s: %s", page_number, exc)`), and use `with Image.open(io.BytesIO(raw)) as img:`.
  3. In `update_config`, serialize or version-stamp model loads (track a monotonic `_load_generation` counter and ignore stale thread completions, or guard `_download_hf_model` cleanup with a lock).
  4. In `reload_model`, allow reload when `bool(MODEL_ID)` is true even if local files don't exist yet.
* **Regression & Side-Effect Check:**
  * Serializing `model.predict()` per worker adds zero latency for single-scan workloads and prevents OpenMP oversubscription under concurrent requests.
* **Suggested Verification:**
  * Send 4 concurrent `POST /v1/panel-detection/scan` requests to `ai-panel` with distinct comic pages and verify all 4 return consistent, uncorrupted panel boxes with 0 errors.

---

### `[C06-09]` Broken Contextual Compression Index Bug Drops Matching Sentences and Always Keeps First N Sentences
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C06-QW9`)
* **Location:** `docker/ai-search/compression.py#L58-L86`
* **Evidence & Failure Mechanism:**
  ```python
  scored = []
  for sentence in sentences:
      sentence_lower = sentence.lower()
      score = sum(1 for kw in query_keywords if kw in sentence_lower)
      scored.append((sentence, score))

  scored.sort(key=lambda x: x[1], reverse=True)
  ...
  kept_indices = set()
  for i, (_, score) in enumerate(scored):
      if len(kept_indices) >= keep_count:
          break
      if score > 0:
          kept_indices.add(i)
  ...
  compressed_text = " ".join(
      sentences[i] for i in sorted(kept_indices)
  )
  ```
  `scored` stores `(sentence, score)` without the original sentence index, then sorts descending by `score`. The loop `for i, (_, score) in enumerate(scored)` then adds the **post-sort rank** (`0, 1, ..., k-1`) to `kept_indices` and indexes `sentences[i]`! If a 6-sentence chunk matches query keywords only in sentences 4 and 5 (`score > 0`), `kept_indices` becomes `{0, 1}`, so `compress_chunks` **drops sentences 4 and 5 (the actual answer!) and returns sentences 0 and 1 (unrelated intro text)**.
* **User / Live-App Impact:**
  Whenever Contextual Compression is enabled in AI Search settings, retrieved chunks lose the exact sentences that matched the user's query, degrading synthesis accuracy and causing false "could not find relevant information" responses.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Store the original index: `scored = [(idx, sentence, score) for idx, sentence in enumerate(sentences)]`, sort by `x[2]` descending, and add `orig_idx` (`for orig_idx, _, score in scored:`) to `kept_indices`.
* **Regression & Side-Effect Check:**
  * Check `docker/ai-search/tests/test_compression.py`—existing tests likely didn't catch this because the matching sentence was near the beginning of the fixture text.
* **Suggested Verification:**
  * Add a unit test in `docker/ai-search/tests/test_compression.py` with a 6-sentence chunk where only sentences 4 and 5 contain the query keywords, asserting the compressed output contains sentences 4 and 5 and omits sentences 0–3.

---

### `[C06-10]` Self-Reflection Retry Builds `strict_system_prompt` and Never Passes It to `synthesize()`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C06-QW9`)
* **Location:**
  * `docker/ai-search/pipeline.py#L239-L258`
  * `docker/ai-search/synthesis.py#L51-L85`
* **Evidence & Failure Mechanism:**
  In `pipeline.py#L239-L256`, when `reflect_on_answer()` detects hallucinations/issues (`reflection.get("has_issues")`), the code constructs `strict_system_prompt` embedding the specific issues found (`"The previous answer had issues: " + "; ".join(...)`), and then calls:
  ```python
  retry_result = synthesize(
      query=parsed,
      chunks=filtered_chunks,
      generate_fn=generate_fn,
      max_tokens=max_tokens,
      temperature=min(temperature, 0.05),
      chat_history=chat_history,
      requested_count=parsed.requested_count,
  )
  ```
  `strict_system_prompt` is **never passed** (unused local variable), and `synthesize()` (`synthesis.py#L51-L59`) does not accept a `system_prompt` override parameter at all.
* **User / Live-App Impact:**
  Self-Reflection (for external LLM providers) pays for two extra LLM calls (critique + regeneration) while completely discarding the critique during regeneration, frequently repeating the exact same hallucination.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Add an optional `system_prompt: str | None = None` parameter to `synthesis.synthesize()` (falling back to `_SYSTEM_PROMPT_TEMPLATE.format(...)` when `None`) and pass `system_prompt=strict_system_prompt` from `pipeline.py#L247`.
* **Regression & Side-Effect Check:**
  * Default `system_prompt=None` keeps all existing callers and unit tests 100% backward-compatible.
* **Suggested Verification:**
  * Add a unit test in `docker/ai-search/tests/test_pipeline.py` verifying that when reflection returns `has_issues=True` with `issues=["Unsupported date"]`, the retry `generate_fn` call receives a `system_prompt` containing `"Unsupported date"`.

---

### `[C06-11]` Useless Page-Number-Only Fallback in `AiPanelDetectionService` Doubles HTTP Traffic on Cover/Blank Pages and Doubles Timeout on Errors
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C06-QW8`)
* **Location:**
  * `fable-api/src/main/java/org/fable/service/ai/AiPanelDetectionService.java#L96-L147`
  * `docker/ai-panel/app.py#L247-L249`
* **Evidence & Failure Mechanism:**
  * When `postScan` throws an exception (`L96-L120`) OR when the sidecar returns `panels.isEmpty()` (`L131-L147`), `AiPanelDetectionService` constructs a fallback payload containing ONLY `pages: [Map.of("pageNumber", pageNumber)]` (without `imageBase64`) and sends a **second** `POST /v1/panel-detection/scan`.
  * `docker/ai-panel/app.py#L247-L249` immediately short-circuits any entry without `imageBase64`:
    ```python
    if not image_b64:
        pages_out.append({"pageNumber": page_number, "panels": []})
        continue
    ```
  * Thus the page-number-only fallback can **never** return panels. Every cover, splash page, blank page, or credits page pays a 2nd wasted HTTP round-trip, and whenever `ai-panel` is slow/hanging (`readTimeoutMs = 30000`), every page burns **2 × 30s = 60s** instead of failing fast or aborting after consecutive connectivity failures.
* **User / Live-App Impact:**
  Noticeably slower comic panel scans (extra HTTP round-trips on non-panel pages) and 2× hang duration (e.g., 24+ minutes on a 24-page comic!) when the `ai-panel` sidecar is offline or timing out mid-scan.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Remove both page-number-only fallback POST blocks (`L96-L120` and `L131-L147`).
  2. Add a consecutive-failure circuit breaker (e.g., abort the current book after 3–5 consecutive connectivity/timeout errors) so an offline sidecar fails a batch scan in seconds instead of hanging for every page of every comic.
* **Regression & Side-Effect Check:**
  * Confirm no alternative external panel-detection server relies on page-number-only lookup (`docker/ai-panel/app.py` is the only panel sidecar in the repo and has no book-storage access).
* **Suggested Verification:**
  * Unit test `AiPanelDetectionService.detectPanelFlow` with a mock sidecar returning empty panels for page 1 and 503/timeout errors, verifying exactly 1 POST per page (no fallback POST) and fast-fail on consecutive errors.

---

### `[C06-12]` CBX OCR Page-Number Attribution Permanently Stalls on First Textless Page (Typically Cover Page 1)
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C06-QW10`)
* **Location:** `fable-api/src/main/java/org/fable/service/ai/AiSearchService.java#L771-L774`, `#L818-L847`
* **Evidence & Failure Mechanism:**
  * During CBX OCR (`L771-L774`), `[Page N]\n` is only appended to `allText` if `pageText` is non-blank. Comic covers (Page 1), splash pages, and silent pages frequently yield blank OCR text, so `[Page 1]` is omitted from `fullText`.
  * Later (`L818-L846`), chunking runs over the concatenated `fullText` and attempts to map each chunk back to its page:
    ```python
    while (pageMarkerIndex < pages.size()) {
        int pageNum = pages.get(pageMarkerIndex);
        String marker = String.format("[Page %d]", pageNum);
        int markerPos = fullText.indexOf(marker, textOffset);
        if (markerPos == -1) {
            break;
        }
        ...
    }
    ```
  * When Page 1 has no text, `fullText.indexOf("[Page 1]", textOffset)` returns `-1`, hitting `break` **without incrementing `pageMarkerIndex`**. On every subsequent chunk in the comic, `pageMarkerIndex` stays stuck at `0`, forever searching for `"[Page 1]"` and stamping **every single chunk in the entire comic with `pageNumber = 1`**! Even if Page 1 has text, the very first silent page permanently freezes `pageNumber` for the rest of the book.
  * Additionally, `textOffset += chunkText.length()` (`L846`) drifts relative to `fullText` because `chunkTextFixed` (`L993`) normalizes whitespace and repeats overlap sentences across adjacent chunks.
* **User / Live-App Impact:**
  Clicking AI Search citations for CBX comics almost always jumps to Page 1 (or an earlier silent page) instead of the actual page containing the matched dialogue.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Either (a) chunk each page's OCR text individually (like `extractPdfChunks` does at `L696-L711`, which cleanly preserves exact `pageNumber` and avoids `[Page N]` marker pollution in embeddings!), or (b) parse the last `[Page (\d+)]` marker appearing at or before each chunk's matched position in `fullText` (and strip the synthetic `[Page N]` marker from `chunkText` before embedding). Option (a) is cleaner, smaller, and matches PDF behavior.
* **Regression & Side-Effect Check:**
  * Only affects newly embedded CBX books; existing embeddings remain readable without migration.
* **Suggested Verification:**
  * Unit test CBX chunking with a 5-page comic where Page 1 and Page 3 return blank OCR text and Pages 2, 4, 5 return text—assert chunks receive `pageNumber` 2, 4, and 5 respectively.

---

### `[C06-13]` Stop/Cancel, Concurrency, and Interceptor Gaps Across Embedding & Panel Scans
* **Severity:** `P2`
* **Quick Win:** `No` (spans multiple services/executors)
* **Location:**
  * `fable-api/src/main/java/org/fable/service/ai/AiSearchService.java#L343-L393`, `#L500-L504`, `#L579-L582`, `#L657-L660`, `#L745-L748`
  * `fable-api/src/main/java/org/fable/service/ai/ComicPanelFlowService.java#L53-L58`, `#L263`, `#L355`, `#L421`, `#L623-L668`
  * `fable-api/src/main/java/org/fable/config/WebMvcConfig.java#L59-L60`
* **Evidence & Failure Mechanism:**
  1. **Stopping a batch AI Search scan mid-book marks a half-embedded book as completed:** `extractEpubChunks` (`L579`), `extractPdfChunks` (`L657`), and `extractCbxChunks` (`L745`) check `if (isBatch && !scanInProgress.get()) return;`. Returning normally causes `extractAndEmbedBookInternal` to update `embedding_model` and return without error, so `scanMarkedAiSearchEmbeddings` (`L389-L392`) increments `scannedCount` and **clears `marked_for_ai_search = false`** on a partially embedded book!
  2. **Task Manager cancellation cannot interrupt in-flight PDF/CBX book extraction:** Those inner loops only check `!scanInProgress.get()`, never `cancellationManager.isTaskCancelled(taskId)`. Cancelling `AI_SEARCH_EMBED_MARKED` from Task Manager waits for the entire current book (up to 10–30 min for CBX OCR) before noticing cancellation.
  3. **Concurrent single-book embed race corrupts `book_embeddings`:** Single-book `@Async extractAndEmbedBook` (`L500`) acquires no per-book lock and ignores `scanInProgress`. Two overlapping embeds of the same `(bookId, userId)` interleave `append=false` (`DELETE FROM book_embeddings`) and `append=true` batches, wiping half the chunks or creating duplicate chunk sequences.
  4. **Panel scan uses `ForkJoinPool.commonPool()` & aborts batch on deleted book:** `ComicPanelFlowService` launches long blocking HTTP/image-processing loops via `CompletableFuture.runAsync(...)` (`L263, L355`) without a custom executor, pinning `commonPool` threads. In `runMissingScan` (`L421`), `BookEntity book = findBook(bookId)` sits **outside** the per-book `try/catch`, so one book deleted mid-scan crashes the entire batch job.
  5. **Single-book panel scan ignores stop & `/scan-missing` bypasses feature toggle:** `SingleBookProgressListener` (`L623`) never overrides `shouldStop()`, so `/stop-scan` cannot abort a single-book scan. Meanwhile, `WebMvcConfig.java#L60` registers `AiPanelDetectionEnabledInterceptor` only on `/book/*/scan` and `/scan-books`, **omitting `/api/v1/ai/panel-flow/scan-missing`**—allowing bulk panel scans even when AI panel detection is disabled in settings!
* **User / Live-App Impact:**
  Stopping or cancelling an AI Search batch leaves partially embedded books unmarked (never retried); double-clicking "Embed" corrupts a book's embeddings; a single deleted comic aborts a whole library panel scan; bulk panel scans work even when the feature is disabled.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Throw `CancellationException` inside `extractEpubChunks`/`extractPdfChunks`/`extractCbxChunks` when stopped OR when `taskId != null && cancellationManager.isTaskCancelled(taskId)`, and roll back/skip clearing `marked_for_ai_search`.
  2. Add a `ConcurrentHashMap<String, Boolean>` per-`(bookId, userId)` in-flight guard in `AiSearchService.extractAndEmbedBookInternal`.
  3. Move `findBook(bookId)` inside the per-book `try/catch` in `ComicPanelFlowService.runMissingScan`, run batch scans on a dedicated virtual-thread/task executor instead of `commonPool`, and add `"/api/v1/ai/panel-flow/scan-missing"` to `WebMvcConfig.java#L60`.
* **Regression & Side-Effect Check:**
  * Verify `TaskCancellationManager` clears cancellation state cleanly when `CancellationException` propagates to `AiSearchEmbedMarkedTask`.
* **Suggested Verification:**
  * Unit test stopping `scanMarkedAiSearchEmbeddings` mid-book and verifying `updateMarkedForAiSearch(..., false)` is NOT called for the interrupted book.
  * MockMvc test asserting `POST /api/v1/ai/panel-flow/scan-missing` returns `403` when `aiPanelDetectionEnabled = false`.

---

### `[C06-14]` Performance & Memory Bottlenecks: `LONGTEXT` Panel Stats Heap Load, Unused JSON Vector Transfers, Single-Chunk CPU Embedding, and Unbounded OCR Subprocess
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C06-QW7`, `C06-QW11` for Python parts; SQL summary columns for panel stats)
* **Location:**
  * `docker/ai-search/retrieval.py#L351-L357`
  * `docker/ai-search/app.py#L799-L809`, `#L849-L895`
  * `fable-api/src/main/java/org/fable/service/ai/ComicPanelFlowService.java#L113-L160`
* **Evidence & Failure Mechanism:**
  1. **Search transfers & allocates unused `embedding_vector` JSON on every query (`retrieval.py#L351-L357`):** `_load_embedding_rows` selects BOTH `be.embedding_vector` (~8–16 KB JSON string per row) AND `be.embedding_blob` (~3 KB) for all user rows, even though `unpack_embedding` completely ignores `embedding_vector` whenever `embedding_blob` is non-NULL! For 100k chunks (~200 books), every single search transfers ~1.2–1.6 GB of unused JSON text from MariaDB into Python RAM.
  2. **Single-chunk local CPU embedding & row-by-row `INSERT` (`app.py#L849-L895`):** `embed_book` calls `_compute_embedding(chunk_text)` inside a `for` loop (`model.encode(single_text)` per chunk) and issues individual `cursor.execute("INSERT ...")` statements instead of batching (`model.encode(texts, batch_size=32, normalize_embeddings=True)` + `cursor.executemany(...)`), forfeiting 3–10× CPU throughput during embedding.
  3. **Unbounded `tesseract` subprocess & unclosed `PIL.Image` (`app.py#L799-L809`):** `perform_ocr` opens `Image.open(io.BytesIO(image_data))` without a `with` context manager and calls `pytesseract.image_to_string(image, lang=lang)` without a `timeout` argument. A corrupt or huge comic/PDF image can hang a `tesseract` child process indefinitely, permanently pinning a Uvicorn worker thread.
  4. **Panel stats loads all `LONGTEXT flow_data` into JVM heap (`ComicPanelFlowService.java#L118-L160`):** `getPanelFlowStatsForCurrentUser` calls `findAllByUserId(userId)` (with `@EntityGraph` fetching `book`, `book.metadata`, `book.bookFiles` + every `LONGTEXT flow_data` JSON) and Jackson-parses every single comic's full panel JSON tree in Java just to count pages/panels and find top-3 leaders. For 1,000 scanned comics (~100 KB each = ~100 MB raw JSON), a single Settings page visit spikes heap and CPU severely.
* **User / Live-App Impact:**
  Slow semantic search and OOM risk on medium-to-large embedded libraries; 3–10× slower book embedding on CPU; potential Uvicorn worker hangs on malformed OCR images; sluggish/memory-heavy AI Panel Stats page for large comic collections.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `retrieval.py#_load_embedding_rows`, replace `be.embedding_vector, be.embedding_blob` with `CASE WHEN be.embedding_blob IS NULL THEN be.embedding_vector ELSE NULL END AS embedding_vector, be.embedding_blob`.
  2. In `docker/ai-search/app.py#embed_book`, batch-encode non-empty chunks via `model.encode(texts, batch_size=32, normalize_embeddings=True)` when `EMBEDDING_PROVIDER == "local"` and bulk-insert via `cursor.executemany(...)`.
  3. In `perform_ocr`, wrap `with Image.open(io.BytesIO(image_data)) as image:` and pass `timeout=30` to `pytesseract.image_to_string(...)`.
  4. For `ComicPanelFlowService.getPanelFlowStatsForCurrentUser`, compute `page_count` and `panel_count` once on save (either in persisted integer columns via a simple nullable migration or lightweight cached/SQL JSON extraction) rather than loading every `LONGTEXT` blob into JVM memory on read.
* **Regression & Side-Effect Check:**
  * `CASE WHEN be.embedding_blob IS NULL ...` preserves lazy backfill for pre-V159 rows identically while eliminating JSON transfer for all backfilled/new rows.
  * Batch `model.encode` produces mathematically identical L2-normalized vectors.
* **Suggested Verification:**
  * Benchmark `/v1/search` memory & latency before/after on a 50k-chunk DB, and benchmark `/v1/embed` with a 50-chunk batch on CPU.
  * Unit test `perform_ocr` with a mocked slow tesseract verifying `RuntimeError` / HTTP `504` on timeout.

---

### `[C06-15]` Redundant `/health` Calls & Uncached Fallback Probing in `AiServiceHealthService` + Dead Code & Doc Drift
* **Severity:** `P3`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C06-QW11`)
* **Location:**
  * `fable-api/src/main/java/org/fable/service/ai/AiServiceHealthService.java#L42-L48`
  * `fable-api/src/main/java/org/fable/service/ai/AiServiceEndpointResolver.java#L36-L50`
  * `fable-api/src/main/java/org/fable/service/ai/AiSearchHealthService.java#L19`
  * `fable-api/src/main/java/org/fable/service/book/BookService.java#L274-L285`
  * `fable-api/src/main/java/org/fable/repository/BookRepository.java#L640-L643`
  * `docker/ai-search/app.py#L714`, `#L778`, `#L789-L796`, `#L935-L1250`
  * `docs/AI-Search-Configuration.md#L1-L55`, `docs/ai_search_sequence.md#L33`
* **Evidence & Failure Mechanism:**
  * `AiServiceHealthService.getStatus()` calls `aiServiceEndpointResolver.resolveBaseUrl(restClient)` (which `GET`s `/health` and discards the JSON) and immediately issues a **second** `GET /health`. When `ai-panel` is offline, `resolveBaseUrl` probes up to 5 fallback URLs sequentially (up to 5 × 3s = 15s) on every status check with no caching.
  * `BookService.applyAiSearchFlags` (`L274-L285`) constructs an unused `embeddedBookModels` map and then builds an identical `modelMap` right below it. Both `Collectors.toMap(...)` calls will throw `NullPointerException` if any row in `book_embeddings` has a `NULL` `embedding_model`.
  * `BookRepository.sumStoredBytesByUserId*` (`L640-L643`) sums `LENGTH(chunk_text) + LENGTH(embedding_vector)` and omits `COALESCE(LENGTH(embedding_blob), 0)` added in Flyway `V159`, underreporting stored bytes.
  * `AiSearchHealthService` (`L19`) injects unused `AiServiceEndpointResolver`.
  * In `docker/ai-search/app.py`, `_llm_warmed_cache` is missing from the `global` declaration in `update_config` (`L714, L778`), `_load_error` is missing from `global` in `reload_model` (`L789-L796`), and ~300 lines of legacy functions (`compute_bm25_scores`, `_ensure_list_citations`, `_deduplicate_same_chunk_items`, `_strip_hallucinated_items`, etc., `L935-L1250`) are unused by `pipeline.py`.
  * `docs/AI-Search-Configuration.md` instructs users to configure `AI_SEARCH_EMBEDDING_MODEL`, `AI_SEARCH_LLM_MODEL`, `AI_SEARCH_TOP_K`, etc. as env vars on `fable-ai-search`, whereas `docker/ai-search/app.py` only reads `/models/config.json` (and `start.sh` reads `LLM_MODEL`, not `AI_SEARCH_LLM_MODEL`). Similarly, `docs/ai_search_sequence.md#L33` and `AiSearchService.java#L440` state a 2-minute search timeout while `buildSearchRestClient()` (`L1384`) uses `330_000` ms (5.5 min).
* **User / Live-App Impact:**
  Slow Settings page status checks when `ai-panel` is offline; potential NPE if `embedding_model` is ever NULL; inaccurate storage size stats; confusing operator documentation when configuring via `.env`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Have `resolveBaseUrl` return both the resolved URL and parsed `/health` map (or cache the resolved URL + health status for 15–30s); remove the duplicate map and guard null `embeddingModel` in `BookService.java`; add `COALESCE(LENGTH(embedding_blob), 0)` to `sumStoredBytesByUserId*`; fix the missing `global` declarations and prune dead legacy helpers in `app.py`; align `docs/AI-Search-Configuration.md` with the UI/config.json architecture.
* **Regression & Side-Effect Check:**
  * Check `docker/ai-search/tests/test_ensure_citations.py` before removing legacy helpers from `app.py` (tests may still import them directly).
* **Suggested Verification:**
  * Run `pytest` in `docker/ai-search/` and `./gradlew test` in `fable-api/` after cleanup.

---

## 4. Areas Verified Clean (No Issues Found)

* `fable-api/src/main/java/org/fable/service/ai/AiSearchAuthHeaders.java` & `docker/ai-search/app.py#L36-L56` — checked shared-secret comparison and header application; confirmed constant-time `secrets.compare_digest` with length check is used, `/health` remains open for container probes, and `AiSearchService`, `AiSearchHealthService`, `AppSettingService`, and `AppSettingController` all consistently apply `X-Fable-Ai-Search-Secret` when configured.
* `fable-api/src/main/java/org/fable/controller/ComicPanelFlowController.java#L34-L82` — checked per-book endpoints (`GET/PUT/DELETE /book/{bookId}` and `POST /book/{bookId}/scan`); confirmed all four enforce `@CheckBookAccess(bookIdParam = "bookId")` and `savePanelFlow` validates finite numeric panel coordinates and positive page numbers (`L133-L208`).
* `fable-api/src/main/java/org/fable/service/ai/ComicPanelFlowService.java#L274-L363` — checked `startScanBooksPanelFlow`; confirmed it properly intersects `bookIds` with `libraryVisibilityService.getAccessibleLibraryIds(currentUser)` via `findAllBookIdsByIdInAndLibraryIdInAndBookType`.
* `fable-api/src/main/java/org/fable/controller/AiSearchController.java#L96` — checked user identity derivation in `/query`; confirmed `userId` is always derived from `authenticationService.getAuthenticatedUser().getId()` rather than trusting client-supplied `userId`.
* `docker/ai-search/vector_codec.py` — checked float32 packing/unpacking, Matryoshka truncation/re-normalization, and divide-by-zero protection in `cosine_scores`; confirmed safe handling of zero-norm vectors, empty matrices, and fallback JSON decoding.
* `docker/ai-search/citation.py`, `disclaimer.py`, `query_parser.py`, `adaptive_routing.py`, `hyde.py` — checked citation ID validation against retrieved chunk set, hallucinated chunk-ID dropping, local-LLM auto-disabling of extra LLM stages, and error fallbacks; confirmed clean and defensive.
* `fable-api/src/main/resources/db/migration/V134`, `V145`, `V159` — checked schema constraints and indexes; confirmed `comic_panel_flow` has unique `(user_id, book_id)` + cascade FKs, `book_embeddings` has composite `(book_id, user_id)` index + cascade FKs, and `V159` adds nullable `embedding_blob` cleanly for rolling upgrades.

---

## 5. Deferred / Out-of-Scope Observations

* **Chunk 01 (Backend Security):** `AppSettingController.getAiStatus()` (`AppSettingController.java#L95-L108`) has no `@PreAuthorize` and uses the shared `RestTemplate` (30s read timeout) directly without caching, and `AppSettingService.redactSensitiveNode` (`AppSettingService.java#L346-L356`) misses `llmApiKey`/`embeddingApiKey` during settings export. `→ Hand off to Chunk 01` for holistic settings-redaction review.
* **Chunk 02 (DB/JPA Performance):** `BookEventBroadcaster` (`BookEventBroadcaster.java#L34-L77`) iterates all users via `userService.getFableUsers()` and runs per-user DB queries (`findScannedBookIdsByUserIdAndBookIdIn`, `findBookIdsWithAiSearchEmbeddings`) on every single book add/update event during library scans. `→ Hand off to Chunk 02` for batching/N+1 review.
* **Chunk 03 (Ingestion & Staging):** `BookCreatorService.java#L97-L111` sets `markedForAiSearch = autoEmbed` at ingestion while `staged = true`, and there is no hook in book file replacement/detachment services to invalidate stale `book_embeddings` or `comic_panel_flow`. `→ Hand off to Chunk 03` to align with staging release lifecycle.
* **Chunk 11 (Docker & Infra):** `docker/ai-panel` has no optional shared-secret middleware (unlike `docker/ai-search`), and `docker/ai-panel/app.py` downloads PyTorch `.pt` files (`torch.load` / pickle) from configurable `modelId` via `/v1/config`; also `dev.docker-compose.yml` sets `HF_HOME=/models` while `docker/ai-search/Dockerfile` sets `HF_HOME=/models/hf` and `docker/ai-panel/app.py#L70` hardcodes `/models/hf/hub`. `→ Hand off to Chunk 11` for Docker env/volume standardization and container hardening.
* **Chunk 12 (Test Blind Spots):** `docker/ai-search/tests/test_compression.py` missed the post-sort indexing bug (`C06-09`) and `test_pipeline.py` missed the unused `strict_system_prompt` (`C06-10`); Java tests lack HTTP 401/500 negative tests for `AiSearchService.postForMap` (`C06-04`) and multi-user isolation tests for `AiSearchController` (`C06-01`). `→ Hand off to Chunk 12`.
