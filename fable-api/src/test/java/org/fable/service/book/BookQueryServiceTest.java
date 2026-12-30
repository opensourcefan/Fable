package org.fable.service.book;

import org.fable.mapper.v2.BookMapperV2;
import org.fable.model.dto.Book;
import org.fable.model.dto.BookMetadata;
import org.fable.model.entity.BookEntity;
import org.fable.repository.BookMetadataRepository;
import org.fable.repository.BookRepository;
import org.fable.service.restriction.ContentRestrictionService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BookQueryServiceTest {

    @Test
    void getAllBooks_listViewPreservesSubtitleWhileStrippingDescription() {
        BookRepository bookRepository = mock(BookRepository.class);
        BookMetadataRepository bookMetadataRepository = mock(BookMetadataRepository.class);
        BookMapperV2 bookMapperV2 = mock(BookMapperV2.class);
        ContentRestrictionService contentRestrictionService = mock(ContentRestrictionService.class);
        EntityManager entityManager = mock(EntityManager.class);
        BookQueryService service = new BookQueryService(bookRepository, bookMetadataRepository, bookMapperV2, contentRestrictionService, entityManager);

        BookEntity entity = new BookEntity();
        entity.setId(1L);

        Book dto = Book.builder()
                .id(1L)
                .metadata(BookMetadata.builder()
                        .title("Existing Title")
                        .subtitle("TEST")
                        .build())
                .build();

        when(bookRepository.findAllWithSummaryMetadata()).thenReturn(List.of(entity));
        when(bookMapperV2.toSummaryDTO(entity)).thenReturn(dto);

        Book result = service.getAllBooks(false, true).getFirst();

        assertEquals("Existing Title", result.getMetadata().getTitle());
        assertEquals("TEST", result.getMetadata().getSubtitle());
        assertNull(result.getMetadata().getDescription());
        verify(bookRepository).findAllWithSummaryMetadata();
        verify(bookMapperV2).toSummaryDTO(entity);
        verify(bookMapperV2, never()).toDTO(entity);
    }

    @Test
    void compareAndSaveEmbeddings_updatesOnlyChangedRowsViaTargetedQuery() {
        BookRepository bookRepository = mock(BookRepository.class);
        BookMetadataRepository bookMetadataRepository = mock(BookMetadataRepository.class);
        BookMapperV2 bookMapperV2 = mock(BookMapperV2.class);
        ContentRestrictionService contentRestrictionService = mock(ContentRestrictionService.class);
        EntityManager entityManager = mock(EntityManager.class);
        BookQueryService service = new BookQueryService(bookRepository, bookMetadataRepository, bookMapperV2, contentRestrictionService, entityManager);

        when(bookMetadataRepository.findEmbeddingVectorsByBookIds(anySet())).thenReturn(List.of(
                new Object[]{1L, "[0.1, 0.2]"},
                new Object[]{2L, "[0.3, 0.4]"}
        ));

        service.compareAndSaveEmbeddings(Map.of(
                1L, "[0.1, 0.2]",
                2L, "[0.9, 0.8]"
        ));

        verify(bookRepository, never()).findAllWithMetadataByIds(anySet());
        verify(bookMetadataRepository, never()).updateEmbeddingVector(eq(1L), any(), any());
        verify(bookMetadataRepository).updateEmbeddingVector(eq(2L), eq("[0.9, 0.8]"), any(Instant.class));
    }
}
