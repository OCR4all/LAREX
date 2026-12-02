package de.uniwue.zpd.dachs.larex.backend.service.importer;

import com.sun.net.httpserver.HttpServer;
import de.uniwue.zpd.dachs.larex.backend.config.IiifProperties;
import de.uniwue.zpd.dachs.larex.backend.entity.ImageType;
import de.uniwue.zpd.dachs.larex.backend.service.admin.IiifSettingsService;
import de.uniwue.zpd.dachs.larex.backend.service.workspace.WorkspaceLinkedImagesService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class IiifLinkedImageResolverTest {

    private HttpServer server;
    private IiifSettingsService settings;
    private WorkspaceLinkedImagesService workspaces;
    private IiifLinkedImageResolver resolver;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] info = "{\"width\": 3000, \"height\": 4000}".getBytes(StandardCharsets.UTF_8);
        byte[] probe = jpeg();
        server.createContext("/svc", exchange -> {
            boolean isInfo = exchange.getRequestURI().getPath().endsWith("/info.json");
            byte[] body = isInfo ? info : probe;
            exchange.getResponseHeaders().set("Content-Type", isInfo ? "application/json" : "image/jpeg");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        settings = mock(IiifSettingsService.class);
        when(settings.isLinkedImageHostAllowed(anyString())).thenReturn(true);
        workspaces = mock(WorkspaceLinkedImagesService.class);
        when(workspaces.allowsLinking("ws")).thenReturn(true);
        IiifRemoteUrlGuard guard = new IiifRemoteUrlGuard(true);
        IiifRemoteRequestThrottler throttler = mock(IiifRemoteRequestThrottler.class);
        resolver = new IiifLinkedImageResolver(
                new IiifImageInfoClient(guard, throttler, new ObjectMapper()),
                new IiifImageDownloader(throttler, guard),
                settings,
                workspaces,
                new IiifProperties());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void takesTheSizeFromTheImageServiceAndProbesTheImageType() throws Exception {
        var linked = resolver.resolve("ws", payload(1500L, 2000L));

        assertThat(linked.width()).isEqualTo(3000);
        assertThat(linked.height()).isEqualTo(4000);
        assertThat(linked.serviceUrl()).isEqualTo(base());
        assertThat(linked.extension()).isEqualTo("jpg");
        assertThat(linked.imageType()).isEqualTo(ImageType.GRAYSCALE);
    }

    @Test
    void linksTheFullSizeImageWhenTheManifestPointsAtAResizedCopy() throws Exception {
        var linked = resolver.resolve("ws", payload(base() + "/full/1000,/0/default.jpg", 3000L, 4000L, base(), "3"));

        assertThat(linked.url()).isEqualTo(base() + "/full/max/0/default.jpg");
        assertThat(linked.width()).isEqualTo(3000);
        assertThat(linked.height()).isEqualTo(4000);
    }

    @Test
    void requestsTheLargestAllowedSizeWhenTheServiceLimitsIt() {
        var info = new IiifImageInfoClient.ImageInfo(3000, 4000, 1500, 0, 0);

        assertThat(info.largestSize()).containsExactly(1125, 1500);
        assertThat(IiifLinkedImageResolver.fullSizeUrl("https://iiif.example/svc/", "2", info))
                .isEqualTo("https://iiif.example/svc/full/1125,1500/0/default.jpg");
    }

    @Test
    void measuresAResizedImageWithoutAServiceInsteadOfTrustingTheManifestSize() throws Exception {
        var linked = resolver.resolve("ws", payload(base() + "/full/!500,500/0/default.jpg", 3000L, 4000L, null, null));

        assertThat(linked.width()).isEqualTo(64);
        assertThat(linked.height()).isEqualTo(64);
    }

    @Test
    void recognisesResizedImageRequests() {
        assertThat(IiifLinkedImageResolver.isResizedRequest("https://x.example/svc/full/full/0/default.jpg")).isFalse();
        assertThat(IiifLinkedImageResolver.isResizedRequest("https://x.example/svc/full/max/0/default.jpg")).isFalse();
        assertThat(IiifLinkedImageResolver.isResizedRequest("https://x.example/svc/full/1000,/0/default.jpg")).isTrue();
        assertThat(IiifLinkedImageResolver.isResizedRequest("https://x.example/svc/0,0,10,10/full/0/default.jpg")).isTrue();
        assertThat(IiifLinkedImageResolver.isResizedRequest("https://x.example/images/page-1.jpg")).isFalse();
    }

    @Test
    void refusesWhenTheWorkspaceNoLongerAllowsLinking() {
        when(workspaces.allowsLinking("ws")).thenReturn(false);

        assertThatThrownBy(() -> resolver.resolve("ws", payload(null, null)))
                .hasMessageContaining("no longer allowed");
    }

    @Test
    void refusesHostsOutsideTheAllowedList() {
        when(settings.isLinkedImageHostAllowed(anyString())).thenReturn(false);

        assertThatThrownBy(() -> resolver.resolve("ws", payload(null, null)))
                .hasMessageContaining("not on the instance's list");
    }

    private IiifJobCanvasPayload payload(Long width, Long height) {
        return payload(base() + "/full/full/0/default.jpg", width, height, base(), "2");
    }

    private IiifJobCanvasPayload payload(String imageUrl, Long width, Long height, String serviceUrl, String serviceVersion) {
        return new IiifJobCanvasPayload("canvas-1", "Page 1", 0, 1000, "Page 1", "Page 1", null, "IMPORT",
                imageUrl, null, null, null, null, null, null, null, null, false,
                new IiifCanvasSource(width, height, width, height, serviceUrl, serviceVersion, List.of()));
    }

    private String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/svc";
    }

    private static byte[] jpeg() throws Exception {
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_BYTE_GRAY);
        for (int x = 0; x < 64; x++) {
            for (int y = 0; y < 64; y++) {
                image.getRaster().setSample(x, y, 0, (x * 4 + y) % 256);
            }
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", output);
        return output.toByteArray();
    }
}
