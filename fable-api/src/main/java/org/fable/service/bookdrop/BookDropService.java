package org.fable.service.bookdrop;

import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.fable.config.AppProperties;
import org.fable.config.security.service.AuthenticationService;
import org.fable.exception.ApiError;
import org.fable.mapper.BookdropFileMapper;
import org.fable.model.FileProcessResult;
import org.fable.model.MetadataUpdateContext;
import org.fable.model.MetadataUpdateWrapper;
import org.fable.model.dto.BookMetadata;
import org.fable.model.dto.BookdropFile;
import org.fable.model.dto.BookdropFileNotification;
import org.fable.model.dto.FableUser;
import org.fable.model.dto.request.BookdropFinalizeRequest;
import org.fable.model.dto.response.BookdropFileResult;
import org.fable.model.dto.response.BookdropFinalizeResult;
import org.fable.model.dto.settings.LibraryFile;
import org.fable.model.entity.BookEntity;
import org.fable.model.entity.BookdropFileEntity;
import org.fable.model.entity.LibraryEntity;
import org.fable.model.entity.LibraryPathEntity;
import org.fable.model.enums.BookFileExtension;
import org.fable.model.enums.BookFileType;
import org.fable.model.enums.MetadataReplaceMode;
import org.fable.model.websocket.Topic;
import org.fable.repository.BookRepository;
import org.fable.repository.BookdropFileRepository;
import org.fable.repository.LibraryRepository;
import org.fable.service.FailureNotificationService;
import org.fable.service.NotificationService;
import org.fable.service.file.FileMovingHelper;
import org.fable.service.fileprocessor.BookFileProcessor;
import org.fable.service.fileprocessor.BookFileProcessorRegistry;
import org.fable.service.kobo.KoboAutoShelfService;
import org.fable.service.library.LibraryVisibilityService;
import org.fable.service.metadata.MetadataRefreshService;
import org.fable.service.monitoring.MonitoringRegistrationService;
import org.fable.util.FileUtils;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Slf4j
@AllArgsConstructor
@Service
public class BookDropService {

    private final BookdropFileRepository bookdropFileRepository;
    private final LibraryRepository libraryRepository;
    private final BookRepository bookRepository;
    private final BookdropMonitoringService bookdropMonitoringService;
    private final NotificationService notificationService;
    private final org.fable.service.event.BookEventBroadcaster bookEventBroadcaster;
    private final FailureNotificationService failureNotificationService;
    private final MetadataRefreshService metadataRefreshService;
    private final BookdropNotificationService bookdropNotificationService;
    private final BookFileProcessorRegistry processorRegistry;
    private final AppProperties appProperties;
    private final BookdropFileMapper mapper;
    private final ObjectMapper objectMapper;
    private final FileMovingHelper fileMovingHelper;
    private final MonitoringRegistrationService monitoringRegistrationService;
    private final KoboAutoShelfService koboAutoShelfService;
    private final AuthenticationService authenticationService;
    private final BookdropInboxService bookdropInboxService;
    private final LibraryVisibilityService libraryVisibilityService;

    private static final int CHUNK_SIZE = 100;

    public BookdropFileNotification getFileNotificationSummary() {
        FableUser user = authenticationService.getAuthenticatedUser();
        long pendingCount;
        long totalCount;
        if (bookdropInboxService.isAdminUser(user)) {
            pendingCount = bookdropFileRepository.countByStatusAndOwnerUserIdIsNull(BookdropFileEntity.Status.PENDING_REVIEW);
            totalCount = bookdropFileRepository.countByOwnerUserIdIsNull();
        } else if (user != null && user.getId() != null) {
            pendingCount = bookdropFileRepository.countByStatusAndOwnerUserId(BookdropFileEntity.Status.PENDING_REVIEW, user.getId());
            totalCount = bookdropFileRepository.countByOwnerUserId(user.getId());
        } else {
            pendingCount = 0;
            totalCount = 0;
        }
        return new BookdropFileNotification((int) pendingCount, (int) totalCount, Instant.now().toString());
    }

