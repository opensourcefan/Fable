package org.fable.task.tasks;

import org.fable.exception.ApiError;
import org.fable.model.dto.FableUser;
import org.fable.model.dto.BookRecommendationLite;
import org.fable.model.dto.request.TaskCreateRequest;
import org.fable.model.dto.response.TaskCreateResponse;
import org.fable.model.entity.BookEntity;
import org.fable.model.entity.BookMetadataEntity;
import org.fable.model.enums.TaskType;
import org.fable.model.enums.UserPermission;
import org.fable.model.websocket.TaskProgressPayload;
import org.fable.model.websocket.Topic;
import org.fable.service.NotificationService;
import org.fable.service.book.BookQueryService;
import org.fable.service.recommender.BookVectorService;
import org.fable.task.TaskCancellationManager;
import org.fable.task.TaskStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
@Slf4j
public class BookRecommendationUpdaterTask implements Task {

    private final BookQueryService bookQueryService;
    private final BookVectorService vectorService;
    private final NotificationService notificationService;
    private final TaskCancellationManager cancellationManager;

    private static final int RECOMMENDATION_LIMIT = 25;
    private static final long MIN_NOTIFICATION_INTERVAL_MS = 250;

    @Override
    public void validatePermissions(FableUser user, TaskCreateRequest request) {
        if (!UserPermission.CAN_ACCESS_TASK_MANAGER.isGranted(user.getPermissions())) {
            throw ApiError.PERMISSION_DENIED.createException(UserPermission.CAN_ACCESS_TASK_MANAGER);
        }
    }

