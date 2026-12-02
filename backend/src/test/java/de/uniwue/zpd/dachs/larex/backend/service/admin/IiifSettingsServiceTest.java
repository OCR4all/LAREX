package de.uniwue.zpd.dachs.larex.backend.service.admin;

import de.uniwue.zpd.dachs.larex.backend.config.IiifProperties;
import de.uniwue.zpd.dachs.larex.backend.dto.IiifSettingsDto;
import de.uniwue.zpd.dachs.larex.backend.entity.IiifRuntimeSettings;
import de.uniwue.zpd.dachs.larex.backend.repository.admin.IiifRuntimeSettingsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IiifSettingsServiceTest {

    private IiifRuntimeSettingsRepository repository;
    private IiifSettingsService service;
    private IiifProperties properties;

    @BeforeEach
    void setUp() {
        repository = mock(IiifRuntimeSettingsRepository.class);
        properties = new IiifProperties();
        properties.setDownloadMinIntervalMs(100);
        service = new IiifSettingsService(repository, properties);
    }

    @Test
    void linkedImagesFollowTheAdminToggleAndHostList() {
        when(repository.findById(IiifRuntimeSettings.SINGLETON_ID)).thenReturn(Optional.empty());
        when(repository.save(any(IiifRuntimeSettings.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(service.isLinkedImagesEnabled()).isFalse();

        IiifSettingsDto.Response response = service.updateLinkedImages(true, List.of(" IIIF.Example.org ", "*.digitale-sammlungen.de"), "admin-1");

        assertThat(service.isLinkedImagesEnabled()).isTrue();
        assertThat(response.linkedImagesAllowedHosts()).containsExactly("iiif.example.org", "*.digitale-sammlungen.de");
        assertThat(service.isLinkedImageHostAllowed("iiif.example.org")).isTrue();
        assertThat(service.isLinkedImageHostAllowed("api.digitale-sammlungen.de")).isTrue();
        assertThat(service.isLinkedImageHostAllowed("example.org")).isFalse();
        assertThat(service.isLinkedImageHostAllowed("evil-digitale-sammlungen.de")).isFalse();

        service.updateLinkedImages(false, List.of(), "admin-1");
        assertThat(service.isLinkedImagesEnabled()).isFalse();
    }

    @Test
    void emptyHostListAllowsAnyHost() {
        assertThat(IiifSettingsService.hostAllowed(List.of(), "anything.example")).isTrue();
    }

    @Test
    void invalidHostIsRejected() {
        assertThatThrownBy(() -> IiifSettingsService.normalizeHosts(List.of("https://example.org/path")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void resettingPacingKeepsLinkedImageSettings() {
        IiifRuntimeSettings settings = new IiifRuntimeSettings();
        settings.setDownloadMinIntervalMs(25);
        settings.setLinkedImagesEnabled(true);
        when(repository.findById(IiifRuntimeSettings.SINGLETON_ID)).thenReturn(Optional.of(settings));
        when(repository.save(any(IiifRuntimeSettings.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.updateSettings(null, "admin-1");

        verify(repository, never()).deleteById(IiifRuntimeSettings.SINGLETON_ID);
        assertThat(settings.getDownloadMinIntervalMs()).isNull();
        assertThat(settings.isLinkedImagesEnabled()).isTrue();
    }

    @Test
    void usesDeploymentDefaultWithoutOverride() {
        IiifSettingsDto.Response response = service.getSettings();

        assertThat(response.deploymentDefaultDownloadMinIntervalMs()).isEqualTo(100);
        assertThat(response.overrideDownloadMinIntervalMs()).isNull();
        assertThat(response.effectiveDownloadMinIntervalMs()).isEqualTo(100);
    }

    @Test
    void persistsAndImmediatelyAppliesOverride() {
        when(repository.findById(IiifRuntimeSettings.SINGLETON_ID)).thenReturn(Optional.empty());
        when(repository.save(org.mockito.ArgumentMatchers.any(IiifRuntimeSettings.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        IiifSettingsDto.Response response = service.updateSettings(25, "admin-1");

        assertThat(response.overrideDownloadMinIntervalMs()).isEqualTo(25);
        assertThat(response.effectiveDownloadMinIntervalMs()).isEqualTo(25);
        assertThat(response.updatedByUserId()).isEqualTo("admin-1");
        assertThat(service.getEffectiveDownloadMinIntervalMs()).isEqualTo(25);

        ArgumentCaptor<IiifRuntimeSettings> captor = ArgumentCaptor.forClass(IiifRuntimeSettings.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(IiifRuntimeSettings.SINGLETON_ID);
        assertThat(captor.getValue().getUpdatedAt()).isNotNull();
    }

    @Test
    void nullOverrideResetsToDeploymentDefault() {
        service.updateSettings(null, "admin-1");

        verify(repository).deleteById(IiifRuntimeSettings.SINGLETON_ID);
        assertThat(service.getEffectiveDownloadMinIntervalMs()).isEqualTo(100);
        assertThat(service.getSettings().overrideDownloadMinIntervalMs()).isNull();
    }

    @Test
    void scheduledRefreshAppliesDatabaseChangesFromAnotherReplica() {
        IiifRuntimeSettings settings = new IiifRuntimeSettings();
        settings.setDownloadMinIntervalMs(250);
        settings.setUpdatedAt(LocalDateTime.of(2026, 7, 6, 12, 0));
        settings.setUpdatedByUserId("admin-2");
        when(repository.findById(IiifRuntimeSettings.SINGLETON_ID)).thenReturn(Optional.of(settings));

        service.refreshFromDatabase();

        assertThat(service.getEffectiveDownloadMinIntervalMs()).isEqualTo(250);
        assertThat(service.getSettings().updatedByUserId()).isEqualTo("admin-2");
    }
}