    public Page<BookdropFile> getFilesByStatus(String status, Pageable pageable) {
        FableUser user = authenticationService.getAuthenticatedUser();
        boolean pending = "pending".equalsIgnoreCase(status);
        if (bookdropInboxService.isAdminUser(user)) {
            if (pending) {
                return bookdropFileRepository
                        .findAllByStatusAndOwnerUserIdIsNull(BookdropFileEntity.Status.PENDING_REVIEW, pageable)
                        .map(mapper::toDto);
            }
            return bookdropFileRepository.findAllByOwnerUserIdIsNull(pageable).map(mapper::toDto);
        }
        Long ownerId = user != null ? user.getId() : null;
        if (ownerId == null) {
            return Page.empty(pageable);
        }
        if (pending) {
            return bookdropFileRepository
                    .findAllByStatusAndOwnerUserId(BookdropFileEntity.Status.PENDING_REVIEW, ownerId, pageable)
                    .map(mapper::toDto);
        }
        return bookdropFileRepository.findAllByOwnerUserId(ownerId, pageable).map(mapper::toDto);
    }

    public Resource getBookdropCover(long bookdropId) {
        BookdropFileEntity entity = bookdropFileRepository.findById(bookdropId).orElse(null);
        if (entity == null || !canAccessBookdropFile(entity)) {
            return null;
        }
        String coverPath = Paths.get(appProperties.getPathConfig(), "bookdrop_temp", bookdropId + ".jpg").toString();
        File coverFile = new File(coverPath);
        if (coverFile.exists() && coverFile.isFile()) {
            return new FileSystemResource(coverFile.toPath());
        } else {
            return null;
        }
    }

    public BookdropFinalizeResult finalizeImport(BookdropFinalizeRequest request) {
        try {
            bookdropMonitoringService.pauseMonitoring();
            return processFinalizationRequest(request);
        } finally {
            bookdropMonitoringService.resumeMonitoring();
            log.info("Bookdrop monitoring resumed");
        }
    }

    public void discardSelectedFiles(boolean selectAll, List<Long> excludedIds, List<Long> selectedIds) {
        bookdropMonitoringService.pauseMonitoring();

        AtomicInteger deletedFiles = new AtomicInteger();
        AtomicInteger deletedDirs = new AtomicInteger();
        AtomicInteger deletedCovers = new AtomicInteger();

        try {
            List<BookdropFileEntity> filesToDelete = getFilesToDelete(selectAll, excludedIds, selectedIds);
            deleteFilesAndCovers(filesToDelete, deletedFiles, deletedCovers);

            FableUser user = authenticationService.getAuthenticatedUser();
            Path inboxRoot = bookdropInboxService.resolveInboxForUser(user);
            if (Files.exists(inboxRoot)) {
                deleteEmptyDirectories(inboxRoot, deletedDirs);
            }

            bookdropFileRepository.deleteAllById(filesToDelete.stream().map(BookdropFileEntity::getId).toList());
            log.info("Deleted {} bookdrop DB entries", filesToDelete.size());

            bookdropNotificationService.sendBookdropFileSummaryNotification();
            log.info("Bookdrop cleanup summary: deleted {} files, {} folders, {} DB entries, {} covers",
                    deletedFiles.get(), deletedDirs.get(), filesToDelete.size(), deletedCovers.get());

        } finally {
            bookdropMonitoringService.resumeMonitoring();
            log.info("Bookdrop monitoring resumed after cleanup (library monitoring unaffected)");
        }
    }

    private BookdropFinalizeResult processFinalizationRequest(BookdropFinalizeRequest request) {
        BookdropFinalizeResult results = BookdropFinalizeResult.builder()
                .processedAt(Instant.now())
                .totalFiles(0)
                .successfullyImported(0)
                .failed(0)
                .build();

        Long defaultLibraryId = request.getDefaultLibraryId();
        Long defaultPathId = request.getDefaultPathId();
        Map<Long, BookdropFinalizeRequest.BookdropFinalizeFile> metadataById = getMetadataMap(request);

        AtomicInteger failedCount = new AtomicInteger();
        AtomicInteger totalFilesProcessed = new AtomicInteger();

        log.info("Starting finalizeImport: selectAll={}, provided file count={}, defaultLibraryId={}, defaultPathId={}", request.getSelectAll(), metadataById.size(), defaultLibraryId, defaultPathId);

        if (Boolean.TRUE.equals(request.getSelectAll())) {
            processAllFiles(request, metadataById, defaultLibraryId, defaultPathId, results, failedCount, totalFilesProcessed);
        } else {
            processSelectedFiles(request, metadataById, defaultLibraryId, defaultPathId, results, failedCount, totalFilesProcessed);
        }

        updateFinalResults(results, totalFilesProcessed, failedCount);
        return results;
    }

