package org.fable.service.library;

import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.fable.exception.ApiError;
import org.fable.model.FileProcessResult;
import org.fable.model.dto.settings.LibraryFile;
import org.fable.model.entity.BookEntity;
import org.fable.model.entity.BookFileEntity;
import org.fable.model.entity.LibraryEntity;
import org.fable.model.enums.BookFileType;
import org.fable.repository.BookAdditionalFileRepository;
import org.fable.repository.BookRepository;
import org.fable.repository.LibraryRepository;
import org.fable.service.event.BookEventBroadcaster;
import org.fable.service.file.FileFingerprint;
import org.fable.service.fileprocessor.BookFileProcessor;
import org.fable.service.fileprocessor.BookFileProcessorRegistry;
import org.fable.service.kobo.KoboAutoShelfService;
import org.fable.service.metadata.extractor.AudiobookMetadataExtractor;
import org.fable.service.metadata.extractor.MetadataExtractorFactory;
import org.fable.util.BookCoverUtils;
import org.fable.util.BookFileGroupingUtils;
import org.fable.util.FileService;
import org.fable.util.FileUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;

@Component
@Slf4j
public class FileAsBookProcessor {

    private final BookEventBroadcaster bookEventBroadcaster;
    private final BookFileProcessorRegistry processorRegistry;
    private final KoboAutoShelfService koboAutoShelfService;
    private final BookRepository bookRepository;
    private final BookAdditionalFileRepository bookAdditionalFileRepository;
    private final LibraryRepository libraryRepository;
    private final FileService fileService;
    private final MetadataExtractorFactory metadataExtractorFactory;
    private final AudiobookMetadataExtractor audiobookMetadataExtractor;

    @org.springframework.beans.factory.annotation.Autowired
    @org.springframework.context.annotation.Lazy
    private FileAsBookProcessor self;

    public FileAsBookProcessor(BookEventBroadcaster bookEventBroadcaster,
                               BookFileProcessorRegistry processorRegistry,
                               KoboAutoShelfService koboAutoShelfService,
                               BookRepository bookRepository,
                               BookAdditionalFileRepository bookAdditionalFileRepository,
                               LibraryRepository libraryRepository,
                               FileService fileService,
                               MetadataExtractorFactory metadataExtractorFactory,
                               AudiobookMetadataExtractor audiobookMetadataExtractor) {
        this.bookEventBroadcaster = bookEventBroadcaster;
        this.processorRegistry = processorRegistry;
        this.koboAutoShelfService = koboAutoShelfService;
        this.bookRepository = bookRepository;
        this.bookAdditionalFileRepository = bookAdditionalFileRepository;
        this.libraryRepository = libraryRepository;
        this.fileService = fileService;
        this.metadataExtractorFactory = metadataExtractorFactory;
        this.audiobookMetadataExtractor = audiobookMetadataExtractor;
    }

    public void processLibraryFiles(List<LibraryFile> libraryFiles, LibraryEntity libraryEntity) {
        Map<String, List<LibraryFile>> groups = BookFileGroupingUtils.groupByBaseName(libraryFiles);
        processLibraryFilesGrouped(groups, libraryEntity);
    }

    public void processLibraryFilesGrouped(Map<String, List<LibraryFile>> groups, LibraryEntity libraryEntity) {
        processLibraryFilesGrouped(groups, libraryEntity, null);
    }

    public void processLibraryFilesGrouped(Map<String, List<LibraryFile>> groups, LibraryEntity libraryEntity, BiConsumer<Integer, Integer> progressCallback) {
        int total = groups.size();
        int current = 0;
        for (Map.Entry<String, List<LibraryFile>> entry : groups.entrySet()) {
            processGroupWithErrorHandling(entry.getValue(), libraryEntity);
            current++;
            if (progressCallback != null) {
                progressCallback.accept(current, total);
            }
        }
        log.info("Finished processing library '{}'", libraryEntity.getName());
    }

    private LibraryEntity ensureManaged(LibraryEntity entity) {
        if (entity.getId() == null) return entity;
        return libraryRepository.findById(entity.getId())
                .orElseThrow(() -> ApiError.LIBRARY_NOT_FOUND.createException(entity.getId()));
    }

