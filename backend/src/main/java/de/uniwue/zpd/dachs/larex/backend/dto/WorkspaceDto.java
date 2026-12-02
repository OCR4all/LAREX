package de.uniwue.zpd.dachs.larex.backend.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public class WorkspaceDto {

    public enum ProjectDefaultPropagationScope {
        FUTURE_ONLY,
        UNSET_ONLY,
        ALL
    }

    public enum ProjectDefaultKey {
        CODEC,
        LABEL_SET,
        DICTIONARY,
        TAG_SET,
        NORMALIZATION_PROFILE,
        VALIDATION_RULESET,
        TEXT_INDICES,
        REVIEW_REQUIRED
    }

    public record LinkedRemoteImagesRequest(boolean enabled) {}

    public record ProjectDefaultsImpact(
            int affectedProjects,
            int skippedLockedProjects
    ) {}

    public record ProjectDefaultsProposal(
            String codecId,
            String labelSetId,
            String dictionaryId,
            String tagSetId,
            String normalizationProfileId,
            String validationRulesetId,
            Integer defaultGtIndex,
            List<Integer> defaultRecognitionIndices,
            Boolean defaultReviewRequired
    ) {}

    public record ProjectDefaultsPreviewResponse(
            List<ProjectDefaultKey> changedDefaults,
            ProjectDefaultsImpact unsetOnly,
            ProjectDefaultsImpact all
    ) {}

    public record ProjectDefaultsPropagationResult(
            ProjectDefaultPropagationScope scope,
            int updatedProjects,
            int skippedLockedProjects
    ) {}

    /**
     * Base response DTO using polymorphic serialization
     */
    @JsonTypeInfo(
            use = JsonTypeInfo.Id.NAME,
            include = JsonTypeInfo.As.PROPERTY,
            property = "type"
    )
    @JsonSubTypes({
            @JsonSubTypes.Type(value = PersonalWorkspaceResponse.class, name = "personal"),
            @JsonSubTypes.Type(value = TeamWorkspaceResponse.class, name = "team")
    })
    public abstract static class Response {
        private final String id;
        private final String name;
        private final String description;
        private final String avatar;
        private final LocalDateTime created;
        private final LocalDateTime updated;
        private final boolean isPersonal;
        private final String ownerUserId;
        private final String codecId;
        private final String labelSetId;
        private final String dictionaryId;
        private final String tagSetId;
        private final String normalizationProfileId;
        private final String validationRulesetId;
        private final Integer defaultGtIndex;
        private final List<Integer> defaultRecognitionIndices;
        private final boolean allowEditorsToEditPageName;
        private final boolean allowEditorsToEditPageDescription;
        private final boolean allowEditorsToEditPageTags;
        private final boolean defaultReviewRequired;
        private final boolean recordPageXmlAuthors;
        private final boolean pageXmlCreatorFromUser;
        private final AuthorizationCapabilitiesDto.WorkspaceCapabilities capabilities;
        private final ProjectDefaultsPropagationResult projectDefaultsPropagation;

        protected Response(String id, String name, String description, String avatar,
                          LocalDateTime created, LocalDateTime updated, boolean isPersonal,
                          String ownerUserId, String codecId, String labelSetId, String dictionaryId, String tagSetId,
                          String normalizationProfileId, String validationRulesetId,
                          Integer defaultGtIndex, List<Integer> defaultRecognitionIndices,
                          boolean allowEditorsToEditPageName, boolean allowEditorsToEditPageDescription, boolean allowEditorsToEditPageTags,
                          boolean defaultReviewRequired,
                          boolean recordPageXmlAuthors, boolean pageXmlCreatorFromUser,
                          AuthorizationCapabilitiesDto.WorkspaceCapabilities capabilities,
                          ProjectDefaultsPropagationResult projectDefaultsPropagation) {
            this.id = id;
            this.name = name;
            this.description = description;
            this.avatar = avatar;
            this.created = created;
            this.updated = updated;
            this.isPersonal = isPersonal;
            this.ownerUserId = ownerUserId;
            this.codecId = codecId;
            this.labelSetId = labelSetId;
            this.dictionaryId = dictionaryId;
            this.tagSetId = tagSetId;
            this.normalizationProfileId = normalizationProfileId;
            this.validationRulesetId = validationRulesetId;
            this.defaultGtIndex = defaultGtIndex;
            this.defaultRecognitionIndices = defaultRecognitionIndices;
            this.allowEditorsToEditPageName = allowEditorsToEditPageName;
            this.allowEditorsToEditPageDescription = allowEditorsToEditPageDescription;
            this.allowEditorsToEditPageTags = allowEditorsToEditPageTags;
            this.defaultReviewRequired = defaultReviewRequired;
            this.recordPageXmlAuthors = recordPageXmlAuthors;
            this.pageXmlCreatorFromUser = pageXmlCreatorFromUser;
            this.capabilities = capabilities;
            this.projectDefaultsPropagation = projectDefaultsPropagation;
        }

        public String getId() { return id; }
        public String getName() { return name; }
        public String getDescription() { return description; }
        public String getAvatar() { return avatar; }
        public LocalDateTime getCreated() { return created; }
        public LocalDateTime getUpdated() { return updated; }
        @JsonProperty("isPersonal")
        public boolean isPersonal() { return isPersonal; }
        public String getOwnerUserId() { return ownerUserId; }
        public String getCodecId() { return codecId; }
        public String getLabelSetId() { return labelSetId; }
        public String getDictionaryId() { return dictionaryId; }
        public String getTagSetId() { return tagSetId; }
        public String getNormalizationProfileId() { return normalizationProfileId; }
        public String getValidationRulesetId() { return validationRulesetId; }
        public Integer getDefaultGtIndex() { return defaultGtIndex; }
        public List<Integer> getDefaultRecognitionIndices() { return defaultRecognitionIndices; }
        public boolean isAllowEditorsToEditPageName() { return allowEditorsToEditPageName; }
        public boolean isAllowEditorsToEditPageDescription() { return allowEditorsToEditPageDescription; }
        public boolean isAllowEditorsToEditPageTags() { return allowEditorsToEditPageTags; }
        public boolean isDefaultReviewRequired() { return defaultReviewRequired; }
        public boolean isRecordPageXmlAuthors() { return recordPageXmlAuthors; }
        public boolean isPageXmlCreatorFromUser() { return pageXmlCreatorFromUser; }
        public AuthorizationCapabilitiesDto.WorkspaceCapabilities getCapabilities() { return capabilities; }
        public ProjectDefaultsPropagationResult getProjectDefaultsPropagation() { return projectDefaultsPropagation; }
    }

    public static class PersonalWorkspaceResponse extends Response {
        public PersonalWorkspaceResponse(String id, String description, String avatar,
                                       LocalDateTime created, LocalDateTime updated,
                                       String ownerUserId, String codecId, String labelSetId, String dictionaryId, String tagSetId,
                                       String normalizationProfileId, String validationRulesetId,
                                       Integer defaultGtIndex, List<Integer> defaultRecognitionIndices,
                                       boolean allowEditorsToEditPageName, boolean allowEditorsToEditPageDescription, boolean allowEditorsToEditPageTags,
                                       boolean defaultReviewRequired,
                                       boolean recordPageXmlAuthors, boolean pageXmlCreatorFromUser,
                                       AuthorizationCapabilitiesDto.WorkspaceCapabilities capabilities,
                                       ProjectDefaultsPropagationResult projectDefaultsPropagation) {
            super(id, "Personal Workspace", description, avatar, created, updated, true, ownerUserId, codecId, labelSetId, dictionaryId, tagSetId,
                    normalizationProfileId, validationRulesetId,
                    defaultGtIndex, defaultRecognitionIndices,
                    allowEditorsToEditPageName, allowEditorsToEditPageDescription, allowEditorsToEditPageTags,
                    defaultReviewRequired,
                    recordPageXmlAuthors, pageXmlCreatorFromUser,
                    capabilities, projectDefaultsPropagation);
        }
    }

    public static class TeamWorkspaceResponse extends Response {
        public TeamWorkspaceResponse(String id, String name, String description, String avatar,
                                   LocalDateTime created, LocalDateTime updated,
                                   String ownerUserId, String codecId, String labelSetId, String dictionaryId, String tagSetId,
                                   String normalizationProfileId, String validationRulesetId,
                                   Integer defaultGtIndex, List<Integer> defaultRecognitionIndices,
                                   boolean allowEditorsToEditPageName, boolean allowEditorsToEditPageDescription, boolean allowEditorsToEditPageTags,
                                   boolean defaultReviewRequired,
                                   boolean recordPageXmlAuthors, boolean pageXmlCreatorFromUser,
                                   AuthorizationCapabilitiesDto.WorkspaceCapabilities capabilities,
                                   ProjectDefaultsPropagationResult projectDefaultsPropagation) {
            super(id, name, description, avatar, created, updated, false, ownerUserId, codecId, labelSetId, dictionaryId, tagSetId,
                    normalizationProfileId, validationRulesetId,
                    defaultGtIndex, defaultRecognitionIndices,
                    allowEditorsToEditPageName, allowEditorsToEditPageDescription, allowEditorsToEditPageTags,
                    defaultReviewRequired,
                    recordPageXmlAuthors, pageXmlCreatorFromUser,
                    capabilities, projectDefaultsPropagation);
        }
    }

    // Request DTOs - backward compatible with existing API
    public record CreateRequest(
            @NotBlank(message = "Name is required")
            @Size(max = 255, message = "Name must not exceed 255 characters")
            String name,
            @Size(max = 1000, message = "Description must not exceed 1000 characters")
            String description
    ) {}

    // New separate request DTOs for clarity
    public record CreateTeamWorkspaceRequest(
            @NotBlank(message = "Name is required")
            @Size(max = 255, message = "Name must not exceed 255 characters")
            String name,
            @Size(max = 1000, message = "Description must not exceed 1000 characters")
            String description,
            List<InviteRequest> initialInvites,
            @PositiveOrZero(message = "Quota limit must not be negative")
            Long quotaLimitBytes
    ) {}

    public record UpdateRequest(
            @NotBlank(message = "Name is required")
            @Size(max = 255, message = "Name must not exceed 255 characters")
            String name,
            @Size(max = 1000, message = "Description must not exceed 1000 characters")
            String description,
            String avatar,
            String codecId,
            String labelSetId,
            String dictionaryId,
            String tagSetId,
            String normalizationProfileId,
            String validationRulesetId,
            Integer defaultGtIndex,
            List<Integer> defaultRecognitionIndices
    ) {}

    public record UpdateTeamWorkspaceRequest(
            @NotBlank(message = "Name is required")
            @Size(max = 255, message = "Name must not exceed 255 characters")
            String name,
            @Size(max = 1000, message = "Description must not exceed 1000 characters")
            String description,
            String avatar,
            String codecId,
            String labelSetId,
            String dictionaryId,
            String tagSetId,
            String normalizationProfileId,
            String validationRulesetId,
            Integer defaultGtIndex,
            List<Integer> defaultRecognitionIndices,
            ProjectDefaultPropagationScope projectDefaultPropagationScope,
            Boolean allowEditorsToEditPageName,
            Boolean allowEditorsToEditPageDescription,
            Boolean allowEditorsToEditPageTags,
            Boolean defaultReviewRequired,
            Boolean recordPageXmlAuthors,
            Boolean pageXmlCreatorFromUser
    ) {}

    public record UpdatePersonalWorkspaceRequest(
            @Size(max = 1000, message = "Description must not exceed 1000 characters")
            String description,
            String avatar,
            String codecId,
            String labelSetId,
            String dictionaryId,
            String tagSetId,
            String normalizationProfileId,
            String validationRulesetId,
            Integer defaultGtIndex,
            List<Integer> defaultRecognitionIndices,
            ProjectDefaultPropagationScope projectDefaultPropagationScope,
            Boolean allowEditorsToEditPageName,
            Boolean allowEditorsToEditPageDescription,
            Boolean allowEditorsToEditPageTags,
            Boolean defaultReviewRequired,
            Boolean recordPageXmlAuthors,
            Boolean pageXmlCreatorFromUser
    ) {}

    // Invitation DTOs (only for team workspaces)
    public record InviteRequest(
            @NotBlank(message = "User ID is required")
            String userId,
            @NotBlank(message = "Role is required")
            String role
    ) {}

    public record UpdateMemberRoleRequest(
            @NotBlank(message = "Role is required")
            String role
    ) {}

    public record TransferOwnerRequest(
            @NotBlank(message = "User ID is required")
            String userId
    ) {}

    public record InvitationResponse(
            String id,
            String workspaceId,
            String workspaceName,
            String role,
            java.time.LocalDateTime invitedAt
    ) {}
}
