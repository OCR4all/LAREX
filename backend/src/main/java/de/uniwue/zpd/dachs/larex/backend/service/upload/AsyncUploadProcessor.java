package de.uniwue.zpd.dachs.larex.backend.service.upload;

import com.maxnth.page4j.formats.SourceImage;
import de.uniwue.zpd.dachs.larex.backend.service.dataset.LinkedDatasetItemSync;
import de.uniwue.zpd.dachs.larex.backend.service.xml.SourceImages;

import de.uniwue.zpd.dachs.larex.backend.config.UploadProperties;
import de.uniwue.zpd.dachs.larex.backend.entity.*;
import de.uniwue.zpd.dachs.larex.backend.entity.StoredFile.StoredFileType;
import de.uniwue.zpd.dachs.larex.backend.entity.UploadSession.UploadSessionStatus;
import de.uniwue.zpd.dachs.larex.backend.entity.UploadSessionFile.UploadFileStatus;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageImageRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageXmlRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.project.ProjectRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.upload.UploadSessionFileRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.upload.UploadSessionRepository;
import de.uniwue.zpd.dachs.larex.backend.service.notification.NotificationService;
import de.uniwue.zpd.dachs.larex.backend.service.page.PageFileWriteService;
import de.uniwue.zpd.dachs.larex.backend.service.page.PageWriteGuard;
import de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterIndexService;
import de.uniwue.zpd.dachs.larex.backend.service.image.HeifImageConverter;
import de.uniwue.zpd.dachs.larex.backend.service.storage.HierarchicalFileStorageService;
import de.uniwue.zpd.dachs.larex.backend.service.storage.StorageTrackingService;
import de.uniwue.zpd.dachs.larex.backend.service.storage.WorkspaceQuotaGuardService;
import de.uniwue.zpd.dachs.larex.backend.service.upload.events.UploadPageIndexingRequestedEvent;
import de.uniwue.zpd.dachs.larex.backend.service.xml.OcrFormatToPageXml;
import de.uniwue.zpd.dachs.larex.backend.service.xml.PageXmlCanonicalizationService;
import de.uniwue.zpd.dachs.larex.backend.service.xml.PageXmlValidationService;
import de.uniwue.zpd.dachs.larex.backend.service.xml.SourceImages;
import de.uniwue.zpd.dachs.larex.backend.exception.InvalidPageXmlException;
import org.springframework.core.io.FileSystemResource;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;


import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;

@Service
public class AsyncUploadProcessor {

    private static final Logger log = LoggerFactory.getLogger(AsyncUploadProcessor.class);

    private final UploadSessionRepository sessionRepository;
    private final UploadSessionFileRepository fileRepository;
    private final ProjectRepository projectRepository;
    private final PageRepository pageRepository;
    private final PageImageRepository pageImageRepository;
    private final PageXmlRepository pageXmlRepository;
    private final NotificationService notificationService;
    private final StorageTrackingService storageTrackingService;
    private final PageFilterIndexService pageFilterIndexService;
    private final HierarchicalFileStorageService hierarchicalFileStorageService;
    private final PageXmlCanonicalizationService pageXmlCanonicalizationService;
    private final PageXmlValidationService pageXmlValidationService;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final UploadRealtimePublisher uploadRealtimePublisher;
    private final WorkspaceQuotaGuardService workspaceQuotaGuardService;
    private final UploadProperties uploadProperties;
    private final LinkedDatasetItemSync linkedDatasetItemSync;
    private final PageWriteGuard pageWriteGuard;
    private final PageFileWriteService pageFileWriteService;
    private final HeifImageConverter heifImageConverter;

    public AsyncUploadProcessor(UploadSessionRepository sessionRepository,
                                UploadSessionFileRepository fileRepository,
                                ProjectRepository projectRepository,
                                PageRepository pageRepository,
                                PageImageRepository pageImageRepository,
                                PageXmlRepository pageXmlRepository,
                                NotificationService notificationService,
                                StorageTrackingService storageTrackingService,
                                PageFilterIndexService pageFilterIndexService,
                                HierarchicalFileStorageService hierarchicalFileStorageService,
                                PageXmlCanonicalizationService pageXmlCanonicalizationService,
                                PageXmlValidationService pageXmlValidationService,
                                ApplicationEventPublisher applicationEventPublisher,
                                UploadRealtimePublisher uploadRealtimePublisher,
                                WorkspaceQuotaGuardService workspaceQuotaGuardService,
                                UploadProperties uploadProperties,
                                LinkedDatasetItemSync linkedDatasetItemSync,
                                PageWriteGuard pageWriteGuard,
                                PageFileWriteService pageFileWriteService,
                                HeifImageConverter heifImageConverter) {
        this.sessionRepository = sessionRepository;
        this.fileRepository = fileRepository;
        this.projectRepository = projectRepository;
        this.pageRepository = pageRepository;
        this.pageImageRepository = pageImageRepository;
        this.pageXmlRepository = pageXmlRepository;
        this.notificationService = notificationService;
        this.storageTrackingService = storageTrackingService;
        this.pageFilterIndexService = pageFilterIndexService;
        this.hierarchicalFileStorageService = hierarchicalFileStorageService;
        this.pageXmlCanonicalizationService = pageXmlCanonicalizationService;
        this.pageXmlValidationService = pageXmlValidationService;
        this.applicationEventPublisher = applicationEventPublisher;
        this.uploadRealtimePublisher = uploadRealtimePublisher;
        this.workspaceQuotaGuardService = workspaceQuotaGuardService;
        this.uploadProperties = uploadProperties;
        this.linkedDatasetItemSync = linkedDatasetItemSync;
        this.pageWriteGuard = pageWriteGuard;
        this.pageFileWriteService = pageFileWriteService;
        this.heifImageConverter = heifImageConverter;
    }

