package org.fable.service.opds;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.fable.exception.ApiError;
import org.fable.mapper.BookMapper;
import org.fable.mapper.custom.FableUserTransformer;
import org.fable.model.dto.Book;
import org.fable.model.dto.FableUser;
import org.fable.model.dto.GroupRule;
import org.fable.model.dto.Library;
import org.fable.model.entity.BookEntity;
import org.fable.model.entity.FableUserEntity;
import org.fable.model.entity.MagicShelfEntity;
import org.fable.repository.BookRepository;
import org.fable.repository.MagicShelfRepository;
import org.fable.repository.UserRepository;
import org.fable.service.BookRuleEvaluatorService;
import org.fable.service.restriction.ContentRestrictionService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@RequiredArgsConstructor
@Service
public class MagicShelfBookService {

    private static final int RESTRICTION_FILTER_BATCH_SIZE = 500;

    private final MagicShelfRepository magicShelfRepository;
    private final BookRepository bookRepository;
    private final BookMapper bookMapper;
    private final UserRepository userRepository;
    private final FableUserTransformer fableUserTransformer;
    private final BookRuleEvaluatorService ruleEvaluatorService;
    private final ContentRestrictionService contentRestrictionService;
    private final ObjectMapper objectMapper;
    private final EntityManager entityManager;

    private record ResolvedMagicShelfAccess(MagicShelfEntity shelf, Set<Long> allowedLibraryIds) {}

    @Transactional(readOnly = true)
    public Page<Book> getBooksByMagicShelfId(Long userId, Long magicShelfId, int page, int size) {
        ResolvedMagicShelfAccess access = validateMagicShelfAccess(userId, magicShelfId);
        try {
            int safePage = Math.max(page, 0);
            Pageable pageable = PageRequest.of(safePage, size);
            Specification<BookEntity> specification = buildSpecification(access, userId);

            List<Long> pageIds = queryMatchingBookIds(specification, safePage * size, size);
            long totalElements = (safePage == 0 && pageIds.size() < size)
                    ? pageIds.size()
                    : countMatchingBooks(specification);

            if (pageIds.isEmpty()) {
                return new PageImpl<>(List.of(), pageable, totalElements);
            }

            List<BookEntity> orderedEntities = fetchOrderedEntities(pageIds, false);
            List<BookEntity> filteredEntities = contentRestrictionService.applyRestrictions(orderedEntities, userId);
            List<Book> books = filteredEntities.stream()
                    .map(bookMapper::toBook)
                    .map(book -> filterBook(book, userId))
                    .toList();
            return new PageImpl<>(books, pageable, totalElements);
        } catch (Exception e) {
            log.error("Failed to parse or execute magic shelf rules", e);
            throw new RuntimeException("Failed to parse or execute magic shelf rules: " + e.getMessage(), e);
        }
    }

    @Transactional(readOnly = true)
    public Page<Long> getBookIdsPageByMagicShelfId(Long userId, Long magicShelfId, int page, int size) {
        ResolvedMagicShelfAccess access = validateMagicShelfAccess(userId, magicShelfId);
        try {
            int safePage = Math.max(page, 0);
            Pageable pageable = PageRequest.of(safePage, size);
            Specification<BookEntity> specification = buildSpecification(access, userId);

            List<Long> pageIds = queryMatchingBookIds(specification, safePage * size, size);
            long totalElements = (safePage == 0 && pageIds.size() < size)
                    ? pageIds.size()
                    : countMatchingBooks(specification);

            if (pageIds.isEmpty() || !contentRestrictionService.hasRestrictions(userId)) {
                return new PageImpl<>(pageIds, pageable, totalElements);
            }

            List<Long> filteredIds = filterIdsByContentRestrictions(pageIds, userId);
            return new PageImpl<>(filteredIds, pageable, totalElements);
        } catch (Exception e) {
            log.error("Failed to parse or execute magic shelf rules", e);
            throw new RuntimeException("Failed to parse or execute magic shelf rules: " + e.getMessage(), e);
        }
    }

    @Transactional(readOnly = true)
    public List<Long> getBookIdsByMagicShelfId(Long userId, Long magicShelfId) {
        return getBookIdsByMagicShelfId(userId, magicShelfId, Integer.MAX_VALUE);
    }

    @Transactional(readOnly = true)
    public List<Long> getBookIdsByMagicShelfId(Long userId, Long magicShelfId, int limit) {
        ResolvedMagicShelfAccess access = validateMagicShelfAccess(userId, magicShelfId);
        try {
            Specification<BookEntity> specification = buildSpecification(access, userId);
            List<Long> matchingIds = queryMatchingBookIds(specification, 0, limit);
            if (matchingIds.isEmpty() || !contentRestrictionService.hasRestrictions(userId)) {
                return matchingIds;
            }
            return filterIdsByContentRestrictions(matchingIds, userId);
        } catch (Exception e) {
            log.error("Failed to parse or execute magic shelf rules", e);
            throw new RuntimeException("Failed to parse or execute magic shelf rules: " + e.getMessage(), e);
        }
    }

    public String getMagicShelfName(Long magicShelfId) {
        return magicShelfRepository.findById(magicShelfId)
                .map(s -> s.getName() + " - Magic Shelf")
                .orElse("Magic Shelf Books");
    }

