package de.uniwue.zpd.dachs.larex.backend.service.importer;

import de.uniwue.zpd.dachs.larex.backend.dto.IiifImportDto;
import de.uniwue.zpd.dachs.larex.backend.entity.IiifImportJob;
import de.uniwue.zpd.dachs.larex.backend.service.importer.annotation.IiifAnnotationSource;

import java.util.List;

record IiifPreviewSession(
        String workspaceId,
        String projectId,
        String userId,
        IiifImportJob.SourceType sourceType,
        String sourceReference,
        IiifImportDto.ManifestSummary manifest,
        long estimatedStorageBytes,
        int unknownSizeCanvasCount,
        List<String> warnings,
        List<IiifPreviewCanvas> canvases
) {}

record IiifPreviewCanvas(
        String canvasId,
        String canvasLabel,
        int index,
        String derivedPageName,
        boolean importable,
        String imageUrl,
        String thumbnailUrl,
        Long estimatedBytes,
        List<String> warnings,
        String sourceManifestId,
        String sourceManifestLabel,
        String sourceManifestUrl,
        String existingPageId,
        String existingPageName,
        boolean existingIiifImage,
        IiifCanvasSource source
) {}

record IiifCanvasSource(
        Long canvasWidth,
        Long canvasHeight,
        Long imageWidth,
        Long imageHeight,
        String imageServiceUrl,
        String imageServiceVersion,
        List<IiifAnnotationSource> annotationSources
) {
    static final IiifCanvasSource EMPTY = new IiifCanvasSource(null, null, null, null, null, null, List.of());

    List<IiifAnnotationSource> annotations() {
        return annotationSources == null ? List.of() : annotationSources;
    }
}

record IiifJobCanvasPayload(
        String canvasId,
        String canvasLabel,
        int index,
        Integer sortOrder,
        String requestedPageName,
        String finalPageName,
        String pageDescription,
        String action,
        String imageUrl,
        Long estimatedBytes,
        String targetPageId,
        String externalSourceUrl,
        String externalSourceMetadataJson,
        String thumbnailUrl,
        String sourceManifestId,
        String sourceManifestLabel,
        String sourceManifestUrl,
        Boolean canReviewPages,
        IiifCanvasSource source
) {
    IiifCanvasSource sourceOrEmpty() {
        return source == null ? IiifCanvasSource.EMPTY : source;
    }

    IiifJobCanvasPayload withCanReviewPages(boolean canReviewPages) {
        return new IiifJobCanvasPayload(
                canvasId,
                canvasLabel,
                index,
                sortOrder,
                requestedPageName,
                finalPageName,
                pageDescription,
                action,
                imageUrl,
                estimatedBytes,
                targetPageId,
                externalSourceUrl,
                externalSourceMetadataJson,
                thumbnailUrl,
                sourceManifestId,
                sourceManifestLabel,
                sourceManifestUrl,
                canReviewPages,
                source
        );
    }
}