    public void processUploadSession(String sessionId) {
        processUploadSessionWork(sessionId);
    }

    public void processUploadSessionWork(String sessionId) {
        log.info("Starting async processing for upload session: {}", sessionId);

        try {
            doProcessUploadSession(sessionId);
        } catch (Exception e) {
            if (isSessionCancelled(sessionId)) {
                log.info("Upload session {} cancelled while processing. Stopping worker loop.", sessionId);
                return;
            }
            log.error("Failed to process upload session: {}", sessionId, e);
            handleSessionError(sessionId, e.getMessage());
        }
    }

    public void doProcessUploadSession(String sessionId) {
        UploadSession session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new RuntimeException("Session not found: " + sessionId));

        if (isSessionCancelled(sessionId)) {
            return;
        }

        // Images and XML can be made visible as soon as their files are complete.
        // PDFs remain gated by finalizeSession() so preflight and confirmation
        // always happen before the expensive conversion starts.
        boolean finalized = session.getStatus() == UploadSessionStatus.PROCESSING;
        if (session.getStatus() != UploadSessionStatus.UPLOADING && !finalized) {
            log.debug("Session {} is not in upload-processing state, current state: {}", sessionId, session.getStatus());
            if (session.getStatus() == UploadSessionStatus.CANCELLED || session.getStatus() == UploadSessionStatus.FAILED) {
                releaseSessionReservationIfNeeded(session, true);
            }
            return;
        }

        Project project = projectRepository.findById(session.getProjectId())
                .orElseThrow(() -> new RuntimeException("Project not found: " + session.getProjectId()));

        List<UploadSessionFile> filesToProcess = fileRepository.findBySessionIdAndStatus(sessionId, UploadFileStatus.UPLOADED);

        List<UploadSessionFile> pdfFiles = new ArrayList<>();

        // Group files by base name
        Map<String, List<UploadSessionFile>> filesByBaseName = new HashMap<>();
        for (UploadSessionFile file : filesToProcess) {
            if (isPdfFile(file)) {
                if (finalized) {
                    pdfFiles.add(file);
                }
            } else {
                filesByBaseName.computeIfAbsent(file.getBaseName(), k -> new ArrayList<>()).add(file);
            }
        }
        Map<String, Page> pagesByName = pageRepository.findByProjectIdAndNameIn(project.getId(), filesByBaseName.keySet())
                .stream()
                .collect(java.util.stream.Collectors.toMap(Page::getName, page -> page));
        Set<String> existingPageNames = new HashSet<>(pageRepository.findPageNamesByProjectId(project.getId()));

        if (finalized) {
            int processingTotalItems = filesByBaseName.size();
            for (UploadSessionFile pdfFile : pdfFiles) {
                processingTotalItems = safeAddProcessingItems(
                        processingTotalItems,
                        getPdfPageCount(pdfFile)
                );
            }
            session.setProcessingCompletedItems(0);
            session.setProcessingTotalItems(processingTotalItems);
            session.setProcessingCurrentFileName(null);
            sessionRepository.save(session);
            emitSessionState(sessionId, "processing-started");
        }

        int processedCount = 0;
        int failedCount = 0;
        Set<String> pagesNeedingIndex = new LinkedHashSet<>();

        for (UploadSessionFile pdfFile : pdfFiles) {
            if (stopProcessingIfCancelled(sessionId, session)) {
                return;
            }
            try {
                pdfFile.setStatus(UploadFileStatus.PROCESSING);
                fileRepository.save(pdfFile);
                emitFileState(sessionId, pdfFile);
                session.setProcessingCurrentFileName(pdfFile.getOriginalFileName());
                if (!persistSessionProgressIfNotCancelled(sessionId, session)) {
                    return;
                }
                emitSessionState(sessionId, "processing-file");

                boolean processed = processPdfFile(
                        sessionId,
                        session,
                        project,
                        session.getWorkspaceId(),
                        session.getUserId(),
                        pdfFile,
                        existingPageNames,
                        session.getPdfRenderDpi()
                );
                if (!processed || stopProcessingIfCancelled(sessionId, session)) {
                    return;
                }

                fileRepository.save(pdfFile);

                if (pdfFile.getStatus() == UploadFileStatus.COMPLETED) {
                    processedCount++;
                    session.incrementProcessedFiles();
                    session.addProcessedBytes(pdfFile.getFileSize());
                } else if (pdfFile.getStatus() == UploadFileStatus.FAILED) {
                    failedCount++;
                    session.incrementFailedFiles();
                }

                if (stopProcessingIfCancelled(sessionId, session)) {
                    return;
                }
                if (!persistSessionProgressIfNotCancelled(sessionId, session)) {
                    return;
                }
                emitFileState(sessionId, pdfFile);
                emitSessionState(sessionId, "file-processed");
            } catch (Exception e) {
                if (stopProcessingIfCancelled(sessionId, session)) {
                    return;
                }
                log.error("Failed to process PDF file: {}", pdfFile.getOriginalFileName(), e);
                pdfFile.setStatus(UploadFileStatus.FAILED);
                pdfFile.setErrorMessage(e.getMessage());
                fileRepository.save(pdfFile);
                failedCount++;
                session.incrementFailedFiles();
                if (stopProcessingIfCancelled(sessionId, session)) {
                    return;
                }
                if (!persistSessionProgressIfNotCancelled(sessionId, session)) {
                    return;
                }
                emitFileState(sessionId, pdfFile);
                emitSessionState(sessionId, "file-failed");
            }
        }

