package de.uniwue.zpd.dachs.larex.backend.service.image.source;

import de.uniwue.zpd.dachs.larex.backend.config.IiifProperties;
import de.uniwue.zpd.dachs.larex.backend.service.importer.IiifImageDownloader;
import de.uniwue.zpd.dachs.larex.backend.service.upload.UploadPathService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

@Service
public class RemoteImageCache {

    public record Entry(Path data, String mimeType, long sizeBytes) {
    }

    private final IiifImageDownloader downloader;
    private final IiifProperties properties;
    private final Path directory;
    private final Semaphore fetchSlots;
    private final ConcurrentHashMap<String, CompletableFuture<Entry>> inFlight = new ConcurrentHashMap<>();

    public RemoteImageCache(IiifImageDownloader downloader, IiifProperties properties, UploadPathService paths) {
        this.downloader = downloader;
        this.properties = properties;
        String configured = properties.getLinkedImages().getCacheDir();
        this.directory = configured == null || configured.isBlank()
                ? paths.root().resolve(".remote-cache")
                : Path.of(configured).toAbsolutePath();
        this.fetchSlots = new Semaphore(Math.max(1, properties.getLinkedImages().getMaxConcurrentFetches()), true);
    }

    public Path directory() {
        return directory;
    }

    public Entry get(String url, String label, Predicate<String> hostAllowed) throws IOException {
        String key = key(url);
        Entry cached = read(key);
        if (cached != null) {
            return cached;
        }
        CompletableFuture<Entry> mine = new CompletableFuture<>();
        CompletableFuture<Entry> existing = inFlight.putIfAbsent(key, mine);
        if (existing != null) {
            return await(existing);
        }
        try {
            Entry entry = read(key);
            if (entry == null) {
                entry = fetch(key, url, label, hostAllowed);
            }
            mine.complete(entry);
            return entry;
        } catch (IOException | RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            inFlight.remove(key, mine);
        }
    }

    public void invalidate(String url) {
        String key = key(url);
        delete(key);
    }

    @Scheduled(fixedDelay = 300_000)
    public synchronized void prune() {
        if (!Files.isDirectory(directory)) {
            return;
        }
        long cutoff = System.currentTimeMillis() - ttl().toMillis();
        List<Path> metas = new ArrayList<>();
        try (var stream = Files.list(directory)) {
            for (Path path : stream.toList()) {
                String name = path.getFileName().toString();
                if (name.endsWith(".meta")) {
                    metas.add(path);
                } else if (name.endsWith(".data")) {
                    if (!Files.exists(directory.resolve(name.replace(".data", ".meta")))) {
                        Files.deleteIfExists(path);
                    }
                } else if (name.startsWith("fetch-") && modified(path) < System.currentTimeMillis() - 3_600_000L) {
                    Files.deleteIfExists(path);
                }
            }
        } catch (IOException ignored) {
            return;
        }
        metas.sort(Comparator.comparingLong(this::modified));
        long total = 0;
        List<Path> kept = new ArrayList<>();
        for (Path meta : metas) {
            String key = meta.getFileName().toString().replace(".meta", "");
            Path data = directory.resolve(key + ".data");
            Properties p = loadMeta(meta);
            if (p == null || !Files.isRegularFile(data) || fetchedAt(p) < cutoff) {
                delete(key);
                continue;
            }
            total += size(data);
            kept.add(meta);
        }
        long max = properties.getLinkedImages().getCacheMaxBytes();
        for (Path meta : kept) {
            if (total <= max) {
                break;
            }
            String key = meta.getFileName().toString().replace(".meta", "");
            total -= size(directory.resolve(key + ".data"));
            delete(key);
        }
    }

