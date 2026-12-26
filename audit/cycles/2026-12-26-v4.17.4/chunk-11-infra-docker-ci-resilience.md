# Audit Report — Chunk 11: Infrastructure, Docker, CI/CD, Resilience & Scheduled Tasks

* **Cycle ID:** `2026-12-26-v4.17.4`
* **Date:** `2026-12-26`
* **App Version / Commit:** `v4.17.4 / 61408234c`
* **Auditor Model:** Antigravity (Chunk 11 Research Subagent)
* **Scope Inspected:**
  * Root container & deploy files: `Dockerfile`, `Dockerfile.ci`, `entrypoint.sh`, `dev.docker-compose.yml`, `.dockerignore`, `fable-ui/.dockerignore`, `example-docker/docker-compose.yml`, `example-podman/*`, `example-chart/*`, `scripts/docker-buildx-push.sh`, `scripts/notify-discord.sh`, `scripts/audit-mobile-styling.sh`, `scripts/audit-overlay-scroll.sh`
  * AI sidecars & archive tooling: `docker/ai-panel/Dockerfile`, `docker/ai-panel/requirements.txt`, `docker/ai-search/Dockerfile`, `docker/ai-search/start.sh`, `docker/ai-search/requirements.txt`, `docker/rar/README.md`, `docker/unrar/*`
  * CI/CD workflows: all 6 files in `.github/workflows/` (`develop-pipeline.yml`, `master-pipeline.yml`, `tag-pipeline.yml`, `migrations-check.yml`, `stable-release.yml`, `dependabot-auto-merge.yml`)
  * Backend scheduling, startup, migrations & resilience: `fable-api/src/main/resources/application.yaml`, `config/TaskSchedulerConfig.java`, `config/TaskExecutorConfig.java`, `config/FlywayConfig.java`, `config/AppProperties.java`, `config/WebSocketConfig.java`, `config/HttpClientConfig.java`, `config/RestClientConfig.java`, `config/TransactionConfig.java`, `controller/HealthcheckController.java`, `controller/TaskController.java`, `crons/OidcSessionCleanupService.java`, `service/library/LibraryHealthService.java`, `service/library/LibraryService.java` (startup), `service/task/*`, `task/TaskCancellationManager.java`, `task/TaskMetadataHelper.java`, `task/tasks/*` (all 11 implementations), `model/enums/TaskType.java`, `repository/TaskHistoryRepository.java`, `repository/MetadataFetchJobRepository.java`, `service/migration/*` (including all 10 migrations), `service/network/*`
  * Dependency hygiene: `fable-api/build.gradle`, `fable-ui/package.json`, `fable-ui/src/environments/environment.prod.ts`

---

## 1. Executive Summary

* **Overall Health Rating:** `Needs Attention`
* **Findings Breakdown:** `P0: 0 | P1: 9 | P2: 5 | P3: 1`
* **High-Leverage Quick Wins (`⚡ QUICK WIN`):** `10`
* **Top 3 Takeaways:**
  1. **Task Scheduler Lock & Silent-Failure Bugs:** `TaskService` can permanently deadlock a `TaskType` in `runningTasks` on any transient DB/executor error during task initialization (`C11-01`), silently records all 4 synchronous cron tasks as `"Task completed successfully"` even when they return `TaskStatus.FAILED` (`C11-02`), and runs `initializeScheduledTasks()` *before* `recoverOrphanedTasks()` at startup while missing `ACCEPTED` orphans (`C11-06`).
  2. **Container & AI Sidecar Drift:** `Dockerfile`'s `HEALTHCHECK` references build-time `ARG FABLE_PORT` (unexpanded at runtime → permanent `unhealthy`), while production GHCR builds use `Dockerfile.ci`, which omits `HEALTHCHECK` and `--enable-native-access=ALL-UNNAMED` (`C11-05`). `.dockerignore` still targets legacy `booklore-*` directories (`C11-08`), and the AI Search sidecar has an `HF_HOME` path split plus a destructive `AUTO_CLEANUP_MODELS` tag comparison that deletes the active Ollama model on every restart (`C11-07`).
  3. **CI/CD Gate & Release Integrity Blind Spots:** `migrations-check.yml` deletes modified historical migrations from the base branch (defeating Flyway checksum validation) and tests against `mariadb:10.6` + Flyway `11.19.0` instead of production `mariadb:11.4` + Flyway `12.9.0` (`C11-03`); `tag-pipeline.yml`'s `workflow_dispatch` builds the default branch under the supplied tag (`C11-04`); and all 14 `docker/ai-search` pytest suites plus `FABLE_TEST_MAX_HEAP` (`BOOKLORE_TEST_MAX_HEAP` mismatch) are silently bypassed (`C11-11`).

---

## 2. Top "Little Changes → Huge Wins" (`⚡ QUICK WIN`)

| ID | Title | Location (`file:line`) | Effort | Risk | Tradeoff | Expected Payoff |
| :--- | :--- | :--- | :---: | :---: | :---: | :--- |
| `C11-QW1` | Roll back `runningTasks` lock on `initializeTask()` / `runAsync()` exceptions | `fable-api/.../service/task/TaskService.java:248-263,385-404` | S | Low | Pure Win | Eliminates permanent `409 CONFLICT` task lockups after transient MariaDB blips until container restart. |
| `C11-QW2` | Honor `TaskStatus.FAILED` in `TaskService.runSync()` & propagate errors in `LibraryScanTask` | `fable-api/.../service/task/TaskService.java:328-341`, `LibraryScanTask.java:41-55` | S | Low | Pure Win | Stops silent failures on all 4 sync cron jobs (`SYNC_LIBRARY_FILES`, `BOOKDROP_PERIODIC_SCANNING`, `CLEANUP_DELETED_BOOKS`, `CLEANUP_TEMP_METADATA`) and restores admin error alerts. |
| `C11-QW3` | Fix `HEALTHCHECK` `FABLE_PORT` expansion in `Dockerfile` & align `Dockerfile.ci` (`HEALTHCHECK` + `--enable-native-access`) | `Dockerfile:63-80`, `Dockerfile.ci:20-35` | S | Low | Pure Win | Fixes broken local Docker healthchecks and gives all GHCR production images working healthchecks and clean JDK 25 native access flags. |
| `C11-QW4` | Fix legacy `booklore-*` paths in `.dockerignore` and exclude `.env` & local runtime volumes | `.dockerignore:1-15` | S | Low | Pure Win | Cuts local Docker build context from multi-GB to a few MB, fixes build cache invalidation, and stops `.env`/local DB data from entering build context. |
| `C11-QW5` | Run `recoverOrphanedTasks()` before `initializeScheduledTasks()`, include `ACCEPTED`, and set `completedAt` on `CANCELLED` | `TaskSchedulerConfig.java:20-24`, `TaskHistoryService.java:84-90,108-110` | S | Low | Pure Win | Eliminates startup race cancelling live cron tasks and clears stuck `ACCEPTED` tasks after mid-startup crashes. |
| `C11-QW6` | Fix `migrations-check.yml` to use `mariadb:11.4` + `flyway:12.9.0`, preserve modified base migrations, and diff `github.event.before` on push | `.github/workflows/migrations-check.yml:55-108`, `develop-pipeline.yml:15` | S | Low | Tradeoff | Restores real Flyway checksum enforcement and production DB parity in CI before bad migrations hit live DBs. |
| `C11-QW7` | Fix `tag-pipeline.yml` `workflow_dispatch` checkout ref & align `FABLE_TEST_MAX_HEAP` in `build.gradle` | `.github/workflows/tag-pipeline.yml:45,112,180`, `fable-api/build.gradle:163-164` | S | Low | Pure Win | Prevents manual tag rebuilds from publishing wrong-branch code under a release tag and fixes ignored CI heap settings. |
| `C11-QW8` | Add Hikari `initialization-fail-timeout: 60000`, scheduler termination timeout, and `@PreDestroy` task cancellation | `application.yaml:76-86`, `TaskExecutorConfig.java:20-25`, `TaskService.java` | S | Low | Tradeoff | Prevents crash-loops during slow MariaDB recovery after power outages and cleanly cancels/drains background tasks on container stop. |
| `C11-QW9` | Align `HF_HOME=/models/hf` in `dev.docker-compose.yml` & fix `AUTO_CLEANUP_MODELS` tag matching in `ai-search/start.sh` | `dev.docker-compose.yml:78,107`, `docker/ai-search/start.sh:21-31` | S | Low | Tradeoff | Prevents multi-GB Ollama model deletion/re-downloads on every restart and unifies HuggingFace cache layout. |
| `C11-QW10` | Add DB liveness check to `/api/v1/healthcheck`, pin `dependabot/fetch-metadata` to SHA, and wire `ai-search` pytest in CI | `HealthcheckController.java:24-35`, `dependabot-auto-merge.yml:24`, `develop-pipeline.yml` | S | Low | Tradeoff | Makes container healthchecks reflect real DB availability, hardens privileged CI workflow, and activates 14 existing Python test files. |

### 2b. Speed, Usability & Access Tradeoff Callouts

