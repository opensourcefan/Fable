package org.fable.service.event;

import org.fable.model.dto.Book;
import org.fable.model.dto.FableUser;
import org.fable.model.enums.UserPermission;
import org.fable.model.websocket.LogNotification;
import org.fable.model.websocket.Topic;
import org.fable.service.book.BookService;
import org.fable.service.library.LibraryVisibilityService;
import org.fable.service.user.UserService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class BookEventBroadcaster {

    private final SimpMessagingTemplate messagingTemplate;
    private final UserService userService;
    private final BookService bookService;
    private final LibraryVisibilityService libraryVisibilityService;

    public BookEventBroadcaster(
            SimpMessagingTemplate messagingTemplate,
            UserService userService,
            @Lazy BookService bookService,
            LibraryVisibilityService libraryVisibilityService) {
        this.messagingTemplate = messagingTemplate;
        this.userService = userService;
        this.bookService = bookService;
        this.libraryVisibilityService = libraryVisibilityService;
    }

    private boolean canReceiveBook(FableUser user, Book book) {
        if (user == null || book == null || !libraryVisibilityService.isLibraryAccessible(user, book.getLibraryId())) {
            return false;
        }
        if (Boolean.TRUE.equals(book.getStaged())) {
            return user.getPermissions() != null
                    && (user.getPermissions().isAdmin() || UserPermission.CAN_EDIT_METADATA.isGranted(user.getPermissions()));
        }
        return true;
    }

    public void broadcastBookAddEvent(Book book) {
        userService.getFableUsers().stream()
                .filter(u -> canReceiveBook(u, book))
                .forEach(u -> {
                    String username = u.getUsername();
                    Book enrichedBook = book.toBuilder().build();
                    bookService.enrichBooksWithAiFlags(java.util.List.of(enrichedBook), u.getId());
                    messagingTemplate.convertAndSendToUser(username, Topic.BOOK_ADD.getPath(), enrichedBook);
                    messagingTemplate.convertAndSendToUser(username, Topic.LOG.getPath(), LogNotification.info("Book added: " + (enrichedBook.getPrimaryFile() != null ? enrichedBook.getPrimaryFile().getFileName() : "unknown")));
                });
    }

    public void broadcastBookUpdateEvent(Book book) {
        userService.getFableUsers().stream()
                .filter(u -> canReceiveBook(u, book))
                .forEach(u -> {
                    String username = u.getUsername();
                    Book enrichedBook = book.toBuilder().build();
                    bookService.enrichBooksWithAiFlags(java.util.List.of(enrichedBook), u.getId());
                    messagingTemplate.convertAndSendToUser(username, Topic.BOOK_UPDATE.getPath(), enrichedBook);
                });
    }

    public void broadcastBookMetadataUpdateEvent(Book book) {
        userService.getFableUsers().stream()
                .filter(u -> canReceiveBook(u, book))
                .forEach(u -> {
                    String username = u.getUsername();
                    Book enrichedBook = book.toBuilder().build();
                    bookService.enrichBooksWithAiFlags(java.util.List.of(enrichedBook), u.getId());
                    messagingTemplate.convertAndSendToUser(username, Topic.BOOK_METADATA_UPDATE.getPath(), enrichedBook);
                });
    }

    public void broadcastBookBatchUpdateEvent(java.util.Collection<Book> books) {
        if (books == null || books.isEmpty()) return;

        userService.getFableUsers().forEach(u -> {
            java.util.List<Book> visibleBooks = books.stream()
                    .filter(b -> canReceiveBook(u, b))
                    .map(b -> b.toBuilder().build())
                    .collect(java.util.stream.Collectors.toList());
            if (visibleBooks.isEmpty()) {
                return;
            }
            String username = u.getUsername();
            bookService.enrichBooksWithAiFlags(visibleBooks, u.getId());
            messagingTemplate.convertAndSendToUser(username, Topic.BOOK_METADATA_BATCH_UPDATE.getPath(), visibleBooks);
        });
    }
}