    private Map<Long, BookdropFinalizeRequest.BookdropFinalizeFile> getMetadataMap(BookdropFinalizeRequest request) {
        return Optional.ofNullable(request.getFiles())
                .orElse(List.of())
                .stream()
                .collect(Collectors.toMap(BookdropFinalizeRequest.BookdropFinalizeFile::getFileId, Function.identity()));
    }

    private void processAllFiles(BookdropFinalizeRequest request,
                                 Map<Long, BookdropFinalizeRequest.BookdropFinalizeFile> metadataById,
                                 Long defaultLibraryId,
                                 Long defaultPathId,
                                 BookdropFinalizeResult results,
                                 AtomicInteger failedCount,
                                 AtomicInteger totalFilesProcessed) {
        List<Long> excludedIds = Optional.ofNullable(request.getExcludedIds()).orElse(List.of());
        List<Long> allIds = resolveScopedFileIds(true, excludedIds, List.of());
        log.info("SelectAll: Total files to finalize (after exclusions): {}, Excluded IDs: {}", allIds.size(), excludedIds);

        processFileChunks(allIds, metadataById, defaultLibraryId, defaultPathId, results, failedCount, totalFilesProcessed);
    }

    private void processSelectedFiles(BookdropFinalizeRequest request,
                                      Map<Long, BookdropFinalizeRequest.BookdropFinalizeFile> metadataById,
                                      Long defaultLibraryId,
                                      Long defaultPathId,
                                      BookdropFinalizeResult results,
                                      AtomicInteger failedCount,
                                      AtomicInteger totalFilesProcessed) {
        List<Long> requestedIds = Optional.ofNullable(request.getFiles())
                .orElse(List.of())
                .stream()
                .map(BookdropFinalizeRequest.BookdropFinalizeFile::getFileId)
                .toList();
        List<Long> ids = resolveScopedFileIds(false, List.of(), requestedIds);

        log.info("Processing {} manually selected files in chunks of {}. File IDs: {}", ids.size(), CHUNK_SIZE, ids);
        processFileChunks(ids, metadataById, defaultLibraryId, defaultPathId, results, failedCount, totalFilesProcessed);
    }

    private void processFileChunks(List<Long> ids,
                                   Map<Long, BookdropFinalizeRequest.BookdropFinalizeFile> metadataById,
                                   Long defaultLibraryId,
                                   Long defaultPathId,
                                   BookdropFinalizeResult results,
                                   AtomicInteger failedCount,
                                   AtomicInteger totalFilesProcessed) {

        // Collect all libraries that will be affected by moves
        Set<Long> affectedLibraries = collectAffectedLibraries(ids, metadataById, defaultLibraryId, defaultPathId);

        // Unregister monitoring for all affected libraries
        unregisterAffectedLibraries(affectedLibraries);

        try {
            for (int i = 0; i < ids.size(); i += CHUNK_SIZE) {
                int end = Math.min(i + CHUNK_SIZE, ids.size());
                List<Long> chunk = ids.subList(i, end);

                log.info("Processing chunk {}/{} ({} files): IDs={}", (i / CHUNK_SIZE + 1), (int) Math.ceil((double) ids.size() / CHUNK_SIZE), chunk.size(), chunk);

                List<BookdropFileEntity> chunkFiles = bookdropFileRepository.findAllById(chunk);
                Map<Long, BookdropFileEntity> fileMap = chunkFiles.stream().collect(Collectors.toMap(BookdropFileEntity::getId, Function.identity()));

                for (Long id : chunk) {
                    BookdropFileEntity file = fileMap.get(id);
                    if (file == null) {
                        log.warn("File ID {} missing in DB during finalizeImport chunk processing", id);
                        failedCount.incrementAndGet();
                        totalFilesProcessed.incrementAndGet();
                        continue;
                    }
                    processFile(file, metadataById.get(id), defaultLibraryId, defaultPathId, results, failedCount);
                    totalFilesProcessed.incrementAndGet();
                }
            }
        } finally {
            // Re-register monitoring for all affected libraries
            reregisterAffectedLibraries(affectedLibraries);
        }
    }

