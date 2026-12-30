package org.fable.service.kobo;

import org.fable.model.dto.FableUser;
import org.fable.model.entity.BookEntity;
import org.fable.model.entity.KoboUserSettingsEntity;
import org.fable.model.entity.ShelfEntity;
import org.fable.model.enums.ShelfType;
import org.fable.repository.BookRepository;
import org.fable.repository.KoboUserSettingsRepository;
import org.fable.repository.ShelfRepository;
import org.fable.service.library.LibraryVisibilityService;
import org.fable.service.user.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class KoboAutoShelfService {

    private final KoboUserSettingsRepository koboUserSettingsRepository;
    private final ShelfRepository shelfRepository;
    private final BookRepository bookRepository;
    private final KoboCompatibilityService koboCompatibilityService;
    private final UserService userService;
    private final LibraryVisibilityService libraryVisibilityService;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void autoAddBookToKoboShelves(Long bookId) {
        if (bookId == null) {
            log.warn("Book ID is null for auto-add to Kobo shelf");
            return;
        }

        BookEntity book = bookRepository.findById(bookId).orElse(null);
        if (!isBookEligible(book)) {
            return;
        }

        List<KoboUserSettingsEntity> eligibleUsers = koboUserSettingsRepository.findByAutoAddToShelfTrueAndSyncEnabledTrue();

        if (eligibleUsers.isEmpty()) {
            log.debug("No Kobo auto-add enabled users for book {}", book.getId());
            return;
        }

        Long libraryId = book.getLibrary() != null ? book.getLibrary().getId() : null;
        if (libraryId != null && userService != null && libraryVisibilityService != null) {
            Map<Long, FableUser> usersById = userService.getFableUsers().stream()
                    .filter(u -> u.getId() != null)
                    .collect(Collectors.toMap(FableUser::getId, Function.identity(), (a, b) -> a));
            eligibleUsers = eligibleUsers.stream()
                    .filter(setting -> {
                        FableUser user = usersById.get(setting.getUserId());
                        return user != null && libraryVisibilityService.isLibraryAccessible(user, libraryId);
                    })
                    .toList();
            if (eligibleUsers.isEmpty()) {
                log.debug("No Kobo auto-add users have access to library {} for book {}", libraryId, book.getId());
                return;
            }
        }

        List<Long> userIds = eligibleUsers.stream()
                .map(KoboUserSettingsEntity::getUserId)
                .toList();

        List<ShelfEntity> shelves = shelfRepository.findByUserIdInAndName(userIds, ShelfType.KOBO.getName());

        Map<Long, ShelfEntity> shelfByUser = shelves
                .stream()
                .collect(Collectors.toMap(s -> s.getUser().getId(), s -> s));

        boolean modified = false;

        for (KoboUserSettingsEntity setting : eligibleUsers) {
            ShelfEntity shelf = shelfByUser.get(setting.getUserId());

            if (shelf == null) {
                log.debug("User {} has auto-add enabled but no Kobo shelf exists", setting.getUserId());
                continue;
            }

            if (book.getShelves() == null) {
                book.setShelves(new HashSet<>());
            }

            if (book.getShelves().contains(shelf)) {
                log.debug("Book {} already on Kobo shelf for user {}", book.getId(), setting.getUserId());
                continue;
            }

            book.getShelves().add(shelf);
            modified = true;
            log.info("Auto-added book {} to Kobo shelf for user {}", book.getId(), setting.getUserId());
        }

        if (modified) {
            bookRepository.save(book);
        }
    }

    private boolean isBookEligible(BookEntity book) {
        if (book == null) {
            log.warn("Book not found for Kobo auto-add");
            return false;
        }

        if (Boolean.TRUE.equals(book.getStaged())) {
            log.debug("Book {} is staged, skipping Kobo auto-add until released", book.getId());
            return false;
        }

        if (!koboCompatibilityService.isBookSupportedForKobo(book)) {
            log.debug("Book {} is not Kobo-compatible, skipping", book.getId());
            return false;
        }

        return true;
    }
}
