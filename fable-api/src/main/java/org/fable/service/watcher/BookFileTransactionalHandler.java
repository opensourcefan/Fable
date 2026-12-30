package org.fable.service.watcher;

import org.fable.exception.ApiError;
import org.fable.model.dto.settings.LibraryFile;
import org.fable.model.entity.BookEntity;
import org.fable.model.entity.BookFileEntity;
import org.fable.model.entity.LibraryEntity;
import org.fable.model.entity.LibraryPathEntity;
import org.fable.model.enums.BookFileExtension;
import org.fable.model.enums.BookFileType;
import org.fable.model.enums.LibraryOrganizationMode;
import org.fable.repository.BookAdditionalFileRepository;
import org.fable.repository.BookRepository;
import org.fable.repository.LibraryRepository;
import org.fable.service.file.FileFingerprint;
import org.fable.service.library.LibraryProcessingService;
import org.fable.util.BookFileGroupingUtils;
import org.fable.util.FileUtils;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;


@Slf4j
@Service
@RequiredArgsConstructor
@SuppressWarnings("deprecation")
public class BookFileTransactionalHandler {

    private static final double FILELESS_MATCH_THRESHOLD = 0.85;

    private final BookFilePersistenceService bookFilePersistenceService;
    private final LibraryProcessingService libraryProcessingService;
    private final LibraryRepository libraryRepository;
    private final BookRepository bookRepository;
    private final BookAdditionalFileRepository bookAdditionalFileRepository;
    private final PendingDeletionPool pendingDeletionPool;

