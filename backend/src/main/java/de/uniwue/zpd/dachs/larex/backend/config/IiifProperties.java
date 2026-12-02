package de.uniwue.zpd.dachs.larex.backend.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "larex.iiif")
public class IiifProperties {

    @Min(0)
    @Max(60_000)
    private int downloadMinIntervalMs = 100;

    @Min(1_048_576)
    @Max(10_737_418_240L)
    private long maxImageDownloadBytes = 536_870_912L;

    @Min(1_048_576)
    @Max(1_073_741_824)
    private long maxManifestBytes = 67_108_864L;

    @Min(65_536)
    @Max(1_073_741_824)
    private long maxAnnotationBytes = 33_554_432L;

    @Valid
    private ExecutorPoolProperties previewAsync = new ExecutorPoolProperties(2, 4, 100);

    @Valid
    private ExecutorPoolProperties downloadAsync = new ExecutorPoolProperties(1, 2, 50);

    private boolean allowPrivateNetworkHosts = false;

    @Valid
    private LinkedImages linkedImages = new LinkedImages();

    @Min(30_000)
    @Max(3_600_000)
    private long workerLeaseDurationMs = 120_000;

    @Min(5_000)
    @Max(300_000)
    private long workerHeartbeatIntervalMs = 30_000;

    @Min(1_000)
    @Max(300_000)
    private long workerRecoveryIntervalMs = 5_000;

    public int getDownloadMinIntervalMs() {
        return downloadMinIntervalMs;
    }

    public void setDownloadMinIntervalMs(int downloadMinIntervalMs) {
        this.downloadMinIntervalMs = downloadMinIntervalMs;
    }

    public long getMaxImageDownloadBytes() {
        return maxImageDownloadBytes;
    }

    public void setMaxImageDownloadBytes(long maxImageDownloadBytes) {
        this.maxImageDownloadBytes = maxImageDownloadBytes;
    }

    public long getMaxManifestBytes() {
        return maxManifestBytes;
    }

    public void setMaxManifestBytes(long maxManifestBytes) {
        this.maxManifestBytes = maxManifestBytes;
    }

    public long getMaxAnnotationBytes() {
        return maxAnnotationBytes;
    }

    public void setMaxAnnotationBytes(long maxAnnotationBytes) {
        this.maxAnnotationBytes = maxAnnotationBytes;
    }

    public ExecutorPoolProperties getPreviewAsync() {
        return previewAsync;
    }

    public void setPreviewAsync(ExecutorPoolProperties previewAsync) {
        this.previewAsync = previewAsync;
    }

    public ExecutorPoolProperties getDownloadAsync() {
        return downloadAsync;
    }

    public void setDownloadAsync(ExecutorPoolProperties downloadAsync) {
        this.downloadAsync = downloadAsync;
    }

    public boolean isAllowPrivateNetworkHosts() {
        return allowPrivateNetworkHosts;
    }

    public void setAllowPrivateNetworkHosts(boolean allowPrivateNetworkHosts) {
        this.allowPrivateNetworkHosts = allowPrivateNetworkHosts;
    }

    public LinkedImages getLinkedImages() {
        return linkedImages;
    }

    public void setLinkedImages(LinkedImages linkedImages) {
        this.linkedImages = linkedImages;
    }

    public long getWorkerLeaseDurationMs() {
        return workerLeaseDurationMs;
    }

    public void setWorkerLeaseDurationMs(long workerLeaseDurationMs) {
        this.workerLeaseDurationMs = workerLeaseDurationMs;
    }

    public long getWorkerHeartbeatIntervalMs() {
        return workerHeartbeatIntervalMs;
    }

    public void setWorkerHeartbeatIntervalMs(long workerHeartbeatIntervalMs) {
        this.workerHeartbeatIntervalMs = workerHeartbeatIntervalMs;
    }

    public long getWorkerRecoveryIntervalMs() {
        return workerRecoveryIntervalMs;
    }

    public void setWorkerRecoveryIntervalMs(long workerRecoveryIntervalMs) {
        this.workerRecoveryIntervalMs = workerRecoveryIntervalMs;
    }

    @AssertTrue(message = "worker heartbeat interval must be shorter than the worker lease duration")
    public boolean isWorkerHeartbeatShorterThanLease() {
        return workerHeartbeatIntervalMs < workerLeaseDurationMs;
    }

    public static class LinkedImages {

        private String cacheDir;

        @Min(67_108_864)
        private long cacheMaxBytes = 10_737_418_240L;

        @Min(1)
        @Max(8_760)
        private int cacheTtlHours = 168;

        @Min(1)
        @Max(64)
        private int maxConcurrentFetches = 8;

        @Min(1_000)
        @Max(600_000)
        private int fetchTimeoutMs = 60_000;

        public String getCacheDir() {
            return cacheDir;
        }

        public void setCacheDir(String cacheDir) {
            this.cacheDir = cacheDir;
        }

        public long getCacheMaxBytes() {
            return cacheMaxBytes;
        }

        public void setCacheMaxBytes(long cacheMaxBytes) {
            this.cacheMaxBytes = cacheMaxBytes;
        }

        public int getCacheTtlHours() {
            return cacheTtlHours;
        }

        public void setCacheTtlHours(int cacheTtlHours) {
            this.cacheTtlHours = cacheTtlHours;
        }

        public int getMaxConcurrentFetches() {
            return maxConcurrentFetches;
        }

        public void setMaxConcurrentFetches(int maxConcurrentFetches) {
            this.maxConcurrentFetches = maxConcurrentFetches;
        }

        public int getFetchTimeoutMs() {
            return fetchTimeoutMs;
        }

        public void setFetchTimeoutMs(int fetchTimeoutMs) {
            this.fetchTimeoutMs = fetchTimeoutMs;
        }
    }
}
