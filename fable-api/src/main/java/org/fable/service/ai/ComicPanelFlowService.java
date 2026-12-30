package org.fable.service.ai;

import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.fable.config.security.service.AuthenticationService;
import org.fable.model.dto.ai.AiBulkScanResponse;
import org.fable.model.dto.ai.AiPanelFlowBookHighlightResponse;
import org.fable.model.dto.ai.AiPanelFlowDirectoryScanStatus;
import org.fable.model.dto.ai.AiPanelFlowStatsResponse;
import org.fable.model.dto.ai.AiPanelScanProgressPayload;
import org.fable.model.dto.FableUser;
import org.fable.model.entity.BookEntity;
import org.fable.model.entity.FableUserEntity;
import org.fable.model.entity.ComicPanelFlowEntity;
import org.fable.model.enums.BookFileType;
import org.fable.model.websocket.Topic;
import org.fable.repository.BookRepository;
import org.fable.repository.ComicPanelFlowRepository;
import org.fable.repository.UserRepository;
import org.fable.service.NotificationService;
import org.fable.service.library.LibraryVisibilityService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
@RequiredArgsConstructor
@Slf4j
public class ComicPanelFlowService {

    private final ComicPanelFlowRepository comicPanelFlowRepository;
    private final BookRepository bookRepository;
    private final UserRepository userRepository;
    private final AuthenticationService authenticationService;
    private final AiPanelDetectionService aiPanelDetectionService;
    private final PlatformTransactionManager transactionManager;
    private final NotificationService notificationService;
    private final LibraryVisibilityService libraryVisibilityService;
    private final ObjectMapper objectMapper;

    private static final Executor PANEL_SCAN_EXECUTOR =
            task -> Thread.ofVirtual().name("ai-panel-scan").start(task);

    private volatile boolean stopRequested = false;
    private final AtomicBoolean batchScanRunning = new AtomicBoolean(false);

    public void requestStop() {
        stopRequested = true;
    }

    @Transactional(readOnly = true)
    public Optional<String> getPanelFlow(Long bookId) {
        Long userId = getCurrentUserId();
        return comicPanelFlowRepository.findByBookIdAndUserId(bookId, userId)
                .map(ComicPanelFlowEntity::getFlowData);
    }

    @Transactional
    public void savePanelFlow(Long bookId, String flowData) {
        savePanelFlowInternal(bookId, flowData, getCurrentUserId());
    }

    private void savePanelFlowInternal(Long bookId, String flowData, Long userId) {
        Optional<ComicPanelFlowEntity> existing = comicPanelFlowRepository.findByBookIdAndUserId(bookId, userId);

        if (existing.isPresent()) {
            ComicPanelFlowEntity entity = existing.get();
            entity.setFlowData(flowData);
            comicPanelFlowRepository.save(entity);
            log.info("Updated comic panel flow for book {} by user {}", bookId, userId);
        } else {
            ComicPanelFlowEntity entity = ComicPanelFlowEntity.builder()
                    .book(findBook(bookId))
                    .user(findUser(userId))
                    .flowData(flowData)
                    .build();
            comicPanelFlowRepository.save(entity);
            log.info("Created comic panel flow for book {} by user {}", bookId, userId);
        }
    }

    @Transactional
    public void deletePanelFlow(Long bookId) {
        Long userId = getCurrentUserId();
        comicPanelFlowRepository.deleteByBookIdAndUserId(bookId, userId);
        log.info("Deleted comic panel flow for book {} by user {}", bookId, userId);
    }

    @Transactional
    public long deleteAllPanelFlowForCurrentUser() {
        Long userId = getCurrentUserId();
        long deleted = comicPanelFlowRepository.deleteByUserId(userId);
        log.info("Deleted {} comic panel flow records for user {}", deleted, userId);
        return deleted;
    }

    @Transactional(readOnly = true)
    public AiPanelFlowStatsResponse getPanelFlowStatsForCurrentUser() {
        return getPanelFlowStatsForCurrentUser(null);
    }

