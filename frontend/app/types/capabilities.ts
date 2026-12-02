export interface WorkspaceCapabilities {
  canAdminWorkspace: boolean
  canManageMembers: boolean
  canEditWorkspace: boolean
  canEditWorkspaceTextIndexDefaults: boolean
  canManageProjects: boolean
  canManageTasks: boolean
  canManageToolkit: boolean
  canSetPresets: boolean
  canReviewPages: boolean
  canEditPageName: boolean
  canEditPageDescription: boolean
  canEditPageTags: boolean
  linkedRemoteImagesAvailable: boolean
  linkedRemoteImagesEnabled: boolean
  canLinkRemoteImages: boolean
}

export interface ProjectCapabilities {
  canEdit: boolean
  canShare: boolean
  canDelete: boolean
  canDeletePages: boolean
  canUpload: boolean
  canExportPackage: boolean
  canExecuteActions: boolean
  canManageActions: boolean
  canChangePageState: boolean
  canReviewPages: boolean
  canEditPageName: boolean
  canEditPageDescription: boolean
  canEditPageTags: boolean
}

export interface DatasetCapabilities {
  canEdit: boolean
  canDelete: boolean
  canManageItems: boolean
  canGenerateSplit: boolean
  canExportPackage: boolean
}

export interface TaskCapabilities {
  canEdit: boolean
  canDelete: boolean
  canAssignOthers: boolean
  canPause: boolean
  canArchive: boolean
  canComment: boolean
}

export interface ResourceCapabilities {
  canEdit: boolean
  canShare: boolean
  canDelete: boolean
}

export type WorkspaceToolkitResourceType
  = | 'CODEC'
    | 'DICTIONARY'
    | 'VIRTUAL_KEYBOARD'
    | 'LABEL_SET'
    | 'TAG_SET'
    | 'NORMALIZATION_PROFILE'
    | 'VALIDATION_RULESET'

export type TransferableResourceType
  = | 'PROJECT'
    | WorkspaceToolkitResourceType

export const DEFAULT_WORKSPACE_CAPABILITIES: WorkspaceCapabilities = {
  canAdminWorkspace: false,
  canManageMembers: false,
  canEditWorkspace: false,
  canEditWorkspaceTextIndexDefaults: false,
  canManageProjects: false,
  canManageTasks: false,
  canManageToolkit: false,
  canSetPresets: false,
  canReviewPages: false,
  canEditPageName: false,
  canEditPageDescription: false,
  canEditPageTags: false,
  linkedRemoteImagesAvailable: false,
  linkedRemoteImagesEnabled: false,
  canLinkRemoteImages: false
}

export const DEFAULT_PROJECT_CAPABILITIES: ProjectCapabilities = {
  canEdit: false,
  canShare: false,
  canDelete: false,
  canDeletePages: false,
  canUpload: false,
  canExportPackage: false,
  canExecuteActions: false,
  canManageActions: false,
  canChangePageState: false,
  canReviewPages: false,
  canEditPageName: false,
  canEditPageDescription: false,
  canEditPageTags: false
}

export const DEFAULT_DATASET_CAPABILITIES: DatasetCapabilities = {
  canEdit: false,
  canDelete: false,
  canManageItems: false,
  canGenerateSplit: false,
  canExportPackage: false
}

export const DEFAULT_TASK_CAPABILITIES: TaskCapabilities = {
  canEdit: false,
  canDelete: false,
  canAssignOthers: false,
  canPause: false,
  canArchive: false,
  canComment: false
}

export const DEFAULT_RESOURCE_CAPABILITIES: ResourceCapabilities = {
  canEdit: false,
  canShare: false,
  canDelete: false
}