    private Specification<BookEntity> buildSpecification(ResolvedMagicShelfAccess access, Long userId) throws Exception {
        GroupRule groupRule = objectMapper.readValue(access.shelf().getFilterJson(), GroupRule.class);
        Specification<BookEntity> specification = ruleEvaluatorService.toSpecification(groupRule, userId);
        return specification.and(createLibraryFilterSpecification(access.allowedLibraryIds()));
    }

    private List<Long> queryMatchingBookIds(Specification<BookEntity> specification, int offset, int limit) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Long> idQuery = cb.createQuery(Long.class);
        Root<BookEntity> root = idQuery.from(BookEntity.class);

        idQuery.select(root.get("id")).distinct(true);
        Predicate predicate = specification.toPredicate(root, idQuery, cb);
        if (predicate != null) {
            idQuery.where(predicate);
        }
        idQuery.orderBy(cb.asc(root.get("id")));

        TypedQuery<Long> typedQuery = entityManager.createQuery(idQuery);
        if (offset > 0) {
            typedQuery.setFirstResult(offset);
        }
        if (limit > 0 && limit < Integer.MAX_VALUE) {
            typedQuery.setMaxResults(limit);
        }
        return typedQuery.getResultList();
    }

    private long countMatchingBooks(Specification<BookEntity> specification) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Long> countQuery = cb.createQuery(Long.class);
        Root<BookEntity> root = countQuery.from(BookEntity.class);

        countQuery.select(cb.countDistinct(root.get("id")));
        Predicate predicate = specification.toPredicate(root, countQuery, cb);
        countQuery.distinct(false);
        if (predicate != null) {
            countQuery.where(predicate);
        }

        Long total = entityManager.createQuery(countQuery).getSingleResult();
        return total != null ? total : 0L;
    }

    private List<BookEntity> fetchOrderedEntities(List<Long> orderedIds, boolean summaryOnly) {
        Set<Long> idSet = new LinkedHashSet<>(orderedIds);
        List<BookEntity> fetched = summaryOnly
                ? bookRepository.findAllWithSummaryMetadataByIds(idSet)
                : bookRepository.findAllWithMetadataByIds(idSet);
        Map<Long, BookEntity> byId = fetched.stream()
                .collect(Collectors.toMap(BookEntity::getId, Function.identity(), (a, b) -> a));
        return orderedIds.stream()
                .map(byId::get)
                .filter(Objects::nonNull)
                .toList();
    }

    private List<Long> filterIdsByContentRestrictions(List<Long> candidateIds, Long userId) {
        List<Long> result = new ArrayList<>(candidateIds.size());
        for (int i = 0; i < candidateIds.size(); i += RESTRICTION_FILTER_BATCH_SIZE) {
            List<Long> batchIds = candidateIds.subList(i, Math.min(i + RESTRICTION_FILTER_BATCH_SIZE, candidateIds.size()));
            List<BookEntity> orderedBatch = fetchOrderedEntities(batchIds, true);
            List<BookEntity> allowed = contentRestrictionService.applyRestrictions(orderedBatch, userId);
            for (BookEntity entity : allowed) {
                result.add(entity.getId());
            }
        }
        return result;
    }

    private ResolvedMagicShelfAccess validateMagicShelfAccess(Long userId, Long magicShelfId) {
        MagicShelfEntity shelf = magicShelfRepository.findById(magicShelfId)
                .orElseThrow(() -> ApiError.MAGIC_SHELF_NOT_FOUND.createException(magicShelfId));

        if (userId == null) {
            if (!shelf.isPublic()) {
                throw ApiError.FORBIDDEN.createException("You are not allowed to access this magic shelf");
            }
            return new ResolvedMagicShelfAccess(shelf, null);
        }

        FableUserEntity entity = userRepository.findById(userId)
                .orElseThrow(() -> ApiError.USER_NOT_FOUND.createException(userId));

        if (entity.getPermissions() == null ||
                (!entity.getPermissions().isPermissionAccessOpds() && !entity.getPermissions().isPermissionAdmin())) {
            throw ApiError.FORBIDDEN.createException("You are not allowed to access this resource");
        }

        boolean isOwner = shelf.getUserId().equals(userId);
        boolean isPublic = shelf.isPublic();
        boolean isAdmin = entity.getPermissions().isPermissionAdmin();

        if (!isOwner && !isPublic && !isAdmin) {
            throw ApiError.FORBIDDEN.createException("You are not allowed to access this magic shelf");
        }

        FableUser user = fableUserTransformer.toDTO(entity);
        if (user.getPermissions() != null && user.getPermissions().isAdmin()) {
            return new ResolvedMagicShelfAccess(shelf, null);
        }

        Set<Long> userLibraryIds = user.getAssignedLibraries() == null
                ? Set.of()
                : user.getAssignedLibraries().stream()
                .map(Library::getId)
                .collect(Collectors.toSet());

        return new ResolvedMagicShelfAccess(shelf, userLibraryIds);
    }

    private Specification<BookEntity> createLibraryFilterSpecification(Set<Long> allowedLibraryIds) {
        return (root, query, cb) -> {
            if (allowedLibraryIds == null) {
                return cb.conjunction();
            }
            if (allowedLibraryIds.isEmpty()) {
                return cb.disjunction();
            }
            return root.get("library").get("id").in(allowedLibraryIds);
        };
    }

    private Book filterBook(Book dto, Long userId) {
        if (dto.getShelves() != null && userId != null) {
            dto.setShelves(dto.getShelves().stream()
                    .filter(shelf -> userId.equals(shelf.getUserId()))
                    .collect(Collectors.toSet()));
        }
        return dto;
    }
}
