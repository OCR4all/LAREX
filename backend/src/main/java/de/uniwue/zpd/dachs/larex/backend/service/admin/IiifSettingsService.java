package de.uniwue.zpd.dachs.larex.backend.service.admin;

import de.uniwue.zpd.dachs.larex.backend.config.IiifProperties;
import de.uniwue.zpd.dachs.larex.backend.dto.IiifSettingsDto;
import de.uniwue.zpd.dachs.larex.backend.entity.IiifRuntimeSettings;
import de.uniwue.zpd.dachs.larex.backend.repository.admin.IiifRuntimeSettingsRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.IDN;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

@Service
public class IiifSettingsService {

    private static final Logger log = LoggerFactory.getLogger(IiifSettingsService.class);
    private static final Pattern HOST_PATTERN = Pattern.compile("^(\\*\\.)?[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$");

    private final IiifRuntimeSettingsRepository repository;
    private final IiifProperties properties;
    private final AtomicReference<RuntimeState> runtimeState;

    public IiifSettingsService(IiifRuntimeSettingsRepository repository, IiifProperties properties) {
        this.repository = repository;
        this.properties = properties;
        this.runtimeState = new AtomicReference<>(RuntimeState.deploymentDefault(properties.getDownloadMinIntervalMs()));
    }

    @PostConstruct
    public void loadInitialSettings() {
        refreshFromDatabase();
    }

    @Scheduled(fixedDelay = 5_000, scheduler = "coordinationTaskScheduler")
    @Transactional(readOnly = true)
    public void refreshFromDatabase() {
        try {
            RuntimeState next = repository.findById(IiifRuntimeSettings.SINGLETON_ID)
                    .map(this::toRuntimeState)
                    .orElseGet(() -> RuntimeState.deploymentDefault(properties.getDownloadMinIntervalMs()));
            runtimeState.set(next);
        } catch (RuntimeException e) {
            log.warn("Could not refresh IIIF runtime settings; retaining the last effective value", e);
        }
    }

    public int getEffectiveDownloadMinIntervalMs() {
        return runtimeState.get().effectiveDownloadMinIntervalMs();
    }

    public boolean isLinkedImagesEnabled() {
        return runtimeState.get().linkedImagesEnabled();
    }

    public boolean isLinkedImageHostAllowed(String host) {
        return hostAllowed(runtimeState.get().linkedImagesAllowedHosts(), host);
    }

    public IiifSettingsDto.Response getSettings() {
        return toResponse(runtimeState.get());
    }

    @Transactional
    public IiifSettingsDto.Response updateSettings(Integer downloadMinIntervalMs, String updatedByUserId) {
        IiifRuntimeSettings settings = repository.findById(IiifRuntimeSettings.SINGLETON_ID).orElse(null);
        if (downloadMinIntervalMs == null && (settings == null || !hasLinkedImageSettings(settings))) {
            repository.deleteById(IiifRuntimeSettings.SINGLETON_ID);
            RuntimeState next = RuntimeState.deploymentDefault(properties.getDownloadMinIntervalMs());
            runtimeState.set(next);
            log.info("IIIF download pacing reset to deployment default by user {}", updatedByUserId);
            return toResponse(next);
        }

        settings = settings == null ? new IiifRuntimeSettings() : settings;
        settings.setDownloadMinIntervalMs(downloadMinIntervalMs);
        RuntimeState next = save(settings, updatedByUserId);
        log.info("IIIF download pacing updated to {} by user {}",
                downloadMinIntervalMs == null ? "the deployment default" : downloadMinIntervalMs + " ms", updatedByUserId);
        return toResponse(next);
    }

