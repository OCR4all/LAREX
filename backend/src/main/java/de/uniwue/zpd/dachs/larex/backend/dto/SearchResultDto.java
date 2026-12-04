package de.uniwue.zpd.dachs.larex.backend.dto;

import jakarta.validation.constraints.NotBlank;
import java.time.LocalDateTime;
import java.util.List;

public class SearchResultDto {

    public record GlobalResponse(
            String query,
            int totalResults,
            List<ProjectResult> projects
    ) {}

    public record ProjectResult(
            String id,
            String name,
            String description,
            List<String> tags,
            String workspaceId,
            String workspaceName,
            LocalDateTime created,
            LocalDateTime updated,
            int pageCount,
            boolean isStarred,
            List<String> matchFields,
            List<PageMatch> pageMatches
    ) {}

    public record PageMatch(
            String pageId,
            String pageName,
            String matchText,
            String matchType
    ) {}

    public record WorkspaceTextResponse(
            String workspaceId,
            String query,
            String target,
            String matchMode,
            int limit,
            int offset,
            long totalHits,
            long totalProjectCount,
            boolean fuzzyExpanded,
            String suggestedQuery,
            List<TextHit> hits,
            TextFacets facets
    ) {}

    public record TextHit(
            String workspaceId,
            String projectId,
            String projectName,
            String pageId,
            String pageName,
            String pageState,
            String textLineId,
            String regionId,
            String elementKind,
            String elementId,
            String snippetHtml,
            String fullText,
            double score,
            String matchKind,
            Integer textIndex,
            List<Integer> matchedIndices,
            Double confidence,
            int gtIndex,
            List<Integer> recognitionIndices,
            List<TextVariant> variants,
            List<String> comments,
            List<RegionType> regionTypes,
            String previewUrl
    ) {}

    public record TextVariant(
            int textIndex,
            String text,
            String html,
            Double confidence,
            boolean matched
    ) {}

    public record RegionType(
            String token,
            String kind,
            String type
    ) {}

    public record TextFacets(
            List<IndexFacet> indices,
            List<ProjectFacet> projects,
            List<RegionTypeFacet> regionTypes
    ) {}

    public record IndexFacet(int textIndex, long count) {}

    public record ProjectFacet(String projectId, String projectName, long count) {}

    public record RegionTypeFacet(String token, String kind, String type, long count) {}

    public record WorkspaceTextSearchRequest(
            @NotBlank String q,
            Integer limit,
            Integer offset,
            String match,
            String target,
            List<Integer> indices,
            List<String> projectIds,
            String comments,
            List<String> regionTypes,
            Double minConfidence,
            Double maxConfidence,
            PageDto.FilterRequest pageFilter
    ) {}

    public record WorkspaceTextHitPages(
            String workspaceId,
            String query,
            long totalPages,
            List<ProjectHitPages> projects
    ) {}

    public record ProjectHitPages(String projectId, String projectName, List<String> pageIds) {}
}
