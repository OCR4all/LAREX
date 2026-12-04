package de.uniwue.zpd.dachs.larex.backend.controller.search;

import de.uniwue.zpd.dachs.larex.backend.dto.SearchResultDto;
import de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterCriteria;
import de.uniwue.zpd.dachs.larex.backend.service.search.SearchService;
import de.uniwue.zpd.dachs.larex.backend.service.search.WorkspacePageFilterService;
import de.uniwue.zpd.dachs.larex.backend.service.search.WorkspaceTextSearchFilters;
import de.uniwue.zpd.dachs.larex.backend.service.search.WorkspaceTextSearchService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/search")
public class SearchController {

    private static final Logger log = LoggerFactory.getLogger(SearchController.class);
    private final SearchService searchService;
    private final WorkspaceTextSearchService workspaceTextSearchService;
    private final WorkspacePageFilterService workspacePageFilterService;

    public SearchController(SearchService searchService,
                            WorkspaceTextSearchService workspaceTextSearchService,
                            WorkspacePageFilterService workspacePageFilterService) {
        this.searchService = searchService;
        this.workspaceTextSearchService = workspaceTextSearchService;
        this.workspacePageFilterService = workspacePageFilterService;
    }

    /**
     * Global search across all user's workspaces
     */
    @GetMapping
    public ResponseEntity<SearchResultDto.GlobalResponse> globalSearch(
            @RequestParam String q,
            @RequestParam(required = false, defaultValue = "10") int limit,
            @AuthenticationPrincipal(expression = "subject") String userId) {

        log.info("Global search request: query='{}', limit={}, userId={}", q, limit, userId);

        if (q == null || q.trim().isEmpty()) {
            log.warn("Empty search query provided");
            return ResponseEntity.badRequest().build();
        }

        try {
            SearchResultDto.GlobalResponse results = searchService.globalSearch(q.trim(), limit, userId);
            log.info("Search completed: found {} projects for query '{}'", results.projects().size(), q);
            return ResponseEntity.ok(results);
        } catch (Exception e) {
            log.error("Search failed for query '{}' and user {}: {}", q, userId, e.getMessage(), e);
            throw e;
        }
    }

    /**
     * Search within a specific workspace
     */
    @GetMapping("/workspace/{workspaceId}")
    public ResponseEntity<List<SearchResultDto.ProjectResult>> searchWorkspace(
            @PathVariable String workspaceId,
            @RequestParam String q,
            @RequestParam(required = false, defaultValue = "20") int limit,
            @AuthenticationPrincipal(expression = "subject") String userId) {

        if (q == null || q.trim().isEmpty()) {
            return ResponseEntity.badRequest().build();
        }

        List<SearchResultDto.ProjectResult> results = searchService.searchWorkspaceProjects(
                workspaceId, q.trim(), limit, userId);
        return ResponseEntity.ok(results);
    }

    @PostMapping("/workspace/{workspaceId}/text")
    public ResponseEntity<SearchResultDto.WorkspaceTextResponse> searchWorkspaceText(
            @PathVariable String workspaceId,
            @Valid @RequestBody SearchResultDto.WorkspaceTextSearchRequest request,
            @AuthenticationPrincipal(expression = "subject") String userId) {

        int limit = request.limit() == null ? 20 : request.limit();
        int offset = request.offset() == null ? 0 : request.offset();
        return ResponseEntity.ok(workspaceTextSearchService.search(
                workspaceId, request.q().trim(), limit, offset, request.match(), searchFilters(workspaceId, request, userId), userId));
    }

    @PostMapping("/workspace/{workspaceId}/text/pages")
    public ResponseEntity<SearchResultDto.WorkspaceTextHitPages> searchWorkspaceTextPages(
            @PathVariable String workspaceId,
            @Valid @RequestBody SearchResultDto.WorkspaceTextSearchRequest request,
            @AuthenticationPrincipal(expression = "subject") String userId) {

        return ResponseEntity.ok(workspaceTextSearchService.hitPages(
                workspaceId, request.q().trim(), request.match(), searchFilters(workspaceId, request, userId), userId));
    }

    private WorkspaceTextSearchFilters searchFilters(String workspaceId,
                                                     SearchResultDto.WorkspaceTextSearchRequest request,
                                                     String userId) {
        WorkspaceTextSearchFilters filters = WorkspaceTextSearchFilters.of(
                request.target(),
                request.indices(),
                request.projectIds(),
                request.comments(),
                request.regionTypes(),
                request.minConfidence(),
                request.maxConfidence());
        if (request.pageFilter() == null) {
            return filters;
        }
        PageFilterCriteria criteria = PageFilterCriteria.of(request.pageFilter());
        if (!criteria.isActive()) {
            return filters;
        }
        return filters.withPageIds(workspacePageFilterService.filterPages(workspaceId, criteria, filters.projectIds(), userId));
    }
}
