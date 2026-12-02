package de.uniwue.zpd.dachs.larex.backend.service.annotation.application;

import de.uniwue.zpd.dachs.larex.backend.service.image.source.PageImageSourceService;
import com.maxnth.page4j.pagexml.PageXmlVersion;
import de.uniwue.zpd.dachs.larex.backend.dto.page.core.PageDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.metadata.LabelDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.metadata.LabelsDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.metadata.MetadataItemDto;
import de.uniwue.zpd.dachs.larex.backend.entity.Page;
import de.uniwue.zpd.dachs.larex.backend.entity.PageImage;
import de.uniwue.zpd.dachs.larex.backend.entity.PageXml;
import de.uniwue.zpd.dachs.larex.backend.entity.StoredFile.StoredFileType;
import de.uniwue.zpd.dachs.larex.backend.entity.XmlSchema;
import de.uniwue.zpd.dachs.larex.backend.entity.workspace.AbstractWorkspace;
import de.uniwue.zpd.dachs.larex.backend.exception.AnnotationAlreadyExistsException;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageXmlRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.workspace.WorkspaceQueryService;
import de.uniwue.zpd.dachs.larex.backend.service.dataset.LinkedDatasetItemSync;
import de.uniwue.zpd.dachs.larex.backend.service.version.PageXmlVersionService;
import de.uniwue.zpd.dachs.larex.backend.service.user.UserDisplayNames;
import de.uniwue.zpd.dachs.larex.backend.service.user.UserService;
import de.uniwue.zpd.dachs.larex.backend.service.annotation.cache.AnnotationReadCache;
import de.uniwue.zpd.dachs.larex.backend.service.annotation.events.AnnotationSavedEvent;
import de.uniwue.zpd.dachs.larex.backend.service.annotation.io.exporter.AnnotationToPageXmlExporter;
import de.uniwue.zpd.dachs.larex.backend.service.annotation.io.exporter.AnnotationToOcrFormatExporter;
import de.uniwue.zpd.dachs.larex.backend.service.annotation.io.exporter.PageXmlWriteResult;
import de.uniwue.zpd.dachs.larex.backend.service.annotation.io.parser.PageXmlToAnnotationParser;
import de.uniwue.zpd.dachs.larex.backend.service.annotation.io.parser.PageXmlParseResult;
import de.uniwue.zpd.dachs.larex.backend.service.storage.HierarchicalFileStorageService;
import de.uniwue.zpd.dachs.larex.backend.service.storage.WorkspaceQuotaRefreshService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.Paths;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Main service for processing XML annotations.
 * Handles conversion between XML formats and PageDto format using page4j.
 */
@Service
public class AnnotationProcessingService {

    private static final Logger log = LoggerFactory.getLogger(AnnotationProcessingService.class);
    private static final DateTimeFormatter PAGE_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");
    private static final String AUTHOR_ITEM_TYPE = "author";
    private static final String AUTHOR_ITEM_NAME = "annotator";
    private static final String APPLICATION_NAME = "LAREX";
    private static final String TOOL_LABEL_TYPE = "tool";

    private final PageRepository pageRepository;
    private final PageXmlRepository pageXmlRepository;
    private final PageXmlToAnnotationParser pageXmlParser;
    private final AnnotationToPageXmlExporter pageXmlExporter;
    private final AnnotationToOcrFormatExporter ocrFormatExporter;
    private final PageXmlVersionService pageXmlVersionService;
    private final HierarchicalFileStorageService hierarchicalFileStorageService;
    private final UserService userService;
    private final AnnotationReadCache annotationReadCache;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final WorkspaceQuotaRefreshService workspaceQuotaRefreshService;
    private final WorkspaceQueryService workspaceQueryService;
    private final LinkedDatasetItemSync linkedDatasetItemSync;

    @Value("${file.upload-dir}")
    private String uploadDir;

