package org.fable.service.ai;

import org.fable.config.security.service.AuthenticationService;
import org.fable.model.dto.FableUser;
import org.fable.model.dto.ai.AiBulkScanResponse;
import org.fable.model.dto.ai.AiPanelFlowBookHighlightResponse;
import org.fable.model.dto.ai.AiPanelFlowStatsResponse;
import org.fable.model.entity.BookEntity;
import org.fable.model.entity.BookMetadataEntity;
import org.fable.model.entity.ComicPanelFlowEntity;
import org.fable.model.enums.BookFileType;
import org.fable.repository.BookRepository;
import org.fable.repository.ComicPanelFlowRepository;
import org.fable.repository.UserRepository;
import org.fable.service.NotificationService;
import org.fable.service.library.LibraryVisibilityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ComicPanelFlowServiceTest {

    @Mock
    private ComicPanelFlowRepository comicPanelFlowRepository;

    @Mock
    private BookRepository bookRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private AuthenticationService authenticationService;

    @Mock
    private AiPanelDetectionService aiPanelDetectionService;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private NotificationService notificationService;

    @Mock
    private LibraryVisibilityService libraryVisibilityService;

    @Mock
    private TransactionStatus transactionStatus;

    private ComicPanelFlowService service;

    @BeforeEach
    void setUp() {
        service = new ComicPanelFlowService(
                comicPanelFlowRepository,
                bookRepository,
                userRepository,
                authenticationService,
                aiPanelDetectionService,
                transactionManager,
                notificationService,
                libraryVisibilityService,
                new ObjectMapper()
        );
    }

    @Test
    void scanAndSavePanelFlowUsesBookQueryWithMetadataLoaded() {
        FableUser currentUser = FableUser.builder()
                .id(7L)
                .username("michael")
                .build();

        BookEntity book = BookEntity.builder()
                .id(1L)
                .metadata(BookMetadataEntity.builder().bookId(1L).title("My Comic").build())
                .build();

        ComicPanelFlowEntity existingFlow = ComicPanelFlowEntity.builder()
                .id(12L)
                .flowData("old")
                .build();

        when(authenticationService.getAuthenticatedUser()).thenReturn(currentUser);
        when(transactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(transactionStatus);
        when(bookRepository.findByIdWithBookFiles(1L)).thenReturn(Optional.of(book));
        when(aiPanelDetectionService.detectPanelFlow(eq(1L), eq("CBX"), any())).thenReturn("new-flow");
        when(comicPanelFlowRepository.findByBookIdAndUserId(1L, 7L)).thenReturn(Optional.of(existingFlow));
        when(comicPanelFlowRepository.save(any(ComicPanelFlowEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));

        String result = service.scanAndSavePanelFlow(1L, "CBX");

        assertThat(result).isEqualTo("new-flow");
        verify(bookRepository).findByIdWithBookFiles(1L);
        verify(bookRepository, never()).findById(anyLong());
    }

    @Test
    void getPanelFlowStatsForCurrentUserReturnsStoredBytesAndScannedComics() {
        FableUser currentUser = FableUser.builder()
                .id(7L)
                .username("michael")
                .build();

        ComicPanelFlowRepository.AiPanelFlowStatsProjection stats = new ComicPanelFlowRepository.AiPanelFlowStatsProjection() {
            @Override
            public long getScannedComicCount() {
                return 12;
            }

            @Override
            public Long getStoredBytes() {
                return 4096L;
            }
        };

        when(authenticationService.getAuthenticatedUser()).thenReturn(currentUser);
        when(comicPanelFlowRepository.findStatsByUserId(7L)).thenReturn(stats);
        when(comicPanelFlowRepository.findAllByUserId(7L)).thenReturn(List.of(
            ComicPanelFlowEntity.builder()
                .bookId(101L)
                .book(BookEntity.builder()
                    .id(101L)
                    .metadata(BookMetadataEntity.builder().bookId(101L).title("Long Runner").build())
                    .build())
                .flowData("""
                    {"pages":[
                      {"pageNumber":1,"panels":[{"x":0.1},{"x":0.2}]},
                      {"pageNumber":2,"panels":[{"x":0.1}]},
                      {"pageNumber":3,"panels":[{"x":0.1},{"x":0.2},{"x":0.3}]}
                    ]}
                    """)
                .build(),
            ComicPanelFlowEntity.builder()
                .bookId(202L)
                .book(BookEntity.builder()
                    .id(202L)
                    .metadata(BookMetadataEntity.builder().bookId(202L).title("Dense Layout").build())
                    .build())
                .flowData("""
                    {"pages":[
                      {"pageNumber":1,"panels":[{"x":0.1},{"x":0.2},{"x":0.3},{"x":0.4}]},
                      {"pageNumber":2,"panels":[{"x":0.1},{"x":0.2},{"x":0.3},{"x":0.4},{"x":0.5}]}
                    ]}
                    """)
                .build()
        ));

        AiPanelFlowStatsResponse result = service.getPanelFlowStatsForCurrentUser();

        assertThat(result.getScannedComicCount()).isEqualTo(12);
        assertThat(result.getTotalPagesScanned()).isEqualTo(5);
        assertThat(result.getTotalPanelsMapped()).isEqualTo(15);
        assertThat(result.getStoredBytes()).isEqualTo(4096L);
        assertThat(result.getComicWithMostPagesScanned())
            .extracting(AiPanelFlowBookHighlightResponse::getBookId, AiPanelFlowBookHighlightResponse::getPageCount)
            .containsExactly(101L, 3L);
        assertThat(result.getComicWithMostPanelsMapped())
            .extracting(AiPanelFlowBookHighlightResponse::getBookId, AiPanelFlowBookHighlightResponse::getPanelCount)
            .containsExactly(202L, 9L);
        assertThat(result.getComicWithHighestPanelsPerPage())
            .extracting(AiPanelFlowBookHighlightResponse::getBookId, AiPanelFlowBookHighlightResponse::getPanelsPerPage)
            .containsExactly(202L, 4.5d);
        verify(comicPanelFlowRepository).findStatsByUserId(7L);
        verify(comicPanelFlowRepository).findAllByUserId(7L);
    }

    @Test
    void getPanelFlowStatsForCurrentUserFiltersByLibraryWhenRequested() {
        FableUser currentUser = FableUser.builder()
                .id(7L)
                .username("michael")
                .build();

        ComicPanelFlowRepository.AiPanelFlowStatsProjection stats = new ComicPanelFlowRepository.AiPanelFlowStatsProjection() {
            @Override
            public long getScannedComicCount() {
                return 3;
            }

            @Override
            public Long getStoredBytes() {
                return 1024L;
            }
        };

        when(authenticationService.getAuthenticatedUser()).thenReturn(currentUser);
        when(comicPanelFlowRepository.findStatsByUserIdAndLibraryId(7L, 99L)).thenReturn(stats);
        when(comicPanelFlowRepository.findAllByUserIdAndBookLibraryId(7L, 99L)).thenReturn(List.of(
            ComicPanelFlowEntity.builder()
                .bookId(303L)
                .book(BookEntity.builder()
                    .id(303L)
                    .metadata(BookMetadataEntity.builder().bookId(303L).title("Library Filtered Comic").build())
                    .build())
                .flowData("""
                    {"pages":[
                      {"pageNumber":1,"panels":[{"x":0.1},{"x":0.2}]}
                    ]}
                    """)
                .build()
        ));

        AiPanelFlowStatsResponse result = service.getPanelFlowStatsForCurrentUser(99L);

        assertThat(result.getScannedComicCount()).isEqualTo(3);
        assertThat(result.getTotalPagesScanned()).isEqualTo(1);
        assertThat(result.getTotalPanelsMapped()).isEqualTo(2);
        assertThat(result.getStoredBytes()).isEqualTo(1024L);
        verify(comicPanelFlowRepository).findStatsByUserIdAndLibraryId(7L, 99L);
        verify(comicPanelFlowRepository).findAllByUserIdAndBookLibraryId(7L, 99L);
    }

    @Test
    void startScanBooksPanelFlowFiltersToAccessibleCbxBooksAndRespectsRescanFlag() throws Exception {
        FableUser currentUser = FableUser.builder().id(7L).username("michael").build();
        when(authenticationService.getAuthenticatedUser()).thenReturn(currentUser);
        when(libraryVisibilityService.getAccessibleLibraryIds(currentUser)).thenReturn(Set.of(10L));
        when(bookRepository.findAllBookIdsByIdInAndLibraryIdInAndBookType(List.of(1L, 2L, 3L), Set.of(10L), BookFileType.CBX))
                .thenReturn(List.of(1L, 2L));
        when(comicPanelFlowRepository.findScannedBookIdsByUserIdAndBookIdIn(7L, List.of(1L, 2L)))
                .thenReturn(List.of(1L, 2L));

        AiBulkScanResponse skipped = service.startScanBooksPanelFlow(List.of(1L, 2L, 3L), false);
        assertThat(skipped.isStarted()).isFalse();
        assertThat(skipped.getTotalEligibleBooks()).isEqualTo(2);
        assertThat(skipped.getMissingBooks()).isZero();
        assertThat(skipped.getAlreadyScannedBooks()).isEqualTo(2);

        CountDownLatch scanStarted = new CountDownLatch(1);
        CountDownLatch releaseScan = new CountDownLatch(1);
        CountDownLatch savesDone = new CountDownLatch(2);
        AtomicBoolean ranOnVirtualThread = new AtomicBoolean(false);
        when(bookRepository.findByIdWithBookFiles(anyLong())).thenAnswer(inv -> Optional.of(
                BookEntity.builder().id(inv.getArgument(0)).metadata(BookMetadataEntity.builder().title("Comic").build()).build()
        ));
        when(aiPanelDetectionService.detectPanelFlow(anyLong(), eq("CBX"), any())).thenAnswer(inv -> {
            ranOnVirtualThread.set(Thread.currentThread().isVirtual());
            scanStarted.countDown();
            releaseScan.await(5, TimeUnit.SECONDS);
            return "{\"pages\":[]}";
        });
        when(transactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(transactionStatus);
        when(comicPanelFlowRepository.findByBookIdAndUserId(anyLong(), eq(7L))).thenReturn(Optional.of(
                ComicPanelFlowEntity.builder().id(1L).flowData("old").build()
        ));
        when(comicPanelFlowRepository.save(any(ComicPanelFlowEntity.class))).thenAnswer(inv -> {
            savesDone.countDown();
            return inv.getArgument(0);
        });

        AiBulkScanResponse rescanResponse = service.startScanBooksPanelFlow(List.of(1L, 2L, 3L), true);
        try {
            assertThat(rescanResponse.isStarted()).isTrue();
            assertThat(rescanResponse.getMissingBooks()).isEqualTo(2);
            assertThat(scanStarted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(ranOnVirtualThread.get()).isTrue();

            AiBulkScanResponse concurrentResponse = service.startScanBooksPanelFlow(List.of(1L), true);
            assertThat(concurrentResponse.isStarted()).isFalse();
            assertThat(concurrentResponse.getMessage()).contains("already running");
        } finally {
            releaseScan.countDown();
        }
        assertThat(savesDone.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void startScanBooksPanelFlowRejectsWhenNoEligibleCbxComicsInSelection() {
        FableUser currentUser = FableUser.builder().id(7L).username("michael").build();
        when(authenticationService.getAuthenticatedUser()).thenReturn(currentUser);
        when(libraryVisibilityService.getAccessibleLibraryIds(currentUser)).thenReturn(Set.of(10L));
        when(bookRepository.findAllBookIdsByIdInAndLibraryIdInAndBookType(List.of(99L), Set.of(10L), BookFileType.CBX))
                .thenReturn(List.of());

        AiBulkScanResponse response = service.startScanBooksPanelFlow(List.of(99L), false);

        assertThat(response.isStarted()).isFalse();
        assertThat(response.getTotalEligibleBooks()).isZero();
        verify(aiPanelDetectionService, never()).detectPanelFlow(anyLong(), any(), any());
    }
}