    @Transactional()
    public void handleNewBookFile(long libraryId, Path path) {
        LibraryEntity libraryEntity = libraryRepository.findById(libraryId).orElseThrow(() -> ApiError.LIBRARY_NOT_FOUND.createException(libraryId));

        String filePath = path.toString();
        String fileName = path.getFileName().toString();
        String libraryPath = bookFilePersistenceService.findMatchingLibraryPath(libraryEntity, path);

        LibraryPathEntity libraryPathEntity = bookFilePersistenceService.getLibraryPathEntityForFile(libraryEntity, libraryPath);
        String fileSubPath = FileUtils.getRelativeSubPath(libraryPathEntity.getPath(), path);

        Optional<BookFileEntity> existingAtPath = bookFilePersistenceService
                .findBookFileByLibraryPathSubPathAndFileName(libraryPathEntity.getId(), fileSubPath, fileName);
        if (existingAtPath.isPresent()) {
            BookFileEntity existing = existingAtPath.get();
            BookEntity existingBook = existing.getBook();
            boolean wasDeleted = Boolean.TRUE.equals(existingBook.getDeleted());
            boolean removedFromLibrary = Boolean.TRUE.equals(existingBook.getRemovedFromLibrary());
            String existingHash = existing.getCurrentHash();
            String currentHash = FileFingerprint.generateHash(path);

            if (wasDeleted) {
                if (removedFromLibrary) {
                    pendingDeletionPool.cancelByPath(path);
                    if (!currentHash.equals(existingHash)) {
                        existing.setCurrentHash(currentHash);
                        bookFilePersistenceService.save(existingBook);
                    }
                    log.info("[CREATE] File '{}' belongs to removed-from-library book id={}, keeping it hidden", filePath, existingBook.getId());
                    return;
                }

                pendingDeletionPool.matchByHash(existingHash);
                existingBook.setDeleted(false);
                existingBook.setDeletedAt(null);
                existingBook.setRemovedFromLibrary(false);
                existing.setCurrentHash(currentHash);
                bookFilePersistenceService.save(existingBook);
                log.info("[CREATE] File '{}' restored deleted book id={}", filePath, existingBook.getId());
                return;
            }

            pendingDeletionPool.cancelByPath(path);

            if (currentHash.equals(existingHash)) {
                log.debug("[CREATE] File '{}' unchanged (same hash), skipping", filePath);
                return;
            }
            existing.setCurrentHash(currentHash);
            bookFilePersistenceService.save(existingBook);
            log.info("[CREATE] File '{}' content changed, updated hash", filePath);
            return;
        }

        String currentHash = FileFingerprint.generateHash(path);

        Optional<PendingDeletionPool.MatchResult> poolMatch = pendingDeletionPool.matchByHash(currentHash);
        if (poolMatch.isPresent()) {
            var match = poolMatch.get();
            pendingDeletionPool.recoverBook(match, libraryPathEntity, fileSubPath, fileName, currentHash);
            log.info("[CREATE] File '{}' matched pending deletion, recovered book id={}", filePath, match.book().bookId());
            return;
        }

        Optional<BookEntity> existingByHash = bookRepository.findByCurrentHashIncludingRecentlyDeleted(currentHash, Instant.now().minus(60, ChronoUnit.SECONDS));
        if (existingByHash.isPresent()) {
            bookFilePersistenceService.updatePathIfChanged(existingByHash.get(), libraryEntity, path, currentHash);
            log.info("[CREATE] File '{}' recognized as moved file, updated existing book's path", filePath);
            return;
        }

        var mode = libraryEntity.getOrganizationMode() != null
                ? libraryEntity.getOrganizationMode() : LibraryOrganizationMode.AUTO_DETECT;

        BookEntity filelessMatch = (mode == LibraryOrganizationMode.AUTO_DETECT)
                ? findMatchingFilelessBook(libraryEntity, fileName, libraryPathEntity)
                : findExactFilelessBook(libraryEntity, fileName, libraryPathEntity);

        if (filelessMatch != null) {
            if (filelessMatch.getLibraryPath() == null) {
                filelessMatch.setLibraryPath(libraryPathEntity);
                bookRepository.save(filelessMatch);
            }
            autoAttachFile(filelessMatch, fileName, fileSubPath, path);
            log.info("[CREATE] Attached file '{}' to fileless book id={}", filePath, filelessMatch.getId());
            return;
        }

        BookEntity matchingBook = null;

        if (mode == LibraryOrganizationMode.BOOK_PER_FILE) {
            // BOOK_PER_FILE: never attach to existing books
        } else if (mode == LibraryOrganizationMode.BOOK_PER_FOLDER) {
            matchingBook = findBookInSameFolder(libraryPathEntity.getId(), fileSubPath);
            if (matchingBook == null) {
                BookFileType fileType = BookFileExtension.fromFileName(fileName)
                        .map(BookFileExtension::getType).orElse(null);
                if (fileType == BookFileType.AUDIOBOOK) {
                    matchingBook = findNearestAncestorBookWithEbook(libraryPathEntity.getId(), fileSubPath);
                }
            }
        } else {
            matchingBook = findMatchingBook(libraryPathEntity.getId(), fileSubPath, fileName);
        }

        if (matchingBook != null) {
            autoAttachFile(matchingBook, fileName, fileSubPath, path);
            log.info("[CREATE] Auto-attached file '{}' to existing book", filePath);
        } else {
            LibraryFile libraryFile = LibraryFile.builder()
                    .libraryEntity(libraryEntity)
                    .libraryPathEntity(libraryPathEntity)
                    .fileSubPath(fileSubPath)
                    .fileName(fileName)
                    .bookFileType(BookFileExtension.fromFileName(fileName)
                            .map(BookFileExtension::getType)
                            .orElseThrow(() -> new IllegalArgumentException("Unsupported book file type: " + fileName)))
                    .build();

            libraryProcessingService.processLibraryFiles(List.of(libraryFile), libraryEntity);
            log.info("[CREATE] Completed processing for file '{}'", filePath);
        }
    }