| Finding ID | Tradeoff Verdict | What Fixing Might Cost (Speed / Clicks / Clutter / Access) | Recommended Sweet Spot / Worthy Sacrifice? |
| :--- | :---: | :--- | :--- |
| `C11-03` | `Tradeoff — Worth Weighing` | Disabling unconditional runtime `flyway.repair()` means legacy Booklore-to-Fable upgrades with historical checksum drift would stop at boot and require a manual repair/env toggle instead of auto-healing; running `migrations-check.yml` on `develop` pushes also adds CI runtime when migration files actually change. | Fix `migrations-check.yml` immediately (CI-only gain), and gate `FlywayConfig` auto-repair behind an opt-in env var (`FABLE_FLYWAY_AUTO_REPAIR`) or restrict it strictly to checksum mismatches with loud `WARN` logging—never auto-repairing `FAILED` partial-DDL states. |
| `C11-07` | `Tradeoff — Worth Weighing` | Switching AI sidecars (`ai-panel`, `ai-search`) to non-root can trigger permission errors on existing root-owned host bind mounts (`./data/ai-models`, `./data/ai-search-models`) until `chown`ed; moving `HF_HOME` from `/models` to `/models/hf` in `dev.docker-compose.yml` can cause a one-time HF model re-download if existing caches aren't moved. | Fix `AUTO_CLEANUP_MODELS` tag matching, stdout logging, and image bloat immediately (zero friction). For non-root, mirror Fable's `PUID`/`PGID` + `su-exec` entrypoint pattern (auto-`chown`ing `/models`), and auto-migrate existing `/models/hub` into `/models/hf` on startup. |
| `C11-09` | `Tradeoff — Worth Weighing` | Hikari `initialization-fail-timeout: 60000` makes Fable wait up to 60s before failing on a genuinely misconfigured DB password/host (instead of failing immediately), and adding `taskTerminationTimeout(15s)` + `stop_grace_period: 30s` makes `docker stop` / upgrades take up to 15–30s longer when a background task is active. | Worth taking: use `initialization-fail-timeout: 60000` (with `HEALTHCHECK --start-period=90s`) and a 15s cooperative task drain (`cancellationManager.cancelTask`) so power-outage MariaDB recovery never crash-loops and container upgrades stop mid-write cleanly without feeling sluggish. |
| `C11-10` | `Tradeoff — Worth Weighing` | Moving initial health checks off `@PostConstruct` to async `ApplicationReadyEvent` leaves `getCurrentHealth()` transiently empty for milliseconds right after boot; flagging an empty directory with >0 DB books as an unmounted NAS requires intentional full-library wipes to happen via the UI rather than deleting all files on disk. | Worth taking: atomic `AtomicReference` swap + async startup check eliminate boot hangs and UI flickers immediately, and the DB-count-vs-empty-dir guard prevents catastrophic library wipes on silent NAS unmounts without needing extra sentinel files. |
| `C11-11` | `Tradeoff — Worth Weighing` | Adding `docker/ai-search` pytest, OWASP `dependencyCheckAnalyze`, stricter `npm audit`, and mobile/overlay audit scripts increases CI pipeline duration (~30–60s for Python tests; minutes for NVD scans) and can block PRs on upstream transitive CVEs if enforced synchronously. | Run `ai-search` pytest as a parallel, path-filtered job (zero extra wall-clock time on non-AI PRs), offset CI time by removing the duplicate `npm ci` in `build-and-push`, and run heavy OWASP/`npm audit` scans on a weekly schedule rather than blocking every feature PR. |
| `C11-12` | `Worthy Sacrifice / Optional` | Maintaining and fixing `example-chart/` (Helm) and `example-podman/` templates requires ongoing chart/Quadlet testing effort with zero payoff if the operator only deploys via Docker Compose. | **Worthy Sacrifice / Optional** for Helm and Podman if you only run Docker Compose; cherry-pick only the small Docker/build fixes (`Dockerfile` `APP_VERSION`, `docker-buildx-push.sh`, `dev.docker-compose.yml` Node 24, and either wiring or removing `SWAGGER_ENABLED`). |

---

## 3. Detailed Findings

### `[C11-01]` `TaskService.initializeTask()` & `runAsync()` Permanently Leak `runningTasks` Lock on Transient DB or Executor Failure
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C11-QW1`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-api/src/main/java/org/fable/service/task/TaskService.java#L248-L263`, `#L326-L350`, `#L385-L404`
* **What the User Actually Sees / Feels:**
  After a brief MariaDB restart, lock timeout, or connection hiccup during task startup, clicking "Run" on that task in the Task Manager—or waiting for its scheduled cron run—fails indefinitely with `409 Conflict ("already running")` even though no task is running. The only way to clear the stuck task is to restart the Fable container.
* **Speed / Usability / Access Tradeoff:**
  **Zero cost.** Adding `try/catch` lock rollback around `taskHistoryService.createTask(...)` and `taskExecutor.execute(...)` adds no startup delay, no runtime overhead, no extra clicks, and no behavior change outside failure recovery.
* **Evidence & Failure Mechanism:**
  In `initializeTask()` (`TaskService.java:385-403`), the non-parallel exclusivity lock is acquired in `runningTasks` *before* persisting the task row to MariaDB:
  ```java
  if (!taskType.isParallel()) {
      String existingTaskId = runningTasks.putIfAbsent(taskType, "");
      if (existingTaskId != null) { ... throw 409 CONFLICT; }
  }
  String taskId = UUID.randomUUID().toString();
  if (!taskType.isParallel()) {
      runningTasks.put(taskType, taskId);
  }
  ...
  taskHistoryService.createTask(taskId, taskType, user.getId(), options);
  ```
  `taskHistoryService.createTask(...)` executes a database INSERT plus `auditService.log(...)` with no `try/catch` around it to release `runningTasks.remove(taskType)`. Similarly, in `runAsync()` (`TaskService.java:248-262`), if `taskExecutor.execute(...)` throws before `executeAsyncTask()` enters its `try/finally` block, `runningTasks.remove(taskType)` is never executed.
* **User / Live-App Impact:**
  If MariaDB restarts briefly, hits a lock timeout, or rejects a connection right as a cron or user task starts, that `TaskType` stays permanently stuck in `runningTasks`. Every subsequent manual run and every scheduled cron run for that task type fails with `409 CONFLICT ("A task of type X is already running")` until the entire container/JVM is restarted.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Wrap everything after `runningTasks.putIfAbsent(taskType, ...)` inside `initializeTask()` in a `try/catch (Throwable t)` that removes `taskType` (using `runningTasks.remove(taskType, taskId)` / `""`) before rethrowing; do the same around `taskExecutor.execute(...)` in `runAsync()` (also marking the created `task_history` row `FAILED` if submission fails). Additionally, use `runningTasks.remove(taskType, taskId)` in `finally` blocks instead of single-arg `remove(taskType)` to prevent a late-exiting worker from releasing a newer lock.
* **Regression & Side-Effect Check:**
  All `TaskType` values currently have `parallel = false` (`TaskType.java:5-90`), so every task benefits immediately. No DB schema changes needed.
* **Suggested Verification:**
  Add unit test in `TaskServiceTest` mocking `taskHistoryService.createTask(...)` to throw `DataAccessResourceFailureException` and asserting a subsequent call for the same `TaskType` succeeds instead of throwing `409 CONFLICT`; repeat with `taskExecutor.execute(...)` throwing `RejectedExecutionException`.

---

### `[C11-02]` All 4 Synchronous Cron Tasks Silently Report `COMPLETED` on Failure & Suppress Admin Error Notifications
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C11-QW2`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-api/src/main/java/org/fable/service/task/TaskService.java#L326-L350`, `fable-api/src/main/java/org/fable/model/enums/TaskType.java#L23-L70`, `fable-api/src/main/java/org/fable/task/tasks/LibraryScanTask.java#L39-L57`, `fable-api/src/main/java/org/fable/task/tasks/BookdropPeriodicScanTask.java#L39-L48`, `fable-api/src/main/java/org/fable/task/tasks/DeletedBooksCleanupTask.java#L41-L57`, `fable-api/src/main/java/org/fable/task/tasks/TempFetchedMetadataCleanupTask.java#L42-L59`
* **What the User Actually Sees / Feels:**
  When scheduled library sync, Bookdrop scanning, deleted-books cleanup, or temp-metadata cleanup fails (for instance, due to an offline NAS or DB error), the Task Manager UI still displays a green `COMPLETED ("Task completed successfully")` status and admins get no inbox error alert—so broken background automation goes completely unnoticed until books stop showing up or cleanup stalls.
* **Speed / Usability / Access Tradeoff:**
  **Zero cost.** Inspecting `response.getStatus()` in `runSync()` and propagating per-library errors in `LibraryScanTask` has zero impact on task speed, startup time, or normal UI cleanliness; notifications only fire when a real failure occurs.
* **Evidence & Failure Mechanism:**
  All four synchronous cron-capable tasks (`CLEANUP_DELETED_BOOKS`, `SYNC_LIBRARY_FILES`, `BOOKDROP_PERIODIC_SCANNING`, `CLEANUP_TEMP_METADATA` — all `async = false`, `cronSupported = true` in `TaskType.java:23-70`) catch `Exception` internally and return a `TaskCreateResponse` with `status(TaskStatus.FAILED)` instead of throwing:
  * `DeletedBooksCleanupTask.java:53-56` → catches `Exception`, sets `builder.status(TaskStatus.FAILED)`.
  * `BookdropPeriodicScanTask.java:43-46` → catches `Exception`, sets `builder.status(TaskStatus.FAILED)`.
  * `TempFetchedMetadataCleanupTask.java:55-58` → catches `Exception`, sets `builder.status(TaskStatus.FAILED)`.
  * `LibraryScanTask.java:41-55` → catches per-library `Exception` *and still sets `builder.status(TaskStatus.COMPLETED)`* even if every single library failed to scan; only outer exceptions set `TaskStatus.FAILED`.

  Then, in `TaskService.runSync()` (`TaskService.java:328-337`):
  ```java
  TaskCreateResponse response = executeTask(request);
  response.setTaskId(taskId);
  taskHistoryService.updateTaskStatus(taskId, TaskStatus.COMPLETED, "Task completed successfully");
  if (request.isTriggeredByCron()) {
      sendCronNotification(taskType, user, true, null, response.getItemsAffected());
  }
  return response;
  ```
  Unlike `executeAsyncTask()` (`TaskService.java:303-310`), `runSync()` **never inspects `response.getStatus()`**. It unconditionally overwrites `task_history` with `TaskStatus.COMPLETED` ("Task completed successfully") and calls `sendCronNotification(..., success = true, ...)` (which skips admin notification). Furthermore, if `response` is `null`, line 332 throws a `NullPointerException`.
* **User / Live-App Impact:**
  When scheduled library sync, Bookdrop periodic scanning, deleted-books cleanup, or temp metadata cleanup fails (e.g., NAS disconnect, DB error, permission error), the Task Manager UI shows a green `COMPLETED ("Task completed successfully")` status and admins receive zero error notifications in the inbox.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Mirror `executeAsyncTask()` in `TaskService.runSync()`: inspect `response != null ? response.getStatus() : null`; when `TaskStatus.FAILED`, call `taskHistoryService.updateTaskError(...)` and `sendCronNotification(taskType, user, false, ...)`; when `TaskStatus.CANCELLED`, record `CANCELLED`. In `LibraryScanTask`, track per-library failures and return `TaskStatus.FAILED` (with failure summary) if any library scan fails. Also include a meaningful error message on `TaskCreateResponse` when tasks catch exceptions so `task_history.error_details` isn't generic `"Task finished with errors"`.
* **Regression & Side-Effect Check:**
  Check `TaskController.startTask()` (`TaskController.java:41-47`) — it returns `200 OK` with the `TaskCreateResponse` body; callers checking `response.status` already expect `FAILED`/`COMPLETED`. No DB migration needed.
* **Suggested Verification:**
  Unit test `TaskService.runSync()` with a mock `Task` returning `TaskStatus.FAILED`, verifying `taskHistoryService.updateTaskError(...)` and `sendCronNotification(..., false, ...)` are invoked and `updateTaskStatus(..., COMPLETED, ...)` is not.

---

### `[C11-03]` `migrations-check.yml` Defeats Flyway Checksum Validation, Runs Against Wrong MariaDB/Flyway Versions & Skips Direct `develop` Pushes
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C11-QW6`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:** `.github/workflows/migrations-check.yml#L55`, `#L74-L110`; `.github/workflows/develop-pipeline.yml#L12-L17`; `fable-api/build.gradle#L75`; `fable-api/src/main/java/org/fable/config/FlywayConfig.java#L12-L21`
* **What the User Actually Sees / Feels:**
  Invisible during normal daily use, but surfaces sharply during version upgrades: a bad or edited Flyway migration can slip past CI and fail on a live MariaDB 11.4 instance, and silent `flyway.repair()` can mask a half-applied DDL failure and retry non-transactional `ALTER TABLE` statements instead of stopping cleanly for operator intervention.