    @Transactional(readOnly = true)
    public AiPanelFlowStatsResponse getPanelFlowStatsForCurrentUser(Long libraryId) {
        Long userId = getCurrentUserId();
        ComicPanelFlowRepository.AiPanelFlowStatsProjection stats = libraryId == null
                ? comicPanelFlowRepository.findStatsByUserId(userId)
                : comicPanelFlowRepository.findStatsByUserIdAndLibraryId(userId, libraryId);

        List<ComicPanelFlowEntity> detailedStats = libraryId == null
                ? comicPanelFlowRepository.findAllByUserId(userId)
                : comicPanelFlowRepository.findAllByUserIdAndBookLibraryId(userId, libraryId);

        long totalPagesScanned = 0;
        long totalPanelsMapped = 0;
        AiPanelFlowBookHighlightResponse mostPagesScanned = null;
        AiPanelFlowBookHighlightResponse mostPanelsMapped = null;
        AiPanelFlowBookHighlightResponse highestPanelsPerPage = null;

        for (ComicPanelFlowEntity flow : detailedStats) {
            FlowCounts counts = summarizePanelFlow(flow.getFlowData());
            totalPagesScanned += counts.pageCount();
            totalPanelsMapped += counts.panelCount();

            AiPanelFlowBookHighlightResponse candidate = AiPanelFlowBookHighlightResponse.builder()
                    .bookId(flow.getBookId())
                    .title(getBookTitle(flow.getBook()))
                    .pageCount(counts.pageCount())
                    .panelCount(counts.panelCount())
                    .panelsPerPage(counts.panelsPerPage())
                    .build();

            if (isBetterPageLeader(candidate, mostPagesScanned)) {
                mostPagesScanned = candidate;
            }
            if (isBetterPanelLeader(candidate, mostPanelsMapped)) {
                mostPanelsMapped = candidate;
            }
            if (isBetterDensityLeader(candidate, highestPanelsPerPage)) {
                highestPanelsPerPage = candidate;
            }
        }

        return AiPanelFlowStatsResponse.builder()
                .scannedComicCount(stats != null ? stats.getScannedComicCount() : 0)
                .totalPagesScanned(totalPagesScanned)
                .totalPanelsMapped(totalPanelsMapped)
                .storedBytes(stats != null && stats.getStoredBytes() != null ? stats.getStoredBytes() : 0)
                .comicWithMostPagesScanned(mostPagesScanned)
                .comicWithMostPanelsMapped(mostPanelsMapped)
                .comicWithHighestPanelsPerPage(highestPanelsPerPage)
                .build();
    }

    @Transactional(readOnly = true)
    public List<AiPanelFlowDirectoryScanStatus> getDirectoryScanStatus(Long libraryId) {
        Long userId = getCurrentUserId();
        List<Object[]> rows = comicPanelFlowRepository.findScannedCountsByLibraryPath(userId, libraryId);

        return rows.stream()
                .map(row -> AiPanelFlowDirectoryScanStatus.builder()
                        .libraryPathId(((Number) row[0]).longValue())
                        .scannedComicCount(((Number) row[1]).longValue())
                        .build())
                .toList();
    }

    public String scanAndSavePanelFlow(Long bookId, String bookType) {
        String username = getCurrentUsername();
        BookEntity book = findBook(bookId);
        String bookTitle = getBookTitle(book);

        sendProgress(username, AiPanelScanProgressPayload.builder()
                .mode("BOOK")
                .event("STARTED")
                .bookId(bookId)
                .bookTitle(bookTitle)
                .message("Scanning comic pages...")
                .build());

        try {
            String flowData = aiPanelDetectionService.detectPanelFlow(bookId, bookType,
                    new SingleBookProgressListener(username, bookId, bookTitle));

            TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
            transactionTemplate.executeWithoutResult(status -> savePanelFlowInternal(bookId, flowData, getCurrentUserId()));

            sendProgress(username, AiPanelScanProgressPayload.builder()
                    .mode("BOOK")
                    .event("COMPLETED")
                    .bookId(bookId)
                    .bookTitle(bookTitle)
                    .message("Panel scan completed.")
                    .build());
            return flowData;
        } catch (RuntimeException ex) {
            sendProgress(username, AiPanelScanProgressPayload.builder()
                    .mode("BOOK")
                    .event("FAILED")
                    .bookId(bookId)
                    .bookTitle(bookTitle)
                    .message("Panel scan failed.")
                    .error(ex.getMessage())
                    .build());
            throw ex;
        }
    }

