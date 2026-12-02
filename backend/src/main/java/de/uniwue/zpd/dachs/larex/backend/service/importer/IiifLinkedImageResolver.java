package de.uniwue.zpd.dachs.larex.backend.service.importer;

import de.uniwue.zpd.dachs.larex.backend.config.IiifProperties;
import de.uniwue.zpd.dachs.larex.backend.entity.ImageType;
import de.uniwue.zpd.dachs.larex.backend.util.ImageTypeDetector;
import de.uniwue.zpd.dachs.larex.backend.service.admin.IiifSettingsService;
import de.uniwue.zpd.dachs.larex.backend.service.workspace.WorkspaceLinkedImagesService;
import de.uniwue.zpd.dachs.larex.backend.service.xml.SourceImages;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class IiifLinkedImageResolver {

    public record LinkedImage(String url,
                              String serviceUrl,
                              String serviceVersion,
                              int width,
                              int height,
                              String mimeType,
                              String extension,
                              ImageType imageType) {
    }

    private static final long TYPE_PROBE_MAX_BYTES = 8L * 1024L * 1024L;
    private static final Pattern IMAGE_REQUEST = Pattern.compile(
            "/(full|square|\\d+,\\d+,\\d+,\\d+|pct:[\\d.]+,[\\d.]+,[\\d.]+,[\\d.]+)/(\\^?[^/]+)/!?\\d+(?:\\.\\d+)?/[A-Za-z]+\\.[A-Za-z0-9]+$");

    private final IiifImageInfoClient infoClient;
    private final IiifImageDownloader downloader;
    private final IiifSettingsService settings;
    private final WorkspaceLinkedImagesService workspaceLinkedImages;
    private final IiifProperties properties;

    public IiifLinkedImageResolver(IiifImageInfoClient infoClient,
                                   IiifImageDownloader downloader,
                                   IiifSettingsService settings,
                                   WorkspaceLinkedImagesService workspaceLinkedImages,
                                   IiifProperties properties) {
        this.infoClient = infoClient;
        this.downloader = downloader;
        this.settings = settings;
        this.workspaceLinkedImages = workspaceLinkedImages;
        this.properties = properties;
    }

    LinkedImage resolve(String workspaceId, IiifJobCanvasPayload payload) throws IOException {
        if (!workspaceLinkedImages.allowsLinking(workspaceId)) {
            throw new IOException("Linking images is no longer allowed for this workspace or instance.");
        }
        Predicate<String> hostAllowed = settings::isLinkedImageHostAllowed;
        requireAllowedHost(payload.imageUrl(), hostAllowed);
        IiifCanvasSource source = payload.sourceOrEmpty();
        String serviceUrl = source.imageServiceUrl();
        if (serviceUrl != null && !hostAllowed.test(host(serviceUrl))) {
            serviceUrl = null;
        }
        Optional<IiifImageInfoClient.ImageInfo> info = serviceUrl == null
                ? Optional.empty()
                : infoClient.fetch(serviceUrl, hostAllowed);
        String url = payload.imageUrl();
        int width;
        int height;
        if (info.isPresent()) {
            int[] size = info.get().largestSize();
            width = size[0];
            height = size[1];
            url = fullSizeUrl(serviceUrl, source.imageServiceVersion(), info.get());
        } else if (positive(source.imageWidth()) && positive(source.imageHeight()) && !isResizedRequest(url)) {
            width = Math.toIntExact(source.imageWidth());
            height = Math.toIntExact(source.imageHeight());
        } else {
            try (IiifImageDownloader.DownloadedImage probe = downloader.download(
                    url, payload.finalPageName(), properties.getMaxImageDownloadBytes(), hostAllowed)) {
                var measured = SourceImages.read(probe.path())
                        .orElseThrow(() -> new IOException("Could not read the size of the linked image."));
                width = measured.width();
                height = measured.height();
                return new LinkedImage(url, serviceUrl, source.imageServiceVersion(),
                        width, height, probe.mimeType(), probe.extension(), detect(probe.path()));
            }
        }
        String extension = extension(url);
        return new LinkedImage(url, serviceUrl, source.imageServiceVersion(),
                width, height, mimeType(extension), extension, probeType(serviceUrl, payload.finalPageName(), hostAllowed));
    }

    static String fullSizeUrl(String serviceUrl, String serviceVersion, IiifImageInfoClient.ImageInfo info) {
        String size;
        if (info.limited()) {
            int[] largest = info.largestSize();
            size = largest[0] + "," + largest[1];
        } else {
            size = "3".equals(serviceVersion) ? "max" : "full";
        }
        return serviceBase(serviceUrl) + "/full/" + size + "/0/default.jpg";
    }

    static boolean isResizedRequest(String url) {
        String path;
        try {
            path = url == null ? null : URI.create(url).getPath();
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (path == null) {
            return false;
        }
        Matcher matcher = IMAGE_REQUEST.matcher(path);
        if (!matcher.find()) {
            return false;
        }
        String size = matcher.group(2);
        return !matcher.group(1).equals("full") || !(size.equals("full") || size.equals("max"));
    }

    private static String serviceBase(String serviceUrl) {
        String base = serviceUrl.trim();
        if (base.endsWith("/info.json")) {
            base = base.substring(0, base.length() - "/info.json".length());
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    private ImageType probeType(String serviceUrl, String label, Predicate<String> hostAllowed) {
        if (serviceUrl == null) {
            return null;
        }
        String base = serviceBase(serviceUrl);
        try (IiifImageDownloader.DownloadedImage probe = downloader.download(
                base + "/full/!256,256/0/default.jpg", label, TYPE_PROBE_MAX_BYTES, hostAllowed)) {
            return detect(probe.path());
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static ImageType detect(java.nio.file.Path path) {
        try {
            return ImageTypeDetector.detect(path);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void requireAllowedHost(String url, Predicate<String> hostAllowed) throws IOException {
        String host = host(url);
        if (host == null || !hostAllowed.test(host)) {
            throw new IOException("The image host " + host + " is not on the instance's list of hosts allowed for linking.");
        }
    }

    private static String host(String url) {
        try {
            return url == null ? null : URI.create(url).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean positive(Long value) {
        return value != null && value > 0 && value <= Integer.MAX_VALUE;
    }

    static String extension(String url) {
        String path;
        try {
            path = URI.create(url).getPath();
        } catch (IllegalArgumentException e) {
            path = url;
        }
        String lower = path == null ? "" : path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) {
            return "png";
        }
        if (lower.endsWith(".webp")) {
            return "webp";
        }
        if (lower.endsWith(".tif") || lower.endsWith(".tiff")) {
            return "tif";
        }
        if (lower.endsWith(".gif")) {
            return "gif";
        }
        return "jpg";
    }

    private static String mimeType(String extension) {
        return switch (extension) {
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            case "tif" -> "image/tiff";
            case "gif" -> "image/gif";
            default -> "image/jpeg";
        };
    }
}
