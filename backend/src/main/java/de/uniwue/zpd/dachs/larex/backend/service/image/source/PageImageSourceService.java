package de.uniwue.zpd.dachs.larex.backend.service.image.source;

import com.maxnth.page4j.formats.SourceImage;
import de.uniwue.zpd.dachs.larex.backend.entity.PageImage;
import de.uniwue.zpd.dachs.larex.backend.service.admin.IiifSettingsService;
import de.uniwue.zpd.dachs.larex.backend.service.image.ImageTypeService;
import de.uniwue.zpd.dachs.larex.backend.service.upload.UploadPathService;
import de.uniwue.zpd.dachs.larex.backend.service.xml.SourceImages;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Predicate;

@Service
public class PageImageSourceService {

    private static final double ASPECT_TOLERANCE = 0.03;

    public record Dimensions(int width, int height) {
    }

    public record Rendition(Path path, String mimeType) {
    }

    public record Region(int x, int y, int width, int height) {
    }

    private final UploadPathService uploadPathService;
    private final RemoteImageCache cache;
    private final IiifSettingsService iiifSettingsService;
    private final ImageTypeService imageTypes;

    public PageImageSourceService(UploadPathService uploadPathService,
                                  RemoteImageCache cache,
                                  IiifSettingsService iiifSettingsService,
                                  ImageTypeService imageTypes) {
        this.uploadPathService = uploadPathService;
        this.cache = cache;
        this.iiifSettingsService = iiifSettingsService;
        this.imageTypes = imageTypes;
    }

    public static boolean isLinked(PageImage image) {
        return image != null && image.isRemote();
    }

    public static Optional<Dimensions> storedDimensions(PageImage image) {
        if (image == null || image.getWidth() == null || image.getHeight() == null
                || image.getWidth() <= 0 || image.getHeight() <= 0) {
            return Optional.empty();
        }
        return Optional.of(new Dimensions(image.getWidth(), image.getHeight()));
    }