    public AiBulkScanResponse startScanMissingPanelFlow(List<Long> libraryPathIds) {
        List<Long> deduplicatedPathIds = deduplicateIds(libraryPathIds);
        if (deduplicatedPathIds.isEmpty()) {
            return AiBulkScanResponse.builder()
                    .started(false)
                    .totalEligibleBooks(0)
                    .missingBooks(0)
                    .alreadyScannedBooks(0)
                    .message("Select at least one library path.")
                    .build();
        }

        FableUser currentUser = authenticationService.getAuthenticatedUser();
        Long userId = currentUser.getId();
        String username = currentUser.getUsername();

        List<Long> candidateBookIds = bookRepository.findAllBookIdsByLibraryPathIdInAndBookType(deduplicatedPathIds, BookFileType.CBX);
        List<Long> scannedBookIds = candidateBookIds.isEmpty()
                ? List.of()
                : comicPanelFlowRepository.findScannedBookIdsByUserIdAndBookIdIn(userId, candidateBookIds);
        Set<Long> scannedBookIdSet = new LinkedHashSet<>(scannedBookIds);
        List<Long> missingBookIds = candidateBookIds.stream()
                .filter(bookId -> !scannedBookIdSet.contains(bookId))
                .toList();

        if (missingBookIds.isEmpty()) {
            return AiBulkScanResponse.builder()
                    .started(false)
                    .totalEligibleBooks(candidateBookIds.size())
                    .missingBooks(0)
                    .alreadyScannedBooks(scannedBookIds.size())
                    .message("All selected comics already have saved AI panel scans.")
                    .build();
        }

        if (!batchScanRunning.compareAndSet(false, true)) {
            return AiBulkScanResponse.builder()
                    .started(false)
                    .totalEligibleBooks(candidateBookIds.size())
                    .missingBooks(missingBookIds.size())
                    .alreadyScannedBooks(scannedBookIds.size())
                    .message("An AI panel scan is already running.")
                    .build();
        }

        stopRequested = false;
        CompletableFuture.runAsync(() -> runMissingScan(username, userId, missingBookIds, scannedBookIds.size()), PANEL_SCAN_EXECUTOR);

        return AiBulkScanResponse.builder()
                .started(true)
                .totalEligibleBooks(candidateBookIds.size())
                .missingBooks(missingBookIds.size())
                .alreadyScannedBooks(scannedBookIds.size())
                .message("Started scanning missing AI panel data in the background.")
                .build();
    }

