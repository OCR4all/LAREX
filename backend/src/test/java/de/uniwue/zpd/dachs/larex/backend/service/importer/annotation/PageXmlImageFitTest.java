package de.uniwue.zpd.dachs.larex.backend.service.importer.annotation;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class PageXmlImageFitTest {

    @Test
    void scalesEveryPointListToTheImageSize() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <PcGts xmlns="http://schema.primaresearch.org/PAGE/gts/pagecontent/2019-07-15">
                  <Metadata><Creator>x</Creator><Created>2020-01-01T00:00:00</Created><LastChange>2020-01-01T00:00:00</LastChange></Metadata>
                  <Page imageFilename="source.tif" imageWidth="2000" imageHeight="3000">
                    <TextRegion id="r1">
                      <Coords points="100,200 900,200 900,400 100,400"/>
                      <TextLine id="l1">
                        <Coords points="100,200 900,200 900,300 100,300"/>
                        <Baseline points="100,290 900,290"/>
                      </TextLine>
                    </TextRegion>
                  </Page>
                </PcGts>
                """;

        PageXmlImageFit.Fitted fitted = PageXmlImageFit.fit(xml.getBytes(StandardCharsets.UTF_8), "page.jpg", 1000, 1500);

        String result = new String(fitted.pageXml(), StandardCharsets.UTF_8);
        assertThat(fitted.scaled()).isTrue();
        assertThat(fitted.regionCount()).isEqualTo(1);
        assertThat(fitted.lineCount()).isEqualTo(1);
        assertThat(result).contains("imageFilename=\"page.jpg\"", "imageWidth=\"1000\"", "imageHeight=\"1500\"");
        assertThat(result).contains("points=\"50,100 450,100 450,200 50,200\"", "points=\"50,145 450,145\"");
    }

    @Test
    void clampsScaledPointsIntoTheImage() {
        assertThat(PageXmlImageFit.scalePoints("0,0 2000,3000", 0.5, 0.5, 999, 1499)).isEqualTo("0,0 999,1499");
    }
}
