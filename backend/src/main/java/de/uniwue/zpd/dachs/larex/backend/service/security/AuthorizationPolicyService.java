package de.uniwue.zpd.dachs.larex.backend.service.security;

import de.uniwue.zpd.dachs.larex.backend.config.security.GlobalAdminService;
import de.uniwue.zpd.dachs.larex.backend.dto.AuthorizationCapabilitiesDto;
import de.uniwue.zpd.dachs.larex.backend.entity.Project;
import de.uniwue.zpd.dachs.larex.backend.entity.Task;
import de.uniwue.zpd.dachs.larex.backend.entity.WorkspaceMember;
import de.uniwue.zpd.dachs.larex.backend.entity.workspace.AbstractWorkspace;
import de.uniwue.zpd.dachs.larex.backend.repository.workspace.WorkspaceMemberRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.workspace.WorkspaceQueryService;
import de.uniwue.zpd.dachs.larex.backend.service.admin.IiifSettingsService;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
public class AuthorizationPolicyService {

    private final WorkspaceQueryService workspaceQueryService;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final GlobalAdminService globalAdminService;
    private final IiifSettingsService iiifSettingsService;

    public AuthorizationPolicyService(WorkspaceQueryService workspaceQueryService,
                                      WorkspaceMemberRepository workspaceMemberRepository,
                                      GlobalAdminService globalAdminService,
                                      IiifSettingsService iiifSettingsService) {
        this.workspaceQueryService = workspaceQueryService;
        this.workspaceMemberRepository = workspaceMemberRepository;
        this.globalAdminService = globalAdminService;
        this.iiifSettingsService = iiifSettingsService;
    }

    public boolean isGlobalAdmin() {
        return globalAdminService.isGlobalAdmin();
    }

    public boolean isGlobalCurator() {
        return globalAdminService.isGlobalCurator();
    }

    public boolean canCreateTeamWorkspace() {
        return globalAdminService.canCreateWorkspaces();
    }

    public boolean canAccessWorkspace(String workspaceId, String userId) {
        if (globalAdminService.isGlobalAdmin()) {
            return true;
        }

        Optional<AbstractWorkspace> workspaceOpt = resolveWorkspace(workspaceId);
        if (workspaceOpt.isEmpty()) {
            return false;
        }

        AbstractWorkspace workspace = workspaceOpt.get();
        if (isWorkspaceOwner(workspace, userId)) {
            return workspace.getOwnerUserId().equals(userId);
        }

        return resolveAcceptedMembership(workspaceId, userId).isPresent();
    }

    /**
     * Owner-level workspace administration (delete workspace, owner-governed metadata).
     */
    public boolean canAdminWorkspace(String workspaceId, String userId) {
        if (globalAdminService.isGlobalAdmin()) {
            return true;
        }

        Optional<AbstractWorkspace> workspaceOpt = resolveWorkspace(workspaceId);
        if (workspaceOpt.isEmpty()) {
            return false;
        }

        AbstractWorkspace workspace = workspaceOpt.get();
        return isWorkspaceOwner(workspace, userId);
    }

    /**
     * Owner + Curator operational access for workspace-scoped mutations.
     */
    public boolean canManageWorkspaceOperations(String workspaceId, String userId) {
        if (globalAdminService.isGlobalAdmin()) {
            return true;
        }

        Optional<AbstractWorkspace> workspaceOpt = resolveWorkspace(workspaceId);
        if (workspaceOpt.isEmpty()) {
            return false;
        }

        AbstractWorkspace workspace = workspaceOpt.get();
        if (isWorkspaceOwner(workspace, userId)) {
            return true;
        }

        return resolveAcceptedMembership(workspaceId, userId)
                .map(member -> member.getRole().isCuratorLike())
                .orElse(false);
    }

    public boolean canManageMembers(String workspaceId, String userId) {
        return canManageWorkspaceOperations(workspaceId, userId);
    }

    public boolean canEditWorkspace(String workspaceId, String userId) {
        return canAdminWorkspace(workspaceId, userId);
    }

    public boolean canEditWorkspaceTextIndexDefaults(String workspaceId, String userId) {
        return canSetPresets(workspaceId, userId);
    }

    public boolean canManageProjects(String workspaceId, String userId) {
        return canManageWorkspaceOperations(workspaceId, userId);
    }