* **Speed / Usability / Access Tradeoff:**
  **CI time & legacy-upgrade migration tradeoff.** Fixing `migrations-check.yml` adds no app runtime cost (only modest CI job duration when direct `develop` pushes actually touch migration files). However, turning off automatic `flyway.repair()` in `FlywayConfig.java` trades away automatic self-healing for legacy Booklore-to-Fable instances with historical checksum drift—requiring a manual repair or setting an opt-in env var (`FABLE_FLYWAY_AUTO_REPAIR=true`) once during upgrade. Keeping auto-repair opt-in (or restricted strictly to checksum mismatches with loud `WARN` logging, never `FAILED` rows) is the safest sweet spot.
* **Evidence & Failure Mechanism:**
  Four compounding gaps weaken DB migration safety across CI and runtime:
  1. **Historical migration edits bypass checksum validation (`migrations-check.yml:74-83`):** The step `"Filter Out New and Modified Migrations from Base Branch"` runs `git diff --name-only ...` (which lists *both* `A` added and `M` modified files) and executes `rm -f "$file"` on the base checkout before applying base migrations. If a PR accidentally modifies an already-shipped migration (e.g., `V100__*.sql`), CI deletes `V100` from base, skips it during base migrate, and applies the edited `V100` on head — passing cleanly instead of failing with a Flyway checksum mismatch!
  2. **Silent runtime `flyway.repair()` (`FlywayConfig.java:15-19`):** On *any* `FlywayValidateException`, `FlywayConfig` silently invokes `flyway.repair(); flyway.migrate();` without even logging a `WARN`/`ERROR`. Because MariaDB DDL statements (`ALTER TABLE`, `CREATE TABLE`) perform implicit commits and are non-transactional, auto-repairing a failed migration deletes its failed record from `flyway_schema_history` and re-runs partially-applied DDL from scratch.
  3. **Version mismatch between CI and production:** `migrations-check.yml:55` tests against `mariadb:10.6` (using `mysqladmin ping`) and `flyway/flyway:11.19.0-alpine` (lines 88, 104), whereas Fable production/dev runs `mariadb:11.4` (`dev.docker-compose.yml:34`, `example-docker/docker-compose.yml:40`) and `org.flywaydb:flyway-mysql:12.9.0` (`fable-api/build.gradle:75`).
  4. **Skipped on `develop` pushes (`develop-pipeline.yml:15-16`):** `develop-pipeline.yml` hardcodes `base_ref: 'develop'` and `head_ref: ${{ github.ref }}`. On a direct push to `develop`, `git diff develop...refs/heads/develop` is always empty, so `has_migrations` is always `false`.