        for (Map.Entry<String, List<UploadSessionFile>> entry : filesByBaseName.entrySet()) {
            String baseName = entry.getKey();
            List<UploadSessionFile> groupFiles = entry.getValue();

            try {
                if (stopProcessingIfCancelled(sessionId, session)) {
                    return;
                }
                if (finalized) {
                    session.setProcessingCurrentFileName(groupFiles.get(0).getOriginalFileName());
                    if (!persistSessionProgressIfNotCancelled(sessionId, session)) {
                        return;
                    }
                    emitSessionState(sessionId, "processing-file");
                }
                boolean processed = processFileGroup(sessionId, project, session.getWorkspaceId(), baseName, groupFiles, session.getUserId(), session.isCanReviewPages(), pagesByName, existingPageNames, pagesNeedingIndex);
                if (!processed || stopProcessingIfCancelled(sessionId, session)) {
                    return;
                }

                for (UploadSessionFile file : groupFiles) {
                    if (file.getStatus() == UploadFileStatus.COMPLETED) {
                        processedCount++;
                        session.incrementProcessedFiles();
                        session.addProcessedBytes(file.getFileSize());
                    } else if (file.getStatus() == UploadFileStatus.FAILED) {
                        failedCount++;
                        session.incrementFailedFiles();
                    }
                }

                // Update session progress
                if (stopProcessingIfCancelled(sessionId, session)) {
                    return;
                }
                if (finalized) {
                    session.addProcessingCompletedItems(1);
                }
                if (!persistSessionProgressIfNotCancelled(sessionId, session)) {
                    return;
                }
                emitSessionState(sessionId, "group-processed");

            } catch (Exception e) {
                if (stopProcessingIfCancelled(sessionId, session)) {
                    return;
                }
                log.error("Failed to process file group for basename: {}", baseName, e);
                for (UploadSessionFile file : groupFiles) {
                    file.setStatus(UploadFileStatus.FAILED);
                    file.setErrorMessage(e.getMessage());
                    fileRepository.save(file);
                    emitFileState(sessionId, file);
                    failedCount++;
                    session.incrementFailedFiles();
                }
                if (finalized) {
                    session.addProcessingCompletedItems(1);
                }
                if (stopProcessingIfCancelled(sessionId, session)) {
                    return;
                }
                if (!persistSessionProgressIfNotCancelled(sessionId, session)) {
                    return;
                }
                emitSessionState(sessionId, "group-failed");
            }
        }

        if (!isSessionCancelled(sessionId)) {
            finalizeSessionIfReady(sessionId);
        }

