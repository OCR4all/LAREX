package de.uniwue.zpd.dachs.larex.backend.service.importer;

import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

@Service
public class IiifImageInfoClient {

    private static final long MAX_INFO_BYTES = 1024L * 1024L;
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final Map<String, String> HEADERS = Map.of(
            "Accept", "application/ld+json, application/json;q=0.9, */*;q=0.1",
            "User-Agent", "LAREX IIIF Importer"
    );

    public record ImageInfo(int width, int height, long maxWidth, long maxHeight, long maxArea) {

        public ImageInfo(int width, int height) {
            this(width, height, 0, 0, 0);
        }

        public int[] largestSize() {
            long limitWidth = maxWidth;
            long limitHeight = maxHeight > 0 ? maxHeight : maxWidth;
            double scale = 1.0;
            if (limitWidth > 0) {
                scale = Math.min(scale, (double) limitWidth / width);
            }
            if (limitHeight > 0) {
                scale = Math.min(scale, (double) limitHeight / height);
            }
            if (maxArea > 0) {
                scale = Math.min(scale, Math.sqrt((double) maxArea / ((double) width * height)));
            }
            if (scale >= 1.0) {
                return new int[]{width, height};
            }
            return new int[]{Math.max(1, (int) Math.floor(width * scale)), Math.max(1, (int) Math.floor(height * scale))};
        }

        public boolean limited() {
            int[] size = largestSize();
            return size[0] != width || size[1] != height;
        }
    }

    private final IiifRemoteUrlGuard urlGuard;
    private final IiifRemoteRequestThrottler throttler;
    private final ObjectMapper objectMapper;

    public IiifImageInfoClient(IiifRemoteUrlGuard urlGuard, IiifRemoteRequestThrottler throttler, ObjectMapper objectMapper) {
        this.urlGuard = urlGuard;
        this.throttler = throttler;
        this.objectMapper = objectMapper;
    }

    public Optional<ImageInfo> fetch(String serviceUrl, Predicate<String> hostAllowed) {
        if (serviceUrl == null || serviceUrl.isBlank()) {
            return Optional.empty();
        }
        String base = serviceUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String url = base.endsWith("/info.json") ? base : base + "/info.json";
        try {
            throttler.awaitPreviewRequestSlot(url);
            try (IiifRemoteUrlGuard.RemoteResponse response = urlGuard.get(new URI(url), HEADERS, TIMEOUT, hostAllowed)) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    return Optional.empty();
                }
                byte[] body = readBounded(response.body());
                JsonNode info = objectMapper.readTree(body);
                int width = info.path("width").asInt(0);
                int height = info.path("height").asInt(0);
                if (width <= 0 || height <= 0) {
                    return Optional.empty();
                }
                JsonNode limits = info;
                if (!info.has("maxWidth") && !info.has("maxHeight") && !info.has("maxArea")) {
                    for (JsonNode profile : info.path("profile")) {
                        if (profile.isObject()) {
                            limits = profile;
                        }
                    }
                }
                return Optional.of(new ImageInfo(width, height,
                        limits.path("maxWidth").asLong(0),
                        limits.path("maxHeight").asLong(0),
                        limits.path("maxArea").asLong(0)));
            }
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private static byte[] readBounded(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes((int) MAX_INFO_BYTES + 1);
        if (bytes.length > MAX_INFO_BYTES) {
            throw new IOException("The IIIF image information is too large.");
        }
        return bytes;
    }
}
