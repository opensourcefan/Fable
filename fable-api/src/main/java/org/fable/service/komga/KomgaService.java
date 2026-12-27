package org.fable.service.komga;

import org.fable.config.security.service.AuthenticationService;
import org.fable.mapper.komga.KomgaMapper;
import org.fable.model.dto.MagicShelf;
import org.fable.model.dto.komga.*;
import org.fable.model.entity.BookEntity;
import org.fable.model.entity.BookMetadataEntity;
import org.fable.model.entity.LibraryEntity;
import org.fable.model.enums.BookFileType;
import org.fable.repository.BookRepository;
import org.fable.repository.LibraryRepository;
import org.fable.service.MagicShelfService;
import org.fable.service.appsettings.AppSettingService;
import org.fable.service.reader.CbxReaderService;
import org.fable.service.reader.PdfReaderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class KomgaService {

    private static final Pattern NON_ALPHANUMERIC_PATTERN = Pattern.compile("[^a-z0-9]+");
    private final BookRepository bookRepository;
    private final LibraryRepository libraryRepository;
    private final KomgaMapper komgaMapper;
    private final MagicShelfService magicShelfService;
    private final CbxReaderService cbxReaderService;
    private final PdfReaderService pdfReaderService;
    private final AppSettingService appSettingService;
    private final AuthenticationService authenticationService;

    public List<KomgaLibraryDto> getAllLibraries() {
        return libraryRepository.findAll().stream()
                .map(komgaMapper::toKomgaLibraryDto)
                .collect(Collectors.toList());
    }

    public KomgaLibraryDto getLibraryById(Long libraryId) {
        LibraryEntity library = libraryRepository.findById(libraryId)
                .orElseThrow(() -> new RuntimeException("Library not found"));
        return komgaMapper.toKomgaLibraryDto(library);
    }

    public KomgaPageableDto<KomgaSeriesDto> getAllSeries(Long libraryId, int page, int size, boolean unpaged) {
        log.debug("Getting all series for libraryId: {}, page: {}, size: {}", libraryId, page, size);
        
        // Check if we should group unknown series
        boolean groupUnknown = appSettingService.getAppSettings().isKomgaGroupUnknown();
        
        // Get distinct series names directly from database (MUCH faster than loading all books)
        List<String> sortedSeriesNames = findDistinctSeriesNames(libraryId, groupUnknown);
        
        log.debug("Found {} distinct series names from database (optimized)", sortedSeriesNames.size());
        
        // Calculate pagination
        int totalElements = sortedSeriesNames.size();
        List<String> pageSeriesNames;
        int actualPage;
        int actualSize;
        int totalPages;
        
        if (unpaged) {
            pageSeriesNames = sortedSeriesNames;
            actualPage = 0;
            actualSize = totalElements;
            totalPages = totalElements > 0 ? 1 : 0;
        } else {
            totalPages = (int) Math.ceil((double) totalElements / size);
            int fromIndex = Math.min(page * size, totalElements);
            int toIndex = Math.min(fromIndex + size, totalElements);
            
            pageSeriesNames = sortedSeriesNames.subList(fromIndex, toIndex);
            actualPage = page;
            actualSize = size;
        }
        
        // Now load books only for the series on this page.
        List<KomgaSeriesDto> content = new ArrayList<>();
        for (String seriesName : pageSeriesNames) {
            try {
                List<BookEntity> seriesBooks = findSeriesBooks(seriesName, libraryId, groupUnknown);
                
                if (!seriesBooks.isEmpty()) {
                    Long libId = seriesBooks.get(0).getLibrary().getId();
                    KomgaSeriesDto seriesDto = komgaMapper.toKomgaSeriesDto(seriesName, libId, seriesBooks);
                    if (seriesDto != null) {
                        content.add(seriesDto);
                    }
                }
            } catch (Exception e) {
                log.error("Error mapping series: {}", seriesName, e);
            }
        }
        
        log.debug("Mapped {} series DTOs for this page", content.size());
        
        return KomgaPageableDto.<KomgaSeriesDto>builder()
                .content(content)
                .number(actualPage)
                .size(actualSize)
                .numberOfElements(content.size())
                .totalElements(totalElements)
                .totalPages(totalPages)
                .first(actualPage == 0)
                .last(totalElements == 0 || actualPage >= totalPages - 1)
                .empty(content.isEmpty())
                .build();
    }

    public KomgaSeriesDto getSeriesById(String seriesId) {
        // Parse seriesId to extract library and series name
        String[] parts = seriesId.split("-", 2);
        if (parts.length < 2) {
            throw new RuntimeException("Invalid series ID");
        }
        
        Long libraryId = Long.parseLong(parts[0]);
        String seriesSlug = parts[1];
        boolean groupUnknown = appSettingService.getAppSettings().isKomgaGroupUnknown();
        String seriesName = resolveSeriesNameBySlug(libraryId, seriesSlug, groupUnknown);
        
        List<BookEntity> seriesBooks = findSeriesBooks(seriesName, libraryId, groupUnknown);
        
        if (seriesBooks.isEmpty()) {
            throw new RuntimeException("Series not found");
        }

        return komgaMapper.toKomgaSeriesDto(seriesName, libraryId, seriesBooks);
    }

    public KomgaPageableDto<KomgaBookDto> getBooksBySeries(String seriesId, int page, int size, boolean unpaged) {
        // Parse seriesId to extract library and series name
        String[] parts = seriesId.split("-", 2);
        if (parts.length < 2) {
            throw new RuntimeException("Invalid series ID");
        }
        
        Long libraryId = Long.parseLong(parts[0]);
        String seriesSlug = parts[1];
        boolean groupUnknown = appSettingService.getAppSettings().isKomgaGroupUnknown();
        String seriesName = resolveSeriesNameBySlug(libraryId, seriesSlug, groupUnknown);
        
        List<BookEntity> seriesBooks = findSeriesBooks(seriesName, libraryId, groupUnknown);
        
        // Handle unpaged mode
        int totalElements = seriesBooks.size();
        List<KomgaBookDto> content;
        int actualPage;
        int actualSize;
        int totalPages;
        
        if (unpaged) {
            // Return all books without pagination
            content = seriesBooks.stream()
                    .map(book -> komgaMapper.toKomgaBookDto(book))
                    .collect(Collectors.toList());
            actualPage = 0;
            actualSize = totalElements;
            totalPages = totalElements > 0 ? 1 : 0;
        } else {
            // Paginate
            totalPages = (int) Math.ceil((double) totalElements / size);
            int fromIndex = Math.min(page * size, totalElements);
            int toIndex = Math.min(fromIndex + size, totalElements);
            
            content = seriesBooks.subList(fromIndex, toIndex).stream()
                    .map(book -> komgaMapper.toKomgaBookDto(book))
                    .collect(Collectors.toList());
            actualPage = page;
            actualSize = size;
        }
        
        return KomgaPageableDto.<KomgaBookDto>builder()
                .content(content)
                .number(actualPage)
                .size(actualSize)
                .numberOfElements(content.size())
                .totalElements(totalElements)
                .totalPages(totalPages)
                .first(actualPage == 0)
                .last(totalElements == 0 || actualPage >= totalPages - 1)
                .empty(content.isEmpty())
                .build();
    }

    public KomgaPageableDto<KomgaBookDto> getAllBooks(Long libraryId, int page, int size) {
        Page<Long> idPage = libraryId != null
                ? bookRepository.findAllIdsByLibraryIdsPage(List.of(libraryId), PageRequest.of(page, size))
                : bookRepository.findAllIdsPage(PageRequest.of(page, size));

        List<Long> orderedIds = idPage.getContent();
        List<BookEntity> orderedBooks;
        if (orderedIds.isEmpty()) {
            orderedBooks = List.of();
        } else {
            Map<Long, BookEntity> byId = bookRepository.findAllWithSummaryMetadataByIds(new HashSet<>(orderedIds)).stream()
                    .collect(Collectors.toMap(BookEntity::getId, b -> b, (a, b) -> a));
            orderedBooks = orderedIds.stream()
                    .map(byId::get)
                    .filter(Objects::nonNull)
                    .toList();
        }

        List<KomgaBookDto> content = orderedBooks.stream()
                .map(book -> komgaMapper.toKomgaBookDto(book))
                .collect(Collectors.toList());
        
        return KomgaPageableDto.<KomgaBookDto>builder()
                .content(content)
                .number(page)
                .size(size)
                .numberOfElements(content.size())
                .totalElements((int) idPage.getTotalElements())
                .totalPages(idPage.getTotalPages())
                .first(page == 0)
                .last(idPage.isLast())
                .empty(content.isEmpty())
                .build();
    }

    private List<String> findDistinctSeriesNames(Long libraryId, boolean groupUnknown) {
        if (groupUnknown) {
            return libraryId != null
                    ? bookRepository.findDistinctSeriesNamesGroupedByLibraryId(libraryId, komgaMapper.getUnknownSeriesName())
                    : bookRepository.findDistinctSeriesNamesGrouped(komgaMapper.getUnknownSeriesName());
        }

        return libraryId != null
                ? bookRepository.findDistinctSeriesNamesUngroupedByLibraryId(libraryId)
                : bookRepository.findDistinctSeriesNamesUngrouped();
    }

    private List<BookEntity> findSeriesBooks(String seriesName, Long libraryId, boolean groupUnknown) {
        if (groupUnknown) {
            return libraryId != null
                    ? bookRepository.findBooksBySeriesNameGroupedByLibraryId(seriesName, libraryId, komgaMapper.getUnknownSeriesName())
                    : bookRepository.findBooksBySeriesNameGrouped(seriesName, komgaMapper.getUnknownSeriesName());
        }

        return libraryId != null
                ? bookRepository.findBooksBySeriesNameUngroupedByLibraryId(seriesName, libraryId)
                : bookRepository.findBooksBySeriesNameUngrouped(seriesName);
    }

    private String resolveSeriesNameBySlug(Long libraryId, String seriesSlug, boolean groupUnknown) {
        return findDistinctSeriesNames(libraryId, groupUnknown).stream()
                .filter(seriesName -> toSeriesSlug(seriesName).equals(seriesSlug))
                .findFirst()
                .orElseThrow(() -> new RuntimeException("Series not found"));
    }

    private String toSeriesSlug(String seriesName) {
        return NON_ALPHANUMERIC_PATTERN.matcher(seriesName.toLowerCase()).replaceAll("-");
    }

    public KomgaBookDto getBookById(Long bookId) {
        BookEntity book = bookRepository.findById(bookId)
                .orElseThrow(() -> new RuntimeException("Book not found"));
        return komgaMapper.toKomgaBookDto(book);
    }

    public List<KomgaPageDto> getBookPages(Long bookId) {
        BookEntity book = bookRepository.findById(bookId)
                .orElseThrow(() -> new RuntimeException("Book not found"));
        
        BookMetadataEntity metadata = book.getMetadata();
        Integer pageCount = metadata != null && metadata.getPageCount() != null ? metadata.getPageCount() : 0;
        
        List<KomgaPageDto> pages = new ArrayList<>();
        if (pageCount > 0) {
            for (int i = 1; i <= pageCount; i++) {
                pages.add(KomgaPageDto.builder()
                        .number(i)
                        .fileName("page-" + i)
                        .mediaType("image/jpeg")
                        .build());
            }
        }
        
        return pages;
    }

    public KomgaPageableDto<KomgaCollectionDto> getCollections(int page, int size, boolean unpaged) {
        log.debug("Getting collections, page: {}, size: {}, unpaged: {}", page, size, unpaged);
        
        List<MagicShelf> magicShelves;
        var opdsUser = authenticationService.getOpdsUser();
        if (opdsUser != null && opdsUser.getOpdsUserV2() != null && opdsUser.getOpdsUserV2().getUserId() != null) {
            magicShelves = magicShelfService.getUserShelvesForOpds(opdsUser.getOpdsUserV2().getUserId());
        } else {
            magicShelves = magicShelfService.getUserShelves();
        }
        log.debug("Found {} magic shelves", magicShelves.size());
        
        // Convert to collection DTOs - for now, series count is 0 since we don't have 
        // the series filter implementation
        List<KomgaCollectionDto> allCollections = magicShelves.stream()
                .map(shelf -> komgaMapper.toKomgaCollectionDto(shelf, 0))
                .sorted(Comparator.comparing(KomgaCollectionDto::getName))
                .collect(Collectors.toList());
        
        log.debug("Mapped to {} collection DTOs", allCollections.size());
        
        // Handle unpaged mode
        int totalElements = allCollections.size();
        List<KomgaCollectionDto> content;
        int actualPage;
        int actualSize;
        int totalPages;
        
        if (unpaged) {
            content = allCollections;
            actualPage = 0;
            actualSize = totalElements;
            totalPages = totalElements > 0 ? 1 : 0;
        } else {
            // Paginate
            totalPages = (int) Math.ceil((double) totalElements / size);
            int fromIndex = Math.min(page * size, totalElements);
            int toIndex = Math.min(fromIndex + size, totalElements);
            
            content = allCollections.subList(fromIndex, toIndex);
            actualPage = page;
            actualSize = size;
        }
        
        return KomgaPageableDto.<KomgaCollectionDto>builder()
                .content(content)
                .number(actualPage)
                .size(actualSize)
                .numberOfElements(content.size())
                .totalElements(totalElements)
                .totalPages(totalPages)
                .first(actualPage == 0)
                .last(totalElements == 0 || actualPage >= totalPages - 1)
                .empty(content.isEmpty())
                .build();
    }
    
    public Resource getBookPageImage(Long bookId, Integer pageNumber, boolean convertToPng) throws IOException {
        log.debug("Getting page {} from book {} (convert to PNG: {})", pageNumber, bookId, convertToPng);
        
        BookEntity book = bookRepository.findById(bookId)
                .orElseThrow(() -> new RuntimeException("Book not found: " + bookId));

        var primaryFile = book.getPrimaryBookFile();
        if (primaryFile == null) {
            throw new IOException("Book has no primary file: " + bookId);
        }
        BookFileType bookType = primaryFile.getBookType();
        if (bookType != BookFileType.PDF && bookType != BookFileType.CBX) {
            throw new IOException("Unsupported book type for page image: " + bookType);
        }

        // Stream the page to a ByteArrayOutputStream
        // streamPageImage will throw if page does not exist
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();

        if (bookType == BookFileType.PDF) {
            pdfReaderService.streamPageImage(bookId, pageNumber, outputStream);
        } else {
            cbxReaderService.streamPageImage(bookId, pageNumber, outputStream);
        }
        
        byte[] imageData = outputStream.toByteArray();
        
        // If conversion to PNG is requested, convert the image
        if (convertToPng) {
            imageData = convertImageToPng(imageData);
        }
        
        return new ByteArrayResource(imageData);
    }
    
    private byte[] convertImageToPng(byte[] imageData) throws IOException {
        try (ByteArrayInputStream inputStream = new ByteArrayInputStream(imageData);
             ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            BufferedImage image = ImageIO.read(inputStream);
            if (image == null) {
                throw new IOException("Failed to read image data");
            }
            
            ImageIO.write(image, "png", outputStream);
            return outputStream.toByteArray();
        }
    }
}