    @Transactional
    public void handleNewFolderAudiobook(long libraryId, Path folderPath) {
        LibraryEntity libraryEntity = libraryRepository.findById(libraryId)
                .orElseThrow(() -> ApiError.LIBRARY_NOT_FOUND.createException(libraryId));

        String folderName = folderPath.getFileName().toString();
        String libraryPath = bookFilePersistenceService.findMatchingLibraryPath(libraryEntity, folderPath);

        LibraryPathEntity libraryPathEntity = bookFilePersistenceService.getLibraryPathEntityForFile(libraryEntity, libraryPath);
        String fileSubPath = FileUtils.getRelativeSubPath(libraryPathEntity.getPath(), folderPath);

        Optional<BookFileEntity> existingAtPath = bookFilePersistenceService
                .findBookFileByLibraryPathSubPathAndFileName(libraryPathEntity.getId(), fileSubPath, folderName);
        if (existingAtPath.isPresent()) {
            BookFileEntity existing = existingAtPath.get();
            BookEntity existingBook = existing.getBook();
            boolean wasDeleted = Boolean.TRUE.equals(existingBook.getDeleted());
            boolean removedFromLibrary = Boolean.TRUE.equals(existingBook.getRemovedFromLibrary());
            String folderHash = FileFingerprint.generateFolderHash(folderPath);
            if (wasDeleted) {
                if (removedFromLibrary) {
                    pendingDeletionPool.cancelByPath(folderPath);
                    if (!folderHash.equals(existing.getCurrentHash())) {
                        existing.setCurrentHash(folderHash);
                        bookFilePersistenceService.save(existingBook);
                    }
                    log.info("[CREATE] Folder audiobook '{}' belongs to removed-from-library book id={}, keeping it hidden", folderName, existingBook.getId());
                    return;
                }
                pendingDeletionPool.matchByHash(existing.getCurrentHash());
                existingBook.setDeleted(false);
                existingBook.setDeletedAt(null);
                existingBook.setRemovedFromLibrary(false);
                existing.setCurrentHash(folderHash);
                bookFilePersistenceService.save(existingBook);
                log.info("[CREATE] Folder audiobook '{}' restored deleted book id={}", folderName, existingBook.getId());
                return;
            }
            pendingDeletionPool.cancelByPath(folderPath);
            if (folderHash.equals(existing.getCurrentHash())) {
                log.debug("[CREATE] Folder audiobook '{}' unchanged (same hash), skipping", folderName);
                return;
            }
            existing.setCurrentHash(folderHash);
            bookFilePersistenceService.save(existingBook);
            log.info("[CREATE] Folder audiobook '{}' content changed, updated hash", folderName);
            return;
        }

        String folderHash = FileFingerprint.generateFolderHash(folderPath);
        Optional<PendingDeletionPool.MatchResult> poolMatch = pendingDeletionPool.matchByHash(folderHash);
        if (poolMatch.isPresent()) {
            var match = poolMatch.get();
            pendingDeletionPool.recoverBook(match, libraryPathEntity, fileSubPath, folderName, folderHash);
            log.info("[CREATE] Folder audiobook '{}' matched pending deletion, recovered book id={}",
                    folderName, match.book().bookId());
            return;
        }

        BookEntity matchingBook = findMatchingBookForFolderAudiobook(libraryPathEntity.getId(), fileSubPath, folderName);

        if (matchingBook != null) {
            autoAttachFolderAudiobook(matchingBook, folderName, fileSubPath, folderPath);
            String primaryFileName = matchingBook.hasFiles() ? matchingBook.getPrimaryBookFile().getFileName() : "book#" + matchingBook.getId();
            log.info("[CREATE] Auto-attached folder audiobook '{}' to existing book '{}'", folderName, primaryFileName);
        } else {
            LibraryFile libraryFile = LibraryFile.builder()
                    .libraryEntity(libraryEntity)
                    .libraryPathEntity(libraryPathEntity)
                    .fileSubPath(fileSubPath)
                    .fileName(folderName)
                    .bookFileType(BookFileType.AUDIOBOOK)
                    .folderBased(true)
                    .build();

            libraryProcessingService.processLibraryFiles(List.of(libraryFile), libraryEntity);
            log.info("[CREATE] Completed processing folder audiobook '{}'", folderPath);
        }
    }

    private static final double FUZZY_MATCH_THRESHOLD = 0.85;

    private BookEntity findMatchingFilelessBook(LibraryEntity library, String fileName, LibraryPathEntity fileLibraryPath) {
        List<BookEntity> filelessBooks = bookRepository.findPhysicalFilelessBooksByLibraryId(library.getId());
        String fileBaseName = BookFileGroupingUtils.extractGroupingKey(fileName);

        for (BookEntity book : filelessBooks) {
            if (book.getLibraryPath() != null && !book.getLibraryPath().getId().equals(fileLibraryPath.getId())) {
                continue;
            }

            if (book.getMetadata() != null && book.getMetadata().getTitle() != null) {
                String bookTitle = BookFileGroupingUtils.extractGroupingKey(book.getMetadata().getTitle());
                double similarity = BookFileGroupingUtils.calculateSimilarity(fileBaseName, bookTitle);
                if (similarity >= FILELESS_MATCH_THRESHOLD) {
                    return book;
                }
            }
        }
        return null;
    }