    public AiBulkScanResponse startScanBooksPanelFlow(List<Long> bookIds, boolean rescan) {
        if (batchScanRunning.get()) {
            return AiBulkScanResponse.builder()
                    .started(false)
                    .totalEligibleBooks(0)
                    .missingBooks(0)
                    .alreadyScannedBooks(0)
                    .message("An AI panel scan is already running.")
                    .build();
        }

        List<Long> deduplicatedBookIds = deduplicateIds(bookIds);
        if (deduplicatedBookIds.isEmpty()) {
            return AiBulkScanResponse.builder()
                    .started(false)
                    .totalEligibleBooks(0)
                    .missingBooks(0)
                    .alreadyScannedBooks(0)
                    .message("Select at least one comic to scan.")
                    .build();
        }

        FableUser currentUser = authenticationService.getAuthenticatedUser();
        Long userId = currentUser.getId();
        String username = currentUser.getUsername();

        Set<Long> accessibleLibraryIds = libraryVisibilityService.getAccessibleLibraryIds(currentUser);
        if (accessibleLibraryIds.isEmpty()) {
            return AiBulkScanResponse.builder()
                    .started(false)
                    .totalEligibleBooks(0)
                    .missingBooks(0)
                    .alreadyScannedBooks(0)
                    .message("No accessible comics found in selection.")
                    .build();
        }

        List<Long> eligibleCbxIds = bookRepository.findAllBookIdsByIdInAndLibraryIdInAndBookType(
                deduplicatedBookIds,
                accessibleLibraryIds,
                BookFileType.CBX
        );
        if (eligibleCbxIds.isEmpty()) {
            return AiBulkScanResponse.builder()
                    .started(false)
                    .totalEligibleBooks(0)
                    .missingBooks(0)
                    .alreadyScannedBooks(0)
                    .message("No eligible CBX comics found in selection.")
                    .build();
        }

        List<Long> scannedBookIds = comicPanelFlowRepository.findScannedBookIdsByUserIdAndBookIdIn(userId, eligibleCbxIds);
        Set<Long> scannedBookIdSet = new LinkedHashSet<>(scannedBookIds);

        List<Long> targetBookIds = rescan
                ? eligibleCbxIds
                : eligibleCbxIds.stream().filter(id -> !scannedBookIdSet.contains(id)).toList();
        int skippedAlreadyScanned = rescan ? 0 : scannedBookIds.size();

        if (targetBookIds.isEmpty()) {
            return AiBulkScanResponse.builder()
                    .started(false)
                    .totalEligibleBooks(eligibleCbxIds.size())
                    .missingBooks(0)
                    .alreadyScannedBooks(scannedBookIds.size())
                    .message("All selected comics already have saved AI panel scans.")
                    .build();
        }

        if (!batchScanRunning.compareAndSet(false, true)) {
            return AiBulkScanResponse.builder()
                    .started(false)
                    .totalEligibleBooks(eligibleCbxIds.size())
                    .missingBooks(targetBookIds.size())
                    .alreadyScannedBooks(skippedAlreadyScanned)
                    .message("An AI panel scan is already running.")
                    .build();
        }

        stopRequested = false;
        CompletableFuture.runAsync(() -> runMissingScan(username, userId, targetBookIds, skippedAlreadyScanned), PANEL_SCAN_EXECUTOR);

        return AiBulkScanResponse.builder()
                .started(true)
                .totalEligibleBooks(eligibleCbxIds.size())
                .missingBooks(targetBookIds.size())
                .alreadyScannedBooks(skippedAlreadyScanned)
                .message(targetBookIds.size() == 1
                        ? "Started AI panel scan in the background."
                        : "Started AI panel scan for " + targetBookIds.size() + " comics in the background.")
                .build();
    }

    private Long getCurrentUserId() {
        return authenticationService.getAuthenticatedUser().getId();
    }

    private String getCurrentUsername() {
        return authenticationService.getAuthenticatedUser().getUsername();
    }

    private BookEntity findBook(Long bookId) {
        return bookRepository.findByIdWithBookFiles(bookId)
                .orElseThrow(() -> new EntityNotFoundException("Book not found: " + bookId));
    }

    private FableUserEntity findUser(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User not found: " + userId));
    }