    public AnnotationProcessingService(
            PageRepository pageRepository,
            PageXmlRepository pageXmlRepository,
            PageXmlToAnnotationParser pageXmlParser,
            AnnotationToPageXmlExporter pageXmlExporter,
            AnnotationToOcrFormatExporter ocrFormatExporter,
            PageXmlVersionService pageXmlVersionService,
            HierarchicalFileStorageService hierarchicalFileStorageService,
            UserService userService,
            AnnotationReadCache annotationReadCache,
            ApplicationEventPublisher applicationEventPublisher,
            WorkspaceQuotaRefreshService workspaceQuotaRefreshService,
            WorkspaceQueryService workspaceQueryService,
            LinkedDatasetItemSync linkedDatasetItemSync) {

        this.pageRepository = pageRepository;
        this.pageXmlRepository = pageXmlRepository;
        this.pageXmlParser = pageXmlParser;
        this.pageXmlExporter = pageXmlExporter;
        this.ocrFormatExporter = ocrFormatExporter;
        this.pageXmlVersionService = pageXmlVersionService;
        this.hierarchicalFileStorageService = hierarchicalFileStorageService;
        this.userService = userService;
        this.annotationReadCache = annotationReadCache;
        this.applicationEventPublisher = applicationEventPublisher;
        this.workspaceQuotaRefreshService = workspaceQuotaRefreshService;
        this.workspaceQueryService = workspaceQueryService;
        this.linkedDatasetItemSync = linkedDatasetItemSync;
    }

    /**
     * Parse XML file to PageDto format.
     */
    public PageDto parseXmlToAnnotation(String xmlId) throws IOException {
        long startedAt = System.nanoTime();
        PageXml xml = pageXmlRepository.findById(xmlId)
                .orElseThrow(() -> new IllegalArgumentException("XML file not found: " + xmlId));
        Path xmlPath = Paths.get(uploadDir, xml.getFilePath());

        if (!Files.exists(xmlPath)) {
            throw new IOException("XML file not found on disk: " + xmlPath);
        }

        if (xml.getSchema() == XmlSchema.PAGE_XML) {
            PageDto cached = annotationReadCache.getIfFresh(xmlId, xmlPath);
            if (cached != null) {
                if (log.isDebugEnabled()) {
                    log.debug("Loaded PAGE XML {} from annotation read cache in {} ms",
                            xmlId, (System.nanoTime() - startedAt) / 1_000_000);
                }
                return cached;
            }

            PageDto parsed = pageXmlParser.parse(xmlPath, xml);
            annotationReadCache.put(xmlId, xmlPath, parsed);
            if (log.isDebugEnabled()) {
                log.debug("Loaded PAGE XML {} from disk in {} ms",
                        xmlId, (System.nanoTime() - startedAt) / 1_000_000);
            }
            return parsed;
        } else {
            throw new UnsupportedOperationException("No parser available for schema: " + xml.getSchema());
        }
    }

    /** Parse a PAGE annotation without populating the editor's annotation cache. */
    public PageDto parsePageXmlForScan(PageXml xml) throws IOException {
        return pageXmlParser.parse(Paths.get(uploadDir, xml.getFilePath()), xml);
    }

    /**
     * Parse a stored PAGE XML version to PageDto format without changing the live XML file.
     */
    public PageDto parseXmlVersionToAnnotation(String xmlId, String versionId) throws IOException {
        Optional<PageXml> xmlOpt = pageXmlRepository.findById(xmlId);
        if (xmlOpt.isEmpty()) {
            throw new IllegalArgumentException("XML file not found: " + xmlId);
        }

        PageXml xml = xmlOpt.get();
        if (xml.getSchema() != XmlSchema.PAGE_XML) {
            throw new UnsupportedOperationException("No parser available for schema: " + xml.getSchema());
        }

        Path versionPath = pageXmlVersionService.resolveVersionPath(versionId, xmlId);
        return pageXmlParser.parse(versionPath, xml);
    }

    public PageDto parseHeadXmlToAnnotation(String pageId) throws IOException {
        PageXml headXml = pageXmlRepository.findByPage_Id(pageId)
                .orElseThrow(() -> new IllegalArgumentException("No XML file found for page: " + pageId));
        return parseXmlToAnnotation(headXml.getId());
    }

