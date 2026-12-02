package de.uniwue.zpd.dachs.larex.backend.service.importer.annotation;

import com.sun.net.httpserver.HttpServer;
import de.uniwue.zpd.dachs.larex.backend.config.IiifProperties;
import de.uniwue.zpd.dachs.larex.backend.service.importer.IiifRemoteRequestThrottler;
import de.uniwue.zpd.dachs.larex.backend.service.importer.IiifRemoteUrlGuard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class IiifAnnotationImporterTest {

    private static final String ALTO = """
            <?xml version="1.0" encoding="UTF-8"?>
            <alto xmlns="http://www.loc.gov/standards/alto/ns-v4#">
              <Description><MeasurementUnit>pixel</MeasurementUnit></Description>
              <Layout>
                <Page ID="p1" WIDTH="2000" HEIGHT="3000" PHYSICAL_IMG_NR="1">
                  <PrintSpace HPOS="0" VPOS="0" WIDTH="2000" HEIGHT="3000">
                    <TextBlock ID="b1" HPOS="100" VPOS="200" WIDTH="800" HEIGHT="100">
                      <TextLine ID="l1" HPOS="100" VPOS="200" WIDTH="800" HEIGHT="100">
                        <String ID="s1" HPOS="100" VPOS="200" WIDTH="300" HEIGHT="100" CONTENT="Hello"/>
                        <SP/>
                        <String ID="s2" HPOS="500" VPOS="200" WIDTH="400" HEIGHT="100" CONTENT="World"/>
                      </TextLine>
                    </TextBlock>
                  </PrintSpace>
                </Page>
              </Layout>
            </alto>
            """;

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void convertsAltoServedAtAnotherResolutionToImagePixels() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        String url = serve("/alto.xml", ALTO, requests);
        IiifAnnotationImporter importer = importer();
        IiifAnnotationImporter.Session session = importer.session();
        List<IiifAnnotationSource> sources = List.of(
                new IiifAnnotationSource(IiifAnnotationSource.Kind.ALTO, url, "application/xml", null, null, null));
        IiifAnnotationImporter.Target target = new IiifAnnotationImporter.Target(
                "https://example.org/canvas/1", "page.jpg", 1000, 1500, 1000L, 1500L);

        IiifAnnotationImporter.Prepared prepared = importer.prepare(session, sources, IiifAnnotationSource.Selection.AUTO, target);
        importer.prepare(session, sources, IiifAnnotationSource.Selection.AUTO, target);

        assertThat(prepared.status()).isEqualTo(IiifAnnotationImporter.Status.READY);
        assertThat(prepared.formatLabel()).isEqualTo("ALTO");
        assertThat(prepared.lineCount()).isEqualTo(1);
        String pageXml = new String(prepared.pageXml(), StandardCharsets.UTF_8);
        assertThat(pageXml).contains("imageWidth=\"1000\"", "imageHeight=\"1500\"", "50,100");
        assertThat(requests).hasValue(1);
    }

    @Test
    void rejectsPageXmlThatCannotBeReadBeforeAnythingIsStored() {
        byte[] unreadable = """
                <PcGts xmlns="http://schema.primaresearch.org/PAGE/gts/pagecontent/2099-01-01">
                  <Page imageFilename="a.jpg" imageWidth="10" imageHeight="10"><TextRegion id="r1"/></Page>
                </PcGts>
                """.getBytes(StandardCharsets.UTF_8);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> IiifAnnotationImporter.requireReadablePageXml(unreadable))
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("could not be read");
    }

    @Test
    void fallsBackToTheNextSourceWhenOneFails() throws Exception {
        String alto = serve("/alto.xml", ALTO, new AtomicInteger());
        String missing = alto.replace("/alto.xml", "/missing.xml");
        List<IiifAnnotationSource> sources = List.of(
                new IiifAnnotationSource(IiifAnnotationSource.Kind.PAGE_XML, missing, null, null, null, null),
                new IiifAnnotationSource(IiifAnnotationSource.Kind.ALTO, alto, null, null, null, null));

        IiifAnnotationImporter.Prepared prepared = importer().prepare(importer().session(), sources,
                IiifAnnotationSource.Selection.AUTO,
                new IiifAnnotationImporter.Target("c", "page.jpg", 2000, 3000, null, null));

        assertThat(prepared.status()).isEqualTo(IiifAnnotationImporter.Status.READY);
        assertThat(prepared.source().url()).isEqualTo(alto);
    }

    @Test
    void reportsFailureWhenTheRequestedFormatDoesNotMatch() throws Exception {
        String url = serve("/doc.xml", ALTO, new AtomicInteger());
        List<IiifAnnotationSource> sources = List.of(
                new IiifAnnotationSource(IiifAnnotationSource.Kind.XML, url, "application/xml", null, null, null));

        IiifAnnotationImporter.Prepared prepared = importer().prepare(importer().session(), sources,
                IiifAnnotationSource.Selection.HOCR,
                new IiifAnnotationImporter.Target("c", "page.jpg", 2000, 3000, null, null));

        assertThat(prepared.status()).isEqualTo(IiifAnnotationImporter.Status.FAILED);
        assertThat(prepared.message()).contains("ALTO");
    }

    private IiifAnnotationImporter importer() {
        return new IiifAnnotationImporter(new IiifRemoteUrlGuard(true), mock(IiifRemoteRequestThrottler.class),
                new ObjectMapper(), new IiifProperties(), null, null, null, null, null, null);
    }

    private String serve(String path, String body, AtomicInteger requests) throws Exception {
        if (server == null) {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/missing.xml", exchange -> {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
            });
            server.start();
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        server.createContext(path, exchange -> {
            requests.incrementAndGet();
            exchange.getResponseHeaders().set("Content-Type", "application/xml");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }
}