    private void runMissingScan(String username, Long userId, List<Long> missingBookIds, int alreadyScannedBooks) {
        int completedBooks = 0;
        int skippedWithError = 0;
        int processedPages = 0;
        int panelsFound = 0;
        int pagesWithPanels = 0;

        sendProgress(username, AiPanelScanProgressPayload.builder()
                .mode("BATCH")
                .event("STARTED")
                .completedBooks(0)
                .totalBooks(missingBookIds.size())
                .skippedBooks(alreadyScannedBooks)
                .processedPages(0)
                .panelsFound(0)
                .pagesWithPanels(0)
                .message("Starting missing AI panel scan.")
                .build());

        try {
            for (Long bookId : missingBookIds) {
                if (stopRequested) {
                    sendProgress(username, AiPanelScanProgressPayload.builder()
                            .mode("BATCH")
                            .event("STOPPED")
                            .completedBooks(completedBooks)
                            .totalBooks(missingBookIds.size())
                            .skippedBooks(alreadyScannedBooks)
                            .processedPages(processedPages)
                            .panelsFound(panelsFound)
                            .pagesWithPanels(pagesWithPanels)
                            .message("Scan stopped by user.")
                            .build());
                    return;
                }
                BookEntity book = findBook(bookId);
                String bookTitle = getBookTitle(book);
                BatchBookProgress batchProgress = new BatchBookProgress(username, bookId, bookTitle, completedBooks, missingBookIds.size(), alreadyScannedBooks + skippedWithError, processedPages, panelsFound, pagesWithPanels);

                try {
                    String flowData = aiPanelDetectionService.detectPanelFlow(bookId, "CBX", batchProgress);

                    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
                    transactionTemplate.executeWithoutResult(status -> savePanelFlowInternal(bookId, flowData, userId));

                    completedBooks++;
                    processedPages += batchProgress.getFinalProcessedPages();
                    panelsFound += batchProgress.getFinalPanelsFound();
                    pagesWithPanels += batchProgress.getFinalPagesWithPanels();

                    sendProgress(username, AiPanelScanProgressPayload.builder()
                            .mode("BATCH")
                            .event("BOOK_COMPLETED")
                            .bookId(bookId)
                            .bookTitle(bookTitle)
                            .completedBooks(completedBooks)
                            .totalBooks(missingBookIds.size())
                            .skippedBooks(alreadyScannedBooks + skippedWithError)
                            .processedPages(processedPages)
                            .panelsFound(panelsFound)
                            .pagesWithPanels(pagesWithPanels)
                            .message("Saved AI panel scan.")
                            .build());
                } catch (AiPanelDetectionService.ScanStoppedException e) {
                    throw e;
                } catch (Exception bookEx) {
                    skippedWithError++;
                    log.warn("Skipping book {} ({}) in panel scan due to error: {}", bookId, bookTitle, bookEx.getMessage());
                    sendProgress(username, AiPanelScanProgressPayload.builder()
                            .mode("BATCH")
                            .event("BOOK_SKIPPED")
                            .bookId(bookId)
                            .bookTitle(bookTitle)
                            .completedBooks(completedBooks)
                            .totalBooks(missingBookIds.size())
                            .skippedBooks(alreadyScannedBooks + skippedWithError)
                            .processedPages(processedPages)
                            .panelsFound(panelsFound)
                            .pagesWithPanels(pagesWithPanels)
                            .message("Skipped: " + bookEx.getMessage())
                            .error(bookEx.getMessage())
                            .build());
                }
            }

            sendProgress(username, AiPanelScanProgressPayload.builder()
                    .mode("BATCH")
                    .event("COMPLETED")
                    .completedBooks(completedBooks)
                    .totalBooks(missingBookIds.size())
                    .skippedBooks(alreadyScannedBooks + skippedWithError)
                    .processedPages(processedPages)
                    .panelsFound(panelsFound)
                    .pagesWithPanels(pagesWithPanels)
                    .message("Missing AI panel scan completed.")
                    .build());
        } catch (AiPanelDetectionService.ScanStoppedException e) {
            log.info("AI panel scan stopped by user after {} completed books", completedBooks);
            sendProgress(username, AiPanelScanProgressPayload.builder()
                    .mode("BATCH")
                    .event("STOPPED")
                    .completedBooks(completedBooks)
                    .totalBooks(missingBookIds.size())
                    .skippedBooks(alreadyScannedBooks)
                    .processedPages(processedPages)
                    .panelsFound(panelsFound)
                    .pagesWithPanels(pagesWithPanels)
                    .message("Scan stopped by user.")
                    .build());
        } catch (Exception ex) {
            log.error("Failed to complete missing AI panel scan for user {}", username, ex);
            sendProgress(username, AiPanelScanProgressPayload.builder()
                    .mode("BATCH")
                    .event("FAILED")
                    .completedBooks(completedBooks)
                    .totalBooks(missingBookIds.size())
                    .skippedBooks(alreadyScannedBooks)
                    .processedPages(processedPages)
                    .panelsFound(panelsFound)
                    .pagesWithPanels(pagesWithPanels)
                    .message("Missing AI panel scan failed.")
                    .error(ex.getMessage())
                    .build());
        } finally {
            batchScanRunning.set(false);
        }
    }

    private void sendProgress(String username, AiPanelScanProgressPayload payload) {
        notificationService.sendMessageToUser(username, Topic.AI_PANEL_SCAN_PROGRESS, payload);
    }