    private void processGroupWithErrorHandling(List<LibraryFile> group, LibraryEntity libraryEntity) {
        try {
            self.processGroupTransactionally(group, libraryEntity);
        } catch (Exception e) {
            String fileNames = group.stream().map(LibraryFile::getFileName).toList().toString();
            log.error("Failed to process file group {}: {}", fileNames, e.getMessage());
        }
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void processGroupTransactionally(List<LibraryFile> group, LibraryEntity libraryEntity) {
        LibraryEntity managedLibrary = ensureManaged(libraryEntity);
        group.forEach(lf -> lf.setLibraryEntity(managedLibrary));

        Optional<LibraryFile> primaryFile = findBestPrimaryFile(group, managedLibrary);
        if (primaryFile.isEmpty()) {
            log.warn("No suitable book file found in group");
            return;
        }

        LibraryFile primary = primaryFile.get();
        log.info("Processing file: {}", primary.getFileName());

        BookFileType type = primary.getBookFileType();
        if (type == null) {
            log.warn("Unsupported file type for file: {}", primary.getFileName());
            return;
        }

        BookFileProcessor processor = processorRegistry.getProcessorOrThrow(type);
        FileProcessResult result = processor.processFile(primary);

        if (result == null || result.getBook() == null) {
            log.warn("Failed to process primary file: {}", primary.getFileName());
            return;
        }

        Runnable postCommitActions = () -> {
            bookEventBroadcaster.broadcastBookAddEvent(result.getBook());
            if (!Boolean.TRUE.equals(result.getBook().getStaged())) {
                try {
                    koboAutoShelfService.autoAddBookToKoboShelves(result.getBook().getId());
                } catch (Exception e) {
                    log.warn("Failed to auto-add book {} to Kobo shelves after commit: {}", result.getBook().getId(), e.getMessage());
                }
            }
        };

        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    postCommitActions.run();
                }
            });
        } else {
            postCommitActions.run();
        }

        List<LibraryFile> additionalFiles = group.stream()
                .filter(f -> !f.equals(primary))
                .toList();

        if (!additionalFiles.isEmpty()) {
            BookEntity bookEntity = bookRepository.getReferenceById(result.getBook().getId());
            for (LibraryFile additionalFile : additionalFiles) {
                createAdditionalBookFile(bookEntity, additionalFile);
            }
        }
    }

    private Optional<LibraryFile> findBestPrimaryFile(List<LibraryFile> group, LibraryEntity libraryEntity) {
        List<BookFileType> formatPriority = libraryEntity.getFormatPriority();
        return group.stream()
                .filter(f -> f.getBookFileType() != null)
                .min(Comparator.<LibraryFile, Integer>comparing(f -> {
                    BookFileType bookFileType = f.getBookFileType();
                    if (formatPriority != null && !formatPriority.isEmpty()) {
                        int index = formatPriority.indexOf(bookFileType);
                        return index >= 0 ? index : Integer.MAX_VALUE;
                    }
                    return bookFileType.ordinal();
                }).thenComparing(LibraryFile::getFileName));
    }

    private void createAdditionalBookFile(BookEntity bookEntity, LibraryFile file) {
        Optional<BookFileEntity> existing = bookAdditionalFileRepository
                .findByLibraryPath_IdAndFileSubPathAndFileName(
                        file.getLibraryPathEntity().getId(), file.getFileSubPath(), file.getFileName());

        if (existing.isPresent()) {
            log.debug("Additional file already exists: {}", file.getFileName());
            return;
        }

        String hash;
        Long fileSizeKb;
        if (file.isFolderBased()) {
            hash = FileFingerprint.generateFolderHash(file.getFullPath());
            fileSizeKb = FileUtils.getFolderSizeInKb(file.getFullPath());
        } else {
            hash = FileFingerprint.generateHash(file.getFullPath());
            fileSizeKb = FileUtils.getFileSizeInKb(file.getFullPath());
        }

        BookFileEntity additionalFile = BookFileEntity.builder()
                .book(bookEntity)
                .fileName(file.getFileName())
                .fileSubPath(file.getFileSubPath())
                .isBookFormat(true)
                .folderBased(file.isFolderBased())
                .bookType(file.getBookFileType())
                .fileSizeKb(fileSizeKb)
                .initialHash(hash)
                .currentHash(hash)
                .addedOn(Instant.now())
                .build();

        try {
            bookAdditionalFileRepository.save(additionalFile);
            log.info("Attached additional format {} to book: {}", file.getFileName(), bookEntity.getPrimaryBookFile().getFileName());
            generateCoverFromAdditionalFile(bookEntity, file);
        } catch (Exception e) {
            log.error("Error creating additional file {}: {}", file.getFileName(), e.getMessage());
        }
    }

    void generateCoverFromAdditionalFile(BookEntity bookEntity, LibraryFile additionalFile) {
        BookFileType additionalType = additionalFile.getBookFileType();
        boolean additionalIsAudiobook = additionalType == BookFileType.AUDIOBOOK;

        // For fileless books, generate cover based on the additional file type
        if (!bookEntity.hasFiles()) {
            try {
                if (additionalIsAudiobook) {
                    generateAudiobookCoverFromFile(bookEntity, additionalFile);
                } else {
                    generateEbookCoverFromFile(bookEntity, additionalFile);
                }
            } catch (Exception e) {
                log.warn("Failed to generate cover from additional file {}: {}", additionalFile.getFileName(), e.getMessage());
            }
            return;
        }

        BookFileType primaryType = bookEntity.getPrimaryBookFile().getBookType();
        boolean primaryIsAudiobook = primaryType == BookFileType.AUDIOBOOK;

        // Only generate cover when mixing audiobook with ebook formats
        if (primaryIsAudiobook == additionalIsAudiobook) {
            return;
        }

        try {
            if (additionalIsAudiobook) {
                generateAudiobookCoverFromFile(bookEntity, additionalFile);
            } else {
                generateEbookCoverFromFile(bookEntity, additionalFile);
            }
        } catch (Exception e) {
            log.warn("Failed to generate cover from additional file {}: {}", additionalFile.getFileName(), e.getMessage());
        }
    }

    private void generateAudiobookCoverFromFile(BookEntity bookEntity, LibraryFile audioFile) {
        try {
            File file = getFileForCoverExtraction(audioFile);
            if (file == null || !file.exists()) {
                log.debug("Audio file not found for cover extraction: {}", audioFile.getFileName());
                return;
            }

            byte[] coverData = audiobookMetadataExtractor.extractCover(file);
            if (coverData == null) {
                log.debug("No cover image found in audiobook '{}'", audioFile.getFileName());
                return;
            }

            try (ByteArrayInputStream bais = new ByteArrayInputStream(coverData)) {
                BufferedImage originalImage = FileService.readImage(bais);
                if (originalImage == null) {
                    log.warn("Failed to decode cover image for audiobook '{}'", audioFile.getFileName());
                    return;
                }
                boolean saved = fileService.saveAudiobookCoverImages(originalImage, bookEntity.getId());
                originalImage.flush();

                if (saved) {
                    bookEntity.getMetadata().setAudiobookCoverUpdatedOn(Instant.now());
                    bookEntity.setAudiobookCoverHash(BookCoverUtils.generateCoverHash());
                    bookRepository.save(bookEntity);
                    log.info("Generated audiobook cover from additional file: {}", audioFile.getFileName());
                }
            }
        } catch (Exception e) {
            log.warn("Error generating audiobook cover from {}: {}", audioFile.getFileName(), e.getMessage());
        }
    }

    private void generateEbookCoverFromFile(BookEntity bookEntity, LibraryFile ebookFile) {
        try {
            File file = ebookFile.getFullPath().toFile();
            if (!file.exists()) {
                log.debug("Ebook file not found for cover extraction: {}", ebookFile.getFileName());
                return;
            }

            var extractor = metadataExtractorFactory.getExtractor(ebookFile.getBookFileType());
            if (extractor == null) {
                log.debug("No extractor available for file type: {}", ebookFile.getBookFileType());
                return;
            }

            byte[] coverData = extractor.extractCover(file);
            if (coverData == null) {
                log.debug("No cover image found in ebook '{}'", ebookFile.getFileName());
                return;
            }

            try (ByteArrayInputStream bais = new ByteArrayInputStream(coverData)) {
                BufferedImage originalImage = FileService.readImage(bais);
                if (originalImage == null) {
                    log.warn("Failed to decode cover image for ebook '{}'", ebookFile.getFileName());
                    return;
                }
                boolean saved = fileService.saveCoverImages(originalImage, bookEntity.getId());
                originalImage.flush();

                if (saved) {
                    FileService.setBookCoverPath(bookEntity.getMetadata());
                    bookEntity.setBookCoverHash(BookCoverUtils.generateCoverHash());
                    bookRepository.save(bookEntity);
                    log.info("Generated ebook cover from additional file: {}", ebookFile.getFileName());
                }
            }
        } catch (Exception e) {
            log.warn("Error generating ebook cover from {}: {}", ebookFile.getFileName(), e.getMessage());
        }
    }

    private File getFileForCoverExtraction(LibraryFile libraryFile) {
        if (libraryFile.isFolderBased()) {
            Path folderPath = libraryFile.getFullPath();
            return FileUtils.getFirstAudioFileInFolder(folderPath)
                    .map(Path::toFile)
                    .orElse(null);
        } else {
            return libraryFile.getFullPath().toFile();
        }
    }
}