    public PageXmlParseResult parseXmlToAnnotationWithAttributes(String xmlId) throws IOException {
        PageXml xml = pageXmlRepository.findById(xmlId)
                .orElseThrow(() -> new IllegalArgumentException("XML file not found: " + xmlId));
        if (xml.getSchema() != XmlSchema.PAGE_XML) {
            throw new UnsupportedOperationException("No PAGE parser available for schema: " + xml.getSchema());
        }

        Path xmlPath = Paths.get(uploadDir, xml.getFilePath());
        if (!Files.exists(xmlPath)) {
            throw new IOException("XML file not found on disk: " + xmlPath);
        }
        return pageXmlParser.parseWithAttributes(xmlPath, xml);
    }

    /**
     * Export PageDto to XML file.
     */
    public String exportAnnotationToPageXml(PageDto pageDto, PageXmlVersion version) throws IOException {
        return pageXmlExporter.exportToString(pageDto, version);
    }

    public String exportAnnotationToXml(PageDto pageDto, XmlSchema targetSchema,
                                       String originalXmlId) throws IOException {

        // Get original XML for data preservation
        PageXml originalXml = null;
        if (originalXmlId != null) {
            Optional<PageXml> xmlOpt = pageXmlRepository.findById(originalXmlId);
            if (xmlOpt.isPresent()) {
                originalXml = xmlOpt.get();
            }
        }

        if (targetSchema == XmlSchema.PAGE_XML) {
            return pageXmlExporter.export(pageDto, originalXml);
        } else if (AnnotationToOcrFormatExporter.supports(targetSchema)) {
            return ocrFormatExporter.toXmlString(pageDto, targetSchema);
        } else {
            throw new UnsupportedOperationException("No exporter available for schema: " + targetSchema);
        }
    }

    /**
     * Save PageDto back to original XML file, preserving unsupported data.
     * Creates a version snapshot before overwriting, and updates the search index after saving.
     */
    @Transactional
    public void saveAnnotationToXml(String xmlId, PageDto pageDto, String userId) throws IOException {
        saveAnnotationToXml(xmlId, pageDto, userId, false);
    }

    private void saveAnnotationToXml(String xmlId, PageDto pageDto, String userId, boolean initializeCreator) throws IOException {
        long saveStartedAt = System.nanoTime();
        Optional<PageXml> xmlOpt = pageXmlRepository.findById(xmlId);
        if (xmlOpt.isEmpty()) {
            throw new IllegalArgumentException("XML file not found: " + xmlId);
        }

        PageXml xml = xmlOpt.get();
        Path xmlPath = Paths.get(uploadDir, xml.getFilePath());
        XmlSchema schema = xml.getSchema();

        PageDto saveReadyPageDto = enrichMetadataForSave(pageDto, userId, initializeCreator, workspaceIdOf(xml.getPage()));

        if (schema == XmlSchema.PAGE_XML) {
            long writeStartedAt = System.nanoTime();
            Path tempPath = Files.createTempFile(xmlPath.getParent(), xmlPath.getFileName().toString(), ".tmp");
            try {
                PageXmlWriteResult writeResult = pageXmlExporter.writeValidated(saveReadyPageDto, xml, tempPath);

                long versionStartedAt = System.nanoTime();
                try {
                    pageXmlVersionService.createVersion(xmlId, userId, "Saved from annotation editor");
                } catch (Exception e) {
                    throw new IOException("Failed to create version before save for XML " + xmlId, e);
                }
                long versionMs = (System.nanoTime() - versionStartedAt) / 1_000_000;

                annotationReadCache.evict(xmlId);
                replaceAtomically(tempPath, xmlPath);
                PageDto written = writeResult.written();
                if (!writeResult.warnings().isEmpty()) {
                    log.warn("PAGE XML {} has {} table problems: {}", xmlId, writeResult.warnings().size(), String.join(" ", writeResult.warnings()));
                }

                long newSize = Files.size(xmlPath);
                xml.setFileSize(newSize);
                xml.setSchemaVersion(writeResult.schemaVersion());
                pageXmlRepository.save(xml);
                try {
                    annotationReadCache.put(xmlId, xmlPath, written);
                } catch (IOException e) {
                    log.warn("Saved XML {} but failed to warm annotation cache: {}", xmlId, e.getMessage());
                }

                if (xml.getPage() != null) {
                    applicationEventPublisher.publishEvent(new AnnotationSavedEvent(
                            xmlId,
                            xml.getPage().getId(),
                            xml.getPage().getProject() != null ? xml.getPage().getProject().getId() : null,
                            written
                    ));
                    if (xml.getPage().getProject() != null && xml.getPage().getProject().getLibrary() != null) {
                        workspaceQuotaRefreshService.scheduleUsageRefresh(xml.getPage().getProject().getLibrary().getWorkspaceId());
                    }
                }

                if (log.isDebugEnabled()) {
                    log.debug("Saved PAGE XML {} in {} ms (version={} ms, write+replace={} ms, bytes={}, warnings={})",
                            xmlId,
                            (System.nanoTime() - saveStartedAt) / 1_000_000,
                            versionMs,
                            (System.nanoTime() - writeStartedAt) / 1_000_000,
                            writeResult.bytesWritten(),
                            writeResult.warnings().size());
                }
            } catch (Exception e) {
                Files.deleteIfExists(tempPath);
                throw e;
            }
        } else {
            throw new UnsupportedOperationException("No exporter available for schema: " + schema);
        }
    }