    private Set<Long> collectAffectedLibraries(List<Long> ids,
                                               Map<Long, BookdropFinalizeRequest.BookdropFinalizeFile> metadataById,
                                               Long defaultLibraryId,
                                               Long defaultPathId) {
        Set<Long> affectedLibraries = new HashSet<>();

        List<BookdropFileEntity> files = bookdropFileRepository.findAllById(ids);

        for (BookdropFileEntity fileEntity : files) {
            try {
                FileProcessingContext context = prepareFileProcessingContext(fileEntity, metadataById.get(fileEntity.getId()), defaultLibraryId, defaultPathId);
                affectedLibraries.add(context.libraryId());
            } catch (Exception e) {
                log.warn("Failed to determine library for file {}: {}", fileEntity.getId(), e.getMessage());
            }
        }

        log.info("Collected {} unique libraries for monitoring unregistration: {}", affectedLibraries.size(), affectedLibraries);
        return affectedLibraries;
    }

    private void unregisterAffectedLibraries(Set<Long> libraryIds) {
        int unregisteredCount = 0;
        for (Long libraryId : libraryIds) {
            if (monitoringRegistrationService.isLibraryMonitored(libraryId)) {
                monitoringRegistrationService.unregisterLibrary(libraryId);
                unregisteredCount++;
                log.debug("Unregistered library {} from monitoring", libraryId);
            }
        }
        log.info("Unregistered {} libraries from monitoring", unregisteredCount);
    }

    private void reregisterAffectedLibraries(Set<Long> libraryIds) {
        int reregisteredCount = 0;
        for (Long libraryId : libraryIds) {
            try {
                LibraryEntity library = libraryRepository.findById(libraryId).orElse(null);
                if (library != null && library.isWatch()) {
                    for (LibraryPathEntity libPath : library.getLibraryPaths()) {
                        Path libraryRoot = Path.of(libPath.getPath());
                        monitoringRegistrationService.registerLibraryPaths(libraryId, libraryRoot);
                        log.debug("Re-registered library {} path {} for monitoring", libraryId, libraryRoot);
                    }
                    reregisteredCount++;
                }
            } catch (Exception e) {
                log.warn("Failed to re-register library {} for monitoring: {}", libraryId, e.getMessage());
            }
        }
        log.info("Re-registered {} libraries for monitoring", reregisteredCount);
    }

    private void updateFinalResults(BookdropFinalizeResult results, AtomicInteger totalFilesProcessed, AtomicInteger failedCount) {
        results.setTotalFiles(totalFilesProcessed.get());
        results.setFailed(failedCount.get());
        results.setSuccessfullyImported(totalFilesProcessed.get() - failedCount.get());

        log.info("Finalization complete. Success: {}, Failed: {}, Total processed: {}",
                results.getSuccessfullyImported(),
                results.getFailed(),
                results.getTotalFiles());
        if (results.getFailed() > 0) {
            failureNotificationService.reportError(
                    "Bookdrop finalize finished with " + results.getFailed()
                            + " failure(s) out of " + results.getTotalFiles() + " file(s)");
        }
    }

