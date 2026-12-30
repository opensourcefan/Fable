package org.fable.app.service;

import jakarta.persistence.EntityManager;
import org.fable.app.dto.AppBookSummary;
import org.fable.app.dto.AppPageResponse;
import org.fable.app.mapper.AppBookMapper;
import org.fable.config.security.service.AuthenticationService;
import org.fable.model.dto.Book;
import org.fable.model.dto.FableUser;
import org.fable.model.entity.BookEntity;
import org.fable.model.entity.BookMetadataEntity;
import org.fable.repository.BookRepository;
import org.fable.repository.ShelfRepository;
import org.fable.repository.UserBookFileProgressRepository;
import org.fable.repository.UserBookProgressRepository;
import org.fable.service.opds.MagicShelfBookService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AppBookServiceTest {

    @Mock private BookRepository bookRepository;
    @Mock private UserBookProgressRepository userBookProgressRepository;
    @Mock private UserBookFileProgressRepository userBookFileProgressRepository;
    @Mock private ShelfRepository shelfRepository;
    @Mock private AuthenticationService authenticationService;
    @Mock private AppBookMapper mobileBookMapper;
    @Mock private MagicShelfBookService magicShelfBookService;
    @Mock private EntityManager entityManager;
    @Mock private org.fable.service.library.LibraryVisibilityService libraryVisibilityService;

    private AppBookService service;

    private final Long userId = 1L;

    @BeforeEach
    void setUp() {
        service = new AppBookService(
                bookRepository, userBookProgressRepository, userBookFileProgressRepository,
                shelfRepository, authenticationService, mobileBookMapper,
                magicShelfBookService, libraryVisibilityService, entityManager
        );
        when(libraryVisibilityService.getAccessibleLibraryIds(any())).thenAnswer(inv -> {
            org.fable.model.dto.FableUser u = inv.getArgument(0);
            if (u.getPermissions() != null && u.getPermissions().isAdmin()) {
                return java.util.Set.of(1L, 2L, 3L);
            }
            if (u.getAssignedLibraries() == null) return java.util.Set.of();
            return u.getAssignedLibraries().stream().map(org.fable.model.dto.Library::getId).collect(java.util.stream.Collectors.toSet());
        });
    }

    @Test
    void getBooksByMagicShelf_includesPhysicalBooksWithoutFiles() {
        mockAdminUser();

        when(magicShelfBookService.getBookIdsPageByMagicShelfId(userId, 7L, 0, 20))
                .thenReturn(new PageImpl<>(List.of(10L), PageRequest.of(0, 20), 1));

        BookEntity physicalBook = BookEntity.builder()
                .id(10L)
                .isPhysical(true)
                .metadata(BookMetadataEntity.builder().title("Physical Book").build())
                .bookFiles(new ArrayList<>())
                .build();
        when(bookRepository.findAllById(anySet())).thenReturn(List.of(physicalBook));
        when(userBookProgressRepository.findByUserIdAndBookIdIn(eq(userId), anySet())).thenReturn(Collections.emptyList());
        when(mobileBookMapper.toSummary(eq(physicalBook), eq(null)))
                .thenReturn(AppBookSummary.builder().id(10L).title("Physical Book").build());

        AppPageResponse<AppBookSummary> result = service.getBooksByMagicShelf(7L, 0, 20);

        assertEquals(1, result.getContent().size());
        assertEquals(10L, result.getContent().getFirst().getId());
        verify(mobileBookMapper).toSummary(eq(physicalBook), eq(null));
    }

    @Test
    void getBooksByMagicShelf_skipsNonPhysicalBooksWithoutFiles() {
        mockAdminUser();

        when(magicShelfBookService.getBookIdsPageByMagicShelfId(userId, 7L, 0, 20))
                .thenReturn(new PageImpl<>(List.of(11L), PageRequest.of(0, 20), 1));

        BookEntity filelessShell = BookEntity.builder()
                .id(11L)
                .isPhysical(false)
                .metadata(BookMetadataEntity.builder().title("Shell Book").build())
                .bookFiles(new ArrayList<>())
                .build();
        when(bookRepository.findAllById(anySet())).thenReturn(List.of(filelessShell));
        when(userBookProgressRepository.findByUserIdAndBookIdIn(eq(userId), anySet())).thenReturn(Collections.emptyList());

        AppPageResponse<AppBookSummary> result = service.getBooksByMagicShelf(7L, 0, 20);

        assertEquals(0, result.getContent().size());
    }

    private void mockAdminUser() {
        var permissions = new FableUser.UserPermissions();
        permissions.setAdmin(true);
        FableUser user = FableUser.builder()
                .id(userId)
                .permissions(permissions)
                .build();
        when(authenticationService.getAuthenticatedUser()).thenReturn(user);
    }
}