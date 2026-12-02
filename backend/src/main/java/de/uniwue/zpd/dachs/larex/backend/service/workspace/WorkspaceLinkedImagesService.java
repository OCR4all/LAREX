package de.uniwue.zpd.dachs.larex.backend.service.workspace;

import de.uniwue.zpd.dachs.larex.backend.entity.workspace.AbstractWorkspace;
import de.uniwue.zpd.dachs.larex.backend.exception.ResourceNotFoundException;
import de.uniwue.zpd.dachs.larex.backend.repository.workspace.WorkspaceQueryService;
import de.uniwue.zpd.dachs.larex.backend.service.admin.IiifSettingsService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.Locale;

@Service
public class WorkspaceLinkedImagesService {

    private final WorkspaceQueryService workspaceQueryService;
    private final WorkspaceAccessService workspaceAccessService;
    private final IiifSettingsService iiifSettingsService;

    public WorkspaceLinkedImagesService(WorkspaceQueryService workspaceQueryService,
                                        WorkspaceAccessService workspaceAccessService,
                                        IiifSettingsService iiifSettingsService) {
        this.workspaceQueryService = workspaceQueryService;
        this.workspaceAccessService = workspaceAccessService;
        this.iiifSettingsService = iiifSettingsService;
    }

    public boolean allowsLinking(String workspaceId) {
        return iiifSettingsService.isLinkedImagesEnabled()
                && workspaceQueryService.findWorkspaceById(workspaceId)
                .map(AbstractWorkspace::isAllowLinkedRemoteImages)
                .orElse(false);
    }

    public boolean allowsLinking(String workspaceId, String... urls) {
        if (!allowsLinking(workspaceId)) {
            return false;
        }
        for (String url : urls) {
            if (url == null) {
                continue;
            }
            String host;
            try {
                host = URI.create(url).getHost();
            } catch (IllegalArgumentException e) {
                return false;
            }
            if (host == null || !iiifSettingsService.isLinkedImageHostAllowed(host.toLowerCase(Locale.ROOT))) {
                return false;
            }
        }
        return true;
    }

    @Transactional
    public boolean setAllowLinkedRemoteImages(String workspaceId, boolean enabled, String userId) {
        AbstractWorkspace workspace = workspaceQueryService.findWorkspaceById(workspaceId)
                .orElseThrow(() -> new ResourceNotFoundException("Workspace", workspaceId));
        workspaceAccessService.requireAdminAccess(workspaceId, userId);
        workspace.setAllowLinkedRemoteImages(enabled);
        return enabled;
    }
}
