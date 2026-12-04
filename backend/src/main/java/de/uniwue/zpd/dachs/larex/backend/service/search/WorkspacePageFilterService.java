package de.uniwue.zpd.dachs.larex.backend.service.search;

import de.uniwue.zpd.dachs.larex.backend.entity.Page;
import de.uniwue.zpd.dachs.larex.backend.entity.Project;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.project.ProjectRepository;
import de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterCriteria;
import de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterIndexService;
import de.uniwue.zpd.dachs.larex.backend.service.task.SubtaskService;
import de.uniwue.zpd.dachs.larex.backend.service.workspace.WorkspaceAccessService;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class WorkspacePageFilterService {

    private final WorkspaceAccessService workspaceAccessService;
    private final ProjectRepository projectRepository;
    private final PageRepository pageRepository;
    private final PageFilterIndexService pageFilterIndexService;
    private final SubtaskService subtaskService;

    public WorkspacePageFilterService(WorkspaceAccessService workspaceAccessService,
                                      ProjectRepository projectRepository,
                                      PageRepository pageRepository,
                                      PageFilterIndexService pageFilterIndexService,
                                      SubtaskService subtaskService) {
        this.workspaceAccessService = workspaceAccessService;
        this.projectRepository = projectRepository;
        this.pageRepository = pageRepository;
        this.pageFilterIndexService = pageFilterIndexService;
        this.subtaskService = subtaskService;
    }

    public Set<String> filterPages(String workspaceId, PageFilterCriteria criteria, Collection<String> projectIds, String userId) {
        if (!workspaceAccessService.hasWorkspaceAccess(workspaceId, userId)) {
            return Set.of();
        }
        Set<String> requestedProjectIds = projectIds == null ? Set.of() : Set.copyOf(projectIds);
        Set<String> matches = new HashSet<>();
        for (Project project : projectRepository.findByLibraryWorkspaceId(workspaceId)) {
            if (!requestedProjectIds.isEmpty() && !requestedProjectIds.contains(project.getId())) {
                continue;
            }
            List<Page> pages = pageRepository.findByProjectId(project.getId());
            if (pages.isEmpty()) {
                continue;
            }
            Set<String> openSubtaskPageIds = Boolean.TRUE.equals(criteria.onlyWithOpenSubtasks())
                    ? subtaskService.getOpenSubtaskCountsForPages(pages.stream().map(Page::getId).toList(), userId).keySet()
                    : Set.of();
            matches.addAll(pageFilterIndexService.filterPages(project.getId(), criteria, openSubtaskPageIds, pages));
        }
        return matches;
    }
}