* **User / Live-App Impact:**
  A modified historical migration or a MariaDB 11.4 / Flyway 12 incompatibility can pass CI undetected and fail or corrupt schema on live self-hosted instances during upgrade.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `migrations-check.yml`, fail immediately if `git diff --diff-filter=MD --name-only "$base...$head" -- fable-api/src/main/resources/db/migration/V*.sql` is non-empty (historical migrations must be immutable; only remove `--diff-filter=A` newly added files from base — which don't exist in base anyway, making the whole delete step unnecessary!).
  2. Upgrade `migrations-check.yml` service image to `mariadb:11.4` (with `mariadb-admin ping`) and Flyway CLI image to `flyway/flyway:12` (matching `build.gradle`'s `12.9.0`).
  3. In `develop-pipeline.yml`, pass `base_ref: ${{ github.event_name == 'pull_request' && github.event.pull_request.base.sha || github.event.before }}`.
  4. In `FlywayConfig.java`, at minimum log a loud `WARN` with full validation details before calling `repair()`, and gate auto-repair behind an opt-in env var (`FABLE_FLYWAY_AUTO_REPAIR`, default `false` once legacy migrations stabilize) so partial DDL crashes aren't blindly re-run.
* **Regression & Side-Effect Check:**
  Check whether existing Booklore-to-Fable upgraded instances still rely on `flyway.repair()` for historical checksum drift; if so, keep it opt-out or restrict auto-repair to checksum mismatches only (not `FAILED` migration states).
* **Suggested Verification:**
  Open a test PR that edits a comment in an old `V*.sql` file and confirm `migrations-check.yml` fails; open a test PR adding a new `V*.sql` file and confirm it passes against `mariadb:11.4`.

---

### `[C11-04]` `tag-pipeline.yml` `workflow_dispatch` Builds Wrong Branch Under Version Tag & `stable-release.yml` Push Never Triggers `master-pipeline.yml`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C11-QW7`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `.github/workflows/tag-pipeline.yml#L44-L47`, `#L111-L112`, `#L180-L228`; `.github/workflows/stable-release.yml#L41-L48`; `.github/workflows/master-pipeline.yml#L3-L7`
* **What the User Actually Sees / Feels:**
  Self-hosters pulling a re-published version tag (or `:latest`) after a manual `workflow_dispatch` rebuild silently get unreleased `develop` code instead of the tagged release; and after a maintainer runs the `Stable Release` workflow, the `:stable` Docker tag stays stuck on the old version because `master-pipeline.yml` never fires.
* **Speed / Usability / Access Tradeoff:**
  **Zero cost.** Passing the explicit tag `ref:` to `actions/checkout` and explicitly triggering `master-pipeline.yml` from `stable-release.yml` adds no runtime, startup, or normal CI overhead—it only guarantees release workflows build the exact commit requested.
* **Evidence & Failure Mechanism:**
  1. **`tag-pipeline.yml` wrong-commit publish on `workflow_dispatch`:** When manually triggered via `workflow_dispatch` with `inputs.tag` (e.g., `v4.17.3` to re-publish an older tag), `actions/checkout` in `get-base-ref` (line 23), `backend-tests` (line 45), `frontend-tests` (line 112), and `build-and-push` (line 180) omits `ref:`. GitHub Actions therefore checks out the branch where the workflow was dispatched (e.g., `develop` HEAD) instead of `refs/tags/${{ inputs.tag }}`. Then `Resolve Image Tag` (`tag-pipeline.yml:191-214`) labels that build as `ghcr.io/opensourcefan/fable:${inputs.tag}` **and** `ghcr.io/opensourcefan/fable:latest` and pushes it to GHCR!
  2. **`stable-release.yml` fails to trigger `master-pipeline.yml`:** `stable-release.yml:22-48` checks out `master` with the default `GITHUB_TOKEN`, merges `origin/develop`, pushes `origin master`, and force-pushes the `stable` tag. By GitHub Actions design, pushes made with `GITHUB_TOKEN` **do not trigger** downstream `on: push` workflows — meaning `master-pipeline.yml` never runs automatically after `stable-release.yml` finishes, leaving the `stable` git tag moved without building/pushing the `:stable` Docker image or creating the release draft.
* **User / Live-App Impact:**
  Rebuilding a historical tag via `workflow_dispatch` silently overwrites that versioned Docker tag (and `:latest`) with unrelated `develop` code. Running the `Stable Release` workflow updates git without publishing the matching `:stable` container image.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. In `tag-pipeline.yml`, pass `ref: ${{ github.event_name == 'workflow_dispatch' && format('refs/tags/{0}', inputs.tag) || github.ref }}` to every `actions/checkout` step (and fail if the tag doesn't exist), and avoid overwriting `:latest` when rebuilding an older tag unless an explicit boolean input (`push_latest`) is enabled.
  2. In `stable-release.yml`, either trigger `master-pipeline.yml` via `workflow_call` / `gh workflow run` (adding `workflow_dispatch` to `master-pipeline.yml`), or use a dedicated GitHub App / fine-grained PAT token for the push.
* **Regression & Side-Effect Check:**
  Ensure `tag-pipeline.yml` `get-base-ref` and `Detect AI image path changes` also operate on the checked-out tag ref rather than `github.sha` (which on `workflow_dispatch` is the branch commit, not the tag commit — line 240 uses `HEAD="${{ github.sha }}"` instead of `$(git rev-parse HEAD)`!).
* **Suggested Verification:**
  Dry-run `workflow_dispatch` on a non-push test branch or inspect `git rev-parse HEAD` vs `git rev-parse refs/tags/<tag>` in job logs.

---

### `[C11-05]` `Dockerfile` `HEALTHCHECK` Always Fails on Default Runtime (Unexpanded `ARG FABLE_PORT`), `Dockerfile.ci` Omits `HEALTHCHECK` & `--enable-native-access`, and `/api/v1/healthcheck` Ignores DB State
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C11-QW3`, `C11-QW10`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `Dockerfile#L63-L80`, `Dockerfile.ci#L20-L35`, `fable-api/src/main/java/org/fable/controller/HealthcheckController.java#L24-L35`
* **What the User Actually Sees / Feels:**
  Self-hosters who build locally see `docker ps` perpetually report `(unhealthy)` even though the app is working; users pulling GHCR production images get no container health status at all (plus JDK 25 native-access warnings); and if MariaDB goes down, monitoring/Portainer still shows Fable as `"UP"` while every page in the UI fails.
* **Speed / Usability / Access Tradeoff:**
  **Zero cost.** Bridging `ENV FABLE_PORT`, syncing `Dockerfile.ci`, and running a lightweight `SELECT 1` once every 30s adds <1 ms of DB work per probe and zero startup or UX penalty. (Only note: if an operator uses an auto-restart watchdog like Autoheal, DB outages will now accurately mark Fable `unhealthy`, so pair with `C11-09`'s startup grace period.)
* **Evidence & Failure Mechanism:**
  1. **Broken `HEALTHCHECK` in `Dockerfile:74-79`:**
     ```dockerfile
     ARG FABLE_PORT=6060
     EXPOSE ${FABLE_PORT}
     HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
         CMD wget -qO- http://localhost:${FABLE_PORT}/api/v1/healthcheck || exit 1
     ```
     Per Docker's Dockerfile specification, `HEALTHCHECK` does **not** perform build-time variable replacement; the command is stored verbatim as `CMD-SHELL` and evaluated by `/bin/sh` at runtime. Because `FABLE_PORT` is declared only as `ARG` (never bridged to `ENV`), `$FABLE_PORT` is unset in the running container by default, evaluating to `http://localhost:/api/v1/healthcheck` → `wget` exits non-zero on every probe → container is permanently marked `unhealthy` unless the user explicitly passes `-e FABLE_PORT=6060` or overrides `healthcheck:` in compose.
  2. **Production `Dockerfile.ci` drift (`Dockerfile.ci:20-35`):** All three CI workflows (`develop-pipeline.yml:338`, `master-pipeline.yml:380`, `tag-pipeline.yml:347`) build and publish `Dockerfile.ci`, which:
     * Completely omits `HEALTHCHECK` (so `docker run` / Portainer / Unraid / K8s deployments without custom compose healthchecks have no built-in health probe).
     * Omits `--enable-native-access=ALL-UNNAMED` from `JAVA_TOOL_OPTIONS` (present in `Dockerfile:63` and `build.gradle:165,170`), triggering JDK 25 restricted native access warnings/failures for native libraries (e.g., WebP ImageIO / JNI).
     * Omits `mkdir -p /bookdrop /opt/fable-rar` (present in `Dockerfile:67`; `/opt/fable-rar` is missing when not bind-mounted).
  3. **Shallow `/api/v1/healthcheck` (`HealthcheckController.java:24-35`):** `getPing()` returns a static `200 OK` JSON `"UP"` payload without verifying MariaDB connectivity or Hikari pool health. If MariaDB crashes, restarts, or becomes unreachable, Fable continues reporting `"status": "UP"` to Docker/Kubernetes.
* **User / Live-App Impact:**
  Locally built Docker containers are stuck `unhealthy` out of the box; GHCR production images lack a default healthcheck and JDK 25 native-access flag; and orchestrators cannot detect DB disconnects via `/api/v1/healthcheck`.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add `ENV FABLE_PORT=${FABLE_PORT}` (and use `${FABLE_PORT:-6060}` in `HEALTHCHECK CMD`) in both `Dockerfile` and `Dockerfile.ci`.
  2. Synchronize `JAVA_TOOL_OPTIONS`, `mkdir -p /bookdrop /opt/fable-rar`, and `HEALTHCHECK` across `Dockerfile` and `Dockerfile.ci` (consider `wget -q --spider http://127.0.0.1:${FABLE_PORT:-6060}/api/v1/healthcheck || exit 1`).
  3. Inject `DataSource` (or `JdbcTemplate` with a short 2s query timeout) into `HealthcheckController` to run `SELECT 1` (or expose Spring Actuator `/actuator/health/readiness` and point healthcheck there), returning `503 Service Unavailable` when the database is unreachable.
* **Regression & Side-Effect Check:**
  Confirm `HealthcheckController` remains unauthenticated in `SecurityConfig.java:57` (`/api/v1/healthcheck/**`) and does not leak DB error stack traces/credentials in the `503` response body.
* **Suggested Verification:**
  Build both `Dockerfile` and `Dockerfile.ci`, inspect `docker inspect --format='{{json .Config.Healthcheck}}'`, run without `-e FABLE_PORT` and confirm `healthy`; pause the MariaDB container and verify `/api/v1/healthcheck` returns `503`.

---

### `[C11-06]` Startup Orphan-Recovery Race, Unrecovered `ACCEPTED` Tasks, Missing `completedAt` on `CANCELLED`, and Destructive On-Demand Temp-Metadata Cleanup
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C11-QW5`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-api/src/main/java/org/fable/config/TaskSchedulerConfig.java#L19-L24`, `fable-api/src/main/java/org/fable/service/task/TaskHistoryService.java#L84-L90`, `#L108-L110`, `fable-api/src/main/java/org/fable/task/tasks/TempFetchedMetadataCleanupTask.java#L46-L50`
* **What the User Actually Sees / Feels:**
  Right after a container restart, a newly launched cron job can abruptly show up as `CANCELLED ("Server restarted during task execution")`, tasks interrupted during startup stay stuck in `ACCEPTED` forever without a completion time, and running "Cleanup Temporary Metadata" manually deletes in-progress batch metadata fetches and unreviewed proposals out from under active users.
* **Speed / Usability / Access Tradeoff:**
  **Zero cost.** Swapping two startup calls, including `ACCEPTED` in orphan recovery, populating `completedAt` on `CANCELLED`, and skipping active/unreviewed jobs during manual cleanup adds zero startup latency, zero clicks, and zero runtime overhead.
* **Evidence & Failure Mechanism:**
  1. **Inverted startup order (`TaskSchedulerConfig.java:20-24`):**
     ```java
     taskService.initializeScheduledTasks();
     taskService.recoverOrphanedTasks();
     ```
     Scheduled cron triggers are armed *before* orphaned tasks are swept. If a cron job fires immediately on startup (e.g., on an every-minute or every-5-minute boundary) and transitions to `IN_PROGRESS`, `recoverOrphanedTasks()` runs milliseconds later and erroneously marks that brand-new running task as `CANCELLED ("Server restarted during task execution")`.
  2. **Missed `ACCEPTED` orphans (`TaskHistoryService.java:108-110`):**
     `getOrphanedInProgressTasks()` queries only `findByStatus(TaskStatus.IN_PROGRESS)`. If the server crashes/restarts in the window between `taskHistoryService.createTask(...)` (`TaskStatus.ACCEPTED`, line 33) and `executeAsyncTask()` setting `IN_PROGRESS`, that row stays `ACCEPTED` forever.
  3. **Null `completedAt` on `CANCELLED` (`TaskHistoryService.java:84-90`):**
     `updateTaskStatus()` only sets `completedAt` when `status == COMPLETED || status == FAILED`. Cancelled and restart-recovered tasks never receive a `completedAt` timestamp.
  4. **Destructive on-demand cleanup (`TempFetchedMetadataCleanupTask.java:46-50`):**
     When triggered manually (`!request.isTriggeredByCron()`), `execute()` calls `metadataFetchJobRepository.deleteAllRecords()` (`DELETE FROM MetadataFetchJobEntity`), deleting **all** rows including actively `IN_PROGRESS` metadata/ISBN batch jobs and completed jobs with pending `FETCHED` proposals still awaiting user review.
* **User / Live-App Impact:**
  Live cron jobs at boot can be falsely marked cancelled; tasks interrupted right after enqueueing remain stuck as `ACCEPTED` in history; and running "Cleanup Temporary Metadata" manually wipes active/unreviewed metadata jobs out from under users.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Swap the two lines in `TaskSchedulerConfig.initializeScheduledTasks()` so `recoverOrphanedTasks()` runs strictly *before* `initializeScheduledTasks()`.
  2. Query `findByStatusIn(List.of(TaskStatus.ACCEPTED, TaskStatus.IN_PROGRESS))` in `getOrphanedInProgressTasks()`.
  3. Set `task.setCompletedAt(LocalDateTime.now())` when `status == TaskStatus.CANCELLED` in `TaskHistoryService.updateTaskStatus()`.
  4. Change `TempFetchedMetadataCleanupTask` on-demand deletion to exclude `MetadataFetchTaskStatus.IN_PROGRESS` jobs (and warn or preserve jobs with unreviewed `FETCHED` proposals unless explicitly forced).
* **Regression & Side-Effect Check:**
  Verify UI Task Manager renders `CANCELLED` tasks cleanly when `completedAt` is populated. No Flyway migration needed.
* **Suggested Verification:**
  Unit tests verifying startup invocation order (`InOrder` mock on `TaskService`), `ACCEPTED` orphan recovery, `completedAt != null` on `CANCELLED`, and `TempFetchedMetadataCleanupTask` preserving `IN_PROGRESS` `MetadataFetchJobEntity` rows.

---

### `[C11-07]` AI Sidecar Container & Startup Script Defects: `HF_HOME` Path Split, Destructive `AUTO_CLEANUP_MODELS`, Dead Seed Logic, Unbounded Ollama Log & Root Execution
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C11-QW9`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:** `dev.docker-compose.yml#L78,L107`, `docker/ai-panel/Dockerfile#L5,L25-L36`, `docker/ai-panel/requirements.txt#L10`, `docker/ai-search/Dockerfile#L6-L35`, `docker/ai-search/start.sh#L5-L42`, `docker/ai-search/requirements.txt#L13`
* **What the User Actually Sees / Feels:**
  Operators using the AI Search sidecar with `AUTO_CLEANUP_MODELS=true` watch multi-GB Ollama models get deleted and re-downloaded on every single container restart (stalling AI search startup for minutes); long-running hosts slowly accumulate an unrotated `/var/log/ollama.log` inside Docker's overlay filesystem; and host `./data/ai-*` folders end up cluttered with `root`-owned files that can't be edited/cleaned without `sudo`.
* **Speed / Usability / Access Tradeoff:**
  **One-time host migration / permission tradeoff.** Fixing `AUTO_CLEANUP_MODELS` tag comparison, routing Ollama logs to stdout, and removing `pytest`/`libtesseract-dev` is pure upside (faster restarts, smaller images). However, switching AI sidecars to run non-root can break existing hosts whose `./data/ai-models` or `./data/ai-search-models` bind-mounts already contain root-owned weights unless the operator runs `chown` once (or the sidecar entrypoint mirrors Fable's `PUID`/`PGID` `su-exec` `chown` pattern); similarly, unifying `HF_HOME=/models/hf` in `dev.docker-compose.yml` can trigger a one-time HF model re-download unless existing `/models/hub` files are moved into `/models/hf`.
* **Evidence & Failure Mechanism:**
  1. **`HF_HOME` discrepancy:** Both `docker/ai-panel/Dockerfile:5` and `docker/ai-search/Dockerfile:6` set `ENV HF_HOME=/models/hf` (and `docker/ai-search/start.sh:5-11` explicitly creates and seeds `/models/hf`), whereas `dev.docker-compose.yml:78,107` overrides `HF_HOME=/models` for both sidecars. This splits HuggingFace caches across `/models` and `/models/hf` and mixes HF cache files directly with `SENTENCE_TRANSFORMERS_HOME=/models` and `/models/ollama`.
  2. **Destructive `AUTO_CLEANUP_MODELS` tag bug (`docker/ai-search/start.sh:21-31`):**
     ```bash
     if [ "$AUTO_CLEANUP_MODELS" = "true" ]; then
         installed_models=$(ollama list | tail -n +2 | awk '{print $1}')
         for model in $installed_models; do
             if [ "$model" != "$LLM_MODEL" ]; then
                 ollama rm "$model" || true
             fi
         done
     fi
     ```
     `ollama list` outputs names with explicit tags (e.g., `qwen2.5:latest` or `llama3.2:latest`). If `LLM_MODEL` is unset/empty OR omits `:latest` (e.g., `LLM_MODEL=llama3.2`), `"$model" != "$LLM_MODEL"` evaluates true for every installed model, causing `start.sh` to **delete the active LLM on every container restart**, then re-download gigabytes on line 36 (`ollama pull "$LLM_MODEL"`).
  3. **Dead embedding seed logic (`docker/ai-search/Dockerfile:9` & `start.sh:5-11`):** `ARG EMBEDDING_MODEL_ID=BAAI/bge-small-en-v1.5` is declared in `Dockerfile` but never used to pre-download a seed into `/app/model-seed/hf`, so `start.sh`'s seed copy (`if [ -d "/app/model-seed/hf" ]`) never runs and the model downloads on first live request.
  4. **Unbounded log & unmonitored Ollama process (`docker/ai-search/start.sh:15,42`):** `ollama serve > /var/log/ollama.log 2>&1 &` writes an unrotated log inside the container's writable overlay layer forever. Because `exec uvicorn` becomes PID 1, if `ollama` crashes later nothing restarts it or marks the container unhealthy, and on container `SIGTERM`, `ollama` is not cleanly terminated before SIGKILL.
  5. **Supply-chain, privilege & bloat issues:**
     * `docker/ai-search/Dockerfile:18` runs `curl -fsSL https://ollama.com/install.sh | sh` (unpinned remote script execution at build time).
     * Both `docker/ai-panel/Dockerfile` and `docker/ai-search/Dockerfile` run as `root` (writing root-owned files into host bind-mounted `./data/ai-models` and `./data/ai-search-models`) and omit `HEALTHCHECK` in the Dockerfiles.
     * `docker/ai-search/Dockerfile:16` installs build headers (`libtesseract-dev`) and `requirements.txt:13` ships `pytest==8.4.2` into the production image; `docker/ai-panel/requirements.txt:10` leaves `huggingface_hub` unpinned and `Dockerfile:25` runs a redundant `pip install huggingface_hub`.
* **User / Live-App Impact:**
  Enabling `AUTO_CLEANUP_MODELS=true` can repeatedly wipe and re-download multi-GB Ollama models on every restart; `/var/log/ollama.log` can exhaust container disk space on long-running hosts; host `./data/ai-*` directories accumulate root-owned files; and sidecar images have no built-in Docker healthcheck.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Change `dev.docker-compose.yml:78,107` to `HF_HOME=/models/hf` to match the Dockerfiles and `start.sh`.
  2. In `docker/ai-search/start.sh`: skip cleanup when `LLM_MODEL` is blank, and normalize tags (`target="${LLM_MODEL}"; [[ "$target" != *:* ]] && target="${target}:latest"`) before comparing.
  3. Stream `ollama serve` logs to stdout/stderr (or cap/rotate) so Docker's log driver manages rotation; add a `HEALTHCHECK` to both AI Dockerfiles; drop `libtesseract-dev` and move `pytest` to `requirements-dev.txt`; pin `huggingface_hub` and pin Ollama to a specific release version/checksum; and support non-root UID/GID (`USER` or `su-exec`).
* **Regression & Side-Effect Check:**
  Existing users with models under `/models` vs `/models/hf`: check if HF cache files exist directly in `/models/hub` before moving, or document volume layout clearly.
* **Suggested Verification:**
  Test `start.sh` cleanup logic with `LLM_MODEL=""`, `LLM_MODEL="llama3.2"`, and `LLM_MODEL="llama3.2:latest"`; inspect `docker inspect` for non-root user and healthcheck on both AI images.

---

### `[C11-08]` `.dockerignore` Still References Legacy `booklore-*` Paths (Massive Build Context Bloat & Local Secrets/Data Sent to Docker Daemon)
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C11-QW4`)
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `.dockerignore#L1-L15`
* **What the User Actually Sees / Feels:**
  Invisible when pulling prebuilt GHCR images, but any developer or self-hoster running `docker build .` waits while gigabytes of `node_modules`, `.venv`, MariaDB data, and local book folders are archived and streamed to the Docker daemon—and minor edits outside the app constantly bust the Docker layer cache.
* **Speed / Usability / Access Tradeoff:**
  **Makes builds strictly faster with zero downside.** Updating `.dockerignore` to match `fable-ui/` and `fable-api/` (while preserving `!fable-api/build/libs/app.jar` for `Dockerfile.ci`) slashes local build context from gigabytes to megabytes and prevents `.env` secrets from entering the Docker daemon context.
* **Evidence & Failure Mechanism:**
  `.dockerignore` lines 7–13 still exclude the pre-rename directories:
  ```gitignore
  booklore-ui/node_modules
  booklore-ui/dist
  booklore-ui/.angular
  booklore-ui/test-results

  booklore-api/build/reports
  booklore-api/build/test-results
  ```
  None of those paths exist anymore (they are `fable-ui/` and `fable-api/`). Worse, the workspace root contains `.env`, `node_modules/`, `.venv/`, `data/`, `books/`, `bookdrop/`, `mariadb/`, `shared/`, `audit/`, and `fable-api/build/` — **every single one of which is tarred up and transferred to the Docker daemon** on `docker build .` (and in CI `Dockerfile.ci` builds, `fable-ui/node_modules` and `fable-api/build/reports` are needlessly streamed into the build context, though note `Dockerfile.ci` specifically needs `fable-api/build/libs/app.jar`).
* **User / Live-App Impact:**
  Local Docker builds stream gigabytes of `node_modules`, `.venv`, MariaDB data, and user book libraries into the Docker build context, severely slowing builds, busting Docker layer caches on `COPY ./fable-ui /angular-app/` (`Dockerfile:12`), and risking leaking `.env` or local data into build stages.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Update `.dockerignore` to exclude `fable-ui/node_modules`, `fable-ui/dist`, `fable-ui/.angular`, `fable-ui/test-results`, `fable-ui/coverage`, `fable-api/build/*` with `!fable-api/build/libs/app.jar` (so `Dockerfile.ci` still finds `app.jar`!), `fable-api/.gradle`, `fable-api/bin`, `.env`, `.env.*`, `node_modules`, `.venv`, `data`, `books`, `bookdrop`, `mariadb`, `shared`, `audit`, `.pytest_cache`, `**/__pycache__`.
* **Regression & Side-Effect Check:**
  Explicitly verify `!fable-api/build/libs/app.jar` works with `Dockerfile.ci` (`COPY fable-api/build/libs/app.jar /app/app.jar`) in CI (`develop-pipeline.yml`, `master-pipeline.yml`, `tag-pipeline.yml`) and with `Dockerfile` (which only copies `fable-api/build.gradle`, `settings.gradle`, `src/`).
* **Suggested Verification:**
  Run `docker buildx build --check .` / measure build context size before and after (`Sending build context to Docker daemon ...`), and confirm `Dockerfile.ci` still sees `fable-api/build/libs/app.jar`.

---

### `[C11-09]` Outage & Restart Recovery Gaps: Zero Startup DB Retry (`initialization-fail-timeout: 1ms`) and Abrupt Background Task Termination on `SIGTERM`
* **Severity:** `P1`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C11-QW8`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:** `fable-api/src/main/resources/application.yaml#L72-L86`, `fable-api/src/main/java/org/fable/config/TaskExecutorConfig.java#L14-L26`, `fable-api/src/main/java/org/fable/service/task/TaskService.java#L45-L426`, `dev.docker-compose.yml#L24-L25`, `example-podman/fable.container#L1-L4`, `example-podman/fable-db.container#L1-L21`
* **What the User Actually Sees / Feels:**
  After a NAS/server power outage or reboot where MariaDB takes 15–45 seconds to finish InnoDB recovery, Fable immediately crashes on boot and enters a Docker restart loop; and during routine container upgrades (`docker compose pull && up -d`), running metadata-flush or tagging tasks are hard-killed mid-write by `SIGKILL` instead of stopping cleanly at their next safe checkpoint.
* **Speed / Usability / Access Tradeoff:**
  **Startup error-latency & shutdown-duration tradeoff.** Setting Hikari `initialization-fail-timeout: 60000` lets Fable calmly wait out slow MariaDB recovery on reboot, **at the cost of waiting up to 60 seconds before failing fast** when an operator genuinely misconfigures DB credentials or hostnames. Likewise, adding `taskTerminationTimeout(15s)` + cooperative `@PreDestroy` cancellation + `stop_grace_period: 30s` protects in-flight file/metadata writes, **at the cost of making `docker stop` / upgrades take up to 15–30s longer** if a background job is running (zero delay when idle).
* **Evidence & Failure Mechanism:**
  1. **Immediate startup crash on slow MariaDB boot (`application.yaml:76-86`):** `spring.datasource.hikari` sets `connection-timeout: 10000`, `max-lifetime: 580000`, `minimum-idle: 5`, etc., but does **not** set `initialization-fail-timeout` (HikariCP defaults to `1` ms). After a NAS/server power outage where MariaDB runs InnoDB crash recovery for 15–45 seconds — or in `dev.docker-compose.yml:24` (`depends_on: [backend_db]` without `condition: service_healthy`) or `example-podman/fable-db.container` (which has no `HealthCmd` at all) — Hikari immediately throws `PoolInitializationException` and crashes the JVM, putting Fable into a container restart loop.
  2. **No cooperative background task shutdown on `SIGTERM` (`TaskExecutorConfig.java:14-26`, `TaskService.java`):** While Spring Boot 4.1.0 defaults `server.shutdown=graceful` for HTTP requests, `TaskExecutorConfig` creates `SimpleAsyncTaskScheduler` with default `taskTerminationTimeout` (`0` — does not wait for active scheduled tasks to finish) and `VirtualThreadTaskExecutor` with no lifecycle drain. Furthermore, `TaskService` has no `@PreDestroy` / `ContextClosedEvent` listener to signal `cancellationManager.cancelTask(taskId)` for running tasks (`MetadataFlushTask` writing files, `RefreshMetadataTask`, `IsbnDiscoveryTask`, `DirectoryTaggingTask`). On `docker stop` (10s default grace period), background tasks keep writing right up until `SIGKILL` kills the JVM mid-operation.
* **User / Live-App Impact:**
  After a host reboot or power outage, Fable crash-loops if MariaDB is slower to recover than Fable; during routine container upgrades (`docker compose pull && up -d`), active metadata/file tasks are killed mid-flight instead of stopping at their next safe checkpoint.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Set `spring.datasource.hikari.initialization-fail-timeout: 60000` (60s startup wait/retry for MariaDB readiness) in `application.yaml`, and add `condition: service_healthy` in `dev.docker-compose.yml:24` plus a `HealthCmd` in `example-podman/fable-db.container`.
  2. In `TaskExecutorConfig.taskScheduler()`, set `scheduler.setTaskTerminationTimeout(Duration.ofSeconds(15))` and configure an `ErrorHandler` that logs uncaught scheduler exceptions clearly.
  3. Add a `@PreDestroy` method in `TaskService` that cancels all active `scheduledTasks` and invokes `cancellationManager.cancelTask(taskId)` for every entry in `runningTasks` so workers exit cleanly at their next checkpoint before `SIGKILL`.
  4. Document `stop_grace_period: 30s` in `example-docker/docker-compose.yml`.
* **Regression & Side-Effect Check:**
  Verify `initialization-fail-timeout: 60000` does not exceed `Dockerfile`'s `HEALTHCHECK --start-period=60s` (bump `--start-period=90s` if needed). Confirm `@PreDestroy` cancellation marks interrupted tasks cleanly without racing with `TaskHistoryService` while the JPA `EntityManagerFactory` is closing (use `ContextClosedEvent` with high precedence rather than late `@PreDestroy` if DB writes are needed).
* **Suggested Verification:**
  Start Fable 15s before starting MariaDB and verify Fable waits cleanly and boots without crashing; send `SIGTERM` while `IsbnDiscoveryTask` or `DirectoryTaggingTask` is running and verify cooperative cancellation logs appear before exit.

---

### `[C11-10]` `LibraryHealthService` NAS Resilience & Concurrency Bugs: Non-Atomic Map Swap, `@PostConstruct` Startup Hang Risk, and Empty Bind-Mount False Positives
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` *(for atomic snapshot swap + moving `init()` off `@PostConstruct`)*
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:** `fable-api/src/main/java/org/fable/service/library/LibraryHealthService.java#L60-L107`
* **What the User Actually Sees / Feels:**
  If a NAS/SMB share is hung when Fable boots, the entire web UI fails to start (it never reaches `/api/v1/healthcheck`); during periodic health refreshes, the UI can briefly receive an empty health map; and if a NAS share silently unmounts beneath a Docker bind-mount leaving an empty `/books` directory, Fable still reports the library as `healthy`.
* **Speed / Usability / Access Tradeoff:**
  **Minor startup-snapshot & empty-folder-detection tradeoff.** Replacing `clear()`+`putAll()` with an `AtomicReference` is pure win with zero cost, and moving `init()` off `@PostConstruct` to async `ApplicationReadyEvent` makes startup faster and immune to hung NAS mounts—at the tiny cost of `getCurrentHealth()` returning an empty initial map for a few milliseconds right after boot. Guarding against empty bind-mounts (flagging a library unhealthy when DB has books but disk has 0 entries) prevents silent-unmount false positives, at the minor operational tradeoff that intentionally emptying an entire library folder on disk without deleting books in the UI would trigger an unhealthy warning rather than auto-deleting library records.
* **Evidence & Failure Mechanism:**
  1. **Non-atomic cache mutation (`LibraryHealthService.java:78-83`):**
     ```java
     previousHealth.clear();
     previousHealth.putAll(result.health());
     previousInaccessiblePaths.clear();
     previousInaccessiblePaths.putAll(result.inaccessiblePaths());
     ```
     `refreshAndBroadcast()` can run from `@Scheduled` or on-demand callers while HTTP requests call `getCurrentHealth()` (`line 91`) / `getInaccessiblePaths()` (`line 95`). Any caller reading between `clear()` and `putAll()` observes an **empty map `{}`**, transiently reporting missing health state to the UI.
  2. **Blocking `@PostConstruct` (`LibraryHealthService.java:60-66`):** `init()` runs `evaluateHealth()` synchronously during Spring bean initialization — hitting both MariaDB and every configured filesystem path. If an NFS/SMB NAS mount is hung at boot, `Files.exists(path)` blocks in uninterruptible sleep and stalls the entire Spring context startup so `/api/v1/healthcheck` never comes up.
  3. **Empty NAS mountpoint false positive (`LibraryHealthService.java:98-107`):** `isPathAccessibleOnDisk()` only checks `Files.exists(path) && Files.isDirectory(path) && Files.isReadable(path)`. When a host NAS share unmounts underneath a Docker bind mount (e.g., `./books:/books`), `/books` often remains an accessible, readable, *empty* directory on the local root filesystem — so `LibraryHealthService` reports `healthy = true` even though the NAS is disconnected.
* **User / Live-App Impact:**
  Brief empty health flickers during health refreshes; full application boot hang if a NAS share is unresponsive at startup; and undetected silent NAS unmounts on bind-mounted directories.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Replace the two mutable `ConcurrentHashMap`s with a single `AtomicReference<HealthEvaluation>` holding immutable maps so readers always see a consistent snapshot.
  2. Move initial evaluation from `@PostConstruct` to an async `ApplicationReadyEvent` task (with per-path timeout warning if a stat call takes >5s) so a slow NAS cannot block Spring Boot startup.
  3. Consider an optional sentinel check (or warning when a previously non-empty library path with books in DB suddenly contains 0 entries) before treating a library path as healthy for destructive sync operations.
* **Regression & Side-Effect Check:**
  Ensure callers of `getCurrentHealth()` immediately after startup handle an empty initial snapshot gracefully (same as before `init()` populates).
* **Suggested Verification:**
  Unit test concurrent `refreshAndBroadcast()` + `getCurrentHealth()` loops asserting `getCurrentHealth()` never returns empty when libraries exist.

---

### `[C11-11]` CI/CD Blind Spots, Broken Test Heap Env Var, Unpinned Privileged Action & Redundant Pipeline Steps
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` (`C11-QW7`, `C11-QW10`)
* **Tradeoff Verdict:** `Tradeoff — Worth Weighing`
* **Location:** `.github/workflows/develop-pipeline.yml#L45,L103,L259-L266`, `.github/workflows/master-pipeline.yml#L59,L117,L325-L333`, `.github/workflows/tag-pipeline.yml#L62,L124,L274-L281`, `.github/workflows/dependabot-auto-merge.yml#L24,L95-L109`, `fable-api/build.gradle#L36-L43,L163-L164`
* **What the User Actually Sees / Feels:**
  Invisible during normal reading, but affects release quality and developer turnaround: broken Python changes in `docker/ai-search` can merge undetected despite 14 existing pytest suites, rapid merges to `develop` can race on `:latest` image pushes, and backend CI tests silently ignore the intended `3g` heap limit.
* **Speed / Usability / Access Tradeoff:**
  **CI pipeline duration vs. release safety tradeoff.** Fixing `FABLE_TEST_MAX_HEAP`, pinning `dependabot/fetch-metadata` to a SHA, adding `concurrency:`, and deduplicating `npm ci` are pure wins that actually *speed up* CI. Adding `ai-search` pytest and security/UI gates (`dependencyCheckAnalyze`, stricter `npm audit`, mobile/overlay audit scripts) adds runner time (~30–60s for Python pytest; minutes for OWASP NVD checks) and can block PRs on upstream CVEs—mitigated by running `ai-search` pytest in parallel with path filters and moving heavy OWASP/`npm audit` scans to a weekly schedule.
* **Evidence & Failure Mechanism:**
  1. **14 Python test files never run in CI:** `docker/ai-search/tests/` contains 14 pytest suites (`test_pipeline.py`, `test_shared_secret.py`, `test_vector_codec.py`, etc.), yet none of the 6 workflows run `pytest` on `docker/ai-search`.
  2. **Ignored test heap env var:** `develop-pipeline.yml:45`, `master-pipeline.yml:59`, and `tag-pipeline.yml:62` all export `FABLE_TEST_MAX_HEAP: 3g`, whereas `fable-api/build.gradle:163-164` still reads `System.getenv('BOOKLORE_TEST_MIN_HEAP')` and `System.getenv('BOOKLORE_TEST_MAX_HEAP')`.
  3. **Unpinned action in `pull_request_target` workflow:** `dependabot-auto-merge.yml:24` uses mutable tag `dependabot/fetch-metadata@v3` inside a `pull_request_target` workflow granted `contents: write` and `pull-requests: write` (every other workflow pins actions to 40-char commit SHAs). Additionally, `curl -s` calls on lines 95, 101, 106 have no `--max-time` timeout.
  4. **Non-enforcing / unwired security & UI gates:** `npm audit --omit=dev ... || true` always passes; OWASP `org.owasp.dependencycheck` (`build.gradle:36-43`) is configured with `failBuildOnCVSS = 9.0` but never executed in CI; `scripts/audit-mobile-styling.sh` and `scripts/audit-overlay-scroll.sh` are never run in CI.
  5. **Missing `concurrency:` & redundant `npm ci`:** `develop-pipeline.yml` lacks a `concurrency:` block (concurrent pushes to `develop` or rapid PR commits race on `:latest` and `:buildcache` pushes), and all three build pipelines run `npm ci` + `npm audit` + `npm ls` twice per run (once in `frontend-tests`, again in `build-and-push`). Also, `develop-pipeline.yml:330` pushes multi-arch `pr-<N>-<sha>` images to GHCR on every internal PR commit with no retention cleanup.
* **User / Live-App Impact:**
  AI Search Python regressions can ship untested; supply-chain exposure from an unpinned action in `pull_request_target`; slower CI feedback loops and wasted runner minutes; and racing `:latest` pushes on rapid merges.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add an `ai-search-tests` job (path-filtered or lightweight Python 3.12 + `pytest`) to `develop-pipeline.yml`, `master-pipeline.yml`, and `tag-pipeline.yml`.
  2. Update `fable-api/build.gradle:163-164` to read `FABLE_TEST_MIN_HEAP` / `FABLE_TEST_MAX_HEAP` (with optional fallback to `BOOKLORE_*`).
  3. Pin `dependabot/fetch-metadata` to its exact 40-char commit SHA and add `--max-time 15` to all `curl` calls in `dependabot-auto-merge.yml`.
  4. Add `concurrency: { group: ${{ github.workflow }}-${{ github.ref }}, cancel-in-progress: ${{ github.event_name == 'pull_request' }} }` to `develop-pipeline.yml`, and consider uploading the built Angular `dist/` or skipping redundant `npm audit`/`npm ls` in `build-and-push`.
  5. Add a scheduled weekly workflow for `./gradlew dependencyCheckAnalyze` and `npm audit --omit=dev --audit-level=high` (non-`|| true` or issue-creating).
* **Regression & Side-Effect Check:**
  Keep `cancel-in-progress: false` on `develop` / `master` / tag pushes so release publishes are never aborted mid-push.
* **Suggested Verification:**
  Run `pytest docker/ai-search/tests` locally and verify CI workflow YAML syntax with `actionlint` or a PR dry run.

---

### `[C11-12]` Deployment Templates & Helper Script Drift: Broken Helm Template, Dead `SWAGGER_ENABLED`, Podman Secret Reuse, Node 22/24 Mismatch & Missing `APP_VERSION` in Local Builds
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` *(for `SWAGGER_ENABLED`, `dev.docker-compose.yml`, `docker-buildx-push.sh`, and `Dockerfile` version injection)*
* **Tradeoff Verdict:** `Worthy Sacrifice / Optional`
* **Location:** `example-chart/templates/deployment.yaml#L39,L66`, `example-chart/values.yaml#L5-L19,L92-L108`, `example-chart/Chart.yaml#L24`, `example-docker/docker-compose.yml#L16`, `example-podman/fable-db.container#L13-L17`, `dev.docker-compose.yml#L55`, `Dockerfile#L11-L13,L32-L34`, `scripts/docker-buildx-push.sh#L22-L27`
* **What the User Actually Sees / Feels:**
  If you run Fable via standard Docker Compose on a home server, you never see the broken Helm chart or Podman Quadlet issues; you only hit this if you try setting `SWAGGER_ENABLED=true` (gets a silent 404), build locally via `Dockerfile`/`docker-buildx-push.sh` (version shows blank or literal `'BUILD_VERSION'`), or deploy on Kubernetes/Podman.
* **Speed / Usability / Access Tradeoff:**
  **Optional maintenance scope.** Zero runtime speed or UX cost if fixed, but repairing and maintaining `example-chart/` (Helm) and `example-podman/` is purely optional if your deployment target is Docker Compose only. Cherry-picking only the Docker/build fixes (`APP_VERSION`, `dev.docker-compose.yml` Node 24, and removing or wiring `SWAGGER_ENABLED`) avoids maintaining unused orchestrator templates.
* **Evidence & Failure Mechanism:**
  1. **Broken Helm chart template (`example-chart/templates/deployment.yaml:39,66`):** References `.Values.mariadb.primary.service.ports.mysql`, which is not defined in `example-chart/values.yaml` (nor in the `cloudpirate` MariaDB chart, unlike Bitnami's chart), causing `helm template` to fail with a nil-pointer evaluation error. Furthermore, `example-chart/values.yaml` uses `mariadb.image.tag: 11.8.3` (instead of `11.4`), stale `Chart.yaml` `appVersion: "4.11.4"`, tiny `dataVolume.size: 100Mi` (quickly exhausted by book covers/cache), no `/bookdrop` volume, `tcpSocket` liveness/readiness probes with no `startupProbe` or `initialDelaySeconds` (Kubernetes can kill Fable during Flyway startup), and default `RollingUpdate` strategy with `ReadWriteOnce` PVCs (deadlocking pod upgrades).
  2. **Dead `SWAGGER_ENABLED` env var (`example-docker/docker-compose.yml:16` vs `application.yaml:109-112`):** `example-docker/docker-compose.yml` documents `SWAGGER_ENABLED=false` as runtime-configurable (`Set to 'true' to allow access`), but `application.yaml` hardcodes `springdoc.api-docs.enabled: false` and `springdoc.swagger-ui.enabled: false` — `SWAGGER_ENABLED` is never referenced anywhere in `fable-api`.
  3. **Podman example hardening (`example-podman/fable-db.container:13-17`):** Reuses the exact same `fable_db_pass` secret for both `MYSQL_ROOT_PASSWORD` and `MYSQL_PASSWORD`, sets `PUID=0`/`PGID=0`, pins older `mariadb:11.4.8` (vs `11.4.12` in `example-docker`), and has no `HealthCmd`.
  4. **Dev Compose Node version drift (`dev.docker-compose.yml:55`):** `ui` uses `node:22-alpine` while `Dockerfile:2` and all CI workflows use `node:24-alpine` (and `backend` has no `unrar` binary).
  5. **Local Docker & `docker-buildx-push.sh` version injection bugs:** `Dockerfile` never replaces `BUILD_VERSION` in `fable-ui/src/environments/environment.prod.ts` (unlike CI workflows), baking literal `'BUILD_VERSION'` into locally built UI bundles; `scripts/docker-buildx-push.sh:22-27` omits `--build-arg APP_VERSION="$VERSION"`, causing `yq eval '.app.version = strenv(APP_VERSION)'` (`Dockerfile:34`) to set `app.version` to `""`.
* **User / Live-App Impact:**
  Kubernetes users cannot render `example-chart`; Docker users setting `SWAGGER_ENABLED=true` get silent 404s; manual `docker-buildx-push.sh` releases ship with blank backend version and literal `'BUILD_VERSION'` UI version.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Fix `application.yaml:109-112` to bind `${SWAGGER_ENABLED:false}` (or remove `SWAGGER_ENABLED` from `example-docker/docker-compose.yml` if Swagger is intentionally permanently disabled).
  2. Update `dev.docker-compose.yml:55` to `node:24-alpine`; pass `--build-arg APP_VERSION="$VERSION" --build-arg APP_REVISION="$(git rev-parse HEAD)"` in `scripts/docker-buildx-push.sh`; default `ARG APP_VERSION=development` in `Dockerfile` and inject it into `environment.prod.ts`.
  3. Repair `example-chart` (`strategy.type: Recreate`, `httpGet: /api/v1/healthcheck` + `startupProbe`, fix MariaDB port reference & `11.4` tag, bump `dataVolume.size: 2Gi`, add optional `/bookdrop` PVC) and separate root/user secrets + add `HealthCmd` in `example-podman`.
* **Regression & Side-Effect Check:**
  Keep `SWAGGER_ENABLED` defaulting to `false` so production security posture does not change.
* **Suggested Verification:**
  Run `helm template test ./example-chart` to confirm clean rendering; run `docker build --build-arg APP_VERSION=v4.17.4-test .` and check `/api/v1/healthcheck` `version` field and UI bundle version.

---

### `[C11-13]` `AppMigrationService` Holds Single Long-Running DB Transaction Across Bulk/Filesystem Migrations & Lacks Startup Listener Ordering
* **Severity:** `P2`
* **Quick Win:** `No`
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-api/src/main/java/org/fable/service/migration/AppMigrationService.java#L20-L35`, `fable-api/src/main/java/org/fable/service/migration/AppMigrationStartup.java#L25-L37`, `fable-api/src/main/java/org/fable/service/migration/migrations/PopulateCoversAndResizeThumbnailsMigration.java#L45-L96`, `fable-api/src/main/java/org/fable/service/migration/migrations/PopulateFileHashesMigration.java#L32-L60`, `fable-api/src/main/java/org/fable/service/library/LibraryService.java#L84-L90`
* **What the User Actually Sees / Feels:**
  Invisible on routine restarts once migrations have already run, but on upgrades that introduce a heavy app migration over a large NAS library, Fable can hit DB lock/connection timeouts and roll back its migration marker after already modifying files on disk—or start file watchers and cron scans while a data migration is still halfway through.
* **Speed / Usability / Access Tradeoff:**
  **Zero runtime/UX cost.** Adding explicit `@Order` annotations and scoping DB transactions to small chunks adds no delay on steady-state restarts (already-completed migrations skip in milliseconds) and makes heavy upgrade migrations faster and far less prone to timeouts or lock contention.
* **Evidence & Failure Mechanism:**
  1. `AppMigrationService.executeMigration()` (`AppMigrationService.java:20`) annotates the entire method `@Transactional`, holding a single Hikari connection and MariaDB transaction open for the full duration of every `Migration.execute()` call.
     * `PopulateCoversAndResizeThumbnailsMigration` decodes and resizes every thumbnail image on disk and recursively deletes `thumbs/` inside an open DB transaction.
     * `PopulateFileHashesMigration` calls `bookRepository.findAll()` (loading the entire library into heap), reads and hashes every book file from disk/NAS, and calls `saveAll(books)` in a single transaction.
     * On large libraries (thousands of books on NAS), this can exceed Hikari's `max-lifetime: 580000ms` or MariaDB's `innodb_lock_wait_timeout` / `wait_timeout`, rolling back the DB record (`app_migration`) while leaving filesystem changes half-applied.
  2. All three `ApplicationReadyEvent` listeners (`AppMigrationStartup.runMigrationsOnce()`, `TaskSchedulerConfig.initializeScheduledTasks()`, and `LibraryService.initializeMonitoring()`) have **no `@Order` annotation**, so execution order is nondeterministic — file watchers and cron tasks can start scanning/mutating books *before* app data migrations complete.
* **User / Live-App Impact:**
  Upgrading large self-hosted libraries when new app migrations are added risks transaction timeouts, partial disk state, and race conditions between file watchers/crons and startup migrations.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add explicit `@Order` annotations across the 3 `ApplicationReadyEvent` listeners: `AppMigrationStartup` (`@Order(10)`), `LibraryService.initializeMonitoring` (`@Order(20)`), `TaskSchedulerConfig.initializeScheduledTasks` (`@Order(30)`).
  2. Move `@Transactional` out of `AppMigrationService.executeMigration()` so each migration manages small chunked transactions (or filesystem work runs outside DB transactions) and `AppMigrationService` only opens a short transaction to check/record `AppMigrationEntity` completion.
* **Regression & Side-Effect Check:**
  Review each of the 10 existing `Migration` implementations to ensure any that rely on an active Hibernate session for lazy-loaded associations (like `MigrateProgressToFileProgressMigration` — which already has `@Transactional` — and `PopulateMissingFileSizesMigration` / `PopulateFileHashesMigration`) explicitly keep their own transaction or batch via `TransactionTemplate`.
* **Suggested Verification:**
  Integration test verifying `@Order` execution sequence on `ApplicationReadyEvent` and verifying a migration failure does not record `AppMigrationEntity`.

---

### `[C11-14]` Unbounded `task_history` Growth, Missing `cron_expression` Guard in `TaskCronService`, Uncancellable `O(N^2)` `BookRecommendationUpdaterTask`, and Redundant DB Lookup in `rescheduleTask()`
* **Severity:** `P2`
* **Quick Win:** `Yes (⚡ QUICK WIN)` *(for `TaskCronService` guard, `BookRecommendationUpdaterTask` cancellation & zero-check, and `rescheduleTask` cleanup)*
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-api/src/main/java/org/fable/repository/TaskHistoryRepository.java#L16-L26`, `fable-api/src/main/java/org/fable/service/task/TaskCronService.java#L44-L66`, `fable-api/src/main/java/org/fable/model/entity/TaskCronConfigurationEntity.java#L25-L26`, `fable-api/src/main/java/org/fable/task/tasks/BookRecommendationUpdaterTask.java#L65-L163`, `fable-api/src/main/java/org/fable/service/task/TaskService.java#L140-L143`
* **What the User Actually Sees / Feels:**
  Over months of frequent cron runs, the Task Manager gradually slows down as `task_history` grows without bound; toggling a cron notification switch before setting a cron expression throws a `500` server error; and clicking "Cancel" on a heavy recommendation-update job fails to stop it while it continues pegging CPU.
* **Speed / Usability / Access Tradeoff:**
  **Zero speed/UX cost (makes the app faster and more responsive).** Validating `cron_expression`, honoring cancellation mid-loop, and deleting the duplicate `rescheduleTask()` DB call have zero downside; pruning `task_history` keeps the DB lean and `GET /api/v1/tasks/last` fast indefinitely (only discarding raw run logs older than 90 days / latest 100 runs per task type).
* **Evidence & Failure Mechanism:**
  1. **Unbounded `task_history` table (`TaskHistoryRepository.java`, `TaskHistoryService.java`):** Every scheduled run (e.g., Bookdrop or Library Sync running every 5–15 minutes → 35,000–105,000 rows/year) appends rows to `task_history` (and `audit_log`) with no retention cleanup. `findLatestTaskForEachType()` runs a correlated subquery (`WHERE t.createdAt = (SELECT MAX(t2.createdAt) FROM TaskHistoryEntity t2 WHERE t2.type = t.type)`) whose cost grows continuously with table size.
  2. **`cron_expression` NOT NULL crash (`TaskCronService.java:47-63`):** `patchCronConfig()` constructs a new `TaskCronConfigurationEntity` with `cronExpression = null` when no config row exists yet. If a client patches `notificationsEnabled` or `enabled` without providing `cronExpression`, `repository.save(config)` violates `@Column(name = "cron_expression", nullable = false)` (`TaskCronConfigurationEntity.java:25`), returning a `500` `DataIntegrityViolationException`.
  3. **Uncancellable `O(N^2)` loop & division-by-zero edge case (`BookRecommendationUpdaterTask.java:65-163`):** `BookRecommendationUpdaterTask` never injects or checks `TaskCancellationManager`, so cancelling an active recommendation job in the UI leaves it pegging CPU through the entire `O(N^2)` pairwise cosine similarity computation. Also, line 105 (`5 + (int) (embeddingProgress * 30L / totalBooks)`) divides by `totalBooks` without guarding `Math.max(1, totalBooks)` (will throw `ArithmeticException: / by zero` if `countAllNonDeleted()` returned `0` and a book was ingested before the batch loop fetched it).
  4. **Redundant DB query (`TaskService.java:142-143`):** `rescheduleTask()` calls `taskCronService.getCronConfigOrDefault(taskType);` twice consecutively, discarding the first return value.
* **User / Live-App Impact:**
  Gradual Task Manager slowdown and DB bloat on long-running instances; `500` error when toggling cron notification settings before setting a schedule; and inability to abort CPU-heavy recommendation updates on large libraries.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  1. Add a lightweight daily `@Scheduled` cleanup (or extend cleanup) retaining e.g. the latest 100 rows per `TaskType` or rows newer than 90 days in `task_history`.
  2. In `TaskCronService.patchCronConfig()`, validate `if (config.getCronExpression() == null) throw APIException("Cron expression is required", HttpStatus.BAD_REQUEST)` before `save()`.
  3. Inject `TaskCancellationManager` into `BookRecommendationUpdaterTask`, check `isTaskCancelled(taskId)` inside both the batch loop and outer similarity loop (returning `TaskStatus.CANCELLED`), and guard `totalBooks` with `Math.max(1, totalBooks)`.
  4. Delete duplicate line `TaskService.java:142`.
* **Regression & Side-Effect Check:**
  Keep at least the latest row per `TaskType` when pruning `task_history` so `GET /api/v1/tasks/last` never loses "last run" timestamps for infrequent tasks.
* **Suggested Verification:**
  Unit tests for `TaskCronService.patchCronConfig()` without `cronExpression` expecting `400`, and `BookRecommendationUpdaterTask` cancellation mid-loop.

---

### `[C11-15]` Dependency Hygiene, Dead Configuration & Build Drift (`build.gradle`, `package.json`, `application.yaml`)
* **Severity:** `P3`
* **Quick Win:** `Yes (⚡ QUICK WIN)`
* **Tradeoff Verdict:** `Pure Win`
* **Location:** `fable-api/build.gradle#L22-L32,L63,L149`, `fable-ui/package.json#L25,L38`, `fable-api/src/main/resources/application.yaml#L24,L33,L37,L121-L123`, `scripts/notify-discord.sh#L14-L17`
* **What the User Actually Sees / Feels:**
  Invisible in everyday use, except that self-hosters enabling remote/proxy auth without `REMOTE_AUTH_ADMIN_GROUP` set could hit unexpected literal-string matching (`"${REMOTE_AUTH_ADMIN_GROUP}"`), and developers see slightly noisier builds/audits (`@eslint/js` in prod `dependencies`, deprecated `mockito-inline`, stale Quartz log config).
* **Speed / Usability / Access Tradeoff:**
  **Zero cost.** Cleaning up misplaced dependencies, dead log settings, and missing property defaults has no startup, CI, or UX penalty (and slightly trims production `npm` audit scope); it is simply low-urgency P3 hygiene that can be batched whenever touching build/config files.
* **Evidence & Failure Mechanism:**
  1. **`fable-ui/package.json:25`:** `"@eslint/js": "^10.0.1"` is listed under production `dependencies` instead of `devDependencies` (pulling lint tooling into production `npm audit --omit=dev` and prod installs).
  2. **`fable-api/build.gradle:149`:** Includes `testImplementation "org.mockito:mockito-inline:5.2.0"` — `mockito-inline` was deprecated and merged into `mockito-core` in Mockito 5.0+, creating a redundant older artifact alongside Spring Boot 4's managed Mockito version.
  3. **`fable-api/build.gradle:22-32`:** Adds `--enable-preview` twice (`compileJava`/`compileTestJava` AND `tasks.withType(JavaCompile)`), while neither `Dockerfile` nor `Dockerfile.ci` passes `--enable-preview` to `java` at runtime (safe only as long as no Java 25 preview APIs are actually referenced, but a landmine if one ever is).
  4. **`fable-api/build.gradle:63`:** Includes `spring-boot-starter-actuator` without exposing or wiring any actuator endpoints in `application.yaml` (either leverage it for `C11-05` readiness/health probes or remove it).
  5. **`application.yaml` hygiene:**
     * Line 24: `admin-group: ${REMOTE_AUTH_ADMIN_GROUP}` lacks an empty default (`:`), so when unset it binds the literal string `"${REMOTE_AUTH_ADMIN_GROUP}"` instead of empty/null (checked via `!= null` in `UserProvisioningService.java:202`).
     * Lines 121–123: Configures `logging.level.org.quartz.*` even though Quartz is not a dependency.
     * Lines 33 & 37: Inconsistent default AI sidecar hostnames (`http://app-ai-panel:8080` vs `http://fable-ai-search:8080`, neither matching `dev.docker-compose.yml`'s `ai-panel` / `ai-search`).
  6. **`scripts/notify-discord.sh:14-17`:** Default URL uses lowercase `your_webhook_id` / `your_webhook_token`, while the placeholder warning check on line 17 tests uppercase `YOUR_WEBHOOK_ID` / `YOUR_WEBHOOK_TOKEN` (always false).
* **User / Live-App Impact:**
  Minor build/image bloat, misleading defaults and dead configuration, and latent JDK 25 `--enable-preview` compile/runtime mismatch risk.
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Move `@eslint/js` to `devDependencies`; remove deprecated `mockito-inline:5.2.0`; remove duplicate `--enable-preview` (or remove entirely if no preview features are used); add `:` fallback to `${REMOTE_AUTH_ADMIN_GROUP:}`; remove stale `org.quartz.*` log lines; fix case in `notify-discord.sh:17`.
* **Regression & Side-Effect Check:**
  Run `./gradlew clean test` after removing `mockito-inline` and `--enable-preview` to confirm no tests or main classes rely on preview syntax or Mockito 5.2 internals; run `npm ci && npx ng build --configuration=production && npx ng lint` after moving `@eslint/js`.
* **Suggested Verification:**
  Full Gradle + Angular build and test pass.

---

## 4. Areas Verified Clean (No Issues Found)

* `entrypoint.sh` — Verified root-to-non-root privilege drop via `exec su-exec "$USER_ID:$GROUP_ID" "$@"` so Java runs as PID 1 and receives `SIGTERM` directly; safely creates UID/GID on Alpine, prepares `/books/_users`, and auto-detects optional executable `/opt/fable-rar/rar`.
* `docker/unrar/unrar-amd64` & `docker/unrar/unrar-arm64` — Verified via `file` that both are stripped musl-linked Alpine PIE binaries (`ld-musl-x86_64.so.1` and `ld-musl-aarch64.so.1`) compatible with `eclipse-temurin:25-jre-alpine` + `libstdc++` + `libgcc`.
* `fable-api/src/main/java/org/fable/crons/OidcSessionCleanupService.java` — Uses `@Scheduled(fixedDelay = 24, timeUnit = TimeUnit.HOURS)` (non-overlapping) inside `@Transactional` with clean 7-day revoked / 30-day max-age retention.
* `fable-api/src/main/java/org/fable/service/network/NetworkResilienceService.java`, `NetworkErrorClassifier.java`, `OutboundHttpSupport.java`, `HttpClientConfig.java`, `RestClientConfig.java` — Well-engineered jittered micro-retries, synchronized per-provider circuit breaker, 1s cancellation-polling outage pause loop, explicit connect/read timeouts, and 20 MB bounded download helper.
* `fable-api/src/main/java/org/fable/service/metadata/MetadataTaskService.java#L555-L583` — Verified orphaned `IN_PROGRESS` `MetadataFetchJobEntity` rows are reconciled to `ERROR` on read and synchronized with `task_history`.
* `fable-api/src/main/java/org/fable/task/TaskCancellationManager.java` — Clean `ConcurrentHashMap`-backed cooperative and interruptible cancellation state with proper cleanup via `unregisterWorker()` / `clearCancellation()`.
* `fable-api/src/main/java/org/fable/repository/BookRepository.java#L268-L276` — Confirmed `@Modifying(flushAutomatically = true, clearAutomatically = true)` and `@Transactional` are properly declared on `deleteAllSoftDeleted()` and `deleteSoftDeletedBefore()`.
* `fable-api/src/main/java/org/fable/config/WebSocketConfig.java` — Secure same-origin default when `ALLOWED_ORIGINS` is blank, bounded transport limits (`512 KB` send buffer, `128 KB` max message, `15s` send timeout), and isolated daemon `ws-heartbeat-` scheduler.

---

## 5. Deferred / Out-of-Scope Observations

* **→ Hand off to Chunk 06 (AI Stack):** `docker/ai-search/app.py` and `docker/ai-panel/app.py` runtime request-queueing, model loading memory behavior, and shared-secret enforcement were not audited here beyond their Dockerfiles, `requirements.txt`, and `start.sh`.
* **→ Hand off to Chunk 02 (DB / JPA):** `spring.jpa.open-in-view` is not explicitly disabled in `fable-api/src/main/resources/application.yaml` (defaults to `true` in Spring Boot), and `TaskHistoryRepository.findLatestTaskForEachType()` uses a correlated subquery over `task_history` that would benefit from index/query review alongside `C11-14`.
* **→ Hand off to Chunk 03 (Ingestion / Watchers):** `LibraryWatchService` and `BookdropMonitoringService` recovery behavior when a NAS share remounts after disconnect (whether `WatchService` keys become invalidated and require re-registration) should be cross-checked against `C11-10`.
* **→ Hand off to Chunk 07/10 (Frontend Bundle / Mobile):** `fable-ui/package.json` still ships legacy `ng-lazyload-image` (used in 3 components) and deprecated `@angular/animations` (used in 3 components); evaluate migrating to native `<img loading="lazy">` / CSS animations for Angular 22 readiness.
* **→ Hand off to Chunk 12 (Test Suite Blind Spots):** `TaskService` lock rollback, `runSync()` `FAILED` handling, `TaskSchedulerConfig` startup order, and the 14 unwired `docker/ai-search/tests/` suites should be tracked in the Chunk 12 test blind-spot map.
