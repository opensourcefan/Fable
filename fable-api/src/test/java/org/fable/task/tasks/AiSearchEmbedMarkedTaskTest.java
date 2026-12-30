package org.fable.task.tasks;

import org.fable.config.security.service.AuthenticationService;
import org.fable.model.dto.FableUser;
import org.fable.model.dto.request.TaskCreateRequest;
import org.fable.model.dto.response.TaskCreateResponse;
import org.fable.model.entity.FableUserEntity;
import org.fable.repository.UserRepository;
import org.fable.service.ai.AiSearchService;
import org.fable.task.TaskCancellationManager;
import org.fable.task.TaskStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiSearchEmbedMarkedTaskTest {

    @Mock
    private AiSearchService aiSearchService;
    @Mock
    private AuthenticationService authenticationService;
    @Mock
    private TaskCancellationManager cancellationManager;
    @Mock
    private UserRepository userRepository;

    @InjectMocks
    private AiSearchEmbedMarkedTask task;

    @Test
    void execute_resolvesAdminUserInsteadOfSystemUserIdMinusOne() {
        when(authenticationService.getAuthenticatedUser())
                .thenReturn(FableUser.builder().id(-1L).username("System").build());
        when(userRepository.findAdminUsers())
                .thenReturn(List.of(FableUserEntity.builder().id(1L).username("admin").build()));
        when(cancellationManager.isTaskCancelled("task-1")).thenReturn(false);

        TaskCreateResponse response = task.execute(TaskCreateRequest.builder().taskId("task-1").build());

        assertThat(response.getStatus()).isEqualTo(TaskStatus.COMPLETED);
        verify(aiSearchService).scanMarkedAiSearchEmbeddings(1L, "admin", false, "task-1");
    }

    @Test
    void execute_failsCleanlyWhenNoAdminExistsForSystemUser() {
        when(authenticationService.getAuthenticatedUser()).thenReturn(null);
        when(userRepository.findAdminUsers()).thenReturn(List.of());

        TaskCreateResponse response = task.execute(TaskCreateRequest.builder().taskId("task-2").build());

        assertThat(response.getStatus()).isEqualTo(TaskStatus.FAILED);
        verify(aiSearchService, never()).scanMarkedAiSearchEmbeddings(anyLong(), any(), anyBoolean(), any());
    }
}
