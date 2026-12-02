package de.uniwue.zpd.dachs.larex.backend.service.importer.annotation;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class IiifAnnotationDiscoveryTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void findsStructuredOcrAndAnnotationListsOnV2Canvases() {
        JsonNode canvas = mapper.readTree("""
                {
                  "@id": "https://example.org/canvas/1",
                  "seeAlso": [
                    {"@id": "https://example.org/alto/1.xml", "format": "application/xml",
                     "profile": "http://www.loc.gov/standards/alto/ns-v3#", "label": "ALTO"},
                    {"@id": "https://example.org/mets.xml", "format": "application/xml", "profile": "http://www.loc.gov/METS/"}
                  ],
                  "otherContent": [{"@id": "https://example.org/list/1", "@type": "sc:AnnotationList"}],
                  "images": [{"resource": {"@id": "https://example.org/img/1.jpg"}}]
                }
                """);

        List<IiifAnnotationSource> sources = IiifAnnotationDiscovery.discover(canvas, "2");

        assertThat(sources).extracting(IiifAnnotationSource::kind, IiifAnnotationSource::url).containsExactly(
                org.assertj.core.groups.Tuple.tuple(IiifAnnotationSource.Kind.ALTO, "https://example.org/alto/1.xml"),
                org.assertj.core.groups.Tuple.tuple(IiifAnnotationSource.Kind.ANNOTATIONS, "https://example.org/list/1"));
    }

    @Test
    void findsPageXmlAndInlineOrReferencedAnnotationPagesOnV3Canvases() {
        JsonNode canvas = mapper.readTree("""
                {
                  "id": "https://example.org/canvas/1",
                  "seeAlso": [{"id": "https://example.org/page/1.xml", "type": "Dataset", "format": "application/xml",
                               "profile": "http://schema.primaresearch.org/PAGE/gts/pagecontent/2019-07-15"}],
                  "annotations": [
                    {"id": "https://example.org/annos/1", "type": "AnnotationPage"},
                    {"id": "https://example.org/annos/inline", "type": "AnnotationPage", "items": [
                      {"type": "Annotation", "motivation": "supplementing",
                       "body": {"type": "TextualBody", "value": "Hello"},
                       "target": "https://example.org/canvas/1#xywh=0,0,10,10"}
                    ]}
                  ]
                }
                """);

        List<IiifAnnotationSource> sources = IiifAnnotationDiscovery.discover(canvas, "3");

        assertThat(sources).extracting(IiifAnnotationSource::kind).containsExactly(
                IiifAnnotationSource.Kind.PAGE_XML,
                IiifAnnotationSource.Kind.ANNOTATIONS,
                IiifAnnotationSource.Kind.ANNOTATIONS);
        assertThat(sources.get(2).inline()).isTrue();
        assertThat(sources.get(2).url()).isNull();
    }

    @Test
    void orderedCandidatesPreferStructuredOcr() {
        List<IiifAnnotationSource> sources = List.of(
                new IiifAnnotationSource(IiifAnnotationSource.Kind.ANNOTATIONS, "a", null, null, null, null),
                new IiifAnnotationSource(IiifAnnotationSource.Kind.HOCR, "h", null, null, null, null),
                new IiifAnnotationSource(IiifAnnotationSource.Kind.ALTO, "x", null, null, null, null));

        assertThat(IiifAnnotationSource.candidates(sources, IiifAnnotationSource.Selection.AUTO))
                .extracting(IiifAnnotationSource::url).containsExactly("x", "h", "a");
        assertThat(IiifAnnotationSource.candidates(sources, IiifAnnotationSource.Selection.ANNOTATIONS))
                .extracting(IiifAnnotationSource::url).containsExactly("a");
        assertThat(IiifAnnotationSource.candidates(sources, IiifAnnotationSource.Selection.NONE)).isEmpty();
    }
}
