package de.uniwue.zpd.dachs.larex.backend.dto;

public class AuthorizationCapabilitiesDto {

    public record WorkspaceCapabilities(
            boolean canAdminWorkspace,
            boolean canManageMembers,
            boolean canEditWorkspace,
            boolean canEditWorkspaceTextIndexDefaults,
            boolean canManageProjects,
            boolean canManageTasks,
            boolean canManageToolkit,
            boolean canSetPresets,
            boolean canReviewPages,
            boolean canEditPageName,
            boolean canEditPageDescription,
            boolean canEditPageTags,
            boolean linkedRemoteImagesAvailable,
            boolean linkedRemoteImagesEnabled,
            boolean canLinkRemoteImages
    ) {}

    public record ProjectCapabilities(
            boolean canEdit,
            boolean canShare,
            boolean canDelete,
            boolean canDeletePages,
            boolean canUpload,
            boolean canExportPackage,
            boolean canExecuteActions,
            boolean canManageActions,
            boolean canChangePageState,
            boolean canReviewPages,
            boolean canEditPageName,
            boolean canEditPageDescription,
            boolean canEditPageTags
    ) {}

    public record PageMetadataPermissions(
            boolean canEditName,
            boolean canEditDescription,
            boolean canEditTags
    ) {}

    public record DatasetCapabilities(
            boolean canEdit,
            boolean canDelete,
            boolean canManageItems,
            boolean canGenerateSplit,
            boolean canExportPackage
    ) {}

    public record TaskCapabilities(
            boolean canEdit,
            boolean canDelete,
            boolean canAssignOthers,
            boolean canPause,
            boolean canArchive,
            boolean canComment
    ) {}

    public record ResourceCapabilities(
            boolean canEdit,
            boolean canShare,
            boolean canDelete
    ) {}
}