    private BookEntity findExactFilelessBook(LibraryEntity library, String fileName, LibraryPathEntity fileLibraryPath) {
        List<BookEntity> filelessBooks = bookRepository.findPhysicalFilelessBooksByLibraryId(library.getId());
        String fileBaseName = BookFileGroupingUtils.extractGroupingKey(fileName);

        for (BookEntity book : filelessBooks) {
            if (book.getLibraryPath() != null && !book.getLibraryPath().getId().equals(fileLibraryPath.getId())) {
                continue;
            }

            if (book.getMetadata() != null && book.getMetadata().getTitle() != null) {
                String bookTitle = BookFileGroupingUtils.extractGroupingKey(book.getMetadata().getTitle());
                if (fileBaseName.equals(bookTitle)) {
                    return book;
                }
            }
        }
        return null;
    }

    private BookEntity findBookInSameFolder(Long libraryPathId, String fileSubPath) {
        if (fileSubPath == null) {
            return null;
        }

        List<BookEntity> booksInDirectory = bookRepository.findAllByLibraryPathIdAndFileSubPath(libraryPathId, fileSubPath);
        List<BookEntity> activeBooks = booksInDirectory.stream()
                .filter(book -> book.getDeleted() == null || !book.getDeleted())
                .filter(BookEntity::hasFiles)
                .toList();

        if (activeBooks.isEmpty()) {
            return null;
        }

        if (activeBooks.size() == 1) {
            return activeBooks.getFirst();
        }

        return activeBooks.stream()
                .max(Comparator.comparingLong(book -> book.getBookFiles() != null ? book.getBookFiles().size() : 0))
                .orElse(null);
    }

    private BookEntity findNearestAncestorBookWithEbook(Long libraryPathId, String subPath) {
        String current = subPath;
        while (true) {
            int lastSep = current.lastIndexOf('/');
            if (lastSep == -1) {
                lastSep = current.lastIndexOf('\\');
            }
            if (lastSep <= 0) {
                break;
            }
            current = current.substring(0, lastSep);

            List<BookEntity> booksAtLevel = bookRepository.findAllByLibraryPathIdAndFileSubPath(libraryPathId, current);
            for (BookEntity book : booksAtLevel) {
                if (book.getDeleted() != null && book.getDeleted()) {
                    continue;
                }
                if (book.getBookFiles() != null && book.getBookFiles().stream()
                        .anyMatch(bf -> bf.getBookType() != BookFileType.AUDIOBOOK)) {
                    log.debug("BOOK_PER_FOLDER: Audio absorption matched to ancestor book id={} at '{}'",
                            book.getId(), current);
                    return book;
                }
            }
        }
        return null;
    }

    private BookEntity findMatchingBook(Long libraryPathId, String fileSubPath, String fileName) {
        if (fileSubPath == null) {
            return null;
        }

        String fileGroupingKey = BookFileGroupingUtils.extractGroupingKey(fileName);

        List<BookEntity> booksInDirectory = bookRepository.findAllByLibraryPathIdAndFileSubPath(libraryPathId, fileSubPath);

        BookEntity fuzzyMatch = null;
        double bestSimilarity = 0;

        for (BookEntity book : booksInDirectory) {
            if (book.getDeleted() != null && book.getDeleted()) {
                continue;
            }
            BookFileEntity primaryFile = book.getPrimaryBookFile();
            if (primaryFile == null) {
                continue;
            }
            String existingGroupingKey = BookFileGroupingUtils.extractGroupingKey(primaryFile.getFileName());

            if (fileGroupingKey.equals(existingGroupingKey)) {
                return book;
            }

            double similarity = BookFileGroupingUtils.calculateSimilarity(fileGroupingKey, existingGroupingKey);
            if (similarity >= FUZZY_MATCH_THRESHOLD && similarity > bestSimilarity) {
                bestSimilarity = similarity;
                fuzzyMatch = book;
            }
        }

        if (fuzzyMatch != null) {
            String primaryFileName = fuzzyMatch.hasFiles() ? fuzzyMatch.getPrimaryBookFile().getFileName() : "book#" + fuzzyMatch.getId();
            log.debug("Fuzzy matched '{}' to '{}' with similarity {}", fileName, primaryFileName, bestSimilarity);
        }
        return fuzzyMatch;
    }

