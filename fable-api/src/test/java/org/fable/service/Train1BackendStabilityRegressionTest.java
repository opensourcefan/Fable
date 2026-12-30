package org.fable.service;

import org.fable.config.TaskSchedulerConfig;
import org.fable.config.security.service.AuthenticationService;
import org.fable.config.security.userdetails.OpdsUserDetails;
import org.fable.exception.APIException;
import org.fable.mapper.BookMapper;
import org.fable.mapper.komga.KomgaMapper;
import org.fable.mapper.v2.BookMapperV2;
import org.fable.model.dto.AudiobookProgressDto;
import org.fable.model.dto.FableUser;
import org.fable.model.dto.MagicShelf;
import org.fable.model.dto.OpdsUserV2;
import org.fable.model.dto.ProgressPercentDto;
import org.fable.model.dto.komga.KomgaCollectionDto;
import org.fable.model.dto.komga.KomgaPageableDto;
import org.fable.model.dto.request.TaskCronConfigRequest;
import org.fable.model.dto.request.TaskCreateRequest;
import org.fable.model.dto.response.BookDistributionsResponse;
import org.fable.model.dto.response.ListeningCompletionResponse;
import org.fable.model.dto.response.ListeningFinishFunnelResponse;
import org.fable.model.dto.response.TaskCreateResponse;
import org.fable.model.entity.*;
import org.fable.model.enums.BookFileType;
import org.fable.model.enums.TaskType;
import org.fable.repository.*;
import org.fable.service.appsettings.AppSettingService;
import org.fable.service.audit.AuditService;
import org.fable.service.komga.KomgaService;
import org.fable.service.library.BookDeletionService;
import org.fable.service.metadata.sidecar.SidecarMetadataWriter;
import org.fable.service.metadata.sidecar.SidecarService;
import org.fable.service.reader.CbxReaderService;
import org.fable.service.reader.PdfReaderService;
import org.fable.service.task.TaskCronService;
import org.fable.service.task.TaskHistoryService;
import org.fable.service.task.TaskService;
import org.fable.service.user.UserService;
import org.fable.service.watcher.PendingDeletionPool;
import org.fable.task.TaskCancellationManager;
import org.fable.task.TaskStatus;
import org.fable.task.tasks.LibraryScanTask;
import org.fable.task.tasks.Task;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.TaskScheduler;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class Train1BackendStabilityRegressionTest {

    // --- C04-01: SidecarService NAS outage safety guard ---

    @Test
    void sidecarBackup_abortsPruning_whenLibraryRootMissingOrEmpty(@TempDir Path tempDir) throws IOException {
        LibraryRepository libraryRepository = mock(LibraryRepository.class);
        BookRepository bookRepository = mock(BookRepository.class);
        SidecarMetadataWriter sidecarWriter = mock(SidecarMetadataWriter.class);
        BookDeletionService bookDeletionService = mock(BookDeletionService.class);
        AuditService auditService = mock(AuditService.class);
        AuditLogRepository auditLogRepository = mock(AuditLogRepository.class);

        SidecarService sidecarService = new SidecarService(
                bookRepository, libraryRepository, auditLogRepository,
                null, sidecarWriter, null, null, auditService, bookDeletionService
        );

        Path emptyMount = tempDir.resolve("unmounted-nas");
        Files.createDirectory(emptyMount);

        LibraryPathEntity pathEntity = LibraryPathEntity.builder().id(1L).path(emptyMount.toString()).build();
        LibraryEntity library = LibraryEntity.builder()
                .id(42L)
                .name("NAS Library")
                .libraryPaths(List.of(pathEntity))
                .build();

        BookEntity book1 = BookEntity.builder().id(101L).build();
        BookEntity book2 = BookEntity.builder().id(102L).build();

        when(libraryRepository.findById(42L)).thenReturn(Optional.of(library));
        when(bookRepository.findAllForMetadataFlushByLibraryId(42L)).thenReturn(List.of(book1, book2));
        when(sidecarWriter.writeSidecarMetadataWithResult(any(), eq(true)))
                .thenReturn(SidecarMetadataWriter.SidecarWriteResult.missingSource("File missing"));

        SidecarService.SidecarBatchResult result = sidecarService.backupLibrarySidecars(42L);

        assertThat(result.pruned()).isZero();
        assertThat(result.failed()).isEqualTo(2);
        assertThat(result.firstError()).contains("empty");
        verify(bookDeletionService, never()).deleteRemovedBooks(any());
    }

    @Test
    void sidecarBackup_abortsPruning_whenOver25PercentOfLibraryMissing(@TempDir Path tempDir) throws IOException {
        LibraryRepository libraryRepository = mock(LibraryRepository.class);
        BookRepository bookRepository = mock(BookRepository.class);
        SidecarMetadataWriter sidecarWriter = mock(SidecarMetadataWriter.class);
        BookDeletionService bookDeletionService = mock(BookDeletionService.class);
        AuditService auditService = mock(AuditService.class);
        AuditLogRepository auditLogRepository = mock(AuditLogRepository.class);

        SidecarService sidecarService = new SidecarService(
                bookRepository, libraryRepository, auditLogRepository,
                null, sidecarWriter, null, null, auditService, bookDeletionService
        );

        Path nonEmptyMount = tempDir.resolve("nas");
        Files.createDirectory(nonEmptyMount);
        Files.writeString(nonEmptyMount.resolve("keep.txt"), "ok");

        LibraryPathEntity pathEntity = LibraryPathEntity.builder().id(1L).path(nonEmptyMount.toString()).build();
        LibraryEntity library = LibraryEntity.builder()
                .id(43L)
                .name("Partial Outage Library")
                .libraryPaths(List.of(pathEntity))
                .build();

        List<BookEntity> books = List.of(
                BookEntity.builder().id(1L).build(),
                BookEntity.builder().id(2L).build(),
                BookEntity.builder().id(3L).build(),
                BookEntity.builder().id(4L).build()
        );

        when(libraryRepository.findById(43L)).thenReturn(Optional.of(library));
        when(bookRepository.findAllForMetadataFlushByLibraryId(43L)).thenReturn(books);
        when(sidecarWriter.writeSidecarMetadataWithResult(books.get(0), true)).thenReturn(SidecarMetadataWriter.SidecarWriteResult.succeeded());
        when(sidecarWriter.writeSidecarMetadataWithResult(books.get(1), true)).thenReturn(SidecarMetadataWriter.SidecarWriteResult.succeeded());
        when(sidecarWriter.writeSidecarMetadataWithResult(books.get(2), true)).thenReturn(SidecarMetadataWriter.SidecarWriteResult.missingSource("missing"));
        when(sidecarWriter.writeSidecarMetadataWithResult(books.get(3), true)).thenReturn(SidecarMetadataWriter.SidecarWriteResult.missingSource("missing"));

        SidecarService.SidecarBatchResult result = sidecarService.backupLibrarySidecars(43L);

        assertThat(result.exported()).isEqualTo(2);
        assertThat(result.pruned()).isZero();
        assertThat(result.failed()).isEqualTo(2);
        verify(bookDeletionService, never()).deleteRemovedBooks(any());
    }

    // --- C05-07 & C05-08: KomgaService page routing & collections OPDS principal ---

    @Test
    void komgaService_getBookPageImage_routesCbxAndPdfCorrectly() throws IOException {
        BookRepository bookRepository = mock(BookRepository.class);
        CbxReaderService cbxReaderService = mock(CbxReaderService.class);
        PdfReaderService pdfReaderService = mock(PdfReaderService.class);
        KomgaService komgaService = new KomgaService(
                bookRepository, mock(LibraryRepository.class), mock(KomgaMapper.class),
                mock(MagicShelfService.class), cbxReaderService, pdfReaderService,
                mock(AppSettingService.class), mock(AuthenticationService.class)
        );

        BookEntity cbxBook = BookEntity.builder().id(10L).bookFiles(List.of(
                BookFileEntity.builder().isBookFormat(true).bookType(BookFileType.CBX).build()
        )).build();
        BookEntity pdfBook = BookEntity.builder().id(11L).bookFiles(List.of(
                BookFileEntity.builder().isBookFormat(true).bookType(BookFileType.PDF).build()
        )).build();
        BookEntity physicalBook = BookEntity.builder().id(12L).bookFiles(List.of()).build();

        when(bookRepository.findById(10L)).thenReturn(Optional.of(cbxBook));
        when(bookRepository.findById(11L)).thenReturn(Optional.of(pdfBook));
        when(bookRepository.findById(12L)).thenReturn(Optional.of(physicalBook));

        komgaService.getBookPageImage(10L, 1, false);
        verify(cbxReaderService).streamPageImage(eq(10L), eq(1), any(OutputStream.class));
        verify(pdfReaderService, never()).streamPageImage(eq(10L), anyInt(), any());

        komgaService.getBookPageImage(11L, 2, false);
        verify(pdfReaderService).streamPageImage(eq(11L), eq(2), any(OutputStream.class));
        verify(cbxReaderService, never()).streamPageImage(eq(11L), anyInt(), any());

        assertThatThrownBy(() -> komgaService.getBookPageImage(12L, 1, false))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no primary file");
    }

    @Test
    void komgaService_getCollections_usesOpdsUserForMagicShelves() {
        MagicShelfService magicShelfService = mock(MagicShelfService.class);
        KomgaMapper komgaMapper = mock(KomgaMapper.class);
        AuthenticationService authenticationService = mock(AuthenticationService.class);
        KomgaService komgaService = new KomgaService(
                mock(BookRepository.class), mock(LibraryRepository.class), komgaMapper,
                magicShelfService, mock(CbxReaderService.class), mock(PdfReaderService.class),
                mock(AppSettingService.class), authenticationService
        );

        OpdsUserV2 opdsUserV2 = OpdsUserV2.builder().id(1L).userId(99L).username("komga_user").build();
        OpdsUserDetails opdsDetails = new OpdsUserDetails(opdsUserV2);
        MagicShelf shelf = new MagicShelf();
        shelf.setId(5L);
        shelf.setName("Comics");

        when(authenticationService.getOpdsUser()).thenReturn(opdsDetails);
        when(magicShelfService.getUserShelvesForOpds(99L)).thenReturn(List.of(shelf));
        when(komgaMapper.toKomgaCollectionDto(shelf, 0))
                .thenReturn(KomgaCollectionDto.builder().id("5").name("Comics").build());

        KomgaPageableDto<KomgaCollectionDto> result = komgaService.getCollections(0, 20, false);

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().getFirst().getName()).isEqualTo("Comics");
        verify(magicShelfService).getUserShelvesForOpds(99L);
        verify(magicShelfService, never()).getUserShelves();
    }

    // --- C05-10: ReadingSessionService 0..100 scale correctness ---

    @Test
    void readingSessionService_bucketsProgressUsingNormalized100Scale() {
        AuthenticationService authService = mock(AuthenticationService.class);
        ReadingSessionRepository sessionRepo = mock(ReadingSessionRepository.class);
        UserBookProgressRepository progressRepo = mock(UserBookProgressRepository.class);
        BookRepository bookRepo = mock(BookRepository.class);
        UserRepository userRepo = mock(UserRepository.class);

        ReadingSessionService service = new ReadingSessionService(
                authService, sessionRepo, bookRepo, userRepo, progressRepo
        );

        FableUser user = new FableUser();
        user.setId(7L);
        when(authService.getAuthenticatedUser()).thenReturn(user);
        when(progressRepo.findRatingDistributionByUser(7L)).thenReturn(List.of());
        when(progressRepo.findStatusDistributionByUser(7L)).thenReturn(List.of());

        ProgressPercentDto epub15 = mock(ProgressPercentDto.class);
        when(epub15.getEpubProgressPercent()).thenReturn(15.0f);

        ProgressPercentDto koreaderHalf = mock(ProgressPercentDto.class);
        when(koreaderHalf.getKoreaderProgressPercent()).thenReturn(0.50f);

        ProgressPercentDto cbxDone = mock(ProgressPercentDto.class);
        when(cbxDone.getCbxProgressPercent()).thenReturn(100.0f);

        when(progressRepo.findAllProgressPercentsByUser(7L)).thenReturn(List.of(epub15, koreaderHalf, cbxDone));

        BookDistributionsResponse dist = service.getBookDistributions();
        Map<String, Long> byRange = new HashMap<>();
        dist.getProgressDistribution().forEach(b -> byRange.put(b.getRange(), b.getCount()));

        assertThat(byRange.get("Just Started")).isEqualTo(1L);
        assertThat(byRange.get("Getting Into It")).isEqualTo(1L);
        assertThat(byRange.get("Completed")).isEqualTo(1L);

        // Audiobook completion & funnel on 0..100 scale
        AudiobookProgressDto audio30 = mock(AudiobookProgressDto.class);
        when(audio30.getBookId()).thenReturn(1L);
        when(audio30.getTitle()).thenReturn("In Progress Audio");
        when(audio30.getMaxProgress()).thenReturn(30.0f);
        when(audio30.getTotalDurationSeconds()).thenReturn(3600L);
        when(audio30.getListenedDurationSeconds()).thenReturn(1080L);

        AudiobookProgressDto audio99 = mock(AudiobookProgressDto.class);
        when(audio99.getMaxProgress()).thenReturn(99.0f);

        when(sessionRepo.findAudiobookProgressByUser(7L)).thenReturn(List.of(audio30, audio99));

        ListeningCompletionResponse completion = service.getListeningCompletion();
        assertThat(completion.getCompleted()).isEqualTo(1);
        assertThat(completion.getInProgressCount()).isEqualTo(1);

        ListeningFinishFunnelResponse funnel = service.getListeningFinishFunnel();
        assertThat(funnel.getTotalStarted()).isEqualTo(2);
        assertThat(funnel.getReached25()).isEqualTo(2);
        assertThat(funnel.getReached50()).isEqualTo(1);
        assertThat(funnel.getReached75()).isEqualTo(1);
        assertThat(funnel.getCompleted()).isEqualTo(1);
    }

    // --- C05-15: CbxReaderService natural sort handles >10 digit timestamps ---

    @Test
    void cbxReaderService_sortNaturally_handlesLongDigitFilenamesWithoutOverflow() throws Exception {
        CbxReaderService cbxReaderService = new CbxReaderService(mock(BookRepository.class));
        Method sortNaturally = CbxReaderService.class.getDeclaredMethod("sortNaturally", List.class);
        sortNaturally.setAccessible(true);

        List<String> entries = new ArrayList<>(List.of(
                "99999999999999.jpg",
                "20260725000002.jpg",
                "20260725000001.jpg",
                "0002.jpg",
                "10.jpg"
        ));
        sortNaturally.invoke(cbxReaderService, entries);

        assertThat(entries).containsExactly(
                "0002.jpg",
                "10.jpg",
                "20260725000001.jpg",
                "20260725000002.jpg",
                "99999999999999.jpg"
        );
    }

    // --- C02-06: Folder-based audiobook extractExtension does not touch disk ---

    @Test
    void bookMapperV2_extractExtension_usesCodecWithoutDiskIoForFolderAudiobooks() {
        BookMapperV2 mapper = mock(BookMapperV2.class, CALLS_REAL_METHODS);
        BookFileEntity folderAudio = BookFileEntity.builder()
                .folderBased(true)
                .fileName("My Audiobook Folder")
                .codec("MPEG-1 Layer 3")
                .build();

        // Notice book/libraryPath are intentionally null — touching getFullFilePath/disk would throw!
        assertThat(mapper.extractExtension(folderAudio)).isEqualTo("mp3");
    }

    // --- C11-01 & C11-02: TaskService lock rollback & sync task failure reporting ---

    @Test
    void taskService_releasesLockOnCreateTaskOrExecutorFailure_andReportsSyncFailure() {
        AuthenticationService auth = mock(AuthenticationService.class);
        TaskHistoryService history = mock(TaskHistoryService.class);
        TaskCronService cron = mock(TaskCronService.class);
        UserService userService = mock(UserService.class);
        NotificationService notification = mock(NotificationService.class);
        LogNotificationService logNotification = mock(LogNotificationService.class);
        FailureNotificationService failureNotification = mock(FailureNotificationService.class);
        TaskCancellationManager cancellationManager = mock(TaskCancellationManager.class);
        Executor executor = mock(Executor.class);
        ObjectMapper objectMapper = new ObjectMapper();
        TaskScheduler scheduler = mock(TaskScheduler.class);

        Task syncTask = mock(Task.class);
        when(syncTask.getTaskType()).thenReturn(TaskType.SYNC_LIBRARY_FILES);
        Task asyncTask = mock(Task.class);
        when(asyncTask.getTaskType()).thenReturn(TaskType.REFRESH_LIBRARY_METADATA);

        TaskService taskService = new TaskService(
                auth, history, cron, userService, notification, logNotification, failureNotification,
                List.of(syncTask, asyncTask), cancellationManager, executor, objectMapper, scheduler
        );

        FableUser admin = new FableUser();
        admin.setId(1L);
        admin.setUsername("admin");
        when(auth.getAuthenticatedUser()).thenReturn(admin);

        // 1. Transient DB failure during initializeTask must NOT leave lock stuck
        doThrow(new DataAccessResourceFailureException("DB hiccup"))
                .doNothing()
                .when(history).createTask(anyString(), eq(TaskType.SYNC_LIBRARY_FILES), eq(1L), anyMap());

        TaskCreateRequest syncReq = TaskCreateRequest.builder()
                .taskType(TaskType.SYNC_LIBRARY_FILES)
                .triggeredByCron(true)
                .build();

        assertThatThrownBy(() -> taskService.runAsUser(syncReq))
                .isInstanceOf(DataAccessResourceFailureException.class);

        // Second run must NOT fail with 409 CONFLICT, and returning FAILED must record error (not COMPLETED)
        when(syncTask.execute(any())).thenReturn(TaskCreateResponse.builder()
                .taskType(TaskType.SYNC_LIBRARY_FILES)
                .status(TaskStatus.FAILED)
                .errorMessage("NAS unreachable")
                .build());
        when(cron.getCronConfigEntity(TaskType.SYNC_LIBRARY_FILES)).thenReturn(Optional.empty());
        when(logNotification.persist(anyString(), any(), any())).thenReturn(new LogNotificationEntity());

        TaskCreateResponse syncResp = taskService.runAsUser(syncReq);
        assertThat(syncResp.getStatus()).isEqualTo(TaskStatus.FAILED);
        verify(history).updateTaskError(anyString(), eq("NAS unreachable"));
        verify(history, never()).updateTaskStatus(anyString(), eq(TaskStatus.COMPLETED), anyString());

        // 2. RejectedExecutionException in runAsync must release lock and record failure
        doNothing().when(history).createTask(anyString(), eq(TaskType.REFRESH_LIBRARY_METADATA), eq(1L), anyMap());
        doThrow(new RejectedExecutionException("pool full"))
                .doNothing()
                .when(executor).execute(any(Runnable.class));

        TaskCreateRequest asyncReq = TaskCreateRequest.builder()
                .taskType(TaskType.REFRESH_LIBRARY_METADATA)
                .build();

        assertThatThrownBy(() -> taskService.runAsUser(asyncReq))
                .isInstanceOf(RejectedExecutionException.class);

        TaskCreateResponse retryAsync = taskService.runAsUser(asyncReq);
        assertThat(retryAsync.getStatus()).isEqualTo(TaskStatus.ACCEPTED);
    }

    // --- C11-06 & C11-14: Startup order, ACCEPTED orphans, CANCELLED completedAt, cron validation ---

    @Test
    void taskSchedulerConfig_recoversOrphansBeforeScheduling() {
        TaskService taskService = mock(TaskService.class);
        TaskSchedulerConfig config = new TaskSchedulerConfig(taskService);

        config.initializeScheduledTasks();

        InOrder order = inOrder(taskService);
        order.verify(taskService).recoverOrphanedTasks();
        order.verify(taskService).initializeScheduledTasks();
    }

    @Test
    void taskHistoryService_setsCompletedAtOnCancelled_andRecoversAcceptedOrphans() {
        TaskHistoryRepository repo = mock(TaskHistoryRepository.class);
        AuditService audit = mock(AuditService.class);
        TaskHistoryService service = new TaskHistoryService(repo, audit);

        TaskHistoryEntity entity = TaskHistoryEntity.builder()
                .id("t-cancel")
                .type(TaskType.SYNC_LIBRARY_FILES)
                .status(TaskStatus.IN_PROGRESS)
                .createdAt(LocalDateTime.now())
                .build();
        when(repo.findById("t-cancel")).thenReturn(Optional.of(entity));

        service.updateTaskStatus("t-cancel", TaskStatus.CANCELLED, "Cancelled");
        assertThat(entity.getCompletedAt()).isNotNull();

        service.getOrphanedInProgressTasks();
        verify(repo).findByStatusIn(List.of(TaskStatus.ACCEPTED, TaskStatus.IN_PROGRESS));
    }

    @Test
    void taskCronService_patchWithoutCronExpressionOnNewRow_throwsBadRequest() {
        TaskCronConfigurationRepository repo = mock(TaskCronConfigurationRepository.class);
        AuthenticationService auth = mock(AuthenticationService.class);
        TaskCronService service = new TaskCronService(repo, auth);

        FableUser user = new FableUser();
        user.setId(1L);
        when(auth.getAuthenticatedUser()).thenReturn(user);
        when(repo.findByTaskType(TaskType.SYNC_LIBRARY_FILES)).thenReturn(Optional.empty());

        TaskCronConfigRequest req = new TaskCronConfigRequest();
        req.setNotificationsEnabled(false);

        assertThatThrownBy(() -> service.patchCronConfig(TaskType.SYNC_LIBRARY_FILES, req))
                .isInstanceOf(APIException.class)
                .satisfies(ex -> assertThat(((APIException) ex).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    // --- C03-13: PendingDeletionPool null-hash safety ---

    @Test
    void pendingDeletionPool_matchByHashNull_doesNotThrow() {
        PendingDeletionPool pool = new PendingDeletionPool(
                mock(BookRepository.class), mock(BookFileRepository.class),
                mock(NotificationService.class), mock(BookMapper.class)
        );
        assertThat(pool.matchByHash(null)).isEmpty();
    }

    // --- C11-02: LibraryScanTask reports FAILED when any library fails ---

    @Test
    void libraryScanTask_returnsFailedWithSummary_whenLibraryScanThrows() {
        org.fable.service.library.LibraryService libraryService = mock(org.fable.service.library.LibraryService.class);
        LibraryScanTask scanTask = new LibraryScanTask(libraryService);

        org.fable.model.dto.Library lib = org.fable.model.dto.Library.builder().id(5L).name("Comics").build();
        when(libraryService.getAllLibraries()).thenReturn(List.of(lib));
        doThrow(new RuntimeException("NAS offline")).when(libraryService).scanLibraryForNewFiles(5L);

        TaskCreateResponse resp = scanTask.execute(TaskCreateRequest.builder().taskType(TaskType.SYNC_LIBRARY_FILES).build());

        assertThat(resp.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(resp.getErrorMessage()).contains("Comics").contains("NAS offline");
    }
}