    private List<Long> deduplicateIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }

        List<Long> deduplicated = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        for (Long id : ids) {
            if (id != null && seen.add(id)) {
                deduplicated.add(id);
            }
        }
        return deduplicated;
    }

    private String getBookTitle(BookEntity book) {
        if (book.getMetadata() != null && book.getMetadata().getTitle() != null && !book.getMetadata().getTitle().isBlank()) {
            return book.getMetadata().getTitle();
        }
        if (book.getPrimaryBookFile() != null && book.getPrimaryBookFile().getFileName() != null && !book.getPrimaryBookFile().getFileName().isBlank()) {
            return book.getPrimaryBookFile().getFileName();
        }
        return "Unknown Comic";
    }

    private FlowCounts summarizePanelFlow(String flowData) {
        if (flowData == null || flowData.isBlank()) {
            return FlowCounts.EMPTY;
        }

        try {
            JsonNode pages = objectMapper.readTree(flowData).path("pages");
            if (!pages.isArray()) {
                return FlowCounts.EMPTY;
            }

            long pageCount = 0;
            long panelCount = 0;
            for (JsonNode page : pages) {
                pageCount++;
                JsonNode panels = page.path("panels");
                if (panels.isArray()) {
                    panelCount += panels.size();
                }
            }

            return new FlowCounts(pageCount, panelCount);
        } catch (Exception ex) {
            log.warn("Failed to parse AI panel-flow stats payload", ex);
            return FlowCounts.EMPTY;
        }
    }

    private boolean isBetterPageLeader(AiPanelFlowBookHighlightResponse candidate, AiPanelFlowBookHighlightResponse current) {
        if (current == null) {
            return true;
        }
        if (candidate.getPageCount() != current.getPageCount()) {
            return candidate.getPageCount() > current.getPageCount();
        }
        if (candidate.getPanelCount() != current.getPanelCount()) {
            return candidate.getPanelCount() > current.getPanelCount();
        }
        return candidate.getTitle().compareToIgnoreCase(current.getTitle()) < 0;
    }

    private boolean isBetterPanelLeader(AiPanelFlowBookHighlightResponse candidate, AiPanelFlowBookHighlightResponse current) {
        if (current == null) {
            return true;
        }
        if (candidate.getPanelCount() != current.getPanelCount()) {
            return candidate.getPanelCount() > current.getPanelCount();
        }
        if (candidate.getPageCount() != current.getPageCount()) {
            return candidate.getPageCount() > current.getPageCount();
        }
        return candidate.getTitle().compareToIgnoreCase(current.getTitle()) < 0;
    }

    private boolean isBetterDensityLeader(AiPanelFlowBookHighlightResponse candidate, AiPanelFlowBookHighlightResponse current) {
        if (candidate.getPageCount() <= 0) {
            return false;
        }
        if (current == null) {
            return true;
        }

        int densityComparison = Double.compare(candidate.getPanelsPerPage(), current.getPanelsPerPage());
        if (densityComparison != 0) {
            return densityComparison > 0;
        }
        if (candidate.getPanelCount() != current.getPanelCount()) {
            return candidate.getPanelCount() > current.getPanelCount();
        }
        return candidate.getTitle().compareToIgnoreCase(current.getTitle()) < 0;
    }

    private record FlowCounts(long pageCount, long panelCount) {
        private static final FlowCounts EMPTY = new FlowCounts(0, 0);

        private double panelsPerPage() {
            return pageCount > 0 ? (double) panelCount / pageCount : 0;
        }
    }

    private class SingleBookProgressListener implements AiPanelDetectionService.AiPanelDetectionProgressListener {
        private final String username;
        private final Long bookId;
        private final String bookTitle;

        private SingleBookProgressListener(String username, Long bookId, String bookTitle) {
            this.username = username;
            this.bookId = bookId;
            this.bookTitle = bookTitle;
        }

        @Override
        public void onScanStarted(int totalPages) {
            sendProgress(username, AiPanelScanProgressPayload.builder()
                    .mode("BOOK")
                    .event("BOOK_STARTED")
                    .bookId(bookId)
                    .bookTitle(bookTitle)
                    .processedPages(0)
                    .totalPages(totalPages)
                    .panelsFound(0)
                    .pagesWithPanels(0)
                    .message("Scanning comic pages...")
                    .build());
        }

        @Override
        public void onPageProcessed(int pageNumber, int processedPages, int totalPages, int pagePanelsFound, int totalPanelsFound, int currentPagesWithPanels) {
            sendProgress(username, AiPanelScanProgressPayload.builder()
                    .mode("BOOK")
                    .event("PAGE_SCANNED")
                    .bookId(bookId)
                    .bookTitle(bookTitle)
                    .processedPages(processedPages)
                    .totalPages(totalPages)
                    .panelsFound(totalPanelsFound)
                    .pagesWithPanels(currentPagesWithPanels)
                    .message("Discovered panels while scanning pages.")
                    .build());
        }

        @Override
        public void onScanCompleted(int processedPages, int totalPages, int totalPanelsFound, int currentPagesWithPanels) {
            sendProgress(username, AiPanelScanProgressPayload.builder()
                    .mode("BOOK")
                    .event("BOOK_COMPLETED")
                    .bookId(bookId)
                    .bookTitle(bookTitle)
                    .processedPages(processedPages)
                    .totalPages(totalPages)
                    .panelsFound(totalPanelsFound)
                    .pagesWithPanels(currentPagesWithPanels)
                    .message("Panel scan finished. Saving results...")
                    .build());
        }
    }

    private class BatchBookProgress implements AiPanelDetectionService.AiPanelDetectionProgressListener {
        private final String username;
        private final Long bookId;
        private final String bookTitle;
        private final int completedBooksBefore;
        private final int totalBooks;
        private final int skippedBooks;
        private final int processedPagesBefore;
        private final int panelsFoundBefore;
        private final int pagesWithPanelsBefore;

        private int finalProcessedPages;
        private int finalPanelsFound;
        private int finalPagesWithPanels;

        private BatchBookProgress(String username,
                                  Long bookId,
                                  String bookTitle,
                                  int completedBooksBefore,
                                  int totalBooks,
                                  int skippedBooks,
                                  int processedPagesBefore,
                                  int panelsFoundBefore,
                                  int pagesWithPanelsBefore) {
            this.username = username;
            this.bookId = bookId;
            this.bookTitle = bookTitle;
            this.completedBooksBefore = completedBooksBefore;
            this.totalBooks = totalBooks;
            this.skippedBooks = skippedBooks;
            this.processedPagesBefore = processedPagesBefore;
            this.panelsFoundBefore = panelsFoundBefore;
            this.pagesWithPanelsBefore = pagesWithPanelsBefore;
        }

        @Override
        public void onScanStarted(int totalPages) {
            sendProgress(username, AiPanelScanProgressPayload.builder()
                    .mode("BATCH")
                    .event("BOOK_STARTED")
                    .bookId(bookId)
                    .bookTitle(bookTitle)
                    .completedBooks(completedBooksBefore)
                    .totalBooks(totalBooks)
                    .skippedBooks(skippedBooks)
                    .processedPages(processedPagesBefore)
                    .totalPages(processedPagesBefore + totalPages)
                    .panelsFound(panelsFoundBefore)
                    .pagesWithPanels(pagesWithPanelsBefore)
                    .message("Scanning comic pages...")
                    .build());
        }

        @Override
        public void onPageProcessed(int pageNumber, int processedPages, int totalPages, int pagePanelsFound, int totalPanelsFound, int currentPagesWithPanels) {
            this.finalProcessedPages = processedPages;
            this.finalPanelsFound = totalPanelsFound;
            this.finalPagesWithPanels = currentPagesWithPanels;

            sendProgress(username, AiPanelScanProgressPayload.builder()
                    .mode("BATCH")
                    .event("PAGE_SCANNED")
                    .bookId(bookId)
                    .bookTitle(bookTitle)
                    .completedBooks(completedBooksBefore)
                    .totalBooks(totalBooks)
                    .skippedBooks(skippedBooks)
                    .processedPages(processedPagesBefore + processedPages)
                    .totalPages(processedPagesBefore + totalPages)
                    .panelsFound(panelsFoundBefore + totalPanelsFound)
                    .pagesWithPanels(pagesWithPanelsBefore + currentPagesWithPanels)
                    .message("Discovered panels while scanning pages.")
                    .build());
        }

        @Override
        public void onScanCompleted(int processedPages, int totalPages, int totalPanelsFound, int currentPagesWithPanels) {
            this.finalProcessedPages = processedPages;
            this.finalPanelsFound = totalPanelsFound;
            this.finalPagesWithPanels = currentPagesWithPanels;
        }

        private int getFinalProcessedPages() {
            return finalProcessedPages;
        }

        private int getFinalPanelsFound() {
            return finalPanelsFound;
        }

        private int getFinalPagesWithPanels() {
            return finalPagesWithPanels;
        }

        @Override
        public boolean shouldStop() {
            return stopRequested;
        }
    }
}
