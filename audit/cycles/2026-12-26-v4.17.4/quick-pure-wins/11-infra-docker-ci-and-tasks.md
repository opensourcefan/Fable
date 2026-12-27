# Quick Win + Pure Win Filter — Chunk 11: Infrastructure, Docker, CI/CD, Resilience & Tasks

* **Cycle ID:** `2026-12-26-v4.17.4` (`v4.17.4 / 61408234c`)
* **Source Report:** [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md)
* **Included:** `8` findings (`P0: 0 | P1: 6 | P2: 1 | P3: 1`)
* **Filter Criteria:** `Quick Win = Yes (Effort S, Risk Low, Payoff High)` **AND** `Tradeoff Verdict = Pure Win` (zero speed, access, or UX sacrifice; deduplicated).

## Quick Index

| ID | Severity | Title |
| :--- | :---: | :--- |
| `C11-01` | `P1` | `TaskService.initializeTask()` & `runAsync()` Permanently Leak `runningTasks` Lock on Transient DB or Executor Failure |
| `C11-02` | `P1` | All 4 Synchronous Cron Tasks Silently Report `COMPLETED` on Failure & Suppress Admin Error Notifications |
| `C11-04` | `P1` | `tag-pipeline.yml` `workflow_dispatch` Builds Wrong Branch Under Version Tag & `stable-release.yml` Push Never Triggers `master-pipeline.yml` |
| `C11-05` | `P1` | `Dockerfile` `HEALTHCHECK` Always Fails on Default Runtime (Unexpanded `ARG FABLE_PORT`), `Dockerfile.ci` Omits `HEALTHCHECK` & `--enable-native-access`, and `/api/v1/healthcheck` Ignores DB State |
| `C11-06` | `P1` | Startup Orphan-Recovery Race, Unrecovered `ACCEPTED` Tasks, Missing `completedAt` on `CANCELLED`, and Destructive On-Demand Temp-Metadata Cleanup |
| `C11-08` | `P1` | `.dockerignore` Still References Legacy `booklore-*` Paths (Massive Build Context Bloat & Local Secrets/Data Sent to Docker Daemon) |
| `C11-14` | `P2` | Unbounded `task_history` Growth, Missing `cron_expression` Guard in `TaskCronService`, Uncancellable `O(N^2)` `BookRecommendationUpdaterTask`, and Redundant DB Lookup in `rescheduleTask()` |
| `C11-15` | `P3` | Dependency Hygiene, Dead Configuration & Build Drift (`build.gradle`, `package.json`, `application.yaml`) |

---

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

## Excluded From This Chunk (Quick Wins With Tradeoffs / Optional)

* `C11-03` (`P1`, `Tradeoff — Worth Weighing`) — `migrations-check.yml` Defeats Flyway Checksum Validation, Runs Against Wrong MariaDB/Flyway Versions & Skips Direct `develop` Pushes *(see [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md))*
* `C11-07` (`P1`, `Tradeoff — Worth Weighing`) — AI Sidecar Container & Startup Script Defects: `HF_HOME` Path Split, Destructive `AUTO_CLEANUP_MODELS`, Dead Seed Logic, Unbounded Ollama Log & Root Execution *(see [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md))*
* `C11-09` (`P1`, `Tradeoff — Worth Weighing`) — Outage & Restart Recovery Gaps: Zero Startup DB Retry (`initialization-fail-timeout: 1ms`) and Abrupt Background Task Termination on `SIGTERM` *(see [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md))*
* `C11-10` (`P2`, `Tradeoff — Worth Weighing`) — `LibraryHealthService` NAS Resilience & Concurrency Bugs: Non-Atomic Map Swap, `@PostConstruct` Startup Hang Risk, and Empty Bind-Mount False Positives *(see [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md))*
* `C11-11` (`P2`, `Tradeoff — Worth Weighing`) — CI/CD Blind Spots, Broken Test Heap Env Var, Unpinned Privileged Action & Redundant Pipeline Steps *(see [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md))*
* `C11-12` (`P2`, `Worthy Sacrifice / Optional`) — Deployment Templates & Helper Script Drift: Broken Helm Template, Dead `SWAGGER_ENABLED`, Podman Secret Reuse, Node 22/24 Mismatch & Missing `APP_VERSION` in Local Builds *(see [chunk-11-infra-docker-ci-resilience.md](../chunk-11-infra-docker-ci-resilience.md))*
