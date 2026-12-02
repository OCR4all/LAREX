package de.uniwue.zpd.dachs.larex.backend.service.importer.annotation;

import com.maxnth.page4j.geometry.Point;
import com.maxnth.page4j.model.Page;
import com.maxnth.page4j.model.TextLine;
import com.maxnth.page4j.model.TextRegion;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WebAnnotationToPageTest {

    private static final String CANVAS = "https://example.org/canvas/1";
    private final ObjectMapper mapper = new ObjectMapper();

    private final WebAnnotationToPage.Target target =
            new WebAnnotationToPage.Target(CANVAS, "page.jpg", 500, 1000, 1000L, 2000L);

    @Test
    void groupsLinesIntoBlocksAndScalesCanvasCoordinatesToTheImage() {
        Page page = convert("""
                {"type": "AnnotationPage", "items": [
                  {"type": "Annotation", "motivation": "supplementing", "textGranularity": "block",
                   "body": {"type": "TextualBody", "value": "First line Second line"},
                   "target": "https://example.org/canvas/1#xywh=100,100,800,400"},
                  {"type": "Annotation", "motivation": "supplementing", "textGranularity": "line",
                   "body": {"type": "TextualBody", "value": "First line", "language": "de"},
                   "target": "https://example.org/canvas/1#xywh=100,100,800,200"},
                  {"type": "Annotation", "motivation": "supplementing", "textGranularity": "line",
                   "body": {"type": "TextualBody", "value": "<p>Second &amp; line</p>", "format": "text/html"},
                   "target": {"type": "SpecificResource", "source": "https://example.org/canvas/1",
                              "selector": {"type": "SvgSelector",
                                           "value": "<svg xmlns='http://www.w3.org/2000/svg'><polygon points='100,300 900,300 900,500 100,500'/></svg>"}}},
                  {"type": "Annotation", "motivation": "supplementing", "textGranularity": "line",
                   "body": {"type": "TextualBody", "value": "Other canvas"},
                   "target": "https://example.org/canvas/2#xywh=0,0,10,10"},
                  {"type": "Annotation", "motivation": "tagging",
                   "body": {"type": "TextualBody", "value": "a tag"},
                   "target": "https://example.org/canvas/1#xywh=0,0,10,10"}
                ]}
                """);

        assertThat(page.imageWidth()).isEqualTo(500);
        List<TextRegion> regions = page.regions().stream().map(TextRegion.class::cast).toList();
        assertThat(regions).hasSize(1);
        TextRegion region = regions.getFirst();
        assertThat(region.coords().points()).contains(new Point(50, 50), new Point(450, 250));
        assertThat(region.textLines()).extracting(line -> line.textEquivs().getFirst().unicode())
                .containsExactly("First line", "Second & line");
        TextLine first = region.textLines().getFirst();
        assertThat(first.coords().points()).contains(new Point(50, 50), new Point(450, 150));
        assertThat(first.primaryLanguage()).isNotNull();
    }

    @Test
    void readsOpenAnnotationListsAndAttachesComments() {
        Page page = convert("""
                {"@type": "sc:AnnotationList", "resources": [
                  {"@type": "oa:Annotation", "motivation": "sc:painting",
                   "resource": {"@type": "cnt:ContentAsText", "chars": "Rubric"},
                   "on": "https://example.org/canvas/1#xywh=0,0,1000,200"},
                  {"@type": "oa:Annotation", "motivation": "oa:commenting",
                   "resource": {"@type": "cnt:ContentAsText", "chars": "Faded ink"},
                   "on": {"@type": "oa:SpecificResource", "full": "https://example.org/canvas/1",
                          "selector": {"@type": "oa:FragmentSelector", "value": "xywh=100,50,100,50"}}}
                ]}
                """);

        TextRegion region = (TextRegion) page.regions().getFirst();
        assertThat(region.textEquivs().getFirst().unicode()).isEqualTo("Rubric");
        assertThat(region.comments()).isEqualTo("Faded ink");
        assertThat(region.coords().points()).contains(new Point(0, 0), new Point(499, 100));
    }

    @Test
    void returnsNothingWhenNoAnnotationTargetsTheCanvas() {
        var result = WebAnnotationToPage.convert(mapper.readTree("""
                {"type": "AnnotationPage", "items": [
                  {"type": "Annotation", "motivation": "supplementing",
                   "body": {"type": "TextualBody", "value": "Elsewhere"},
                   "target": "https://example.org/canvas/9#xywh=0,0,10,10"}
                ]}
                """), target, "test");

        assertThat(result).isEmpty();
    }

    @Test
    void parsesSvgPathsAndPercentFragments() {
        assertThat(WebAnnotationToPage.svg("<svg><path d='M10,10 L20,10 L20,20 Z'/></svg>").orElseThrow().points())
                .containsExactly(new Point(10, 10), new Point(20, 10), new Point(20, 20));
        assertThat(WebAnnotationToPage.fragment("#xywh=percent:10,10,50,50", 1000, 2000).orElseThrow().points())
                .contains(new Point(100, 200), new Point(600, 1200));
    }

    private Page convert(String json) {
        return WebAnnotationToPage.convert(mapper.readTree(json), target, "test").orElseThrow().page();
    }
}
