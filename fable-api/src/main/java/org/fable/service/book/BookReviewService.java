package org.fable.service.book;

import org.fable.config.security.service.AuthenticationService;
import org.fable.exception.ApiError;
import org.fable.mapper.BookMapper;
import org.fable.mapper.BookReviewMapper;
import org.fable.model.dto.Book;
import org.fable.model.dto.FableUser;
import org.fable.model.dto.BookMetadata;
import org.fable.model.dto.BookReview;
import org.fable.model.dto.settings.MetadataPublicReviewsSettings;
import org.fable.model.entity.BookEntity;
import org.fable.model.enums.MetadataProvider;
import org.fable.repository.BookRepository;
import org.fable.repository.BookReviewRepository;
import org.fable.service.appsettings.AppSettingService;
import org.fable.service.metadata.BookReviewUpdateService;
import org.fable.service.metadata.MetadataRefreshService;
import jakarta.persistence.EntityNotFoundException;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@AllArgsConstructor
public class BookReviewService {

    private final BookReviewRepository bookReviewRepository;
    private final BookReviewMapper mapper;
    private final BookReviewUpdateService bookReviewUpdateService;
    private final BookRepository bookRepository;
    private final AppSettingService appSettingService;
    private final MetadataRefreshService metadataRefreshService;
    private final AuthenticationService authenticationService;
    private final BookMapper bookMapper;
    private final TransactionTemplate transactionTemplate;

    public List<BookReview> getByBookId(Long bookId) {
        BookEntity bookEntity = bookRepository.findById(bookId).orElseThrow(() -> ApiError.BOOK_NOT_FOUND.createException(bookId));

        List<BookReview> existingReviews = bookReviewRepository.findByBookMetadataBookId(bookId).stream()
                .map(mapper::toDto)
                .collect(Collectors.toList());

        MetadataPublicReviewsSettings reviewSettings = appSettingService.getAppSettings().getMetadataPublicReviewsSettings();

        // Return existing reviews if download is disabled or reviews already exist
        if (!reviewSettings.isDownloadEnabled() || !existingReviews.isEmpty()) {
            return existingReviews;
        }

        // Check user permissions for auto-download
        FableUser currentUser = authenticationService.getAuthenticatedUser();
        boolean hasPermission = currentUser.getPermissions().isAdmin() || currentUser.getPermissions().isCanManageLibrary();

        if (!hasPermission || !reviewSettings.isAutoDownloadEnabled()) {
            return existingReviews;
        }

        try {
            List<BookReview> fetchedReviews = fetchBookReviews(bookEntity);
            if (!fetchedReviews.isEmpty()) {
                return persistReviews(bookId, fetchedReviews, false);
            }
        } catch (Exception e) {
            log.warn("Failed to auto-fetch reviews for book {}: {}", bookId, e.getMessage());
        }

        return existingReviews;
    }

    public List<BookReview> fetchBookReviews(BookEntity bookEntity) {
        List<MetadataProvider> providers = resolveEnabledReviewProviders();
        if (providers.isEmpty()) {
            return Collections.emptyList();
        }

        Map<MetadataProvider, BookMetadata> metadataMap = metadataRefreshService.fetchMetadataForBook(providers, bookEntity);

        return extractReviewsFromMetadata(metadataMap);
    }

    private List<BookReview> fetchBookReviews(Book book) {
        List<MetadataProvider> providers = resolveEnabledReviewProviders();
        if (providers.isEmpty()) {
            return Collections.emptyList();
        }

        Map<MetadataProvider, BookMetadata> metadataMap = metadataRefreshService.fetchMetadataForBook(providers, book);

        return extractReviewsFromMetadata(metadataMap);
    }

    private List<MetadataProvider> resolveEnabledReviewProviders() {
        MetadataPublicReviewsSettings settings = appSettingService.getAppSettings().getMetadataPublicReviewsSettings();
        if (!settings.isDownloadEnabled()) {
            return Collections.emptyList();
        }

        return settings.getProviders().stream()
                .filter(MetadataPublicReviewsSettings.ReviewProviderConfig::isEnabled)
                .map(MetadataPublicReviewsSettings.ReviewProviderConfig::getProvider)
                .collect(Collectors.toList());
    }

    private List<BookReview> extractReviewsFromMetadata(Map<MetadataProvider, BookMetadata> metadataMap) {
        return metadataMap.values().stream()
                .filter(meta -> meta.getBookReviews() != null)
                .flatMap(meta -> meta.getBookReviews().stream())
                .collect(Collectors.toList());
    }

    @Transactional
    public void delete(Long id) {
        if (!bookReviewRepository.existsById(id)) {
            throw new EntityNotFoundException("Review not found: " + id);
        }
        bookReviewRepository.deleteById(id);
    }

    public List<BookReview> refreshReviews(Long bookId) {
        Book bookDto = transactionTemplate.execute(status -> {
            List<BookEntity> loaded = bookRepository.findAllWithMetadataByIds(Set.of(bookId));
            BookEntity bookEntity = loaded.isEmpty()
                    ? bookRepository.findById(bookId).orElseThrow(() -> ApiError.BOOK_NOT_FOUND.createException(bookId))
                    : loaded.getFirst();
            return bookMapper.toBook(bookEntity);
        });

        List<BookReview> freshReviews = fetchBookReviews(bookDto);
        return persistReviews(bookId, freshReviews, true);
    }

    private List<BookReview> persistReviews(Long bookId, List<BookReview> reviews, boolean replaceExisting) {
        List<BookReview> persisted = transactionTemplate.execute(status -> {
            BookEntity bookEntity = bookRepository.findById(bookId)
                    .orElseThrow(() -> ApiError.BOOK_NOT_FOUND.createException(bookId));

            if (replaceExisting) {
                if (bookEntity.getMetadata() != null && bookEntity.getMetadata().getReviews() != null) {
                    bookEntity.getMetadata().getReviews().clear();
                }
                bookReviewRepository.deleteByBookMetadataBookId(bookId);
            }

            if (!reviews.isEmpty()) {
                bookReviewUpdateService.addReviewsToBook(reviews, bookEntity.getMetadata());
                bookRepository.save(bookEntity);
            }

            return bookReviewRepository.findByBookMetadataBookId(bookId).stream()
                    .map(mapper::toDto)
                    .collect(Collectors.toList());
        });
        return persisted != null ? persisted : Collections.emptyList();
    }

    @Transactional
    public void deleteAllByBookId(Long bookId) {
        if (!bookRepository.existsById(bookId)) {
            throw ApiError.BOOK_NOT_FOUND.createException(bookId);
        }
        bookReviewRepository.deleteByBookMetadataBookId(bookId);
    }
}