    private void processFile(BookdropFileEntity fileEntity,
                             BookdropFinalizeRequest.BookdropFinalizeFile fileReq,
                             Long defaultLibraryId,
                             Long defaultPathId,
                             BookdropFinalizeResult results,
                             AtomicInteger failedCount) {
        try {
            FileProcessingContext context = prepareFileProcessingContext(fileEntity, fileReq, defaultLibraryId, defaultPathId);
            BookdropFileResult result = moveFile(context.libraryId, context.pathId, context.metadata, fileEntity);

            results.getResults().add(result);
            if (!result.isSuccess()) {
                log.warn("Finalization failed (non-exception) for file id={}, name={}, message={}", fileEntity.getId(), fileEntity.getFileName(), result.getMessage());
                failedCount.incrementAndGet();
            } else {
                log.info("Successfully finalized file id={}, name={}", fileEntity.getId(), fileEntity.getFileName());
            }

        } catch (Exception e) {
            failedCount.incrementAndGet();
            String msg = String.format("Error finalizing file [id=%s, name=%s]: %s", fileEntity.getId(), fileEntity.getFileName(), e.getMessage());
            log.error(msg, e);
        }
    }

    private FileProcessingContext prepareFileProcessingContext(BookdropFileEntity fileEntity,
                                                               BookdropFinalizeRequest.BookdropFinalizeFile fileReq,
                                                               Long defaultLibraryId,
                                                               Long defaultPathId) throws Exception {
        Long libraryId;
        Long pathId;
        BookMetadata metadata;

        if (fileReq != null) {
            libraryId = fileReq.getLibraryId() != null ? fileReq.getLibraryId() : defaultLibraryId;
            pathId = fileReq.getPathId() != null ? fileReq.getPathId() : defaultPathId;
            metadata = fileReq.getMetadata();
            log.debug("Processing fileId={}, fileName={} with provided metadata, libraryId={}, pathId={}", fileEntity.getId(), fileEntity.getFileName(), libraryId, pathId);
        } else {
            if (defaultLibraryId == null || defaultPathId == null) {
                log.warn("Missing default metadata for fileId={}", fileEntity.getId());
                throw ApiError.GENERIC_BAD_REQUEST.createException("Missing metadata and defaults for fileId=" + fileEntity.getId());
            }

            metadata = fileEntity.getFetchedMetadata() != null
                    ? objectMapper.readValue(fileEntity.getFetchedMetadata(), BookMetadata.class)
                    : objectMapper.readValue(fileEntity.getOriginalMetadata(), BookMetadata.class);

            libraryId = defaultLibraryId;
            pathId = defaultPathId;
            log.debug("Processing fileId={}, fileName={} with default metadata, libraryId={}, pathId={}", fileEntity.getId(), fileEntity.getFileName(), libraryId, pathId);
        }

        return new FileProcessingContext(libraryId, pathId, metadata);
    }

    private BookdropFileResult moveFile(long libraryId, long pathId, BookMetadata metadata, BookdropFileEntity bookdropFile) {
        if (!canAccessBookdropFile(bookdropFile)) {
            return failureResult(bookdropFile.getFileName(), "File is outside your BookDrop inbox");
        }

        FableUser user = authenticationService.getAuthenticatedUser();
        if (!libraryVisibilityService.isLibraryAccessible(user, libraryId)) {
            return failureResult(bookdropFile.getFileName(), "You do not have access to the target library");
        }

        LibraryEntity library = libraryRepository.findById(libraryId)
                .orElseThrow(() -> ApiError.LIBRARY_NOT_FOUND.createException(libraryId));

        LibraryPathEntity path = library.getLibraryPaths().stream()
                .filter(p -> p.getId().equals(pathId))
                .findFirst()
                .orElseThrow(() -> ApiError.INVALID_LIBRARY_PATH.createException(libraryId));

        BookFileType fileType = BookFileExtension.fromFileName(bookdropFile.getFileName())
                .map(BookFileExtension::getType)
                .orElseThrow(() -> ApiError.INVALID_FILE_FORMAT.createException("Unsupported file extension"));

        if (!isFormatAllowed(library, fileType)) {
            return failureResult(bookdropFile.getFileName(),
                    "Format '" + fileType.name() + "' is not allowed in library '" + library.getName() + "'");
        }

        String filePattern = fileMovingHelper.getFileNamingPattern(library);
        Path source = Path.of(bookdropFile.getFilePath());
        Path target = fileMovingHelper.generateNewFilePath(path.getPath(), metadata, filePattern, bookdropFile.getFilePath());
        File targetFile = target.toFile();

        log.debug("Preparing to move file id={}, name={}, source={}, target={}, library={}, path={}", bookdropFile.getId(), bookdropFile.getFileName(), source, target, library.getName(), path.getPath());

        if (!Files.exists(source)) {
            bookdropFileRepository.deleteById(bookdropFile.getId());
            log.warn("Source file [id={}] not found at '{}'. Deleting entry from DB.", bookdropFile.getId(), source);
            bookdropNotificationService.sendBookdropFileSummaryNotification();
            return failureResult(targetFile.getName(), "Source file does not exist in bookdrop folder");
        }

        if (targetFile.exists()) {
            log.warn("Target file already exists: id={}, name={}, target={}", bookdropFile.getId(), bookdropFile.getFileName(), target);
            return failureResult(targetFile.getName(), "File already exists in the library '" + library.getName() + "'");
        }

        return performFileMove(bookdropFile, source, target, library, path, metadata);
    }