    public static String sourceHost(PageImage image) {
        if (!isLinked(image)) {
            return null;
        }
        try {
            return URI.create(image.getRemoteUrl()).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public Path localFile(PageImage image) throws IOException {
        return localFile(image, true);
    }

    public Path materializationFile(PageImage image) throws IOException {
        return localFile(image, false);
    }

    private Path localFile(PageImage image, boolean serving) throws IOException {
        if (!isLinked(image)) {
            return uploadPathService.resolve(image.getFilePath());
        }
        Dimensions expected = storedDimensions(image).orElseThrow(() -> new LinkedImageException(
                LinkedImageException.Reason.SOURCE_CHANGED, "The linked image has no stored dimensions."));
        RemoteImageCache.Entry entry = fetch(image, image.getRemoteUrl(), serving);
        Dimensions actual = read(entry.data());
        if (actual == null || actual.width() != expected.width() || actual.height() != expected.height()) {
            cache.invalidate(image.getRemoteUrl());
            throw sourceChanged(image, expected, actual);
        }
        if (imageTypes != null) {
            imageTypes.recordLinked(image, entry.data());
        }
        return entry.data();
    }

    public Dimensions dimensions(PageImage image) throws IOException {
        Optional<Dimensions> stored = storedDimensions(image);
        if (stored.isPresent()) {
            return stored.get();
        }
        Dimensions read = read(localFile(image));
        if (read == null) {
            throw new IOException("Could not read the image dimensions.");
        }
        return read;
    }

    public Optional<Rendition> rendition(PageImage image, int maxEdge) throws IOException {
        if (!isLinked(image) || image.getRemoteServiceUrl() == null || maxEdge <= 0) {
            return Optional.empty();
        }
        Dimensions expected = storedDimensions(image).orElse(null);
        if (expected == null || (expected.width() <= maxEdge && expected.height() <= maxEdge)) {
            return Optional.empty();
        }
        String url = serviceBase(image) + "/full/!" + maxEdge + "," + maxEdge + "/0/default.jpg";
        return fetchRendition(image, url, expected.width(), expected.height());
    }

    public Optional<Rendition> region(PageImage image, Region region, int maxEdge) throws IOException {
        if (!isLinked(image) || image.getRemoteServiceUrl() == null) {
            return Optional.empty();
        }
        Dimensions bounds = storedDimensions(image).orElse(null);
        if (bounds == null) {
            return Optional.empty();
        }
        int x = clamp(region.x(), 0, bounds.width() - 1);
        int y = clamp(region.y(), 0, bounds.height() - 1);
        int w = clamp(region.width(), 1, bounds.width() - x);
        int h = clamp(region.height(), 1, bounds.height() - y);
        String size = w <= maxEdge && h <= maxEdge ? (isV3(image) ? "max" : "full") : "!" + maxEdge + "," + maxEdge;
        String url = serviceBase(image) + "/" + x + "," + y + "," + w + "," + h + "/" + size + "/0/default.jpg";
        return fetchRendition(image, url, w, h);
    }

    public void requireServing() {
        if (!iiifSettingsService.isLinkedImagesEnabled()) {
            throw new LinkedImageException(LinkedImageException.Reason.DISABLED,
                    "Linked remote images are disabled on this instance. Ask an administrator to enable them or download the images into LAREX.");
        }
    }

    private Optional<Rendition> fetchRendition(PageImage image, String url, int expectedWidth, int expectedHeight)
            throws IOException {
        RemoteImageCache.Entry entry;
        try {
            entry = fetch(image, url, true);
        } catch (LinkedImageException e) {
            if (e.reason() == LinkedImageException.Reason.FETCH_FAILED) {
                return Optional.empty();
            }
            throw e;
        }
        Dimensions actual = read(entry.data());
        if (actual == null) {
            cache.invalidate(url);
            return Optional.empty();
        }
        if (!sameShape(expectedWidth, expectedHeight, actual)) {
            cache.invalidate(url);
            throw sourceChanged(image, new Dimensions(expectedWidth, expectedHeight), actual);
        }
        return Optional.of(new Rendition(entry.data(), entry.mimeType()));
    }

    static boolean sameShape(int expectedWidth, int expectedHeight, Dimensions actual) {
        double scale = expectedWidth >= expectedHeight
                ? (double) actual.width() / expectedWidth
                : (double) actual.height() / expectedHeight;
        double width = expectedWidth * scale;
        double height = expectedHeight * scale;
        return Math.abs(actual.width() - width) <= Math.max(2.0, width * ASPECT_TOLERANCE)
                && Math.abs(actual.height() - height) <= Math.max(2.0, height * ASPECT_TOLERANCE);
    }

    private RemoteImageCache.Entry fetch(PageImage image, String url, boolean serving) throws IOException {
        if (serving) {
            requireServing();
        }
        Predicate<String> hostAllowed = serving ? iiifSettingsService::isLinkedImageHostAllowed : ignored -> true;
        String host;
        try {
            host = URI.create(url).getHost();
        } catch (IllegalArgumentException e) {
            host = null;
        }
        if (host == null || !hostAllowed.test(host)) {
            throw new LinkedImageException(LinkedImageException.Reason.HOST_NOT_ALLOWED,
                    "The host of this linked image is not on the instance's allowed list: " + host);
        }
        try {
            return cache.get(url, image.getFileName(), hostAllowed);
        } catch (LinkedImageException e) {
            throw e;
        } catch (IOException e) {
            throw new LinkedImageException(LinkedImageException.Reason.FETCH_FAILED,
                    "Could not load the linked image from " + host + ": " + e.getMessage(), e);
        }
    }

    private static LinkedImageException sourceChanged(PageImage image, Dimensions expected, Dimensions actual) {
        return new LinkedImageException(LinkedImageException.Reason.SOURCE_CHANGED,
                "The linked image at " + sourceHost(image) + " no longer matches the linked size ("
                        + expected.width() + "×" + expected.height() + ", now "
                        + (actual == null ? "unreadable" : actual.width() + "×" + actual.height())
                        + "). Annotations would no longer line up, so it is not shown.");
    }

    private static Dimensions read(Path path) {
        return SourceImages.read(path)
                .filter(source -> source.width() > 0 && source.height() > 0)
                .map(PageImageSourceService::toDimensions)
                .orElse(null);
    }

    private static Dimensions toDimensions(SourceImage source) {
        return new Dimensions(source.width(), source.height());
    }

    private static String serviceBase(PageImage image) {
        String base = image.getRemoteServiceUrl().trim();
        if (base.endsWith("/info.json")) {
            base = base.substring(0, base.length() - "/info.json".length());
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    private static boolean isV3(PageImage image) {
        return "3".equals(image.getRemoteServiceVersion());
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