    private BookEntity findMatchingBookForFolderAudiobook(Long libraryPathId, String fileSubPath, String folderName) {
        String parentPath = Optional.ofNullable(fileSubPath)
                .filter(p -> !p.isEmpty())
                .map(p -> {
                    int lastSep = p.lastIndexOf('/');
                    if (lastSep == -1) {
                        lastSep = p.lastIndexOf('\\');
                    }
                    return lastSep > 0 ? p.substring(0, lastSep) : "";
                })
                .orElse("");

        String folderGroupingKey = BookFileGroupingUtils.extractGroupingKey(folderName);

        List<BookEntity> booksInParent = bookRepository.findAllByLibraryPathIdAndFileSubPath(libraryPathId, parentPath);

        BookEntity fuzzyMatch = null;
        double bestSimilarity = 0;

        for (BookEntity book : booksInParent) {
            if (book.getDeleted() != null && book.getDeleted()) {
                continue;
            }
            BookFileEntity primaryFile = book.getPrimaryBookFile();
            if (primaryFile == null) {
                continue;
            }
            String existingGroupingKey = BookFileGroupingUtils.extractGroupingKey(primaryFile.getFileName());

            if (folderGroupingKey.equals(existingGroupingKey)) {
                return book;
            }

            double similarity = BookFileGroupingUtils.calculateSimilarity(folderGroupingKey, existingGroupingKey);
            if (similarity >= FUZZY_MATCH_THRESHOLD && similarity > bestSimilarity) {
                bestSimilarity = similarity;
                fuzzyMatch = book;
            }
        }

        if (fuzzyMatch != null) {
            String primaryFileName = fuzzyMatch.hasFiles() ? fuzzyMatch.getPrimaryBookFile().getFileName() : "book#" + fuzzyMatch.getId();
            log.debug("Fuzzy matched folder '{}' to '{}' with similarity {}", folderName, primaryFileName, bestSimilarity);
        }
        return fuzzyMatch;
    }

    private void autoAttachFolderAudiobook(BookEntity book, String folderName, String fileSubPath, Path folderPath) {
        String hash = FileFingerprint.generateFolderHash(folderPath);
        BookFileEntity additionalFile = BookFileEntity.builder()
                .book(book)
                .fileName(folderName)
                .fileSubPath(fileSubPath)
                .isBookFormat(true)
                .folderBased(true)
                .bookType(BookFileType.AUDIOBOOK)
                .fileSizeKb(FileUtils.getFolderSizeInKb(folderPath))
                .initialHash(hash)
                .currentHash(hash)
                .addedOn(Instant.now())
                .build();

        bookAdditionalFileRepository.save(additionalFile);
        String primaryFileName = book.hasFiles() ? book.getPrimaryBookFile().getFileName() : "book#" + book.getId();
        log.info("Auto-attached folder audiobook {} to existing book: {}", folderName, primaryFileName);
    }

    private void autoAttachFile(BookEntity book, String fileName, String fileSubPath, Path fullPath) {
        String hash = FileFingerprint.generateHash(fullPath);
        BookFileEntity additionalFile = BookFileEntity.builder()
                .book(book)
                .fileName(fileName)
                .fileSubPath(fileSubPath)
                .isBookFormat(true)
                .bookType(BookFileExtension.fromFileName(fileName)
                        .map(BookFileExtension::getType)
                        .orElse(null))
                .fileSizeKb(FileUtils.getFileSizeInKb(fullPath))
                .initialHash(hash)
                .currentHash(hash)
                .addedOn(Instant.now())
                .build();

        bookAdditionalFileRepository.save(additionalFile);
        String primaryFileName = book.hasFiles() ? book.getPrimaryBookFile().getFileName() : "book#" + book.getId();
        log.info("Auto-attached new format {} to existing book: {}", fileName, primaryFileName);
    }
}