    private Entry fetch(String key, String url, String label, Predicate<String> hostAllowed) throws IOException {
        acquire();
        try (IiifImageDownloader.DownloadedImage downloaded = downloader.download(
                url, label, properties.getMaxImageDownloadBytes(), hostAllowed)) {
            Files.createDirectories(directory);
            Path data = directory.resolve(key + ".data");
            Path meta = directory.resolve(key + ".meta");
            Path temporary = Files.createTempFile(directory, "fetch-", ".tmp");
            try {
                Files.copy(downloaded.path(), temporary, StandardCopyOption.REPLACE_EXISTING);
                move(temporary, data);
                Properties p = new Properties();
                p.setProperty("url", url);
                p.setProperty("type", downloaded.mimeType());
                p.setProperty("size", Long.toString(downloaded.sizeBytes()));
                p.setProperty("fetched", Long.toString(System.currentTimeMillis()));
                try (OutputStream output = Files.newOutputStream(temporary)) {
                    p.store(output, null);
                }
                move(temporary, meta);
            } finally {
                Files.deleteIfExists(temporary);
            }
            Entry entry = new Entry(data, downloaded.mimeType(), downloaded.sizeBytes());
            if (directorySizeExceeded()) {
                prune();
            }
            return entry;
        } finally {
            fetchSlots.release();
        }
    }

    private synchronized Entry read(String key) {
        Path meta = directory.resolve(key + ".meta");
        Path data = directory.resolve(key + ".data");
        if (!Files.isRegularFile(meta) || !Files.isRegularFile(data)
                || Files.isSymbolicLink(meta) || Files.isSymbolicLink(data)) {
            return null;
        }
        Properties p = loadMeta(meta);
        if (p == null || fetchedAt(p) < System.currentTimeMillis() - ttl().toMillis()) {
            delete(key);
            return null;
        }
        String type = p.getProperty("type");
        long size = size(data);
        if (type == null || size <= 0 || !Long.toString(size).equals(p.getProperty("size"))) {
            delete(key);
            return null;
        }
        try {
            Files.setLastModifiedTime(meta, FileTime.fromMillis(System.currentTimeMillis()));
        } catch (IOException ignored) {
        }
        return new Entry(data, type, size);
    }

    private void acquire() throws IOException {
        try {
            if (!fetchSlots.tryAcquire(properties.getLinkedImages().getFetchTimeoutMs(), TimeUnit.MILLISECONDS)) {
                throw new LinkedImageException(LinkedImageException.Reason.BUSY,
                        "Too many linked images are being loaded right now. Please retry shortly.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting to load a linked image.", e);
        }
    }

    private Entry await(CompletableFuture<Entry> future) throws IOException {
        try {
            return future.get(properties.getLinkedImages().getFetchTimeoutMs() * 2L, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new LinkedImageException(LinkedImageException.Reason.BUSY,
                    "Loading the linked image took too long. Please retry shortly.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while loading a linked image.", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IOException(e.getCause());
        }
    }

    private boolean directorySizeExceeded() {
        try (var stream = Files.list(directory)) {
            long total = 0;
            for (Path path : stream.toList()) {
                if (path.getFileName().toString().endsWith(".data")) {
                    total += size(path);
                }
            }
            return total > properties.getLinkedImages().getCacheMaxBytes();
        } catch (IOException e) {
            return false;
        }
    }

    private Duration ttl() {
        return Duration.ofHours(Math.max(1, properties.getLinkedImages().getCacheTtlHours()));
    }

    private synchronized void delete(String key) {
        try {
            Files.deleteIfExists(directory.resolve(key + ".meta"));
            Files.deleteIfExists(directory.resolve(key + ".data"));
        } catch (IOException ignored) {
        }
    }

    private static Properties loadMeta(Path meta) {
        Properties p = new Properties();
        try (InputStream input = Files.newInputStream(meta)) {
            p.load(input);
            return p;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    private static long fetchedAt(Properties p) {
        try {
            return Long.parseLong(p.getProperty("fetched", "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long size(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return 0;
        }
    }

    private long modified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static String key(String url) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(url.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