    @Transactional
    public IiifSettingsDto.Response updateLinkedImages(boolean enabled, List<String> allowedHosts, String updatedByUserId) {
        List<String> hosts = normalizeHosts(allowedHosts);
        IiifRuntimeSettings settings = repository.findById(IiifRuntimeSettings.SINGLETON_ID)
                .orElseGet(IiifRuntimeSettings::new);
        settings.setLinkedImagesEnabled(enabled);
        settings.setLinkedImagesAllowedHosts(hosts.isEmpty() ? null : String.join("\n", hosts));
        RuntimeState next = save(settings, updatedByUserId);
        log.info("Linked IIIF images {} by user {} (allowed hosts: {})",
                enabled ? "enabled" : "disabled", updatedByUserId, hosts.isEmpty() ? "any public host" : hosts);
        return toResponse(next);
    }

    static List<String> normalizeHosts(List<String> hosts) {
        if (hosts == null) {
            return List.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String raw : hosts) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String host = raw.trim().toLowerCase(Locale.ROOT);
            boolean wildcard = host.startsWith("*.");
            String name = wildcard ? host.substring(2) : host;
            try {
                name = IDN.toASCII(name);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid host name: " + raw.trim());
            }
            String candidate = wildcard ? "*." + name : name;
            if (!HOST_PATTERN.matcher(candidate).matches()) {
                throw new IllegalArgumentException("Invalid host name: " + raw.trim()
                        + ". Use a host such as iiif.example.org or *.example.org.");
            }
            normalized.add(candidate);
        }
        return List.copyOf(normalized);
    }

    static boolean hostAllowed(List<String> allowedHosts, String host) {
        if (allowedHosts.isEmpty()) {
            return true;
        }
        if (host == null) {
            return false;
        }
        String normalized;
        try {
            normalized = IDN.toASCII(host.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return false;
        }
        for (String allowed : allowedHosts) {
            if (allowed.startsWith("*.")
                    ? normalized.endsWith(allowed.substring(1))
                    : normalized.equals(allowed)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasLinkedImageSettings(IiifRuntimeSettings settings) {
        return settings.isLinkedImagesEnabled()
                || (settings.getLinkedImagesAllowedHosts() != null && !settings.getLinkedImagesAllowedHosts().isBlank());
    }

    private RuntimeState save(IiifRuntimeSettings settings, String updatedByUserId) {
        settings.setUpdatedAt(LocalDateTime.now());
        settings.setUpdatedByUserId(updatedByUserId);
        RuntimeState next = toRuntimeState(repository.save(settings));
        runtimeState.set(next);
        return next;
    }

    private RuntimeState toRuntimeState(IiifRuntimeSettings settings) {
        Integer override = settings.getDownloadMinIntervalMs();
        int effective = override == null ? properties.getDownloadMinIntervalMs() : override;
        String hosts = settings.getLinkedImagesAllowedHosts();
        return new RuntimeState(
                override,
                effective,
                settings.isLinkedImagesEnabled(),
                hosts == null || hosts.isBlank()
                        ? List.of()
                        : Arrays.stream(hosts.split("\\s+")).filter(host -> !host.isBlank()).toList(),
                settings.getUpdatedAt(),
                settings.getUpdatedByUserId());
    }

    private IiifSettingsDto.Response toResponse(RuntimeState state) {
        return new IiifSettingsDto.Response(
                properties.getDownloadMinIntervalMs(),
                state.overrideDownloadMinIntervalMs(),
                state.effectiveDownloadMinIntervalMs(),
                state.linkedImagesEnabled(),
                state.linkedImagesAllowedHosts(),
                state.updatedAt(),
                state.updatedByUserId()
        );
    }

    private record RuntimeState(
            Integer overrideDownloadMinIntervalMs,
            int effectiveDownloadMinIntervalMs,
            boolean linkedImagesEnabled,
            List<String> linkedImagesAllowedHosts,
            LocalDateTime updatedAt,
            String updatedByUserId
    ) {
        private static RuntimeState deploymentDefault(int deploymentDefault) {
            return new RuntimeState(null, deploymentDefault, false, List.of(), null, null);
        }
    }
}