    /**
     * Release/share management is intentionally restricted to owner, curator-like members, and global admins.
     * Keep this separate from broader project-management semantics.
     */
    public boolean canManageProjectReleasesAndShares(String workspaceId, String userId) {
        return canManageWorkspaceOperations(workspaceId, userId);
    }

    public boolean canManageTasks(String workspaceId, String userId) {
        return canManageWorkspaceOperations(workspaceId, userId);
    }

    public boolean canReviewPages(String workspaceId, String userId) {
        return canManageWorkspaceOperations(workspaceId, userId);
    }

    public boolean canManageToolkit(String workspaceId, String userId) {
        return canManageWorkspaceOperations(workspaceId, userId);
    }

    public boolean canSetPresets(String workspaceId, String userId) {
        return canManageWorkspaceOperations(workspaceId, userId);
    }

    /**
     * Resolve which page metadata fields a user may edit in a workspace.
     * Curator-like members (and owners/global admins) can edit everything;
     * editors can only edit the fields explicitly enabled on the workspace.
     */
    public AuthorizationCapabilitiesDto.PageMetadataPermissions resolvePageMetadataPermissions(String workspaceId, String userId) {
        boolean manage = canManageProjects(workspaceId, userId);
        Optional<AbstractWorkspace> workspaceOpt = resolveWorkspace(workspaceId);
        boolean canEditName = manage || workspaceOpt.map(AbstractWorkspace::isAllowEditorsToEditPageName).orElse(false);
        boolean canEditDescription = manage || workspaceOpt.map(AbstractWorkspace::isAllowEditorsToEditPageDescription).orElse(false);
        boolean canEditTags = manage || workspaceOpt.map(AbstractWorkspace::isAllowEditorsToEditPageTags).orElse(false);
        return new AuthorizationCapabilitiesDto.PageMetadataPermissions(canEditName, canEditDescription, canEditTags);
    }

    public AuthorizationCapabilitiesDto.WorkspaceCapabilities resolveWorkspaceCapabilities(String workspaceId, String userId) {
        boolean canAccessWorkspace = canAccessWorkspace(workspaceId, userId);
        boolean canAdminWorkspace = canAdminWorkspace(workspaceId, userId);
        boolean canManageMembers = canManageMembers(workspaceId, userId);
        boolean canEditWorkspace = canEditWorkspace(workspaceId, userId);
        boolean canEditWorkspaceTextIndexDefaults = canEditWorkspaceTextIndexDefaults(workspaceId, userId);
        boolean canManageProjects = canManageProjects(workspaceId, userId);
        boolean canManageTasks = canManageTasks(workspaceId, userId);
        boolean canManageToolkit = canManageToolkit(workspaceId, userId);
        boolean canSetPresets = canSetPresets(workspaceId, userId);
        boolean canReviewPages = canReviewPages(workspaceId, userId);
        AuthorizationCapabilitiesDto.PageMetadataPermissions metadata = resolvePageMetadataPermissions(workspaceId, userId);
        boolean linkedAvailable = iiifSettingsService.isLinkedImagesEnabled();
        boolean linkedEnabled = resolveWorkspace(workspaceId).map(AbstractWorkspace::isAllowLinkedRemoteImages).orElse(true);

        return new AuthorizationCapabilitiesDto.WorkspaceCapabilities(
                canAdminWorkspace,
                canManageMembers,
                canEditWorkspace,
                canEditWorkspaceTextIndexDefaults,
                canManageProjects,
                canManageTasks,
                canManageToolkit,
                canSetPresets,
                canReviewPages,
                metadata.canEditName(),
                metadata.canEditDescription(),
                metadata.canEditTags(),
                linkedAvailable,
                linkedEnabled,
                linkedAvailable && linkedEnabled && canManageProjects
        );
    }

    public boolean canLinkRemoteImages(String workspaceId, String userId) {
        return iiifSettingsService.isLinkedImagesEnabled()
                && resolveWorkspace(workspaceId).map(AbstractWorkspace::isAllowLinkedRemoteImages).orElse(true)
                && canManageProjects(workspaceId, userId);
    }

