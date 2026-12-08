package de.uniwue.zpd.dachs.larex.backend.service.image;

import de.uniwue.zpd.dachs.larex.backend.config.ImagePresentationProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

@Component
public class HeifImageConverter {
    private static final Logger log = LoggerFactory.getLogger(HeifImageConverter.class);
    private static final Set<String> MIME_TYPES = Set.of("image/heic", "image/heif", "image/heic-sequence", "image/heif-sequence");
    private static final Set<String> EXTENSIONS = Set.of("heic", "heif");

    private final ImageDecoder decoder;
    private final ImagePresentationProperties limits;
    private volatile Boolean decodable;

    public HeifImageConverter(ImageDecoder decoder, ImagePresentationProperties limits) {
        this.decoder = decoder;
        this.limits = limits;
    }

    public static boolean isHeif(String fileName, String mimeType) {
        if (mimeType != null && MIME_TYPES.contains(mimeType.trim().toLowerCase(Locale.ROOT))) return true;
        return EXTENSIONS.contains(extension(fileName));
    }

    public static String jpegFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) return "image.jpg";
        int dot = fileName.lastIndexOf('.');
        return (dot > 0 ? fileName.substring(0, dot) : fileName) + ".jpg";
    }

    public Path convertToJpeg(Path source) throws IOException {
        if (!decodable()) {
            throw new IOException("HEIC images cannot be decoded on this server: the libheif HEVC decoder plugin is missing");
        }
        Path target = source.resolveSibling(source.getFileName() + ".jpg");
        try {
            decoder.convertToJpeg(source, target, limits);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(target);
            throw e;
        }
        return target;
    }

    private boolean decodable() {
        Boolean known = decodable;
        if (known != null) return known;
        synchronized (this) {
            if (decodable == null) decodable = probe();
            return decodable;
        }
    }

    private boolean probe() {
        try (InputStream input = getClass().getResourceAsStream("/images/heif-probe.heic")) {
            if (input == null) throw new IOException("HEIF probe image is missing");
            boolean ok = decoder.average(input.readAllBytes()) > 60;
            if (!ok) log.error("libvips cannot decode HEVC-compressed HEIF images; install libheif-plugin-libde265");
            return ok;
        } catch (IOException | RuntimeException | LinkageError e) {
            log.error("HEIF decoding is unavailable", e);
            return false;
        }
    }

    private static String extension(String fileName) {
        if (fileName == null) return "";
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
