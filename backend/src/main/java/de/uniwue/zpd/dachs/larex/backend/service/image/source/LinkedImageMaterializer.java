package de.uniwue.zpd.dachs.larex.backend.service.image.source;

import de.uniwue.zpd.dachs.larex.backend.entity.PageImage;
import de.uniwue.zpd.dachs.larex.backend.entity.StoredFile;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageImageRepository;
import de.uniwue.zpd.dachs.larex.backend.service.page.PageWriteGuard;
import de.uniwue.zpd.dachs.larex.backend.service.storage.HierarchicalFileStorageService;
import de.uniwue.zpd.dachs.larex.backend.service.storage.WorkspaceQuotaGuardService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

@Service
public class LinkedImageMaterializer {

    private record Target(PageImage image, String pageId, String workspaceId, String projectId) {
    }

    private final PageImageSourceService sources;
    private final HierarchicalFileStorageService storage;
    private final WorkspaceQuotaGuardService quota;
    private final PageImageRepository pageImageRepository;
    private final PageWriteGuard pageWriteGuard;
    private final TransactionTemplate transactions;

    public LinkedImageMaterializer(PageImageSourceService sources,
                                   HierarchicalFileStorageService storage,
                                   WorkspaceQuotaGuardService quota,
                                   PageImageRepository pageImageRepository,
                                   PageWriteGuard pageWriteGuard,
                                   PlatformTransactionManager transactionManager) {
        this.sources = sources;
        this.storage = storage;
        this.quota = quota;
        this.pageImageRepository = pageImageRepository;
        this.pageWriteGuard = pageWriteGuard;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public HierarchicalFileStorageService.StoredFileDescriptor store(PageImage linked,
                                                                    String workspaceId,
                                                                    String projectId,
                                                                    String userId) throws IOException {
        Path file = sources.materializationFile(linked);
        long size = Files.size(file);
        long reserved = quota.reserveBytesOrThrow(workspaceId, size, "Downloading a linked image into LAREX");
        try {
            return storage.storeFromPath(file, linked.getFileName(), linked.getMimeType(),
                    workspaceId, projectId, StoredFile.StoredFileType.IMG, userId, false);
        } finally {
            quota.syncUsageAndReleaseReservation(workspaceId, reserved);
        }
    }

    public boolean materialize(String imageId, String userId, boolean canReviewPages) throws IOException {
        Target target = transactions.execute(status -> pageImageRepository.findById(imageId)
                .filter(PageImage::isRemote)
                .map(image -> {
                    requireWritable(image.getPage().getId(), canReviewPages);
                    return new Target(image,
                            image.getPage().getId(),
                            image.getPage().getProject().getLibrary().getWorkspaceId(),
                            image.getPage().getProject().getId());
                })
                .orElse(null));
        if (target == null) {
            return false;
        }
        var stored = store(target.image(), target.workspaceId(), target.projectId(), userId);
        Boolean updated;
        try {
            updated = transactions.execute(status -> {
                requireWritable(target.pageId(), canReviewPages);
                return pageImageRepository.findById(imageId)
                        .filter(PageImage::isRemote)
                        .filter(image -> Objects.equals(image.getRemoteUrl(), target.image().getRemoteUrl()))
                        .map(image -> {
                            image.setSourceKind(PageImage.SourceKind.MANAGED);
                            image.setFilePath(stored.storagePath());
                            image.setFileSize(stored.sizeBytes());
                            image.setMimeType(stored.mimeType());
                            pageImageRepository.save(image);
                            return true;
                        })
                        .orElse(false);
            });
        } catch (RuntimeException e) {
            discard(stored, target.workspaceId());
            throw e;
        }
        if (!Boolean.TRUE.equals(updated)) {
            discard(stored, target.workspaceId());
            return false;
        }
        return true;
    }

    private void requireWritable(String pageId, boolean canReviewPages) {
        String reason = pageWriteGuard.lockPages(List.of(pageId), canReviewPages).get(pageId);
        if (reason != null) {
            throw new IllegalArgumentException(reason + ". Unlock the page to download its image into LAREX.");
        }
    }

    private void discard(HierarchicalFileStorageService.StoredFileDescriptor stored, String workspaceId) {
        storage.deleteStoredFiles(List.of(stored.storagePath()));
        quota.syncUsage(workspaceId);
    }
}
