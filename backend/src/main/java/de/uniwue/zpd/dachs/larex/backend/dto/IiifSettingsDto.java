package de.uniwue.zpd.dachs.larex.backend.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public final class IiifSettingsDto {

    private IiifSettingsDto() {
    }

    public record UpdateRequest(
            @Min(0) @Max(60_000) Integer downloadMinIntervalMs
    ) {
    }

    public record LinkedImagesUpdateRequest(
            boolean enabled,
            @Size(max = 200) List<@Size(max = 253) String> allowedHosts
    ) {
    }

    public record Response(
            int deploymentDefaultDownloadMinIntervalMs,
            Integer overrideDownloadMinIntervalMs,
            int effectiveDownloadMinIntervalMs,
            boolean linkedImagesEnabled,
            List<String> linkedImagesAllowedHosts,
            LocalDateTime updatedAt,
            String updatedByUserId
    ) {
    }
}
