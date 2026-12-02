package de.uniwue.zpd.dachs.larex.backend;

import de.uniwue.zpd.dachs.larex.backend.dto.AdminUserDto;
import de.uniwue.zpd.dachs.larex.backend.repository.user.UserLoginRepository;
import de.uniwue.zpd.dachs.larex.backend.dto.AdminUserIdentitySource;
import de.uniwue.zpd.dachs.larex.backend.dto.AdminUserOnboardingState;
import de.uniwue.zpd.dachs.larex.backend.dto.AdminUserPageDto;
import de.uniwue.zpd.dachs.larex.backend.dto.AdminUserStatusFilter;
import de.uniwue.zpd.dachs.larex.backend.dto.AdminUserSort;
import de.uniwue.zpd.dachs.larex.backend.dto.AdminGlobalRolesDto;
import de.uniwue.zpd.dachs.larex.backend.dto.IiifSettingsDto;
import de.uniwue.zpd.dachs.larex.backend.dto.AvatarSettingsDto;
import de.uniwue.zpd.dachs.larex.backend.dto.AvatarStyle;
import de.uniwue.zpd.dachs.larex.backend.dto.StorageCleanupDto;
import de.uniwue.zpd.dachs.larex.backend.dto.action.ActionOutputDto;
import de.uniwue.zpd.dachs.larex.backend.exception.AdminUserErrorCode;
import de.uniwue.zpd.dachs.larex.backend.exception.AdminUserManagementException;
import de.uniwue.zpd.dachs.larex.backend.service.admin.AdminService;
import de.uniwue.zpd.dachs.larex.backend.service.admin.IiifSettingsService;
import de.uniwue.zpd.dachs.larex.backend.service.admin.AvatarSettingsService;
import de.uniwue.zpd.dachs.larex.backend.service.action.ActionOutputService;
import de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterIndexService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AdminControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AdminService adminService;

    @MockitoBean
    private PageFilterIndexService pageFilterIndexService;

    @MockitoBean
    private IiifSettingsService iiifSettingsService;

    @MockitoBean
    private AvatarSettingsService avatarSettingsService;

    @MockitoBean
    private ActionOutputService actionOutputService;

    @Autowired
    private UserLoginRepository userLoginRepository;

    @Test
    void login_requiresAuthentication() throws Exception {
        mockMvc.perform(post("/profile/login"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void login_recordsOnlyTheAuthenticatedUser() throws Exception {
        mockMvc.perform(post("/profile/login")
                        .with(jwt()
                                .jwt(jwt -> jwt.subject("login-authenticated-user")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"other-user\",\"lastLoginAt\":\"2099-01-01T00:00:00Z\"}"))
                .andExpect(status().isNoContent());
        assertTrue(userLoginRepository.findById("login-authenticated-user").isPresent());
        assertTrue(userLoginRepository.findById("other-user").isEmpty());
    }

    @Test
    void outputs_requiresAuthentication() throws Exception {
        mockMvc.perform(get("/admin/outputs"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(roles = "USER")
    void outputs_forbiddenForNonAdmin() throws Exception {
        mockMvc.perform(get("/admin/outputs"))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/admin/outputs/output-1"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void outputs_areAvailableToAdmin() throws Exception {
        when(actionOutputService.listAdminOutputs(1, 25, "created", "desc"))
                .thenReturn(new ActionOutputDto.AdminOutputPageResponse(
                        List.of(new ActionOutputDto.AdminOutputResponse(
                                "output-1", "workspace-1", "project-1", "Project", null, null, "run-1", "definition-1",
                                "processor", "Processor", "user-1", 2, 2048, null, null,
                                LocalDateTime.of(2026, 7, 18, 12, 0), LocalDateTime.of(2026, 7, 18, 12, 0),
                                LocalDateTime.of(2026, 7, 18, 12, 0)
                        )),
                        1, 25, 1, 1
                ));
        when(actionOutputService.deleteAdminOutput("output-1"))
                .thenReturn(new StorageCleanupDto.CleanupResponse(1, 0, 2048, "2.0 KB", List.of()));
        when(actionOutputService.deleteAdminOutputsOlderThan(30, null))
                .thenReturn(new StorageCleanupDto.CleanupResponse(0, 0, 0, "0 B", List.of()));
        when(actionOutputService.listAdminOutputsOlderThan(30))
                .thenReturn(List.of(new ActionOutputDto.AdminOutputResponse(
                        "output-1", "workspace-1", "project-1", "Project", null, null, "run-1", "definition-1",
                        "processor", "Processor", "user-1", 2, 2048, null, null,
                        LocalDateTime.of(2026, 7, 18, 12, 0), LocalDateTime.of(2026, 7, 18, 12, 0),
                        LocalDateTime.of(2026, 7, 18, 12, 0)
                )));
        when(actionOutputService.deleteAdminOutputsOlderThan(30, List.of("output-1")))
                .thenReturn(new StorageCleanupDto.CleanupResponse(1, 0, 2048, "2.0 KB", List.of()));

        mockMvc.perform(get("/admin/outputs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outputs[0].id").value("output-1"))
                .andExpect(jsonPath("$.outputs[0].totalSizeBytes").value(2048));

        mockMvc.perform(delete("/admin/outputs/output-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedCount").value(1));

        mockMvc.perform(post("/admin/outputs/cleanup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"olderThanDays\":30}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedCount").value(0));

        mockMvc.perform(get("/admin/outputs/cleanup-preview").param("olderThanDays", "30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("output-1"));

        mockMvc.perform(post("/admin/outputs/cleanup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"olderThanDays\":30,\"outputIds\":[\"output-1\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedCount").value(1));

        verify(actionOutputService).deleteAdminOutputsOlderThan(30, null);
        verify(actionOutputService).deleteAdminOutputsOlderThan(30, List.of("output-1"));
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void outputs_rejectsInvalidCleanupAge() throws Exception {
        mockMvc.perform(post("/admin/outputs/cleanup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"olderThanDays\":0}"))
                .andExpect(status().isBadRequest());

        verify(actionOutputService, never()).deleteAdminOutputsOlderThan(any(Integer.class), any());
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void outputs_rejectsInvalidPagination() throws Exception {
        mockMvc.perform(get("/admin/outputs").param("size", "101"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/admin/outputs").param("page", "0"))
                .andExpect(status().isBadRequest());

        verify(actionOutputService, never()).listAdminOutputs(any(Integer.class), any(Integer.class), any(), any());
    }

    @Test
    void avatarSettings_requiresAuthentication() throws Exception {
        mockMvc.perform(get("/avatar-settings"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(roles = "USER")
    void avatarSettings_areReadableByAuthenticatedUsers() throws Exception {
        when(avatarSettingsService.getPublicSettings())
                .thenReturn(new AvatarSettingsDto.PublicResponse(AvatarStyle.GRADIENT));

        mockMvc.perform(get("/avatar-settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultStyle").value("GRADIENT"));
    }

    @Test
    @WithMockUser(roles = "USER")
    void avatarSettings_forbiddenForNonAdmin() throws Exception {
        mockMvc.perform(get("/admin/settings/avatar"))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/admin/settings/avatar")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "defaultStyle": "IDENTICON"
                                }
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "admin-1", roles = "GLOBAL_ADMIN")
    void avatarSettings_canBeReadAndUpdatedByAdmin() throws Exception {
        AvatarSettingsDto.AdminResponse response = new AvatarSettingsDto.AdminResponse(
                AvatarStyle.IDENTICON,
                LocalDateTime.of(2026, 7, 18, 12, 0),
                "admin-1"
        );
        when(avatarSettingsService.getAdminSettings()).thenReturn(response);
        when(avatarSettingsService.updateSettings(AvatarStyle.IDENTICON, "admin-1")).thenReturn(response);

        mockMvc.perform(get("/admin/settings/avatar"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultStyle").value("IDENTICON"));

        mockMvc.perform(put("/admin/settings/avatar")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "defaultStyle": "IDENTICON"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updatedByUserId").value("admin-1"));

        verify(avatarSettingsService).updateSettings(AvatarStyle.IDENTICON, "admin-1");
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void avatarSettings_rejectsUnknownStyle() throws Exception {
        mockMvc.perform(put("/admin/settings/avatar")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "defaultStyle": "UNKNOWN"
                                }
                                """))
                .andExpect(status().isBadRequest());

        verify(avatarSettingsService, never()).updateSettings(any(), any());
    }

    @Test
    @WithMockUser(roles = "USER")
    void iiifSettings_forbiddenForNonAdmin() throws Exception {
        mockMvc.perform(get("/admin/settings/iiif"))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/admin/settings/iiif")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "downloadMinIntervalMs": 25
                                }
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "admin-1", roles = "GLOBAL_ADMIN")
    void iiifSettings_canBeReadAndUpdatedByAdmin() throws Exception {
        IiifSettingsDto.Response response = new IiifSettingsDto.Response(
                100,
                25,
                25,
                false,
                java.util.List.of(),
                LocalDateTime.of(2026, 7, 6, 12, 0),
                "admin-1"
        );
        when(iiifSettingsService.getSettings()).thenReturn(response);
        when(iiifSettingsService.updateSettings(25, "admin-1")).thenReturn(response);

        mockMvc.perform(get("/admin/settings/iiif"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deploymentDefaultDownloadMinIntervalMs").value(100))
                .andExpect(jsonPath("$.overrideDownloadMinIntervalMs").value(25))
                .andExpect(jsonPath("$.effectiveDownloadMinIntervalMs").value(25));

        mockMvc.perform(put("/admin/settings/iiif")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "downloadMinIntervalMs": 25
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updatedByUserId").value("admin-1"));

        verify(iiifSettingsService).updateSettings(25, "admin-1");
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void iiifSettings_rejectsOutOfRangeInterval() throws Exception {
        mockMvc.perform(put("/admin/settings/iiif")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "downloadMinIntervalMs": 60001
                                }
                                """))
                .andExpect(status().isBadRequest());

        verify(iiifSettingsService, never()).updateSettings(any(), any());
    }

    @Test
    @WithMockUser(roles = "USER")
    void createUser_forbiddenForNonAdmin() throws Exception {
        mockMvc.perform(post("/admin/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "alice",
                                  "email": "alice@example.org"
                                }
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void createUser_createdForAdmin() throws Exception {
        when(adminService.createUserForAdmin(any(), any(), any())).thenReturn(adminUser(
                "user-1",
                true,
                false,
                false,
                AdminUserIdentitySource.LOCAL,
                AdminUserOnboardingState.PENDING_SETUP
        ));

        mockMvc.perform(post("/admin/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "alice",
                                  "email": "alice@example.org",
                                  "firstName": "Alice",
                                  "lastName": "Admin"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.email").value("alice@example.org"))
                .andExpect(jsonPath("$.serviceAccount").value(false))
                .andExpect(jsonPath("$.externallyManaged").value(false))
                .andExpect(jsonPath("$.identitySource").value("LOCAL"))
                .andExpect(jsonPath("$.onboardingState").value("PENDING_SETUP"));
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void createUser_rejectsUnknownFields() throws Exception {
        mockMvc.perform(post("/admin/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "alice",
                                  "email": "alice@example.org",
                                  "roles": ["GLOBAL_ADMIN"]
                                }
                                """))
                .andExpect(status().isBadRequest());

        verify(adminService, never()).createUserForAdmin(any(), any(), any());
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void createUser_returnsProvisioningDisabledErrorCode() throws Exception {
        when(adminService.createUserForAdmin(any(), any(), any()))
                .thenThrow(new AdminUserManagementException(
                        AdminUserErrorCode.ADMIN_USER_PROVISIONING_DISABLED,
                        "User creation is disabled because this deployment uses LDAP-managed identities."
                ));

        mockMvc.perform(post("/admin/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "alice",
                                  "email": "alice@example.org"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_USER_PROVISIONING_DISABLED"));
    }

    @Test
    @WithMockUser(roles = "USER")
    void disableUser_forbiddenForNonAdmin() throws Exception {
        mockMvc.perform(post("/admin/users/user-1/disable"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "USER")
    void enableUser_forbiddenForNonAdmin() throws Exception {
        mockMvc.perform(post("/admin/users/user-1/enable"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "USER")
    void resendSetup_forbiddenForNonAdmin() throws Exception {
        mockMvc.perform(post("/admin/users/user-1/resend-setup"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void disableUser_allowedForAdmin() throws Exception {
        when(adminService.disableUserForAdmin(any(), any(), eq("user-1")))
                .thenReturn(adminUser("user-1", false, false, false, AdminUserIdentitySource.LOCAL, AdminUserOnboardingState.DISABLED));

        mockMvc.perform(post("/admin/users/user-1/disable"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.onboardingState").value("DISABLED"));
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void disableUser_returnsStructuredErrorCode() throws Exception {
        when(adminService.disableUserForAdmin(any(), any(), eq("user-1")))
                .thenThrow(new AdminUserManagementException(
                        AdminUserErrorCode.ADMIN_USER_SELF_DISABLE_FORBIDDEN,
                        "You cannot disable your own account."
                ));

        mockMvc.perform(post("/admin/users/user-1/disable"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_USER_SELF_DISABLE_FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("You cannot disable your own account."));
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void disableUser_returnsExternallyManagedErrorCode() throws Exception {
        when(adminService.disableUserForAdmin(any(), any(), eq("ldap-1")))
                .thenThrow(new AdminUserManagementException(
                        AdminUserErrorCode.ADMIN_USER_EXTERNALLY_MANAGED,
                        "This user is managed externally through LDAP and cannot be changed here."
                ));

        mockMvc.perform(post("/admin/users/ldap-1/disable"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_USER_EXTERNALLY_MANAGED"));
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void getUsers_forwardsLastLoginFiltersAndRejectsInvalidParameters() throws Exception {
        mockMvc.perform(get("/admin/users")
                        .param("sort", "LAST_LOGIN_ASC")
                        .param("lastLoginBefore", "2026-10-01T00:00:00Z"))
                .andExpect(status().isOk());
        verify(adminService).getUserPageForAdmin(0, 25, null, false, AdminUserStatusFilter.ALL,
                AdminUserSort.LAST_LOGIN_ASC, java.time.Instant.parse("2026-10-01T00:00:00Z"));
        mockMvc.perform(get("/admin/users").param("lastLoginBefore", "invalid"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/admin/users").param("sort", "invalid"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void getUsers_returnsPagedPayloadWithCapabilities() throws Exception {
        when(adminService.getUserPageForAdmin(eq(0), eq(25), any(), anyBoolean(), eq(AdminUserStatusFilter.ALL), eq(AdminUserSort.CREATED_DESC), any()))
                .thenReturn(new AdminUserPageDto(
                        List.of(adminUser("user-1", true, false, false, AdminUserIdentitySource.LOCAL, AdminUserOnboardingState.PENDING_SETUP)),
                        0,
                        25,
                        1,
                        1,
                        false,
                        false
                ));

        mockMvc.perform(get("/admin/users"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(25))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.creationAllowed").value(false))
                .andExpect(jsonPath("$.setupEmailAllowed").value(false))
                .andExpect(jsonPath("$.items[0].username").value("alice"))
                .andExpect(jsonPath("$.items[0].identitySource").value("LOCAL"))
                .andExpect(jsonPath("$.items[0].externallyManaged").value(false))
                .andExpect(jsonPath("$.items[0].onboardingState").value("PENDING_SETUP"));
    }

    @Test
    @WithMockUser(roles = "USER")
    void globalCuratorEndpoints_forbiddenForNonAdmin() throws Exception {
        mockMvc.perform(get("/admin/users/user-1/global-roles"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/admin/users/user-1/global-curator/grant")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "reason": "Needed for workspace operations"
                                }
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/admin/users/user-1/global-curator/revoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "reason": "No longer needed"
                                }
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void getGlobalRoles_allowedForAdmin() throws Exception {
        when(adminService.getGlobalRolesForAdmin("user-1"))
                .thenReturn(new AdminGlobalRolesDto(true, false));

        mockMvc.perform(get("/admin/users/user-1/global-roles"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.globalAdmin").value(true))
                .andExpect(jsonPath("$.globalCurator").value(false));
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void grantGlobalCurator_validatesReason() throws Exception {
        when(adminService.grantGlobalCuratorForAdmin(any(), any(), eq("user-1"), eq("Needed for workspace operations")))
                .thenReturn(new AdminGlobalRolesDto(false, true));

        mockMvc.perform(post("/admin/users/user-1/global-curator/grant")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "reason": "Needed for workspace operations"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.globalAdmin").value(false))
                .andExpect(jsonPath("$.globalCurator").value(true));

        mockMvc.perform(post("/admin/users/user-1/global-curator/grant")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "reason": "   "
                                }
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(roles = "GLOBAL_ADMIN")
    void revokeGlobalCurator_allowedForAdmin() throws Exception {
        when(adminService.revokeGlobalCuratorForAdmin(any(), any(), eq("user-1"), eq("No longer needed")))
                .thenReturn(new AdminGlobalRolesDto(false, false));

        mockMvc.perform(post("/admin/users/user-1/global-curator/revoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "reason": "No longer needed"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.globalAdmin").value(false))
                .andExpect(jsonPath("$.globalCurator").value(false));
    }

    private AdminUserDto adminUser(
            String id,
            boolean enabled,
            boolean emailVerified,
            boolean externallyManaged,
            AdminUserIdentitySource identitySource,
            AdminUserOnboardingState onboardingState) {
        return new AdminUserDto(
                id,
                "alice",
                "alice@example.org",
                "Alice",
                "Admin",
                null,
                enabled,
                emailVerified,
                identitySource == AdminUserIdentitySource.SERVICE_ACCOUNT,
                externallyManaged,
                identitySource,
                onboardingState,
                null,
                null
        );
    }
}
