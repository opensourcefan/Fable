package org.fable.service.metadata.writer;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.apache.xmpbox.XMPMetadata;
import org.apache.xmpbox.schema.DublinCoreSchema;
import org.apache.xmpbox.xml.XmpSerializer;
import org.fable.model.MetadataClearFlags;
import org.fable.model.dto.settings.MetadataPersistenceSettings;
import org.fable.model.entity.AuthorEntity;
import org.fable.model.entity.BookMetadataEntity;
import org.fable.model.entity.CategoryEntity;
import org.fable.model.entity.MoodEntity;
import org.fable.model.entity.TagEntity;
import org.fable.model.enums.BookFileType;
import org.fable.service.appsettings.AppSettingService;
import org.fable.util.SecureXmlUtils;
import org.fable.service.metadata.FableMetadata;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;

@Slf4j
@Component
@RequiredArgsConstructor
public class PdfMetadataWriter implements MetadataWriter {

    private final AppSettingService appSettingService;

    @Override
    public void saveMetadataToFile(File file, BookMetadataEntity metadataEntity, String thumbnailUrl, MetadataClearFlags clear) {
        if (!shouldSaveMetadataToFile(file)) {
            return;
        }

        if (!file.exists() || !file.getName().toLowerCase().endsWith(".pdf")) {
            log.warn("Invalid PDF file: {}", file.getAbsolutePath());
            return;
        }

        Path filePath = file.toPath();
        Path parentDir = filePath.getParent();
        Path backupPath = null;
        Path tempFilePath = null;
        boolean writeSucceeded = false;
        boolean restored = false;

        try {
            backupPath = Files.createTempFile(parentDir, ".fable_pdf_bak_", ".pdf");
            Files.copy(filePath, backupPath, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            log.warn("Could not create PDF backup for {}; aborting metadata write: {}", file.getName(), e.getMessage());
            if (backupPath != null) {
                try {
                    Files.deleteIfExists(backupPath);
                } catch (IOException ignored) {
                }
            }
            return;
        }

        try (PDDocument pdf = Loader.loadPDF(file, IOUtils.createTempFileOnlyStreamCache())) {
            pdf.setAllSecurityToBeRemoved(true);
            applyMetadataToDocument(pdf, metadataEntity, clear);
            tempFilePath = Files.createTempFile(parentDir, ".fable_pdf_tmp_", ".pdf");
            // PDFBox 3.x saves in compressed mode by default
            pdf.save(tempFilePath.toFile());
            replaceFileAtomic(tempFilePath, filePath);
            tempFilePath = null; // Prevent deletion in finally block after successful move
            writeSucceeded = true;
            log.info("Successfully embedded metadata into PDF: {}", file.getName());
        } catch (Exception e) {
            log.warn("Failed to write metadata to PDF {}: {}", file.getName(), e.getMessage(), e);
            try {
                Files.copy(backupPath, filePath, StandardCopyOption.REPLACE_EXISTING);
                restored = true;
                log.info("Restored PDF {} from backup after failure", file.getName());
            } catch (IOException ex) {
                log.error("Failed to restore PDF backup for {}: {}", file.getName(), ex.getMessage(), ex);
            }
        } finally {
            if (tempFilePath != null) {
                try {
                    Files.deleteIfExists(tempFilePath);
                } catch (IOException ignored) {
                }
            }
            if ((writeSucceeded || restored) && backupPath != null) {
                try {
                    Files.deleteIfExists(backupPath);
                } catch (IOException e) {
                    log.warn("Could not delete PDF backup for {}: {}", file.getName(), e.getMessage());
                }
            }
        }
    }

    private static void replaceFileAtomic(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Override
    public BookFileType getSupportedBookType() {
        return BookFileType.PDF;
    }

    public boolean shouldSaveMetadataToFile(File pdfFile) {
        MetadataPersistenceSettings.SaveToOriginalFile settings = appSettingService.getAppSettings().getMetadataPersistenceSettings().getSaveToOriginalFile();

        MetadataPersistenceSettings.FormatSettings pdfSettings = settings.getPdf();
        if (pdfSettings == null || !pdfSettings.isEnabled()) {
            log.debug("PDF metadata writing is disabled. Skipping: {}", pdfFile.getName());
            return false;
        }

        long fileSizeInMb = pdfFile.length() / (1024 * 1024);
        if (fileSizeInMb > pdfSettings.getMaxFileSizeInMb()) {
            log.info("PDF file {} ({} MB) exceeds max size limit ({} MB). Skipping metadata write.", pdfFile.getName(), fileSizeInMb, pdfSettings.getMaxFileSizeInMb());
            return false;
        }

        return true;
    }

    // Maximum length for PDF Info Dictionary keywords (some older PDF specs limit to 255 bytes)
    private static final int MAX_INFO_KEYWORDS_LENGTH = 255;

    private static boolean shouldClearField(boolean clearRequested, Boolean locked) {
        return clearRequested && !Boolean.TRUE.equals(locked);
    }

    private static <T> T resolveFieldValue(T value, boolean clearRequested, Boolean locked) {
        return shouldClearField(clearRequested, locked) ? null : value;
    }

    private static Set<String> extractNames(Collection<?> entities) {
        if (entities == null || entities.isEmpty()) {
            return Set.of();
        }
        Set<String> names = new LinkedHashSet<>();
        for (Object item : entities) {
            if (item instanceof AuthorEntity a && a.getName() != null) names.add(a.getName());
            else if (item instanceof CategoryEntity c && c.getName() != null) names.add(c.getName());
            else if (item instanceof MoodEntity m && m.getName() != null) names.add(m.getName());
            else if (item instanceof TagEntity t && t.getName() != null) names.add(t.getName());
        }
        return names;
    }

    private void applyMetadataToDocument(PDDocument pdf, BookMetadataEntity entity, MetadataClearFlags clear) {
        PDDocumentInformation info = pdf.getDocumentInformation();

        // When rebuilding PDF metadata/XMP from the authoritative DB entity, locked fields
        // must still be serialized (locks protect DB values from incoming scrapes; they must
        // never cause locked values to be wiped out of the PDF's Info Dictionary or XMP).
        Set<String> categories = shouldClearField(clear != null && clear.isCategories(), entity.getCategoriesLocked())
                ? Set.of()
                : extractNames(entity.getCategories());
        String title = resolveFieldValue(entity.getTitle(), clear != null && clear.isTitle(), entity.getTitleLocked());
        String publisher = resolveFieldValue(entity.getPublisher(), clear != null && clear.isPublisher(), entity.getPublisherLocked());
        Set<String> authors = shouldClearField(clear != null && clear.isAuthors(), entity.getAuthorsLocked())
                ? Set.of()
                : extractNames(entity.getAuthors());
        java.time.LocalDate publishedDate = resolveFieldValue(entity.getPublishedDate(), clear != null && clear.isPublishedDate(), entity.getPublishedDateLocked());
        String description = resolveFieldValue(entity.getDescription(), clear != null && clear.isDescription(), entity.getDescriptionLocked());
        String language = resolveFieldValue(entity.getLanguage(), clear != null && clear.isLanguage(), entity.getLanguageLocked());

        // Build categories-only keywords for PDF legacy compatibility (Info Dictionary)
        // Moods and tags are stored separately in XMP fable namespace, so they should NOT be in Info Dict keywords
        StringBuilder keywordsBuilder = new StringBuilder();
        if (!categories.isEmpty()) {
            keywordsBuilder.append(String.join("; ", categories));
        }

        if (title != null || shouldClearField(clear != null && clear.isTitle(), entity.getTitleLocked())) {
            info.setTitle(title != null ? title : "");
        }
        if (publisher != null || shouldClearField(clear != null && clear.isPublisher(), entity.getPublisherLocked())) {
            info.setProducer(publisher != null ? publisher : "");
        }
        if (!authors.isEmpty() || shouldClearField(clear != null && clear.isAuthors(), entity.getAuthorsLocked())) {
            info.setAuthor(!authors.isEmpty() ? String.join(", ", authors) : "");
        }
        if (publishedDate != null || shouldClearField(clear != null && clear.isPublishedDate(), entity.getPublishedDateLocked())) {
            Calendar cal = Calendar.getInstance();
            cal.setTimeInMillis((publishedDate != null ? publishedDate : ZonedDateTime.now().toLocalDate())
                    .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli());
            info.setCreationDate(cal);
        }

        // Truncate keywords for legacy PDF Info Dictionary (255 byte limit in older specs)
        if (!categories.isEmpty() || shouldClearField(clear != null && clear.isCategories(), entity.getCategoriesLocked())) {
            String keywords = keywordsBuilder.toString();
            if (keywords.length() > MAX_INFO_KEYWORDS_LENGTH) {
                keywords = keywords.substring(0, MAX_INFO_KEYWORDS_LENGTH - 3) + "...";
                log.debug("PDF keywords truncated from {} to {} characters for legacy compatibility",
                        keywordsBuilder.length(), keywords.length());
            }
            info.setKeywords(keywords);
        }

        try {
            XMPMetadata xmp = XMPMetadata.createXMPMetadata();
            DublinCoreSchema dc = xmp.createAndAddDublinCoreSchema();

            if (title != null) {
                dc.setTitle(title);
            }
            if (description != null) {
                dc.setDescription(description);
            }
            if (publisher != null) {
                dc.addPublisher(publisher);
            }

            // Write language as provided by user
            if (language != null && !language.isBlank()) {
                dc.addLanguage(language);
            }

            // Use date-only format for dc:date (YYYY-MM-DD)
            if (publishedDate != null) {
                // XMPBox requires Calendar, but we can create one with just the date (no time)
                Calendar cal = Calendar.getInstance();
                cal.clear(); // Clear time fields
                cal.set(publishedDate.getYear(), publishedDate.getMonthValue() - 1, publishedDate.getDayOfMonth());
                dc.addDate(cal);
            }

            // Clean author names (normalize whitespace)
            if (!authors.isEmpty()) {
                authors.stream()
                        .map(name -> name.replaceAll("\\s+", " ").trim())
                        .filter(name -> !name.isBlank())
                        .forEach(dc::addCreator);
            }

            // Add categories as dc:subject
            if (!categories.isEmpty()) {
                categories.forEach(dc::addSubject);
            }

            // Note: Fable custom fields (subtitle, ratings, moods, tags as separate field)
            // are added via raw XML manipulation in addCustomIdentifiersToXmp to avoid XMPBox namespace issues
            // Moods and tags are stored separately in fable namespace to avoid confusion with categories

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            new XmpSerializer().serialize(xmp, baos, true);
            byte[] baseXmpBytes = baos.toByteArray();

            byte[] newXmpBytes = addCustomIdentifiersToXmp(baseXmpBytes, entity, clear);

            byte[] existingXmpBytes = null;
            PDMetadata existingMetadata = pdf.getDocumentCatalog().getMetadata();
            if (existingMetadata != null) {
                try {
                    existingXmpBytes = existingMetadata.toByteArray();
                } catch (IOException ignore) {
                }
            }

            if (!isXmpMetadataDifferent(existingXmpBytes, newXmpBytes)) {
                log.info("XMP metadata unchanged, skipping write");
                return;
            }

            PDMetadata pdMetadata = new PDMetadata(pdf);
            pdMetadata.importXMPMetadata(newXmpBytes);
            pdf.getDocumentCatalog().setMetadata(pdMetadata);

            log.info("XMP metadata updated for PDF");
        } catch (Exception e) {
            log.warn("Failed to embed XMP metadata: {}", e.getMessage(), e);
        }
    }


    /**
     * Adds custom metadata to XMP using Fable namespace for all custom fields.
     * <p>
     * Namespace strategy:
     * - Dublin Core (dc:) for title, description, creator, publisher, date, subject, language
     * - XMP Basic (xmp:) for metadata dates, creator tool
     * - Fable (fable:) for series, subtitle, ISBNs, external IDs, ratings, moods, tags, page count
     */
    private byte[] addCustomIdentifiersToXmp(byte[] xmpBytes, BookMetadataEntity metadata, MetadataClearFlags clear) throws Exception {
        DocumentBuilder builder = SecureXmlUtils.createSecureDocumentBuilder(true);
        Document doc = builder.parse(new ByteArrayInputStream(xmpBytes));

        Element rdfRoot = (Element) doc.getElementsByTagNameNS("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "RDF").item(0);
        if (rdfRoot == null) throw new IllegalStateException("RDF root missing in XMP");

        // XMP Basic namespace for tool and date info
        Element xmpBasicDescription = doc.createElementNS("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "rdf:Description");
        xmpBasicDescription.setAttributeNS("http://www.w3.org/2000/xmlns/", "xmlns:xmp", "http://ns.adobe.com/xap/1.0/");
        xmpBasicDescription.setAttributeNS("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "rdf:about", "");

        xmpBasicDescription.appendChild(createXmpElement(doc, "xmp:CreatorTool", "Fable"));
        // Use ISO-8601 format for current timestamps
        String nowIso = ZonedDateTime.now().format(java.time.format.DateTimeFormatter.ISO_INSTANT);
        xmpBasicDescription.appendChild(createXmpElement(doc, "xmp:MetadataDate", nowIso));
        xmpBasicDescription.appendChild(createXmpElement(doc, "xmp:ModifyDate", nowIso));
        java.time.LocalDate publishedDate = resolveFieldValue(metadata.getPublishedDate(), clear != null && clear.isPublishedDate(), metadata.getPublishedDateLocked());
        if (publishedDate != null) {
            // Use date-only format (YYYY-MM-DD) when we only have a date, not a full timestamp
            xmpBasicDescription.appendChild(createXmpElement(doc, "xmp:CreateDate",
                    publishedDate.toString()));
        }

        rdfRoot.appendChild(xmpBasicDescription);

        // Fable namespace for all custom metadata
        Element fableDescription = doc.createElementNS("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "rdf:Description");
        fableDescription.setAttributeNS("http://www.w3.org/2000/xmlns/", "xmlns:" + FableMetadata.NS_PREFIX, FableMetadata.NS_URI);
        fableDescription.setAttributeNS("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "rdf:about", "");

        // Series Information - ONLY write if BOTH name AND number are valid
        // A series name without a number is broken/incomplete data
        if (hasValidSeries(metadata, clear)) {
            appendFableElement(doc, fableDescription, "seriesName", metadata.getSeriesName());
            appendFableElement(doc, fableDescription, "seriesNumber", formatSeriesNumber(metadata.getSeriesNumber()));

            // Series total is optional, only write if > 0
            Integer seriesTotal = resolveFieldValue(metadata.getSeriesTotal(), clear != null && clear.isSeriesTotal(), metadata.getSeriesTotalLocked());
            if (seriesTotal != null && seriesTotal > 0) {
                appendFableElement(doc, fableDescription, "seriesTotal", seriesTotal.toString());
            }
        }

        appendNonBlankFable(doc, fableDescription, "subtitle",
                resolveFieldValue(metadata.getSubtitle(), clear != null && clear.isSubtitle(), metadata.getSubtitleLocked()));
        appendNonBlankFable(doc, fableDescription, "isbn13",
                resolveFieldValue(metadata.getIsbn13(), clear != null && clear.isIsbn13(), metadata.getIsbn13Locked()));
        appendNonBlankFable(doc, fableDescription, "isbn10",
                resolveFieldValue(metadata.getIsbn10(), clear != null && clear.isIsbn10(), metadata.getIsbn10Locked()));
        appendNonBlankFable(doc, fableDescription, "googleId",
                resolveFieldValue(metadata.getGoogleId(), clear != null && clear.isGoogleId(), metadata.getGoogleIdLocked()));
        appendNonBlankFable(doc, fableDescription, "goodreadsId",
                normalizeGoodreadsId(resolveFieldValue(metadata.getGoodreadsId(), clear != null && clear.isGoodreadsId(), metadata.getGoodreadsIdLocked())));
        appendNonBlankFable(doc, fableDescription, "hardcoverId",
                resolveFieldValue(metadata.getHardcoverId(), clear != null && clear.isHardcoverId(), metadata.getHardcoverIdLocked()));
        appendNonBlankFable(doc, fableDescription, "hardcoverBookId",
                resolveFieldValue(metadata.getHardcoverBookId(), clear != null && clear.isHardcoverBookId(), metadata.getHardcoverBookIdLocked()));
        appendNonBlankFable(doc, fableDescription, "asin",
                resolveFieldValue(metadata.getAsin(), clear != null && clear.isAsin(), metadata.getAsinLocked()));
        appendNonBlankFable(doc, fableDescription, "comicvineId",
                resolveFieldValue(metadata.getComicvineId(), clear != null && clear.isComicvineId(), metadata.getComicvineIdLocked()));
        appendNonBlankFable(doc, fableDescription, "lubimyczytacId",
                resolveFieldValue(metadata.getLubimyczytacId(), clear != null && clear.isLubimyczytacId(), metadata.getLubimyczytacIdLocked()));
        appendNonBlankFable(doc, fableDescription, "ranobedbId",
                resolveFieldValue(metadata.getRanobedbId(), clear != null && clear.isRanobedbId(), metadata.getRanobedbIdLocked()));

        // Ratings (only if > 0)
        Double primaryRating = metadata.getGoodreadsRating() != null ? metadata.getGoodreadsRating()
                : metadata.getAmazonRating() != null ? metadata.getAmazonRating()
                : metadata.getHardcoverRating();
        appendFableRating(doc, fableDescription, "rating", primaryRating);
        appendFableRating(doc, fableDescription, "hardcoverRating",
                resolveFieldValue(metadata.getHardcoverRating(), clear != null && clear.isHardcoverRating(), metadata.getHardcoverRatingLocked()));
        appendFableRating(doc, fableDescription, "goodreadsRating",
                resolveFieldValue(metadata.getGoodreadsRating(), clear != null && clear.isGoodreadsRating(), metadata.getGoodreadsRatingLocked()));
        appendFableRating(doc, fableDescription, "amazonRating",
                resolveFieldValue(metadata.getAmazonRating(), clear != null && clear.isAmazonRating(), metadata.getAmazonRatingLocked()));
        appendFableRating(doc, fableDescription, "lubimyczytacRating",
                resolveFieldValue(metadata.getLubimyczytacRating(), clear != null && clear.isLubimyczytacRating(), metadata.getLubimyczytacRatingLocked()));
        appendFableRating(doc, fableDescription, "ranobedbRating",
                resolveFieldValue(metadata.getRanobedbRating(), clear != null && clear.isRanobedbRating(), metadata.getRanobedbRatingLocked()));

        // Tags (as RDF Bag)
        Set<String> tags = shouldClearField(clear != null && clear.isTags(), metadata.getTagsLocked())
                ? Set.of()
                : extractNames(metadata.getTags());
        if (!tags.isEmpty()) {
            appendFableBag(doc, fableDescription, "tags", tags);
        }

        // Moods (as RDF Bag)
        Set<String> moods = shouldClearField(clear != null && clear.isMoods(), metadata.getMoodsLocked())
                ? Set.of()
                : extractNames(metadata.getMoods());
        if (!moods.isEmpty()) {
            appendFableBag(doc, fableDescription, "moods", moods);
        }

        // Page Count
        Integer pageCount = resolveFieldValue(metadata.getPageCount(), clear != null && clear.isPageCount(), metadata.getPageCountLocked());
        if (pageCount != null && pageCount > 0) {
            appendFableElement(doc, fableDescription, "pageCount", pageCount.toString());
        }

        if (fableDescription.hasChildNodes()) {
            rdfRoot.appendChild(fableDescription);
        }

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        Transformer tf = TransformerFactory.newInstance().newTransformer();
        tf.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
        tf.setOutputProperty(OutputKeys.INDENT, "yes");
        tf.transform(new DOMSource(doc), new StreamResult(baos));
        return baos.toByteArray();
    }

    private void appendNonBlankFable(Document doc, Element parent, String localName, String value) {
        if (value != null && !value.isBlank()) {
            appendFableElement(doc, parent, localName, value);
        }
    }

    private Element createXmpElement(Document doc, String name, String content) {
        Element el = doc.createElementNS("http://ns.adobe.com/xap/1.0/", name);
        el.setTextContent(content);
        return el;
    }

    private void appendFableElement(Document doc, Element parent, String localName, String value) {
        Element elem = doc.createElementNS(FableMetadata.NS_URI, FableMetadata.NS_PREFIX + ":" + localName);
        elem.setTextContent(value);
        parent.appendChild(elem);
    }

    private void appendFableRating(Document doc, Element parent, String localName, Double rating) {
        if (rating != null && rating > 0) {
            Element elem = doc.createElementNS(FableMetadata.NS_URI, FableMetadata.NS_PREFIX + ":" + localName);
            elem.setTextContent(String.format(Locale.US, "%.1f", rating));
            parent.appendChild(elem);
        }
    }

    private void appendFableBag(Document doc, Element parent, String localName, Set<String> values) {
        Element elem = doc.createElementNS(FableMetadata.NS_URI, FableMetadata.NS_PREFIX + ":" + localName);
        Element rdfBag = doc.createElementNS("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "rdf:Bag");
        
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                Element li = doc.createElementNS("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "rdf:li");
                li.setTextContent(value);
                rdfBag.appendChild(li);
            }
        }
        
        elem.appendChild(rdfBag);
        parent.appendChild(elem);
    }

    private boolean isXmpMetadataDifferent(byte[] existingBytes, byte[] newBytes) {
        if (existingBytes == null || newBytes == null) return true;
        try {
            DocumentBuilder builder = SecureXmlUtils.createSecureDocumentBuilder(false);
            Document doc1 = builder.parse(new ByteArrayInputStream(existingBytes));
            Document doc2 = builder.parse(new ByteArrayInputStream(newBytes));
            return !Objects.equals(
                    doc1.getDocumentElement().getTextContent().trim(),
                    doc2.getDocumentElement().getTextContent().trim()
            );
        } catch (Exception e) {
            log.warn("XMP diff failed: {}", e.getMessage());
            return true;
        }
    }

    /**
     * Validates that both series name AND series number are present and valid.
     * A series name without a number (or vice versa) is broken/incomplete data and should not be written.
     */
    private boolean hasValidSeries(BookMetadataEntity metadata, MetadataClearFlags clear) {
        // If clearing an unlocked series field, don't write it
        if (clear != null && (shouldClearField(clear.isSeriesName(), metadata.getSeriesNameLocked())
                || shouldClearField(clear.isSeriesNumber(), metadata.getSeriesNumberLocked()))) {
            return false;
        }

        // Both name AND number must be valid (locked fields still serialize their authoritative DB values)
        return metadata.getSeriesName() != null
                && !metadata.getSeriesName().isBlank()
                && metadata.getSeriesNumber() != null
                && metadata.getSeriesNumber() > 0;
    }

    /**
     * Formats series number nicely: "22" for whole numbers, "1.5" for decimals.
     * Avoids unnecessary ".00" suffix.
     */
    private String formatSeriesNumber(Float number) {
        if (number == null) return "0";
        
        // If it's a whole number, don't show decimal places
        if (number % 1 == 0) {
            return String.valueOf(number.intValue());
        }
        
        // For decimals, show up to 2 decimal places but trim trailing zeros
        String formatted = String.format(Locale.US, "%.2f", number);
        // Remove trailing zeros after decimal point: "1.50" -> "1.5"
        formatted = formatted.replaceAll("0+$", "").replaceAll("\\.$", "");
        return formatted;
    }

    /**
     * Normalizes Goodreads ID to extract just the numeric part.
     * Goodreads URLs/IDs can be in formats like:
     * - "52555538" (just ID)
     * - "52555538-dead-simple-python" (ID with slug)
     * The slug can change but the numeric ID is stable.
     */
    private String normalizeGoodreadsId(String goodreadsId) {
        if (goodreadsId == null || goodreadsId.isBlank()) {
            return null;
        }
        
        // Extract numeric ID from slug format "12345678-book-title"
        int dashIndex = goodreadsId.indexOf('-');
        if (dashIndex > 0) {
            String numericPart = goodreadsId.substring(0, dashIndex);
            // Validate it's actually numeric
            if (numericPart.matches("\\d+")) {
                return numericPart;
            }
        }
        
        // Already just the ID, or return as-is if it's all numeric
        return goodreadsId.matches("\\d+") ? goodreadsId : goodreadsId;
    }

}