    @Override
    public TaskCreateResponse execute(TaskCreateRequest request) {
        TaskCreateResponse.TaskCreateResponseBuilder builder = TaskCreateResponse.builder()
                .taskId(request.getTaskId())
                .taskType(TaskType.UPDATE_BOOK_RECOMMENDATIONS);

        String taskId = builder.build().getTaskId();

        long startTime = System.currentTimeMillis();
        log.info("{}: Task started", getTaskType());

        long lastNotificationTime = 0;

        lastNotificationTime = sendTaskProgressNotification(taskId, 0, "Starting book recommendation update", TaskStatus.IN_PROGRESS, lastNotificationTime, true);

        long totalBooksLong = bookQueryService.countAllNonDeleted();
        int totalBooks = (int) totalBooksLong;
        int safeTotalBooks = Math.max(1, totalBooks);

        lastNotificationTime = sendTaskProgressNotification(taskId, 5, String.format("Found %d books, generating embeddings in batches...", totalBooks), TaskStatus.IN_PROGRESS, lastNotificationTime, false);

        Map<Long, double[]> embeddings = new HashMap<>();
        Map<Long, String> seriesNames = new HashMap<>();
        int BATCH_SIZE = 100;

        int embeddingProgress = 0;
        int batchPage = 0;
        while (true) {
            if (taskId != null && cancellationManager.isTaskCancelled(taskId)) {
                log.info("{}: Cancelled during embedding generation", getTaskType());
                return builder.status(TaskStatus.CANCELLED).build();
            }
            List<BookEntity> batch = bookQueryService.getAllFullBookEntitiesBatch(
                    PageRequest.of(batchPage, BATCH_SIZE));
            if (batch.isEmpty()) break;

            for (BookEntity book : batch) {
                double[] embedding = vectorService.generateEmbedding(book);
                embeddings.put(book.getId(), embedding);

                // Store series name for similarity filtering
                String series = Optional.ofNullable(book.getMetadata())
                        .map(BookMetadataEntity::getSeriesName)
                        .map(String::toLowerCase)
                        .orElse(null);
                if (series != null) {
                    seriesNames.put(book.getId(), series);
                }

                embeddingProgress++;
            }

            // Save embedding vectors for this batch within a transaction
            Map<Long, String> batchEmbeddingJson = new HashMap<>();
            for (BookEntity book : batch) {
                batchEmbeddingJson.put(book.getId(), vectorService.serializeVector(embeddings.get(book.getId())));
            }
            bookQueryService.compareAndSaveEmbeddings(batchEmbeddingJson);

            int progress = Math.min(35, 5 + (int) (embeddingProgress * 30L / safeTotalBooks));
            lastNotificationTime = sendTaskProgressNotification(taskId, progress,
                    String.format("Generated embeddings: %d/%d books", embeddingProgress, totalBooks),
                    TaskStatus.IN_PROGRESS, lastNotificationTime, false);

            if (batch.size() < BATCH_SIZE) break;
            batchPage++;
        }

        lastNotificationTime = sendTaskProgressNotification(taskId, 35, "Computing book similarities...", TaskStatus.IN_PROGRESS, lastNotificationTime, false);

        // Compute similarities using only in-memory vectors (no entities needed)
        Set<Long> allBookIds = embeddings.keySet();
        Map<Long, Set<BookRecommendationLite>> allRecommendations = new HashMap<>();
        int safeSimilarityTotal = Math.max(1, allBookIds.size());

        int processedBooks = 0;
        for (Long targetId : allBookIds) {
            if (taskId != null && cancellationManager.isTaskCancelled(taskId)) {
                log.info("{}: Cancelled during similarity computation", getTaskType());
                return builder.status(TaskStatus.CANCELLED).build();
            }
            try {
                double[] targetVector = embeddings.get(targetId);
                if (targetVector == null) continue;

                String targetSeries = seriesNames.get(targetId);

                List<BookVectorService.ScoredBook> candidates = allBookIds.stream()
                        .filter(candidateId -> !candidateId.equals(targetId))
                        .filter(candidateId -> {
                            if (targetSeries == null) return true;
                            String candidateSeries = seriesNames.get(candidateId);
                            return !targetSeries.equals(candidateSeries);
                        })
                        .map(candidateId -> {
                            double[] candidateVector = embeddings.get(candidateId);
                            double similarity = vectorService.cosineSimilarity(targetVector, candidateVector);
                            return new BookVectorService.ScoredBook(candidateId, similarity);
                        })
                        .filter(scored -> scored.getScore() > 0.1)
                        .collect(Collectors.toList());

                List<BookVectorService.ScoredBook> topSimilar = vectorService.findTopKSimilar(
                        targetVector,
                        candidates,
                        RECOMMENDATION_LIMIT
                );

                Set<BookRecommendationLite> recommendations = topSimilar.stream()
                        .map(scored -> new BookRecommendationLite(scored.getBookId(), scored.getScore()))
                        .collect(Collectors.toSet());

                allRecommendations.put(targetId, recommendations);

            } catch (Exception e) {
                log.error("{}: Error computing similarity for book ID {}", getTaskType(), targetId, e);
            }

            processedBooks++;
            if (processedBooks % 10 == 0 || processedBooks == allBookIds.size()) {
                int progress = Math.min(85, 35 + (int) (processedBooks * 50L / safeSimilarityTotal));
                lastNotificationTime = sendTaskProgressNotification(taskId, progress,
                        String.format("Computing similarities: %d/%d books", processedBooks, allBookIds.size()),
                        TaskStatus.IN_PROGRESS, lastNotificationTime, false);
            }
        }

        // Save recommendations in batches
        lastNotificationTime = sendTaskProgressNotification(taskId, 85, String.format("Saving recommendations for %d books...", allRecommendations.size()), TaskStatus.IN_PROGRESS, lastNotificationTime, false);

        bookQueryService.saveRecommendationsInBatches(allRecommendations, BATCH_SIZE);

        long endTime = System.currentTimeMillis();
        log.info("{}: Task completed. Duration: {} ms", getTaskType(), endTime - startTime);

        sendTaskProgressNotification(taskId, 100, String.format("Updated recommendations for %d books in %d ms", totalBooks, endTime - startTime), TaskStatus.COMPLETED, lastNotificationTime, true);

        return builder
                .status(TaskStatus.COMPLETED)
                .build();
    }

    private long sendTaskProgressNotification(String taskId, int progress, String message, TaskStatus taskStatus, long lastNotificationTime, boolean force) {
        long currentTime = System.currentTimeMillis();

        // Send if forced (start/end) or if enough time has passed
        if (force || (currentTime - lastNotificationTime) >= MIN_NOTIFICATION_INTERVAL_MS) {
            try {
                TaskProgressPayload payload = TaskProgressPayload.builder()
                        .taskId(taskId)
                        .taskType(TaskType.UPDATE_BOOK_RECOMMENDATIONS)
                        .message(message)
                        .progress(progress)
                        .taskStatus(taskStatus)
                        .build();

                notificationService.sendMessage(Topic.TASK_PROGRESS, payload);
                return currentTime;
            } catch (Exception e) {
                log.error("Failed to send task progress notification for taskId={}: {}", taskId, e.getMessage(), e);
            }
        }

        return lastNotificationTime;
    }

    @Override
    public TaskType getTaskType() {
        return TaskType.UPDATE_BOOK_RECOMMENDATIONS;
    }
}