    private BookdropFileResult performFileMove(BookdropFileEntity bookdropFile, Path source, Path target, LibraryEntity library, LibraryPathEntity path, BookMetadata metadata) {
        Path tempPath = null;
        try {
            String suffix = "";
            String fileName = bookdropFile.getFileName();
            int lastDotIndex = fileName.lastIndexOf('.');
            if (lastDotIndex >= 0) {
                suffix = fileName.substring(lastDotIndex);
            }
            tempPath = Files.createTempFile("bookdrop-finalize-", suffix);
            Files.copy(source, tempPath, StandardCopyOption.REPLACE_EXISTING);

            Files.createDirectories(target.getParent());
            Files.move(tempPath, target, StandardCopyOption.REPLACE_EXISTING);

            log.info("Moved file id={}, name={} from '{}' to '{}'", bookdropFile.getId(), bookdropFile.getFileName(), source, target);

            BookdropFileResult result;
            try {
                result = processMovedFile(bookdropFile, target.toFile(), library, path, metadata);
            } catch (Exception e) {
                cleanupTargetFile(target, bookdropFile.getId(), "processing exception");
                return failureResult(bookdropFile.getFileName(), "Processing failed: " + e.getMessage());
            }

            if (result.isSuccess()) {
                try {
                    Files.delete(source);
                    log.info("Successfully deleted source file '{}' after successful import for file id={}", source, bookdropFile.getId());
                } catch (IOException e) {
                    log.warn("Failed to delete source file '{}' after successful import for file id={}: {}", source, bookdropFile.getId(), e.getMessage());
                }
            } else {
                cleanupTargetFile(target, bookdropFile.getId(), "logical failure");
            }

            return result;

        } catch (Exception e) {
            log.error("Failed to move file id={}, name={} from '{}' to '{}': {}", bookdropFile.getId(), bookdropFile.getFileName(), source, target, e.getMessage(), e);
            cleanupFailedMove(target);
            return failureResult(bookdropFile.getFileName(), "Failed to move file: " + e.getMessage());
        } finally {
            cleanupTempFile(tempPath);
        }
    }

    private BookdropFileResult processMovedFile(BookdropFileEntity bookdropFile,
                                                File targetFile,
                                                LibraryEntity library,
                                                LibraryPathEntity path,
                                                BookMetadata metadata) {
        FileProcessResult fileProcessResult = processFileInLibrary(targetFile.getName(), library, path, targetFile,
                BookFileExtension.fromFileName(bookdropFile.getFileName())
                        .orElseThrow(() -> ApiError.INVALID_FILE_FORMAT.createException("Unsupported file extension"))
                        .getType());

        BookEntity bookEntity = bookRepository.findById(fileProcessResult.getBook().getId())
                .orElseThrow(() -> ApiError.FILE_NOT_FOUND.createException("Book ID missing after import"));

        if (bookEventBroadcaster != null) {
            bookEventBroadcaster.broadcastBookAddEvent(fileProcessResult.getBook());
        } else {
            notificationService.sendMessage(Topic.BOOK_ADD, fileProcessResult.getBook());
        }
        MetadataUpdateContext context = MetadataUpdateContext.builder()
                .bookEntity(bookEntity)
                .metadataUpdateWrapper(MetadataUpdateWrapper.builder()
                        .metadata(metadata)
                        .build())
                .updateThumbnail(metadata.getThumbnailUrl() != null)
                .mergeCategories(false)
                .replaceMode(MetadataReplaceMode.REPLACE_WHEN_PROVIDED)
                .mergeMoods(true)
                .mergeTags(true)
                .build();

        metadataRefreshService.updateBookMetadata(context);
        if (!Boolean.TRUE.equals(bookEntity.getStaged())) {
            koboAutoShelfService.autoAddBookToKoboShelves(bookEntity.getId());
        }

        cleanupBookdropData(bookdropFile);

        log.info("File import completed: id={}, name={}, library={}, path={}", bookdropFile.getId(), targetFile.getName(), library.getName(), path.getPath());

        return BookdropFileResult.builder()
                .fileName(targetFile.getName())
                .message("File successfully imported into the '" + library.getName() + "' library from the Bookdrop folder")
                .success(true)
                .build();
    }

