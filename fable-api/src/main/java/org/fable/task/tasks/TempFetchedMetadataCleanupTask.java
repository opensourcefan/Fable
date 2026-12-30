package org.fable.task.tasks;

import org.fable.exception.ApiError;
import org.fable.model.dto.FableUser;
import org.fable.model.dto.request.TaskCreateRequest;
import org.fable.model.dto.response.TaskCreateResponse;
import org.fable.model.enums.MetadataFetchTaskStatus;
import org.fable.model.enums.TaskType;
import org.fable.model.enums.UserPermission;
import org.fable.repository.MetadataFetchJobRepository;
import org.fable.task.TaskStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@Slf4j
public class TempFetchedMetadataCleanupTask implements Task {

    private final MetadataFetchJobRepository metadataFetchJobRepository;

    @Override
    public void validatePermissions(FableUser user, TaskCreateRequest request) {
        if (!UserPermission.CAN_ACCESS_TASK_MANAGER.isGranted(user.getPermissions())) {
            throw ApiError.PERMISSION_DENIED.createException(UserPermission.CAN_ACCESS_TASK_MANAGER);
        }
    }

    @Override
    @Transactional
    public TaskCreateResponse execute(TaskCreateRequest request) {
        TaskCreateResponse.TaskCreateResponseBuilder builder = TaskCreateResponse.builder()
                .taskId(UUID.randomUUID().toString())
                .taskType(getTaskType());

        long startTime = System.currentTimeMillis();
        log.info("{}: Task started", getTaskType());

        try {
            int deleted;
            if (request.isTriggeredByCron()) {
                Instant cutoff = Instant.now().minus(3, ChronoUnit.DAYS);
                deleted = metadataFetchJobRepository.deleteAllByCompletedAtBefore(cutoff);
                log.info("{}: Removed {} metadata fetch jobs older than {}", getTaskType(), deleted, cutoff);
            } else {
                deleted = metadataFetchJobRepository.deleteAllByStatusNot(MetadataFetchTaskStatus.IN_PROGRESS);
                log.info("{}: Removed {} non-running metadata fetch jobs (on-demand execution)", getTaskType(), deleted);
            }

            builder.status(TaskStatus.COMPLETED)
                    .itemsAffected(deleted);
        } catch (Exception e) {
            log.error("{}: Error cleaning up temp metadata", getTaskType(), e);
            builder.status(TaskStatus.FAILED)
                    .errorMessage(e.getMessage());
        }

        long endTime = System.currentTimeMillis();
        log.info("{}: Task completed. Duration: {} ms", getTaskType(), endTime - startTime);

        return builder.build();
    }

    @Override
    public TaskType getTaskType() {
        return TaskType.CLEANUP_TEMP_METADATA;
    }

    @Override
    public String getMetadata() {
        long count = metadataFetchJobRepository.countAll();
        return "Metadata " + (count != 1 ? "rows" : "row") + " pending cleanup: " + count;
    }
}