    @Transactional
    public PageXml createInitialAnnotationXml(String projectId, String pageId, PageDto pageDto, String userId) throws IOException {
        Page page = pageRepository.findByIdAndProjectId(pageId, projectId)
                .orElseThrow(() -> new IllegalArgumentException("Page not found: " + pageId));

        Optional<PageXml> existingPageXml = pageXmlRepository.findByPage_Id(pageId);
        if (existingPageXml.isPresent()) {
            throw new AnnotationAlreadyExistsException(existingPageXml.get().getId());
        }

        String workspaceId = page.getProject().getLibrary().getWorkspaceId();
        PageDto saveReadyPageDto = enrichMetadataForSave(useStoredImageDimensions(page, pageDto), userId, true, workspaceId);

        Path tempPath = Files.createTempFile("larex-initial-annotation-", ".xml");
        try {
            PageXmlWriteResult writeResult = pageXmlExporter.writeValidated(saveReadyPageDto, null, tempPath);
            String fileName = buildInitialXmlFilename(page.getName());
            var storedXml = hierarchicalFileStorageService.storeFromPath(
                    tempPath,
                    fileName,
                    pageXmlExporter.getMimeType(),
                    workspaceId,
                    projectId,
                    StoredFileType.XML,
                    userId,
                    true
            );

            String baseName = fileName.endsWith(".xml") ? fileName.substring(0, fileName.length() - 4) : fileName;
            PageXml createdXml = new PageXml(
                    storedXml.originalFilename(),
                    storedXml.storagePath(),
                    storedXml.mimeType(),
                    storedXml.sizeBytes(),
                    "original",
                    baseName,
                    XmlSchema.PAGE_XML,
                    writeResult.schemaVersion(),
                    page
            );
            createdXml = pageXmlRepository.save(createdXml);
            linkedDatasetItemSync.relink(createdXml);

            Path xmlPath = Paths.get(uploadDir, createdXml.getFilePath());
            annotationReadCache.put(createdXml.getId(), xmlPath, writeResult.written());
            applicationEventPublisher.publishEvent(new AnnotationSavedEvent(
                    createdXml.getId(),
                    page.getId(),
                    projectId,
                    writeResult.written()
            ));
            workspaceQuotaRefreshService.scheduleUsageRefresh(workspaceId);
            return createdXml;
        } catch (Exception e) {
            Files.deleteIfExists(tempPath);
            if (e instanceof IOException ioException) {
                throw ioException;
            }
            throw new IOException("Failed to create initial PAGE XML for page " + pageId, e);
        }
    }

    /**
     * Get available schemas for export.
     */
    public Map<XmlSchema, String> getAvailableExportSchemas() {
        Map<XmlSchema, String> schemas = new HashMap<>();
        schemas.put(XmlSchema.PAGE_XML, XmlSchema.PAGE_XML.getDisplayName());
        schemas.put(XmlSchema.ALTO_XML, XmlSchema.ALTO_XML.getDisplayName());
        schemas.put(XmlSchema.FINE_READER_XML, XmlSchema.FINE_READER_XML.getDisplayName());
        schemas.put(XmlSchema.HOCR, XmlSchema.HOCR.getDisplayName());
        return schemas;
    }