    private void cleanupBookdropData(BookdropFileEntity bookdropFile) {
        bookdropFileRepository.deleteById(bookdropFile.getId());
        bookdropNotificationService.sendBookdropFileSummaryNotification();

        Path cachedCoverPath = Paths.get(appProperties.getPathConfig(), "bookdrop_temp", bookdropFile.getId() + ".jpg");
        if (Files.exists(cachedCoverPath)) {
            try {
                Files.delete(cachedCoverPath);
                log.debug("Deleted cached cover image for bookdropId={}", bookdropFile.getId());
            } catch (IOException e) {
                log.warn("Failed to delete cached cover image for bookdropId={}: {}", bookdropFile.getId(), e.getMessage());
            }
        }
    }

    private void cleanupFailedMove(Path target) {
        try {
            if (Files.deleteIfExists(target)) {
                log.info("Cleaned up partially created target file: {}", target);
            } else {
                log.debug("No partially created target file to cleanup: {}", target);
            }
        } catch (IOException e) {
            log.warn("Failed to cleanup partially created target file: {}: {}", target, e.getMessage());
        }
    }

    private void cleanupTempFile(Path tempPath) {
        if (tempPath != null) {
            try {
                Files.deleteIfExists(tempPath);
            } catch (Exception e) {
                log.warn("Failed to cleanup temp file: {}", tempPath, e);
            }
        }
    }

    private void cleanupTargetFile(Path target, Long fileId, String reason) {
        try {
            if (Files.deleteIfExists(target)) {
                log.info("Cleaned up target file '{}' after {} for file id={}", target, reason, fileId);
            } else {
                log.debug("Target file '{}' not present, nothing to cleanup for file id={}", target, fileId);
            }
        } catch (IOException e) {
            log.warn("Failed to cleanup target file '{}' after {} for file id={}: {}", 
                    target, reason, fileId, e.getMessage());
        }
    }

    private FileProcessResult processFileInLibrary(String fileName, LibraryEntity library, LibraryPathEntity path, File file, BookFileType type) {
        LibraryFile libraryFile = LibraryFile.builder()
                .libraryEntity(library)
                .libraryPathEntity(path)
                .fileSubPath(FileUtils.getRelativeSubPath(path.getPath(), file.toPath()))
                .bookFileType(type)
                .fileName(fileName)
                .build();

        BookFileProcessor processor = processorRegistry.getProcessorOrThrow(type);
        return processor.processFile(libraryFile);
    }

    private List<BookdropFileEntity> getFilesToDelete(boolean selectAll, List<Long> excludedIds, List<Long> selectedIds) {
        List<Long> scopedIds = resolveScopedFileIds(selectAll, excludedIds, selectedIds);
        List<BookdropFileEntity> filesToDelete = bookdropFileRepository.findAllById(scopedIds);
        log.info("Discarding {} scoped bookdrop files (selectAll={})", filesToDelete.size(), selectAll);
        return filesToDelete;
    }