    public AuthorizationCapabilitiesDto.ProjectCapabilities resolveProjectCapabilities(Project project, String userId) {
        String workspaceId = project.getLibrary().getWorkspaceId();
        boolean canAccessWorkspace = canAccessWorkspace(workspaceId, userId);
        boolean canManageProjects = canManageProjects(workspaceId, userId);
        boolean canManageReleasesAndShares = canManageProjectReleasesAndShares(workspaceId, userId);
        boolean unlocked = !project.isLocked();

        boolean canEdit = canManageProjects && unlocked;
        boolean canShare = canManageReleasesAndShares && unlocked;
        boolean canDelete = canManageProjects && unlocked;
        boolean canDeletePages = canManageProjects && unlocked;
        boolean canUpload = canManageProjects && unlocked;
        boolean canExportPackage = canAccessWorkspace;
        boolean canExecuteActions = canAccessWorkspace && unlocked;
        boolean canManageActions = canManageProjects;
        boolean canChangePageState = canAccessWorkspace && unlocked;
        boolean canReviewPages = canReviewPages(workspaceId, userId) && unlocked;
        AuthorizationCapabilitiesDto.PageMetadataPermissions metadata = resolvePageMetadataPermissions(workspaceId, userId);

        return new AuthorizationCapabilitiesDto.ProjectCapabilities(
                canEdit,
                canShare,
                canDelete,
                canDeletePages,
                canUpload,
                canExportPackage,
                canExecuteActions,
                canManageActions,
                canChangePageState,
                canReviewPages,
                unlocked && metadata.canEditName(),
                unlocked && metadata.canEditDescription(),
                unlocked && metadata.canEditTags()
        );
    }

    public AuthorizationCapabilitiesDto.DatasetCapabilities resolveDatasetCapabilities(String workspaceId, String userId) {
        boolean canAccessWorkspace = canAccessWorkspace(workspaceId, userId);
        boolean canManageProjects = canManageProjects(workspaceId, userId);

        return new AuthorizationCapabilitiesDto.DatasetCapabilities(
                canManageProjects,
                canManageProjects,
                canManageProjects,
                canManageProjects,
                canAccessWorkspace
        );
    }

    public AuthorizationCapabilitiesDto.TaskCapabilities resolveTaskCapabilities(Task task, String userId) {
        return taskCapabilityResolver(userId).apply(task);
    }

    public java.util.function.Function<Task, AuthorizationCapabilitiesDto.TaskCapabilities> taskCapabilityResolver(String userId) {
        java.util.Map<String, boolean[]> rightsByWorkspace = new java.util.HashMap<>();
        return task -> {
            boolean[] rights = rightsByWorkspace.computeIfAbsent(task.getWorkspaceId(), workspaceId -> {
                boolean canAccess = canAccessWorkspace(workspaceId, userId);
                return new boolean[]{canAccess, canAccess && canManageTasks(workspaceId, userId)};
            });
            if (!rights[0]) {
                return new AuthorizationCapabilitiesDto.TaskCapabilities(false, false, false, false, false, false);
            }
            boolean canManageTasks = rights[1];
            return new AuthorizationCapabilitiesDto.TaskCapabilities(
                    canManageTasks,
                    canManageTasks,
                    canManageTasks,
                    canManageTasks,
                    canManageTasks,
                    canManageTasks || isTaskAssignee(task, userId)
            );
        };
    }

    public boolean canCommentOnTask(Task task, String userId) {
        return canAccessWorkspace(task.getWorkspaceId(), userId)
                && (canManageTasks(task.getWorkspaceId(), userId) || isTaskAssignee(task, userId));
    }

    private static boolean isTaskAssignee(Task task, String userId) {
        return task.getAssignedUserIds() != null && task.getAssignedUserIds().contains(userId);
    }

    public AuthorizationCapabilitiesDto.ResourceCapabilities resolveWorkspaceResourceCapabilities(String workspaceId, String userId) {
        boolean canEdit = canManageToolkit(workspaceId, userId);
        boolean canShare = canEdit;
        boolean canDelete = canEdit;
        return new AuthorizationCapabilitiesDto.ResourceCapabilities(canEdit, canShare, canDelete);
    }

    private Optional<AbstractWorkspace> resolveWorkspace(String workspaceId) {
        return workspaceQueryService.findWorkspaceById(workspaceId);
    }

    private Optional<WorkspaceMember> resolveAcceptedMembership(String workspaceId, String userId) {
        return workspaceMemberRepository.findByWorkspaceIdAndUserId(workspaceId, userId)
                .filter(member -> member.getInvitationStatus() == WorkspaceMember.InvitationStatus.ACCEPTED);
    }

    private boolean isWorkspaceOwner(AbstractWorkspace workspace, String userId) {
        return workspace != null
                && workspace.getOwnerUserId() != null
                && workspace.getOwnerUserId().equals(userId);
    }
}
