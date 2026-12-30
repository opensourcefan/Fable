package org.fable.service.library;

import org.fable.model.dto.settings.LibraryFile;
import org.fable.model.entity.BookEntity;
import org.fable.model.entity.LibraryEntity;
import org.fable.model.entity.LibraryPathEntity;
import org.fable.repository.BookAdditionalFileRepository;
import org.fable.repository.BookRepository;
import org.fable.repository.LibraryRepository;
import org.fable.service.book.PhysicalBookService;
import org.fable.service.NotificationService;
import org.fable.task.options.RescanLibraryContext;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LibraryProcessingServiceRegressionTest {

    @Mock
    private LibraryRepository libraryRepository;
    @Mock
    private BookRepository bookRepository;
    @Mock
    private NotificationService notificationService;
    @Mock
    private org.fable.service.FailureNotificationService failureNotificationService;
    @Mock
    private BookAdditionalFileRepository bookAdditionalFileRepository;
    @Mock
    private FileAsBookProcessor fileAsBookProcessor;
    @Mock
    private BookRestorationService bookRestorationService;
    @Mock
    private BookDeletionService bookDeletionService;
    @Mock
    private LibraryFileHelper libraryFileHelper;
    @Mock
    private BookGroupingService bookGroupingService;
    @Mock
    private DirectoryTagTaskStarter directoryTagTaskStarter;
    @Mock
    private PhysicalBookService physicalBookService;
    @Mock
    private EntityManager entityManager;

    private LibraryProcessingService libraryProcessingService;

    @BeforeEach
    void setUp() {
        libraryProcessingService = new LibraryProcessingService(
                libraryRepository,
                bookRepository,
                notificationService,
                failureNotificationService,
                bookAdditionalFileRepository,
                fileAsBookProcessor,
                bookRestorationService,
                bookDeletionService,
                libraryFileHelper,
                bookGroupingService,
                directoryTagTaskStarter,
                physicalBookService,
                entityManager
        );
    }

    @Test
    void rescanLibrary_shouldNotDeleteFilelessBooks(@TempDir Path tempDir) throws IOException {
        long libraryId = 1L;
        Path accessiblePath = tempDir.resolve("accessible");
        Files.createDirectory(accessiblePath);

        LibraryEntity libraryEntity = new LibraryEntity();
        libraryEntity.setId(libraryId);
        libraryEntity.setName("Test Library");

        LibraryPathEntity pathEntity = new LibraryPathEntity();
        pathEntity.setId(10L);
        pathEntity.setPath(accessiblePath.toString());
        libraryEntity.setLibraryPaths(List.of(pathEntity));

        // Create a fileless book (e.g., physical book)
        BookEntity filelessBook = new BookEntity();
        filelessBook.setId(1L);
        filelessBook.setLibraryPath(pathEntity);
        filelessBook.setIsPhysical(true);
        filelessBook.setBookFiles(Collections.emptyList());

        libraryEntity.setBookEntities(List.of(filelessBook));

        when(libraryRepository.findById(libraryId)).thenReturn(Optional.of(libraryEntity));
        when(libraryFileHelper.getAllLibraryFilesForMode(libraryEntity)).thenReturn(List.of(
            LibraryFile.builder()
                .libraryPathEntity(pathEntity)
                .fileName("other.epub")
                .fileSubPath("")
                .build()
        ));
        when(libraryFileHelper.filterByAllowedFormats(anyList(), any())).thenAnswer(inv -> inv.getArgument(0));
        when(bookAdditionalFileRepository.findByLibraryId(libraryId)).thenReturn(Collections.emptyList());
        when(bookRepository.findFilelessBooksByLibraryId(libraryId)).thenReturn(List.of(filelessBook));
        when(bookRepository.findAllByLibraryIdWithFilesAndPathIncludingRemoved(libraryId)).thenReturn(Collections.emptyList());
        when(bookGroupingService.groupForRescan(anyList(), any(LibraryEntity.class)))
                .thenReturn(new BookGroupingService.GroupingResult(Collections.emptyMap(), Collections.emptyMap()));

        RescanLibraryContext context = RescanLibraryContext.builder().libraryId(libraryId).build();

        libraryProcessingService.rescanLibrary(context);

        verify(physicalBookService).importPhysicalBooksFromSidecars(libraryEntity, List.of(pathEntity));
        // Fileless books should NOT be marked as deleted - they are intentionally without files
        verify(bookDeletionService, never()).processDeletedLibraryFiles(any(), any());
        verify(bookDeletionService, never()).deleteRemovedBooks(any());
    }

    @Test
    void rescanLibrary_shouldDeleteNonPhysicalFilelessBooks(@TempDir Path tempDir) throws IOException {
        long libraryId = 1L;
        Path accessiblePath = tempDir.resolve("accessible");
        Files.createDirectory(accessiblePath);

        LibraryEntity libraryEntity = new LibraryEntity();
        libraryEntity.setId(libraryId);
        libraryEntity.setName("Test Library");

        LibraryPathEntity pathEntity = new LibraryPathEntity();
        pathEntity.setId(10L);
        pathEntity.setPath(accessiblePath.toString());
        libraryEntity.setLibraryPaths(List.of(pathEntity));
        libraryEntity.setBookEntities(List.of());

        BookEntity accidentalShell = new BookEntity();
        accidentalShell.setId(88L);
        accidentalShell.setLibraryPath(pathEntity);
        accidentalShell.setIsPhysical(false);
        accidentalShell.setBookFiles(Collections.emptyList());

        when(libraryRepository.findById(libraryId)).thenReturn(Optional.of(libraryEntity));
        when(libraryFileHelper.getAllLibraryFilesForMode(libraryEntity)).thenReturn(List.of());
        when(libraryFileHelper.filterByAllowedFormats(anyList(), any())).thenAnswer(inv -> inv.getArgument(0));
        when(bookAdditionalFileRepository.findByLibraryId(libraryId)).thenReturn(Collections.emptyList());
        when(bookRepository.findFilelessBooksByLibraryId(libraryId)).thenReturn(List.of(accidentalShell));
        when(bookRepository.findAllByLibraryIdWithFilesAndPathIncludingRemoved(libraryId)).thenReturn(Collections.emptyList());
        when(bookGroupingService.groupForRescan(anyList(), any(LibraryEntity.class)))
                .thenReturn(new BookGroupingService.GroupingResult(Collections.emptyMap(), Map.of()));

        RescanLibraryContext context = RescanLibraryContext.builder().libraryId(libraryId).build();

        libraryProcessingService.rescanLibrary(context);

        verify(bookDeletionService).deleteRemovedBooks(List.of(88L));
    }
}