    /**
     * Admin → global inbox rows ({@code owner_user_id IS NULL}).
     * Non-admin → rows owned by the current user.
     */
    List<Long> resolveScopedFileIds(boolean selectAll, List<Long> excludedIds, List<Long> selectedIds) {
        FableUser user = authenticationService.getAuthenticatedUser();
        boolean admin = bookdropInboxService.isAdminUser(user);
        Long ownerId = user != null ? user.getId() : null;

        if (selectAll) {
            List<Long> excluded = excludedIds != null ? excludedIds : List.of();
            if (admin) {
                return excluded.isEmpty()
                        ? bookdropFileRepository.findAllGlobalIds()
                        : bookdropFileRepository.findAllGlobalExcludingIdsFlat(excluded);
            }
            if (ownerId == null) {
                return List.of();
            }
            return excluded.isEmpty()
                    ? bookdropFileRepository.findAllIdsByOwnerUserId(ownerId)
                    : bookdropFileRepository.findAllByOwnerExcludingIdsFlat(ownerId, excluded);
        }

        List<Long> requested = selectedIds != null ? selectedIds : List.of();
        if (requested.isEmpty()) {
            return List.of();
        }
        return bookdropFileRepository.findAllById(requested).stream()
                .filter(this::canAccessBookdropFile)
                .map(BookdropFileEntity::getId)
                .toList();
    }

    private boolean canAccessBookdropFile(BookdropFileEntity entity) {
        if (entity == null) {
            return false;
        }
        FableUser user = authenticationService.getAuthenticatedUser();
        if (bookdropInboxService.isAdminUser(user)) {
            return entity.getOwnerUserId() == null;
        }
        return user != null && user.getId() != null && user.getId().equals(entity.getOwnerUserId());
    }

    private void deleteFilesAndCovers(List<BookdropFileEntity> filesToDelete, AtomicInteger deletedFiles, AtomicInteger deletedCovers) {
        for (BookdropFileEntity entity : filesToDelete) {
            Path filePath = Path.of(entity.getFilePath());
            if (Files.exists(filePath) && Files.isRegularFile(filePath)) {
                try {
                    Files.delete(filePath);
                    deletedFiles.incrementAndGet();
                    log.debug("Deleted file from disk: id={}, path={}", entity.getId(), filePath);
                } catch (IOException e) {
                    log.warn("Failed to delete file from disk for bookdropId={}: {}", entity.getId(), e.getMessage());
                }
            }
            Path coverPath = Paths.get(appProperties.getPathConfig(), "bookdrop_temp", entity.getId() + ".jpg");
            if (Files.exists(coverPath)) {
                try {
                    Files.delete(coverPath);
                    deletedCovers.incrementAndGet();
                    log.debug("Deleted cover image: id={}, path={}", entity.getId(), coverPath);
                } catch (IOException e) {
                    log.warn("Failed to delete cover image for bookdropId={}: {}", entity.getId(), e.getMessage());
                }
            }
        }
    }

    private void deleteEmptyDirectories(Path bookdropPath, AtomicInteger deletedDirs) {
        try (Stream<Path> paths = Files.walk(bookdropPath)) {
            paths.sorted(Comparator.reverseOrder())
                    .filter(p -> !p.equals(bookdropPath) && Files.isDirectory(p))
                    .forEach(p -> {
                        try (Stream<Path> subPaths = Files.list(p)) {
                            if (subPaths.findAny().isEmpty()) {
                                try {
                                    Files.delete(p);
                                    deletedDirs.incrementAndGet();
                                    log.debug("Deleted empty directory: {}", p);
                                } catch (IOException e) {
                                    log.warn("Failed to delete empty directory: {}: {}", p, e.getMessage());
                                }
                            }
                        } catch (IOException e) {
                            log.warn("Failed to delete folder: {}", p, e);
                        }
                    });
        } catch (IOException e) {
            log.warn("Failed to scan bookdrop folder for empty directories", e);
        }
    }

    private BookdropFileResult failureResult(String fileName, String message) {
        return BookdropFileResult.builder()
                .fileName(fileName)
                .message(message)
                .success(false)
                .build();
    }

    private boolean isFormatAllowed(LibraryEntity library, BookFileType fileType) {
        var allowedFormats = library.getAllowedFormats();
        return allowedFormats == null || allowedFormats.isEmpty() || allowedFormats.contains(fileType);
    }

    private record FileProcessingContext(Long libraryId, Long pathId, BookMetadata metadata) {
    }
}

