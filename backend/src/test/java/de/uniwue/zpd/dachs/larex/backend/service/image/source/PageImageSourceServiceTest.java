package de.uniwue.zpd.dachs.larex.backend.service.image.source;

import com.sun.net.httpserver.HttpServer;
import de.uniwue.zpd.dachs.larex.backend.config.IiifProperties;
import de.uniwue.zpd.dachs.larex.backend.entity.PageImage;
import de.uniwue.zpd.dachs.larex.backend.service.admin.IiifSettingsService;
import de.uniwue.zpd.dachs.larex.backend.service.importer.IiifImageDownloader;
import de.uniwue.zpd.dachs.larex.backend.service.importer.IiifRemoteRequestThrottler;
import de.uniwue.zpd.dachs.larex.backend.service.importer.IiifRemoteUrlGuard;
import de.uniwue.zpd.dachs.larex.backend.service.upload.UploadPathService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PageImageSourceServiceTest {

    @TempDir
    Path cacheDir;

    private HttpServer server;
    private IiifSettingsService settings;
    private PageImageSourceService sources;
    private final AtomicInteger requests = new AtomicInteger();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private final AtomicReference<byte[]> original = new AtomicReference<>();
    private final AtomicReference<CountDownLatch> gate = new AtomicReference<>();

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.createContext("/svc", exchange -> {
            requests.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            paths.add(path);
            CountDownLatch latch = gate.get();
            if (latch != null) {
                try {
                    latch.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] body = path.contains("/full/full/") ? original.get() : png(400, 600);
            exchange.getResponseHeaders().set("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        original.set(png(800, 1200));

        IiifProperties properties = new IiifProperties();
        properties.getLinkedImages().setCacheDir(cacheDir.toString());
        settings = mock(IiifSettingsService.class);
        when(settings.isLinkedImagesEnabled()).thenReturn(true);
        when(settings.isLinkedImageHostAllowed(anyString())).thenReturn(true);
        IiifImageDownloader downloader = new IiifImageDownloader(mock(IiifRemoteRequestThrottler.class), new IiifRemoteUrlGuard(true));
        RemoteImageCache cache = new RemoteImageCache(downloader, properties, mock(UploadPathService.class));
        sources = new PageImageSourceService(mock(UploadPathService.class), cache, settings, null);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void fetchesTheOriginalOnceAndServesItFromTheCache() throws Exception {
        PageImage image = linked(800, 1200);

        Path first = sources.localFile(image);
        Path second = sources.localFile(image);

        assertThat(first).isEqualTo(second).startsWith(cacheDir);
        assertThat(requests).hasValue(1);
    }

    @Test
    void concurrentRequestsShareOneFetch() throws Exception {
        PageImage image = linked(800, 1200);
        CountDownLatch latch = new CountDownLatch(1);
        gate.set(latch);
        var executor = Executors.newFixedThreadPool(4);
        try {
            List<Future<Path>> results = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) {
                results.add(executor.submit(() -> sources.localFile(image)));
            }
            Thread.sleep(200);
            latch.countDown();
            for (Future<Path> result : results) {
                assertThat(result.get(10, TimeUnit.SECONDS)).exists();
            }
        } finally {
            executor.shutdownNow();
        }
        assertThat(requests).hasValue(1);
    }

    @Test
    void rejectsAnOriginalWhoseSizeChanged() throws Exception {
        PageImage image = linked(1000, 1200);

        assertThatThrownBy(() -> sources.localFile(image))
                .isInstanceOfSatisfying(LinkedImageException.class,
                        e -> assertThat(e.reason()).isEqualTo(LinkedImageException.Reason.SOURCE_CHANGED));
        assertThatThrownBy(() -> sources.localFile(image)).isInstanceOf(LinkedImageException.class);
        assertThat(requests).hasValue(2);
    }

    @Test
    void requestsAnIiifRenditionForDisplaySizes() throws Exception {
        PageImage image = linked(4000, 6000);

        var rendition = sources.rendition(image, 1600);

        assertThat(rendition).isPresent();
        assertThat(paths).containsExactly("/svc/full/!1600,1600/0/default.jpg");
    }

    @Test
    void requestsARegionForSearchPreviews() throws Exception {
        PageImage image = linked(4000, 6000);

        sources.region(image, new PageImageSourceService.Region(100, 200, 200, 300), 1280);

        assertThat(paths).containsExactly("/svc/100,200,200,300/full/0/default.jpg");
    }

    @Test
    void refusesWhenLinkedImagesAreDisabled() {
        when(settings.isLinkedImagesEnabled()).thenReturn(false);

        assertThatThrownBy(() -> sources.localFile(linked(800, 1200)))
                .isInstanceOfSatisfying(LinkedImageException.class,
                        e -> assertThat(e.status()).isEqualTo(403));
        assertThat(requests).hasValue(0);
    }

    @Test
    void refusesHostsOutsideTheAllowedList() {
        when(settings.isLinkedImageHostAllowed(anyString())).thenReturn(false);

        assertThatThrownBy(() -> sources.localFile(linked(800, 1200)))
                .isInstanceOfSatisfying(LinkedImageException.class,
                        e -> assertThat(e.reason()).isEqualTo(LinkedImageException.Reason.HOST_NOT_ALLOWED));
        assertThat(requests).hasValue(0);
    }

    private PageImage linked(int width, int height) {
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/svc";
        PageImage image = new PageImage();
        image.setFileName("page.png");
        image.setMimeType("image/png");
        image.setSourceKind(PageImage.SourceKind.REMOTE);
        image.setRemoteUrl(base + "/full/full/0/default.png");
        image.setRemoteServiceUrl(base);
        image.setRemoteServiceVersion("2");
        image.setWidth(width);
        image.setHeight(height);
        return image;
    }

    private static byte[] png(int width, int height) {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY), "png", output);
            return output.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void acceptsRoundingOnNarrowRenditionsButRejectsAChangedShape() {
        assertThat(PageImageSourceService.sameShape(300, 12000, new PageImageSourceService.Dimensions(9, 320))).isTrue();
        assertThat(PageImageSourceService.sameShape(3000, 4000, new PageImageSourceService.Dimensions(240, 320))).isTrue();
        assertThat(PageImageSourceService.sameShape(3000, 4000, new PageImageSourceService.Dimensions(320, 240))).isFalse();
    }
}
