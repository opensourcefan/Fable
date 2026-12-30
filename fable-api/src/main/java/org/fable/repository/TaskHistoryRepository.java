package org.fable.repository;

import org.fable.model.entity.TaskHistoryEntity;
import org.fable.model.enums.TaskType;
import org.fable.task.TaskStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface TaskHistoryRepository extends JpaRepository<TaskHistoryEntity, String> {

    @Query("SELECT t FROM TaskHistoryEntity t WHERE t.createdAt = " +
           "(SELECT MAX(t2.createdAt) FROM TaskHistoryEntity t2 WHERE t2.type = t.type) " +
           "ORDER BY t.createdAt DESC")
    List<TaskHistoryEntity> findLatestTaskForEachType();

    List<TaskHistoryEntity> findByUserIdAndTypeOrderByCreatedAtDesc(Long userId, TaskType type);

    Page<TaskHistoryEntity> findByTypeOrderByCreatedAtDesc(TaskType type, Pageable pageable);

    List<TaskHistoryEntity> findByStatus(TaskStatus status);

    List<TaskHistoryEntity> findByStatusIn(java.util.Collection<TaskStatus> statuses);

    @Modifying(flushAutomatically = true)
    @Query(value = """
            DELETE FROM tasks
            WHERE created_at < :cutoff
              AND status NOT IN ('ACCEPTED', 'IN_PROGRESS')
              AND id NOT IN (
                  SELECT latest_id FROM (
                      SELECT id AS latest_id
                      FROM (
                          SELECT id, ROW_NUMBER() OVER (PARTITION BY type ORDER BY created_at DESC) AS rn
                          FROM tasks
                      ) ranked
                      WHERE rn <= :keepPerType
                  ) keep_ids
              )
            """, nativeQuery = true)
    int deleteOldCompletedTasks(@Param("cutoff") LocalDateTime cutoff, @Param("keepPerType") int keepPerType);
}
