package org.fable.service.event;

import org.fable.model.dto.Book;
import org.fable.model.dto.BookFile;
import org.fable.model.dto.FableUser;
import org.fable.model.websocket.Topic;
import org.fable.service.book.BookService;
import org.fable.service.library.LibraryVisibilityService;
import org.fable.service.user.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BookEventBroadcasterTest {

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @Mock
    private UserService userService;

    @Mock
    private BookService bookService;

    @Mock
    private LibraryVisibilityService libraryVisibilityService;

    private BookEventBroadcaster broadcaster;

    private FableUser adminUser;
    private FableUser editorUser;
    private FableUser readerUser;

    @BeforeEach
    void setUp() {
        broadcaster = new BookEventBroadcaster(messagingTemplate, userService, bookService, libraryVisibilityService);

        FableUser.UserPermissions adminPerms = new FableUser.UserPermissions();
        adminPerms.setAdmin(true);
        adminUser = FableUser.builder().id(1L).username("admin").permissions(adminPerms).build();

        FableUser.UserPermissions editorPerms = new FableUser.UserPermissions();
        editorPerms.setCanEditMetadata(true);
        editorUser = FableUser.builder().id(2L).username("editor").permissions(editorPerms).build();

        FableUser.UserPermissions readerPerms = new FableUser.UserPermissions();
        readerUser = FableUser.builder().id(3L).username("reader").permissions(readerPerms).build();
    }

    @Test
    void broadcastBookAddEvent_hidesStagedBooksFromNonEditors() {
        Book stagedBook = Book.builder()
                .id(10L)
                .libraryId(5L)
                .staged(true)
                .primaryFile(BookFile.builder().fileName("staged.epub").build())
                .build();

        when(userService.getFableUsers()).thenReturn(List.of(adminUser, editorUser, readerUser));
        when(libraryVisibilityService.isLibraryAccessible(adminUser, 5L)).thenReturn(true);
        when(libraryVisibilityService.isLibraryAccessible(editorUser, 5L)).thenReturn(true);
        when(libraryVisibilityService.isLibraryAccessible(readerUser, 5L)).thenReturn(true);

        broadcaster.broadcastBookAddEvent(stagedBook);

        verify(messagingTemplate).convertAndSendToUser(eq("admin"), eq(Topic.BOOK_ADD.getPath()), any(Book.class));
        verify(messagingTemplate).convertAndSendToUser(eq("editor"), eq(Topic.BOOK_ADD.getPath()), any(Book.class));
        verify(messagingTemplate, never()).convertAndSendToUser(eq("reader"), eq(Topic.BOOK_ADD.getPath()), any());
    }

    @Test
    void broadcastBookMetadataUpdateEvent_hidesStagedBooksFromNonEditors() {
        Book stagedBook = Book.builder().id(11L).libraryId(5L).staged(true).build();

        when(userService.getFableUsers()).thenReturn(List.of(editorUser, readerUser));
        when(libraryVisibilityService.isLibraryAccessible(editorUser, 5L)).thenReturn(true);
        when(libraryVisibilityService.isLibraryAccessible(readerUser, 5L)).thenReturn(true);

        broadcaster.broadcastBookMetadataUpdateEvent(stagedBook);

        verify(messagingTemplate).convertAndSendToUser(eq("editor"), eq(Topic.BOOK_METADATA_UPDATE.getPath()), any(Book.class));
        verify(messagingTemplate, never()).convertAndSendToUser(eq("reader"), eq(Topic.BOOK_METADATA_UPDATE.getPath()), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void broadcastBookBatchUpdateEvent_filtersPerUserVisibilityAndStaging() {
        Book stagedBook = Book.builder().id(20L).libraryId(5L).staged(true).build();
        Book releasedBook = Book.builder().id(21L).libraryId(5L).staged(false).build();
        Book privateBook = Book.builder().id(22L).libraryId(99L).staged(false).build();

        when(userService.getFableUsers()).thenReturn(List.of(editorUser, readerUser));
        when(libraryVisibilityService.isLibraryAccessible(editorUser, 5L)).thenReturn(true);
        when(libraryVisibilityService.isLibraryAccessible(editorUser, 99L)).thenReturn(false);
        when(libraryVisibilityService.isLibraryAccessible(readerUser, 5L)).thenReturn(true);
        when(libraryVisibilityService.isLibraryAccessible(readerUser, 99L)).thenReturn(false);

        broadcaster.broadcastBookBatchUpdateEvent(List.of(stagedBook, releasedBook, privateBook));

        ArgumentCaptor<List<Book>> editorCaptor = ArgumentCaptor.forClass(List.class);
        verify(messagingTemplate).convertAndSendToUser(eq("editor"), eq(Topic.BOOK_METADATA_BATCH_UPDATE.getPath()), editorCaptor.capture());
        assertThat(editorCaptor.getValue()).extracting(Book::getId).containsExactlyInAnyOrder(20L, 21L);

        ArgumentCaptor<List<Book>> readerCaptor = ArgumentCaptor.forClass(List.class);
        verify(messagingTemplate).convertAndSendToUser(eq("reader"), eq(Topic.BOOK_METADATA_BATCH_UPDATE.getPath()), readerCaptor.capture());
        assertThat(readerCaptor.getValue()).extracting(Book::getId).containsExactly(21L);
    }
}