    /**
     * Check if a schema is supported for parsing.
     */
    public boolean isSchemaSupported(XmlSchema schema) {
        return schema == XmlSchema.PAGE_XML;
    }

    /**
     * Check if a schema is supported for export.
     */
    public boolean isExportSupported(XmlSchema schema) {
        return schema == XmlSchema.PAGE_XML || AnnotationToOcrFormatExporter.supports(schema);
    }

    private PageDto enrichMetadataForSave(PageDto dto, String userId, boolean initializeCreator, String workspaceId) {
        if (dto == null) {
            return null;
        }

        String now = OffsetDateTime.now(ZoneOffset.UTC).format(PAGE_TIME_FORMAT);
        Optional<AbstractWorkspace> workspace = Optional.ofNullable(workspaceId).flatMap(workspaceQueryService::findWorkspaceById);
        boolean recordAuthors = workspace.map(AbstractWorkspace::isRecordPageXmlAuthors).orElse(true);
        boolean creatorFromUser = workspace.map(AbstractWorkspace::isPageXmlCreatorFromUser).orElse(true);
        String userName = recordAuthors || creatorFromUser ? resolveUserName(userId) : null;

        var metadata = dto.metadata();
        String creator = normalize(metadata != null ? metadata.creator() : null);
        String created = normalize(metadata != null ? metadata.created() : null);
        String comments = normalize(metadata != null ? metadata.comments() : null);
        String externalRef = normalize(metadata != null ? metadata.externalRef() : null);
        var userDefined = metadata != null ? metadata.userDefined() : null;
        var items = metadata != null ? metadata.items() : null;
        if (recordAuthors) {
            items = withAuthor(items, userName, now);
        }
        String saveCreator = initializeCreator || creator == null
            ? (creatorFromUser ? userName + " (" + APPLICATION_NAME + ")" : APPLICATION_NAME)
            : creator;

        var saveMetadata = new de.uniwue.zpd.dachs.larex.backend.dto.page.metadata.MetadataDto(
            saveCreator,
            created != null ? created : now,
            now,
            comments,
            externalRef,
            userDefined,
            items
        );

        return new PageDto(
            dto.imageFilename(),
            dto.imageWidth(),
            dto.imageHeight(),
            dto.imageXResolution(),
            dto.imageYResolution(),
            dto.imageResolutionUnit(),
            saveMetadata,
            dto.pcGtsId(),
            dto.type(),
            dto.custom(),
            dto.orientation(),
            dto.primaryLanguage(),
            dto.secondaryLanguage(),
            dto.primaryScript(),
            dto.secondaryScript(),
            dto.readingDirection(),
            dto.textLineOrder(),
            dto.confidence(),
            dto.border(),
            dto.printSpace(),
            dto.regions(),
            dto.readingOrder(),
            dto.alternativeImages(),
            dto.labels(),
            dto.userDefined(),
            dto.textStyle(),
            dto.layers(),
            dto.relations(),
            dto.formatVersion(),
            dto.comments(),
            dto.customLanguages(),
            dto.customScripts()
        );
    }

    private PageDto useStoredImageDimensions(Page page, PageDto dto) {
        if (dto == null || page.getImages() == null || dto.imageFilename() == null) {
            return dto;
        }

        Optional<PageImage> matchingImage = page.getImages().stream()
                .filter(image -> dto.imageFilename().equals(image.getFileName()))
                .findFirst();
        if (matchingImage.isEmpty()) {
            log.warn("Cannot verify initial PAGE XML dimensions for page {}: image '{}' was not found",
                    page.getId(), dto.imageFilename());
            return dto;
        }

        Optional<PageDto.Dimensions> dimensions = readImageDimensions(matchingImage.get());
        if (dimensions.isEmpty()) {
            return dto;
        }

        PageDto.Dimensions actual = dimensions.get();
        if (actual.width() != dto.imageWidth() || actual.height() != dto.imageHeight()) {
            log.info("Correcting initial PAGE XML dimensions for page {} from {}x{} to {}x{}",
                    page.getId(), dto.imageWidth(), dto.imageHeight(), actual.width(), actual.height());
        }
        return dto.withImageDimensions(actual.width(), actual.height());
    }