        log.info("Processed upload session work cycle {}: {} processed, {} failed",
                sessionId, processedCount, failedCount);
    }

    private boolean processFileGroup(String sessionId,
                                     Project project,
                                     String workspaceId,
                                     String baseName,
                                     List<UploadSessionFile> files,
                                     String createdByUserId,
                                     boolean canReviewPages,
                                     Map<String, Page> pagesByName,
                                     Set<String> existingPageNames,
                                     Set<String> pagesNeedingIndex) throws IOException {
        if (isSessionCancelled(sessionId)) {
            return false;
        }

        // Reject invalid XML before creating a page or replacing existing assets.
        Page existingPage = pagesByName.get(baseName);
        List<UploadSessionFile> groupImages = files.stream().filter(this::isImageFile).toList();
        Function<String, Optional<SourceImage>> pageImage = imageFilename -> SourceImages
                .matching(groupImages, UploadSessionFile::getOriginalFileName, imageFilename)
                .flatMap(image -> SourceImages.read(Paths.get(image.getTempFilePath())))
                .or(() -> existingPage == null
                        ? Optional.empty()
                        : pageXmlCanonicalizationService.storedPageImage(existingPage.getId()).apply(imageFilename));
        List<UploadSessionFile> acceptedFiles = new ArrayList<>();
        Map<UploadSessionFile, byte[]> convertedXml = new IdentityHashMap<>();
        for (UploadSessionFile file : files) {
            if (isXmlFile(file)) {
                try {
                    pageXmlValidationService.toImportablePageXml(new FileSystemResource(file.getTempFilePath()), pageImage)
                            .ifPresent(converted -> convertedXml.put(file, converted));
                } catch (InvalidPageXmlException error) {
                    file.setStatus(UploadFileStatus.FAILED);
                    file.setErrorMessage(error.getMessage());
                    fileRepository.save(file);
                    emitFileState(sessionId, file);
                    continue;
                }
            }
            acceptedFiles.add(file);
        }
        if (acceptedFiles.isEmpty()) {
            return true;
        }
        acceptedFiles.sort(Comparator.comparing(file -> isXmlFile(file)));

        // Find or create page
        Page page = pagesByName.get(baseName);
        if (page == null) {
            Optional<String> projectLockReason = pageWriteGuard.projectLockReason(project.getId());
            if (projectLockReason.isPresent()) {
                for (UploadSessionFile file : acceptedFiles) {
                    skipLockedFile(file, projectLockReason.get());
                    fileRepository.save(file);
                    emitFileState(sessionId, file);
                }
                return true;
            }
            page = createPage(project, baseName);
            pagesByName.put(baseName, page);
            existingPageNames.add(baseName);
        }

        Page targetPage = page;
        for (UploadSessionFile sessionFile : acceptedFiles) {
            if (isSessionCancelled(sessionId)) {
                return false;
            }

            sessionFile.setStatus(UploadFileStatus.PROCESSING);
            fileRepository.save(sessionFile);
            emitFileState(sessionId, sessionFile);

            try {
                if (isImageFile(sessionFile)) {
                    pageFileWriteService.writeUnlessLocked(page.getId(), canReviewPages, changes ->
                            processImageFile(targetPage, sessionFile, workspaceId, project.getId(), createdByUserId, changes)
                    ).ifPresent(reason -> skipLockedFile(sessionFile, reason));
                    if (sessionFile.getStatus() == UploadFileStatus.COMPLETED) {
                        uploadRealtimePublisher.broadcastPageCreatedOrUpdated(sessionId, project.getId(), page.getId(), page.getName(), "image");
                    }
                } else if (isXmlFile(sessionFile)) {
                    pageFileWriteService.writeUnlessLocked(page.getId(), canReviewPages, changes ->
                            processXmlFile(targetPage, sessionFile, convertedXml.get(sessionFile), workspaceId, project.getId(), createdByUserId, changes)
                    ).ifPresent(reason -> skipLockedFile(sessionFile, reason));
                    if (sessionFile.getStatus() == UploadFileStatus.COMPLETED) {
                        uploadRealtimePublisher.broadcastPageCreatedOrUpdated(sessionId, project.getId(), page.getId(), page.getName(), "xml");
                        queuePageIndexing(sessionId, project.getId(), page.getId(), pagesNeedingIndex);
                    }
                } else {
                    sessionFile.setStatus(UploadFileStatus.SKIPPED);
                    sessionFile.setErrorMessage("Unsupported file type");
                }

                if (isSessionCancelled(sessionId)) {
                    return false;
                }
                fileRepository.save(sessionFile);
                emitFileState(sessionId, sessionFile);

            } catch (Exception e) {
                if (isSessionCancelled(sessionId)) {
                    return false;
                }
                sessionFile.setStatus(UploadFileStatus.FAILED);
                sessionFile.setErrorMessage(e.getMessage());
                fileRepository.save(sessionFile);
                emitFileState(sessionId, sessionFile);
                throw e;
            }
        }

        return true;
    }

    private void processImageFile(Page page,
                                  UploadSessionFile sessionFile,
                                  String workspaceId,
                                  String projectId,
                                  String createdByUserId,
                                  PageFileWriteService.FileChanges changes) throws IOException {
        Path tempFilePath = Paths.get(sessionFile.getTempFilePath());
        if (!Files.exists(tempFilePath)) {
            throw new IOException("Temp file not found: " + tempFilePath);
        }

        // Check for existing image with same variant
        List<PageImage> existingImages = pageImageRepository.findByPageIdAndVariant(page.getId(), sessionFile.getVariant());

        String conflictResolution = sessionFile.getConflictResolution();
        if (!existingImages.isEmpty()) {
            if ("skip".equals(conflictResolution) || "keep_existing".equals(conflictResolution)) {
                sessionFile.setStatus(UploadFileStatus.SKIPPED);
                sessionFile.setConflictType("IMAGE_VARIANT_EXISTS");
                Files.deleteIfExists(tempFilePath);
                return;
            } else if (!"replace".equals(conflictResolution) && !"replace_with_new".equals(conflictResolution)) {
                // Default: create conflict status
                sessionFile.setStatus(UploadFileStatus.CONFLICT);
                sessionFile.setConflictType("IMAGE_VARIANT_EXISTS");
                return;
            }
        }

        Path imagePath = tempFilePath;
        String imageFileName = sessionFile.getOriginalFileName();
        String imageMimeType = sessionFile.getMimeType();
        if (HeifImageConverter.isHeif(imageFileName, imageMimeType)) {
            imagePath = heifImageConverter.convertToJpeg(tempFilePath);
            imageFileName = HeifImageConverter.jpegFileName(imageFileName);
            imageMimeType = "image/jpeg";
        }

        var storedImage = hierarchicalFileStorageService.storeFromPath(
                imagePath,
                OcrFormatToPageXml.pageXmlFileName(imageFileName),
                imageMimeType,
                workspaceId,
                projectId,
                StoredFileType.IMG,
                createdByUserId,
                true
        );
        changes.stored(storedImage.storagePath());
        if (!imagePath.equals(tempFilePath)) {
            Files.deleteIfExists(tempFilePath);
        }

        if (!existingImages.isEmpty()) {
            // Delete existing image
            PageImage existingImage = existingImages.get(0);
            changes.replaced(existingImage.getFilePath());
            changes.replaced(existingImage.getThumbnailPath());
            pageImageRepository.delete(existingImage);
        }

        // Create PageImage entity
        PageImage pageImage = new PageImage(
                storedImage.originalFilename(),
                storedImage.storagePath(),
                storedImage.mimeType(),
                storedImage.sizeBytes(),
                sessionFile.getVariant(),
                sessionFile.getBaseName(),
                page
        );
        pageImage.setImageType(storedImage.imageType());

        pageImage = pageImageRepository.save(pageImage);

        sessionFile.setStatus(UploadFileStatus.COMPLETED);
        sessionFile.setCreatedPageId(page.getId());
        sessionFile.setCreatedPageImageId(pageImage.getId());
    }

    private void processXmlFile(Page page,
                                UploadSessionFile sessionFile,
                                byte[] convertedXml,
                                String workspaceId,
                                String projectId,
                                String createdByUserId,
                                PageFileWriteService.FileChanges changes) throws IOException {
        Path tempFilePath = Paths.get(sessionFile.getTempFilePath());
        if (!Files.exists(tempFilePath)) {
            throw new IOException("Temp file not found: " + tempFilePath);
        }

        Optional<PageXml> existingXml = pageXmlRepository.findByPage_Id(page.getId());
        String conflictResolution = sessionFile.getConflictResolution();
        if (existingXml.isPresent()) {
            if ("skip".equals(conflictResolution) || "keep_existing".equals(conflictResolution)) {
                sessionFile.setStatus(UploadFileStatus.SKIPPED);
                sessionFile.setConflictType("XML_FILE_EXISTS");
                Files.deleteIfExists(tempFilePath);
                return;
            } else if ("replace".equals(conflictResolution) || "replace_with_new".equals(conflictResolution)) {
                PageXml headXml = existingXml.get();
                changes.replaced(headXml.getFilePath());
                pageXmlRepository.delete(headXml);
                pageXmlRepository.flush();
            } else {
                // Default: create conflict status
                sessionFile.setStatus(UploadFileStatus.CONFLICT);
                sessionFile.setConflictType("XML_FILE_EXISTS");
                return;
            }
        }

        Path sourcePath = tempFilePath;
        if (convertedXml != null) {
            sourcePath = tempFilePath.resolveSibling(tempFilePath.getFileName() + ".page.xml");
            OcrFormatToPageXml.writeAtomically(sourcePath, convertedXml);
        }
        var storedXml = hierarchicalFileStorageService.storeFromPath(
                sourcePath,
                OcrFormatToPageXml.pageXmlFileName(sessionFile.getOriginalFileName()),
                sessionFile.getMimeType(),
                workspaceId,
                projectId,
                StoredFileType.XML,
                createdByUserId,
                true
        );
        changes.stored(storedXml.storagePath());
        if (convertedXml != null) {
            Files.deleteIfExists(tempFilePath);
        }

        // Create PageXml entity
        String originalFileName = storedXml.originalFilename();
        String baseName = (originalFileName != null && originalFileName.contains("."))
                ? originalFileName.substring(0, originalFileName.lastIndexOf('.'))
                : originalFileName;

        PageXml pageXml = new PageXml(
                originalFileName,
                storedXml.storagePath(),
                storedXml.mimeType(),
                storedXml.sizeBytes(),
                "original",
                baseName,
                XmlSchema.PAGE_XML, null, page
        );
        pageXml = pageXmlRepository.save(pageXml);
        pageXmlCanonicalizationService.canonicalizeAtIngest(pageXml, createdByUserId, "async chunked upload");
        linkedDatasetItemSync.relink(pageXml);

        // Clear stale filter index rows; background indexing will rebuild after commit.
        pageFilterIndexService.clearPageIndex(page.getId());

        sessionFile.setStatus(UploadFileStatus.COMPLETED);
        sessionFile.setCreatedPageId(page.getId());
    }

    private void skipLockedFile(UploadSessionFile sessionFile, String lockReason) {
        sessionFile.setStatus(UploadFileStatus.SKIPPED);
        sessionFile.setErrorMessage(lockReason);
        try {
            Files.deleteIfExists(Paths.get(sessionFile.getTempFilePath()));
        } catch (IOException e) {
            log.warn("Failed to delete temp file: {}", sessionFile.getTempFilePath(), e);
        }
    }

    private boolean processPdfFile(String sessionId,
                                   UploadSession session,
                                   Project project,
                                   String workspaceId,
                                   String createdByUserId,
                                   UploadSessionFile sessionFile,
                                   Set<String> existingPageNames,
                                   Integer sessionRenderDpi) throws IOException {
        if (isSessionCancelled(sessionId)) {
            return false;
        }

        Path tempFilePath = Paths.get(sessionFile.getTempFilePath());
        if (!Files.exists(tempFilePath)) {
            throw new IOException("Temp file not found: " + tempFilePath);
        }

        String prefix = sessionFile.getBaseName();
        if (prefix == null || prefix.isBlank()) {
            String originalFileName = sessionFile.getOriginalFileName();
            int dotIndex = originalFileName != null ? originalFileName.indexOf('.') : -1;
            prefix = (dotIndex >= 0 && originalFileName != null) ? originalFileName.substring(0, dotIndex) : (originalFileName != null ? originalFileName : "pdf");
        }
        prefix = prefix.trim();

        MemoryUsageSetting pdfMemoryUsage = MemoryUsageSetting.setupTempFileOnly()
                .setTempDir(tempFilePath.toAbsolutePath().getParent().toFile());
        try (PDDocument document = Loader.loadPDF(tempFilePath.toFile(), pdfMemoryUsage.streamCache)) {
            int pageCount = document.getNumberOfPages();
            int padWidth = Math.max(3, String.valueOf(pageCount).length());

            String firstCreatedPageId = null;
            for (int pageIndex = 0; pageIndex < pageCount; pageIndex++) {
                if (isSessionCancelled(sessionId)) {
                    return false;
                }
                String pageNumber = String.format("%0" + padWidth + "d", pageIndex + 1);
                String basePageName = prefix + "_" + pageNumber;
                String pageName = resolveUniquePageName(existingPageNames, basePageName);
                Page page = createPage(project, pageName);
                existingPageNames.add(pageName);

                BufferedImage image = renderPdfPage(document, pageIndex, sessionRenderDpi);
                try {
                    String pageImageFileName = pageName + ".png";
                    var storedImage = hierarchicalFileStorageService.storeBufferedImage(
                            image,
                            "png",
                            pageImageFileName,
                            workspaceId,
                            project.getId(),
                            createdByUserId
                    );

                    PageImage pageImage = new PageImage(
                            storedImage.originalFilename(),
                            storedImage.storagePath(),
                            storedImage.mimeType(),
                            storedImage.sizeBytes(),
                            "png",
                            pageName,
                            page
                    );
                    pageImage.setImageType(storedImage.imageType());

                    pageImage = pageImageRepository.save(pageImage);
                    uploadRealtimePublisher.broadcastPageCreatedOrUpdated(sessionId, project.getId(), page.getId(), page.getName(), "pdf");

                    if (firstCreatedPageId == null) {
                        firstCreatedPageId = page.getId();
                        sessionFile.setCreatedPageId(firstCreatedPageId);
                        sessionFile.setCreatedPageImageId(pageImage.getId());
                    }
                } finally {
                    image.flush();
                }

                session.addProcessingCompletedItems(1);
                if (!persistSessionProgressIfNotCancelled(sessionId, session)) {
                    return false;
                }
                emitSessionState(sessionId, "pdf-page-processed");
            }

            sessionFile.setStatus(UploadFileStatus.COMPLETED);
            Files.deleteIfExists(tempFilePath);
            return true;
        }
    }

    private int getPdfPageCount(UploadSessionFile sessionFile) {
        if (sessionFile.getTempFilePath() == null || sessionFile.getTempFilePath().isBlank()) {
            throw new IllegalStateException("PDF temp file is missing: " + sessionFile.getOriginalFileName());
        }
        Path tempFilePath = Paths.get(sessionFile.getTempFilePath());
        if (!Files.exists(tempFilePath)) {
            throw new IllegalStateException("PDF temp file not found: " + tempFilePath);
        }

        MemoryUsageSetting pdfMemoryUsage = MemoryUsageSetting.setupTempFileOnly()
                .setTempDir(tempFilePath.toAbsolutePath().getParent().toFile());
        try (PDDocument document = Loader.loadPDF(tempFilePath.toFile(), pdfMemoryUsage.streamCache)) {
            return document.getNumberOfPages();
        } catch (IOException e) {
            throw new IllegalStateException("Unable to inspect PDF page count: " + sessionFile.getOriginalFileName(), e);
        }
    }

    private int safeAddProcessingItems(int current, int additional) {
        if (additional > 0 && current > Integer.MAX_VALUE - additional) {
            return Integer.MAX_VALUE;
        }
        return current + Math.max(0, additional);
    }

    private BufferedImage renderPdfPage(PDDocument document, int pageIndex, Integer sessionRenderDpi) throws IOException {
        PDPage page = document.getPage(pageIndex);
        float scale = resolvePdfRenderScale(
                page,
                sessionRenderDpi != null ? sessionRenderDpi : uploadProperties.getPdf().getRenderDpi(),
                uploadProperties.getPdf().getMaxRenderedPixels()
        );
        // Validate the final dimensions as well as the pixel budget before PDFBox allocates the raster.
        resolvePdfImageDimensions(page, scale);

        try {
            // Use a renderer per page so PDFRenderer's internal pageImage reference
            // cannot retain the previous page while the next raster is allocated.
            PDFRenderer renderer = new PDFRenderer(document);
            renderer.setSubsamplingAllowed(true);
            return renderer.renderImage(pageIndex, scale, ImageType.RGB);
        } catch (OutOfMemoryError e) {
            throw new IOException("PDF page " + (pageIndex + 1) + " could not be rendered within the available memory", e);
        }
    }

    static float resolvePdfRenderScale(PDPage page, int renderDpi, long maxRenderedPixels) {
        PDRectangle cropBox = page.getCropBox();
        double pageWidth = cropBox.getWidth();
        double pageHeight = cropBox.getHeight();
        if (!Double.isFinite(pageWidth) || !Double.isFinite(pageHeight)
                || pageWidth <= 0 || pageHeight <= 0) {
            throw new IllegalArgumentException("PDF page has an invalid crop box");
        }
        if (renderDpi <= 0 || maxRenderedPixels <= 0) {
            throw new IllegalArgumentException("PDF render settings must be positive");
        }

        float requestedScale = renderDpi / 72.0f;
        double requestedPixels = pageWidth * pageHeight * requestedScale * requestedScale;

        if (Double.isFinite(requestedPixels) && requestedPixels <= maxRenderedPixels) {
            return requestedScale;
        }

        return (float) Math.sqrt(maxRenderedPixels / (pageWidth * pageHeight));
    }

    static int[] resolvePdfImageDimensions(PDPage page, float scale) {
        PDRectangle cropBox = page.getCropBox();
        int width = renderedDimension(cropBox.getWidth(), scale);
        int height = renderedDimension(cropBox.getHeight(), scale);
        int rotation = Math.floorMod(page.getRotation(), 360);
        return rotation == 90 || rotation == 270
                ? new int[]{height, width}
                : new int[]{width, height};
    }

    private static int renderedDimension(float points, float scale) {
        double pixels = Math.floor(points * scale);
        if (!Double.isFinite(pixels) || pixels > Integer.MAX_VALUE - 1) {
            throw new IllegalArgumentException("PDF page dimensions are too large to render");
        }
        return Math.max(1, (int) pixels);
    }

    private void finalizeSessionIfReady(String sessionId) {
        if (isSessionCancelled(sessionId)) {
            return;
        }

        UploadSession session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null || session.getStatus() != UploadSessionStatus.PROCESSING) {
            return;
        }

        List<UploadSessionFile> pendingOrUploading = fileRepository.findBySessionIdAndStatusIn(
                sessionId, List.of(UploadFileStatus.PENDING, UploadFileStatus.UPLOADING)
        );
        if (!pendingOrUploading.isEmpty()) {
            return;
        }

        List<UploadSessionFile> processingBacklog = fileRepository.findBySessionIdAndStatusIn(
                sessionId, List.of(UploadFileStatus.UPLOADED, UploadFileStatus.PROCESSING)
        );
        if (!processingBacklog.isEmpty()) {
            return;
        }

        Project project = projectRepository.findById(session.getProjectId()).orElse(null);
        if (project == null) {
            throw new RuntimeException("Project not found: " + session.getProjectId());
        }

        List<UploadSessionFile> conflictFiles = fileRepository.findBySessionIdAndStatus(sessionId, UploadFileStatus.CONFLICT);
        int conflictCount = conflictFiles.size();

        if (isSessionCancelled(sessionId)) {
            return;
        }
        LocalDateTime completedAt = LocalDateTime.now();
        int completedRows = sessionRepository.updateStatusAndCompletedAtIfStatusNot(
                sessionId,
                UploadSessionStatus.COMPLETED,
                completedAt,
                completedAt,
                UploadSessionStatus.CANCELLED
        );
        if (completedRows == 0) {
            emitSessionState(sessionId, "cancelled");
            return;
        }
        session.setStatus(UploadSessionStatus.COMPLETED);
        session.setCompletedAt(completedAt);
        session.setProcessingCompletedItems(session.getProcessingTotalItems());
        session.setProcessingCurrentFileName(null);
        sessionRepository.save(session);
        emitSessionState(sessionId, "completed");

        cleanupTempFilesExceptConflicts(sessionId, conflictFiles);

        try {
            releaseSessionReservationIfNeeded(session, true);
        } catch (Exception e) {
            log.warn("Failed to settle quota reservation for workspace: {}", session.getWorkspaceId(), e);
        }

        if (conflictCount > 0) {
            notificationService.createUploadConflictsNotification(
                    session.getUserId(),
                    project.getName(),
                    project.getId(),
                    session.getTotalFiles(),
                    session.getProcessedFiles(),
                    conflictCount
            );
        } else {
            notificationService.createUploadCompletedNotification(
                    session.getUserId(),
                    project.getName(),
                    project.getId(),
                    session.getTotalFiles(),
                    session.getFailedFiles()
            );
        }
    }

    private String resolveUniquePageName(Set<String> existingPageNames, String baseName) {
        if (!existingPageNames.contains(baseName)) {
            return baseName;
        }

        int suffix = 2;
        while (true) {
            String candidate = baseName + "_" + suffix;
            if (!existingPageNames.contains(candidate)) {
                return candidate;
            }
            suffix++;
        }
    }

    private Page createPage(Project project, String baseName) {
        Page page = new Page();
        page.setProject(project);
        page.setName(baseName);
        page.setTags(new ArrayList<>());
        return pageRepository.save(page);
    }

    private boolean isImageFile(UploadSessionFile file) {
        String mimeType = file.getMimeType();
        if (mimeType != null && mimeType.startsWith("image/")) {
            return true;
        }
        String fileName = file.getOriginalFileName().toLowerCase();
        return fileName.endsWith(".png") || fileName.endsWith(".jpg") ||
               fileName.endsWith(".jpeg") || fileName.endsWith(".gif") ||
               fileName.endsWith(".bmp") || fileName.endsWith(".tiff") ||
               fileName.endsWith(".webp") || HeifImageConverter.isHeif(fileName, mimeType);
    }

    private boolean isXmlFile(UploadSessionFile file) {
        return OcrFormatToPageXml.hasSupportedExtension(file.getOriginalFileName());
    }

    private boolean isPdfFile(UploadSessionFile file) {
        String mimeType = file.getMimeType();
        if (mimeType != null && mimeType.equalsIgnoreCase("application/pdf")) {
            return true;
        }
        String fileName = file.getOriginalFileName() != null ? file.getOriginalFileName().toLowerCase() : "";
        return fileName.endsWith(".pdf");
    }

    private void queuePageIndexing(String sessionId, String projectId, String pageId, Set<String> pagesNeedingIndex) {
        if (!pagesNeedingIndex.add(pageId)) {
            return;
        }
        try {
            applicationEventPublisher.publishEvent(new UploadPageIndexingRequestedEvent(sessionId, projectId, Set.of(pageId)));
        } catch (Exception e) {
            pagesNeedingIndex.remove(pageId);
            // Indexing is best-effort and should not fail upload processing/cancellation.
            log.warn("Failed to queue background page indexing for upload session {} (project {}, page {}): {}",
                    sessionId, projectId, pageId, e.getMessage(), e);
        }
    }

    private void emitFileState(String sessionId, UploadSessionFile file) {
        try {
            uploadRealtimePublisher.broadcastFileState(sessionId, file);
        } catch (Exception e) {
            log.debug("Failed to broadcast upload file state for session {} file {}: {}", sessionId, file != null ? file.getId() : "null", e.getMessage());
        }
    }

    private void emitSessionState(String sessionId, String message) {
        try {
            uploadRealtimePublisher.broadcastSessionState(sessionId, message);
        } catch (Exception e) {
            log.debug("Failed to broadcast upload session state for session {}: {}", sessionId, e.getMessage());
        }
    }

    private void handleSessionError(String sessionId, String errorMessage) {
        try {
            UploadSession session = sessionRepository.findById(sessionId).orElse(null);
            if (session != null) {
                if (isSessionCancelled(sessionId) || session.getStatus() == UploadSessionStatus.CANCELLED) {
                    emitSessionState(sessionId, "cancelled");
                    return;
                }

                LocalDateTime completedAt = LocalDateTime.now();
                int failedRows = sessionRepository.updateStatusErrorAndCompletedAtIfStatusNot(
                        sessionId,
                        UploadSessionStatus.FAILED,
                        errorMessage,
                        completedAt,
                        completedAt,
                        UploadSessionStatus.CANCELLED
                );
                if (failedRows == 0 || isSessionCancelled(sessionId)) {
                    emitSessionState(sessionId, "cancelled");
                    return;
                }

                session.setStatus(UploadSessionStatus.FAILED);
                session.setErrorMessage(errorMessage);
                session.setCompletedAt(completedAt);
                releaseSessionReservationIfNeeded(session, true);
                sessionRepository.save(session);
                emitSessionState(sessionId, "failed");

                Project project = projectRepository.findById(session.getProjectId()).orElse(null);
                if (project != null) {
                    notificationService.createUploadFailedNotification(
                            session.getUserId(),
                            project.getName(),
                            project.getId(),
                            errorMessage
                    );
                }

                cleanupTempFiles(sessionId);
            }
        } catch (Exception e) {
            log.error("Failed to handle session error for session: {}", sessionId, e);
        }
    }

    private boolean isSessionCancelled(String sessionId) {
        return sessionRepository.findStatusById(sessionId)
                .map(status -> status == UploadSessionStatus.CANCELLED)
                .orElse(false);
    }

    private boolean persistSessionProgressIfNotCancelled(String sessionId, UploadSession session) {
        int updatedRows = sessionRepository.updateProgressIfStatusNot(
                sessionId,
            session.getProcessedFiles(),
            session.getFailedFiles(),
            session.getProcessedBytes(),
            session.getProcessingCompletedItems(),
            session.getProcessingTotalItems(),
            session.getProcessingCurrentFileName(),
            LocalDateTime.now(),
                UploadSessionStatus.CANCELLED
        );
        if (updatedRows > 0) {
            return true;
        }
        stopProcessingIfCancelled(sessionId, session);
        return false;
    }

    private boolean stopProcessingIfCancelled(String sessionId, UploadSession session) {
        if (!isSessionCancelled(sessionId)) {
            return false;
        }
        if (session != null) {
            session.setStatus(UploadSessionStatus.CANCELLED);
            if (session.getCompletedAt() == null) {
                session.setCompletedAt(LocalDateTime.now());
            }
            releaseSessionReservationIfNeeded(session, true);
            sessionRepository.save(session);
        }
        emitSessionState(sessionId, "cancelled");
        return true;
    }

    private void releaseSessionReservationIfNeeded(UploadSession session, boolean syncUsage) {
        if (session == null || session.isQuotaReservationReleased() || session.getReservedBytes() <= 0) {
            return;
        }

        if (syncUsage) {
            workspaceQuotaGuardService.syncUsageAndReleaseReservation(session.getWorkspaceId(), session.getReservedBytes());
        } else {
            workspaceQuotaGuardService.releaseReservation(session.getWorkspaceId(), session.getReservedBytes());
        }

        session.setQuotaReservationReleased(true);
        session.setReservedBytes(0L);
    }

    private void cleanupTempFiles(String sessionId) {
        try {
            Path sessionDir = uploadProperties.getTempDirectory().resolve(sessionId);
            if (Files.exists(sessionDir)) {
                Files.walk(sessionDir)
                        .sorted((a, b) -> b.compareTo(a))
                        .forEach(path -> {
                            try {
                                Files.delete(path);
                            } catch (IOException e) {
                                log.warn("Failed to delete temp file: {}", path, e);
                            }
                        });
            }
        } catch (IOException e) {
            log.error("Failed to cleanup temp files for session: {}", sessionId, e);
        }
    }

    private void cleanupTempFilesExceptConflicts(String sessionId, List<UploadSessionFile> conflictFiles) {
        Set<String> conflictPaths = conflictFiles.stream()
                .map(UploadSessionFile::getTempFilePath)
                .filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());

        try {
            Path sessionDir = uploadProperties.getTempDirectory().resolve(sessionId);
            if (Files.exists(sessionDir)) {
                // Get all files to delete (excluding conflict files)
                List<Path> pathsToDelete = Files.walk(sessionDir)
                        .filter(path -> {
                            String pathStr = path.toAbsolutePath().toString();
                            // Keep files that are in the conflict paths or are parent directories of conflict files
                            for (String conflictPath : conflictPaths) {
                                if (conflictPath != null && (pathStr.equals(conflictPath) || conflictPath.startsWith(pathStr + "/"))) {
                                    return false;
                                }
                            }
                            return true;
                        })
                        .sorted((a, b) -> b.compareTo(a)) // Sort in reverse order (files before dirs)
                        .toList();

                for (Path path : pathsToDelete) {
                    try {
                        // Only delete if directory is empty or it's a file
                        if (Files.isRegularFile(path)) {
                            Files.delete(path);
                        } else if (Files.isDirectory(path)) {
                            try (var entries = Files.list(path)) {
                                if (entries.findAny().isEmpty()) {
                                    Files.delete(path);
                                }
                            }
                        }
                    } catch (IOException e) {
                        log.warn("Failed to delete temp file: {}", path, e);
                    }
                }
            }
        } catch (IOException e) {
            log.error("Failed to cleanup temp files for session: {}", sessionId, e);
        }

        if (!conflictFiles.isEmpty()) {
            log.info("Preserved {} conflict files for session {} pending resolution", conflictFiles.size(), sessionId);
        }
    }
}