    private Optional<PageDto.Dimensions> readImageDimensions(PageImage image) {
        if (image.isRemote()) {
            return PageImageSourceService.storedDimensions(image)
                    .map(d -> new PageDto.Dimensions(d.width(), d.height()));
        }
        Path uploadRoot = Paths.get(uploadDir).toAbsolutePath().normalize();
        Path imagePath = uploadRoot.resolve(image.getFilePath()).normalize();
        if (!imagePath.startsWith(uploadRoot)) {
            log.warn("Cannot read dimensions for image {}: path escapes the upload directory", image.getId());
            return Optional.empty();
        }
        if (!Files.isRegularFile(imagePath)) {
            log.warn("Cannot read dimensions for image {}: file does not exist at {}", image.getId(), imagePath);
            return Optional.empty();
        }

        try (ImageInputStream input = ImageIO.createImageInputStream(imagePath.toFile())) {
            if (input == null) {
                log.warn("Cannot read dimensions for image {}: unsupported image input", image.getId());
                return Optional.empty();
            }

            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                log.warn("Cannot read dimensions for image {}: no image reader is available", image.getId());
                return Optional.empty();
            }

            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0) {
                    log.warn("Cannot read dimensions for image {}: invalid size {}x{}", image.getId(), width, height);
                    return Optional.empty();
                }
                return Optional.of(new PageDto.Dimensions(width, height));
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Cannot read dimensions for image {} at {}: {}", image.getId(), imagePath, e.getMessage());
            return Optional.empty();
        }
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String workspaceIdOf(Page page) {
        if (page == null || page.getProject() == null || page.getProject().getLibrary() == null) {
            return null;
        }
        return page.getProject().getLibrary().getWorkspaceId();
    }

    private String resolveUserName(String userId) {
        String normalizedUserId = normalize(userId);
        if (normalizedUserId == null) {
            return "unknown";
        }
        return UserDisplayNames.of(userService.getUserById(normalizedUserId).orElse(null), normalizedUserId);
    }

    private static List<MetadataItemDto> withAuthor(List<MetadataItemDto> items, String userName, String now) {
        List<MetadataItemDto> result = new ArrayList<>();
        boolean updated = false;
        for (MetadataItemDto item : items != null ? items : List.<MetadataItemDto>of()) {
            if (!updated && isAuthorItem(item, userName)) {
                result.add(new MetadataItemDto(item.type(), item.name(), item.value(), now, withToolLabel(item.labels())));
                updated = true;
            } else {
                result.add(item);
            }
        }
        if (!updated) {
            result.add(new MetadataItemDto(AUTHOR_ITEM_TYPE, AUTHOR_ITEM_NAME, userName, now, withToolLabel(null)));
        }
        return result;
    }

    private static List<LabelsDto> withToolLabel(List<LabelsDto> groups) {
        List<LabelsDto> result = groups != null ? new ArrayList<>(groups) : new ArrayList<>();
        boolean present = result.stream()
            .filter(group -> group.labels() != null)
            .flatMap(group -> group.labels().stream())
            .anyMatch(label -> TOOL_LABEL_TYPE.equals(label.type()) && APPLICATION_NAME.equals(label.value()));
        if (!present) {
            result.add(new LabelsDto(null, null, null, null, List.of(new LabelDto(APPLICATION_NAME, TOOL_LABEL_TYPE, null))));
        }
        return result;
    }

    private static boolean isAuthorItem(MetadataItemDto item, String userName) {
        return AUTHOR_ITEM_TYPE.equals(item.type())
            && AUTHOR_ITEM_NAME.equals(item.name())
            && userName.equals(item.value());
    }

    private String buildInitialXmlFilename(String pageName) {
        String safeStem = pageName == null ? "page" : pageName
                .replaceAll("[\\\\/:*?\"<>|]+", " ")
                .replaceAll("\\p{Cntrl}+", " ")
                .replaceAll("\\s+", " ")
                .trim();
        if (safeStem.isBlank()) {
            safeStem = "page";
        }
        return safeStem + ".xml";
    }

    private void replaceAtomically(Path tempPath, Path xmlPath) throws IOException {
        try {
            Files.move(tempPath, xmlPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tempPath, xmlPath, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
