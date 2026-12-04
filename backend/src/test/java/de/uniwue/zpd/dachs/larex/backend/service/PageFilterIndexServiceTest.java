package de.uniwue.zpd.dachs.larex.backend.service;

import de.uniwue.zpd.dachs.larex.backend.dto.page.core.PageDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.readingorder.ReadingOrderDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.region.RegionDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.region.RegionKind;
import de.uniwue.zpd.dachs.larex.backend.dto.page.text.GlyphDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.text.TextContentVariantDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.text.TextLineDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.text.WordDto;
import de.uniwue.zpd.dachs.larex.backend.entity.Page;
import de.uniwue.zpd.dachs.larex.backend.entity.PageConfidenceIndex;
import de.uniwue.zpd.dachs.larex.backend.entity.PageLabelIndex;
import de.uniwue.zpd.dachs.larex.backend.entity.PageTextContent;
import de.uniwue.zpd.dachs.larex.backend.entity.PageXml;
import de.uniwue.zpd.dachs.larex.backend.entity.PageXmlAttributeIndex;
import de.uniwue.zpd.dachs.larex.backend.entity.Project;
import de.uniwue.zpd.dachs.larex.backend.entity.XmlSchema;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageConfidenceIndexRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageLabelIndexRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageTextContentRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageXmlRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageXmlAttributeIndexRepository;
import de.uniwue.zpd.dachs.larex.backend.service.annotation.application.AnnotationProcessingService;
import de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterIndexService;
import de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterCriteriaBuilder;
import de.uniwue.zpd.dachs.larex.backend.service.search.SearchLexiconRebuildScheduler;
import de.uniwue.zpd.dachs.larex.backend.service.search.SearchLexiconService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;


import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterCriteriaBuilder.matchAll;
import static de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterCriteriaBuilder.matchAny;
import static de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterCriteriaBuilder.withOperator;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PageFilterIndexServiceTest {

    @TempDir
    Path tempDir;

    @Mock
    private PageRepository pageRepository;

    @Mock
    private PageXmlRepository pageXmlRepository;

    @Mock
    private PageTextContentRepository textContentRepository;

    @Mock
    private PageLabelIndexRepository labelIndexRepository;

    @Mock
    private PageConfidenceIndexRepository confidenceIndexRepository;
    @Mock
    private PageXmlAttributeIndexRepository xmlAttributeIndexRepository;

    @Mock
    private AnnotationProcessingService annotationProcessingService;
    @Mock
    private SearchLexiconService searchLexiconService;

    @Mock
    private SearchLexiconRebuildScheduler lexiconRebuildScheduler;

    @Mock
    private PlatformTransactionManager transactionManager;

    private PageFilterIndexService service;

    @BeforeEach
    void setUp() {
        service = new PageFilterIndexService(
            pageRepository,
            pageXmlRepository,
            textContentRepository,
            labelIndexRepository,
            confidenceIndexRepository,
            xmlAttributeIndexRepository,
            annotationProcessingService,
            searchLexiconService,
            lexiconRebuildScheduler,
            tempDir.toString(),
            transactionManager
        );
    }

    @Test
    void rebuildProjectIndex_indexesPagesInSeparateBatchTransactions() {
        List<String> pageIds = new ArrayList<>();
        for (int index = 0; index < 120; index++) {
            pageIds.add("page-" + index);
        }
        when(pageRepository.findIdsByProjectId("project-1")).thenReturn(pageIds);
        when(pageRepository.findAllById(anyList())).thenAnswer(invocation -> {
            List<String> ids = invocation.getArgument(0);
            return ids.stream().map(id -> page(id, "project-1")).toList();
        });
        when(pageXmlRepository.findByPage_Id(any())).thenReturn(Optional.empty());

        service.rebuildProjectIndex("project-1");

        // 120 pages in batches of 50: three transactions, each loading only its own pages.
        verify(transactionManager, times(3)).getTransaction(any());
        verify(transactionManager, times(3)).commit(any());
        ArgumentCaptor<List<String>> batches = ArgumentCaptor.forClass(List.class);
        verify(pageRepository, times(3)).findAllById(batches.capture());
        assertEquals(List.of(50, 50, 20), batches.getAllValues().stream().map(List::size).toList());
        verify(searchLexiconService).rebuildProjectLexicon("project-1");
    }

    @Test
    void indexPage_afterEditorSaveCombinesDtoWithLightweightSourceAttributePass() throws Exception {
        Page page = page("page-1", "project-1");
        Files.writeString(tempDir.resolve("saved.xml"), """
            <PcGts xmlns="http://schema.primaresearch.org/PAGE/gts/pagecontent/2019-07-15">
              <Page imageFilename="image.png" imageWidth="100" imageHeight="200" comments=" raw value "/>
            </PcGts>
            """);
        PageXml xml = new PageXml();
        xml.setSchema(XmlSchema.PAGE_XML);
        xml.setFilePath("saved.xml");
        when(pageXmlRepository.findByPage_Id(page.getId())).thenReturn(Optional.of(xml));

        service.indexPage(page, pageDto(List.of(), null, null));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Iterable<PageXmlAttributeIndex>> captor = ArgumentCaptor.forClass(
            (Class<Iterable<PageXmlAttributeIndex>>) (Class<?>) Iterable.class
        );
        verify(xmlAttributeIndexRepository).saveAll(captor.capture());
        Set<String> attributes = streamOf(captor.getValue()).stream()
            .map(attribute -> attribute.getElementName() + "@" + attribute.getAttributeName() + "=" + attribute.getAttributeValue())
            .collect(Collectors.toSet());
        assertTrue(attributes.contains("Page@comments= raw value "));
        assertTrue(attributes.contains("Page@imageFilename=image.png"));
    }

    @Test
    void indexPage_generatesCanonicalLabelTokens() {
        Page page = page("page-1", "project-1");
        TextLineDto line = textLine(
            "line-1",
            "readingOrder { index:1; level:body; }",
            List.of(),
            List.of(),
            null
        );

        List<RegionDto> regions = List.of(
            region("r1", RegionKind.TextRegion, "paragraph", null, List.of(), List.of(line), null),
            region("r2", RegionKind.TextRegion, "heading", null, List.of(), List.of(), null),
            region("r3", RegionKind.ImageRegion, "logo", null, List.of(), List.of(), null),
            region("r4", RegionKind.GraphicRegion, null, "structure { type:diagram; }", List.of(), List.of(), null)
        );

        service.indexPage(page, pageDto(regions, null, null));

        ArgumentCaptor<Iterable<PageLabelIndex>> captor = ArgumentCaptor.forClass(Iterable.class);
        verify(labelIndexRepository).saveAll(captor.capture());

        Set<String> tokens = streamOf(captor.getValue())
            .stream()
            .map(PageLabelIndex::getLabelId)
            .collect(Collectors.toSet());

        assertTrue(tokens.contains("region|kind=TextRegion"));
        assertTrue(tokens.contains("region|kind=TextRegion|textType=paragraph"));
        assertTrue(tokens.contains("region|kind=TextRegion|textType=heading"));
        assertTrue(tokens.contains("region|kind=ImageRegion|subType=logo"));
        assertTrue(tokens.contains("region|kind=GraphicRegion|subType=diagram"));
        assertTrue(tokens.contains("line|customKey=readingOrder"));
        assertTrue(tokens.contains("line|customKey=readingOrder|pairs=index=1,level=body"));
    }

    @Test
    void indexPage_indexesUnicodeAcrossRegionLineWordAndGlyph() {
        Page page = page("page-1", "project-1");

        GlyphDto glyph = glyph(
            "glyph-1",
            List.of(variant("glyph unicode", 0.55, 0)),
            0.67
        );
        WordDto word = word(
            "word-1",
            List.of(variant("word unicode", 0.66, 0)),
            List.of(glyph),
            0.75
        );
        TextLineDto line = textLine(
            "line-1",
            null,
            List.of(variant("line unicode", 0.77, 0)),
            List.of(word),
            0.81
        );
        RegionDto region = region(
            "region-1",
            RegionKind.TextRegion,
            "paragraph",
            null,
            List.of(variant("region unicode", 0.88, 0)),
            List.of(line),
            0.9
        );

        service.indexPage(page, pageDto(List.of(region), 0.91, null));

        ArgumentCaptor<Iterable<PageTextContent>> textCaptor = ArgumentCaptor.forClass(Iterable.class);
        verify(textContentRepository).saveAll(textCaptor.capture());
        List<PageTextContent> rows = streamOf(textCaptor.getValue());

        Set<String> indexedTexts = rows.stream().map(PageTextContent::getTextContent).collect(Collectors.toSet());
        assertTrue(indexedTexts.contains("region unicode"));
        assertTrue(indexedTexts.contains("line unicode"));
        assertTrue(indexedTexts.contains("word unicode"));
        assertTrue(indexedTexts.contains("glyph unicode"));

        PageTextContent regionRow = rows.stream()
            .filter(row -> "region unicode".equals(row.getTextContent()))
            .findFirst()
            .orElseThrow();
        assertEquals(null, regionRow.getTextLineId());
        assertEquals(PageTextContent.ElementKind.REGION, regionRow.getElementKind());
        assertEquals(0.88, regionRow.getConfidence());

        PageTextContent glyphRow = rows.stream()
            .filter(row -> "glyph unicode".equals(row.getTextContent()))
            .findFirst()
            .orElseThrow();
        assertEquals("line-1", glyphRow.getTextLineId());
        assertEquals("region-1", glyphRow.getRegionId());
        assertEquals(PageTextContent.ElementKind.GLYPH, glyphRow.getElementKind());
        assertEquals("glyph-1", glyphRow.getElementId());

        ArgumentCaptor<Iterable<PageConfidenceIndex>> confidenceCaptor = ArgumentCaptor.forClass(Iterable.class);
        verify(confidenceIndexRepository).saveAll(confidenceCaptor.capture());
        Set<PageConfidenceIndex.ElementType> confidenceTypes = streamOf(confidenceCaptor.getValue())
            .stream()
            .map(PageConfidenceIndex::getElementType)
            .collect(Collectors.toCollection(() -> EnumSet.noneOf(PageConfidenceIndex.ElementType.class)));

        assertTrue(confidenceTypes.contains(PageConfidenceIndex.ElementType.PAGE));
        assertTrue(confidenceTypes.contains(PageConfidenceIndex.ElementType.TEXTEQUIV));
    }

    @Test
    void indexPage_indexesCommentAttributesAsCommentEntries() {
        Page page = page("page-1", "project-1");

        TextLineDto line = new TextLineDto(
            "line-1",
            null,
            null,
            List.of(new TextContentVariantDto("line unicode", null, 0.77, 0, null, null, "variant comment")),
            List.of(),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            0.81,
            null,
            null,
            "line comment"
        );
        RegionDto region = region(
            "region-1",
            RegionKind.TextRegion,
            "paragraph",
            null,
            List.of(),
            List.of(line),
            0.9,
            "region comment"
        );

        service.indexPage(page, pageDto(List.of(region), 0.91, null));

        ArgumentCaptor<Iterable<PageTextContent>> textCaptor = ArgumentCaptor.forClass(Iterable.class);
        verify(textContentRepository).saveAll(textCaptor.capture());
        List<PageTextContent> rows = streamOf(textCaptor.getValue());

        Set<String> indexedCommentTexts = rows.stream()
            .filter(PageTextContent::isCommentEntry)
            .map(PageTextContent::getTextContent)
            .collect(Collectors.toSet());

        assertTrue(indexedCommentTexts.contains("region comment"));
        assertTrue(indexedCommentTexts.contains("line comment"));
        assertTrue(indexedCommentTexts.contains("variant comment"));

        Map<String, PageTextContent> commentsByText = rows.stream()
            .filter(PageTextContent::isCommentEntry)
            .collect(Collectors.toMap(PageTextContent::getTextContent, row -> row));
        assertEquals(null, commentsByText.get("region comment").getTextLineId());
        assertEquals("region-1", commentsByText.get("region comment").getRegionId());
        assertEquals(PageTextContent.ElementKind.REGION, commentsByText.get("region comment").getElementKind());
        assertEquals("line-1", commentsByText.get("line comment").getTextLineId());
        assertEquals(PageTextContent.ElementKind.LINE, commentsByText.get("line comment").getElementKind());
        assertEquals("line-1", commentsByText.get("variant comment").getTextLineId());
    }

    @Test
    void filterPages_appliesGlobalAndAcrossGroups() {
        String projectId = "project-1";

        Page taggedPage = page("page-2", projectId);
        taggedPage.setTags(List.of("tag-A"));
        Page otherTaggedPage = page("page-3", projectId);
        otherTaggedPage.setTags(List.of("tag-A"));
        when(pageRepository.findByProjectId(projectId)).thenReturn(List.of(taggedPage, otherTaggedPage));

        when(textContentRepository.findPageIdsByProjectIdAndTextContentContaining(projectId, "needle"))
            .thenReturn(List.of("page-1", "page-2"));
        when(labelIndexRepository.findPageIdsByProjectIdAndAllLabelIds(projectId, List.of("L1", "L2"), 2))
            .thenReturn(List.of("page-2", "page-3"));
        when(confidenceIndexRepository.findPageIdsByProjectIdAndConfidenceRangeAndElementTypes(
            eq(projectId),
            eq(0.3),
            eq(0.8),
            anyList()
        )).thenReturn(List.of("page-2", "page-4"));

        Set<String> result = filter(projectId, matchAll()
            .textContent("needle")
            .labelIds(List.of("L1", "L2"))
            .tags(List.of("tag-A"))
            .confidence(0.3, 0.8, List.of("TEXTEQUIV")));

        assertEquals(Set.of("page-2"), result);
    }

    @Test
    void filterPages_appliesGlobalOrAcrossGroups() {
        String projectId = "project-1";

        Page tagPage = page("page-3", projectId);
        tagPage.setTags(List.of("tag-A"));
        when(pageRepository.findByProjectId(projectId)).thenReturn(List.of(tagPage));

        when(textContentRepository.findPageIdsByProjectIdAndTextContentContaining(projectId, "needle"))
            .thenReturn(List.of("page-1"));
        when(labelIndexRepository.findPageIdsByProjectIdAndLabelIdsIn(projectId, List.of("L1")))
            .thenReturn(List.of("page-2"));
        when(confidenceIndexRepository.findPageIdsByProjectIdAndConfidenceRangeAndElementTypes(
            eq(projectId),
            anyDouble(),
            anyDouble(),
            anyList()
        )).thenReturn(List.of("page-4"));

        Set<String> result = filter(projectId, matchAny()
            .textContent("needle")
            .labelIds(List.of("L1"))
            .tags(List.of("tag-A"))
            .confidence(0.1, 0.9, List.of("PAGE")));

        assertEquals(Set.of("page-1", "page-2", "page-3", "page-4"), result);
    }

    @Test
    void filterPages_negatesImageRegionBeforeCombiningWithPageState() {
        String projectId = "project-1";
        List<String> labels = List.of("region|kind=ImageRegion");
        List<Page> accessiblePages = List.of(
            page("done-with-image", projectId), page("done-without-image", projectId),
            page("open-with-image", projectId), page("open-without-image", projectId)
        );
        List<String> labelMatches = List.of("done-with-image", "open-with-image");
        when(labelIndexRepository.findPageIdsByProjectIdAndAllLabelIds(projectId, labels, 1)).thenReturn(labelMatches);
        when(labelIndexRepository.findPageIdsByProjectIdAndLabelIdsIn(projectId, labels)).thenReturn(labelMatches);
        when(pageRepository.findIdsByProjectIdAndWorkflowStateIn(projectId, Set.of(Page.WorkflowState.DONE)))
            .thenReturn(List.of("done-with-image", "done-without-image"));

        assertEquals(Set.of("done-without-image"), service.filterPages(projectId,
            matchAll().labelIds(labels).workflowStates(List.of("DONE")).negated("labels").build(),
            Set.of(), accessiblePages));
        assertEquals(Set.of("done-with-image", "done-without-image", "open-without-image"), service.filterPages(projectId,
            matchAny().labelIds(labels).workflowStates(List.of("DONE")).negated("labels").build(),
            Set.of(), accessiblePages));
    }

    @Test
    void filterPages_confidenceTypesDefaultToAllWhenNoneSelected() {
        String projectId = "project-1";
        when(confidenceIndexRepository.findPageIdsByProjectIdAndConfidenceRangeAndElementTypes(
            eq(projectId),
            eq(0.2),
            eq(0.6),
            anyList()
        )).thenReturn(List.of("page-9"));

        filter(projectId, matchAny().confidence(0.2, 0.6, null));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PageConfidenceIndex.ElementType>> typesCaptor = ArgumentCaptor.forClass((Class<List<PageConfidenceIndex.ElementType>>) (Class<?>) List.class);
        verify(confidenceIndexRepository).findPageIdsByProjectIdAndConfidenceRangeAndElementTypes(
            eq(projectId),
            eq(0.2),
            eq(0.6),
            typesCaptor.capture()
        );

        Set<PageConfidenceIndex.ElementType> actual = new HashSet<>(typesCaptor.getValue());
        assertEquals(EnumSet.allOf(PageConfidenceIndex.ElementType.class), actual);
    }

    @Test
    void filterPages_confidenceOnlyReturnsEmptyWhenNoMatch() {
        String projectId = "project-1";
        when(confidenceIndexRepository.findPageIdsByProjectIdAndConfidenceRangeAndElementTypes(
            eq(projectId),
            eq(0.4),
            eq(0.5),
            anyList()
        )).thenReturn(Collections.emptyList());

        Set<String> result = filter(projectId, matchAll().confidence(0.4, 0.5, List.of("COORDS")));

        assertTrue(result.isEmpty());
    }

    @Test
    void filterPages_withHasCommentsOnly_returnsCommentMatchedPages() {
        String projectId = "project-1";
        when(textContentRepository.findPageIdsByProjectIdWithComments(projectId))
            .thenReturn(List.of("page-2", "page-4"));

        Set<String> result = filter(projectId, matchAll().hasComments(true));

        assertEquals(Set.of("page-2", "page-4"), result);
    }

    @Test
    void filterPages_commentsTextSearchesOnlyDedicatedCommentEntries() {
        String projectId = "project-1";
        when(textContentRepository.findPageIdsByProjectIdAndCommentContaining(projectId, "review me"))
            .thenReturn(List.of("page-3"));

        Set<String> result = filter(projectId, matchAll().hasComments(true).commentText("  review me  "));

        assertEquals(Set.of("page-3"), result);
        verify(textContentRepository, never()).findPageIdsByProjectIdWithComments(projectId);
    }

    @Test
    void filterPages_combinesRepeatedScopedAndUnscopedXmlAttributePredicates() {
        String projectId = "project-1";
        when(xmlAttributeIndexRepository.findPageIdsWithAttribute(projectId, "TextLine", "comments"))
            .thenReturn(List.of("page-1", "page-2"));
        when(xmlAttributeIndexRepository.findPageIdsWithAttributeValueContaining(projectId, null, "custom", "readingOrder"))
            .thenReturn(List.of("page-2", "page-3"));

        Set<String> result = filter(projectId, matchAll().xmlAttributeFilters(
            new PageFilterIndexService.XmlAttributePredicate("TextLine", "comments", "exists", null),
            new PageFilterIndexService.XmlAttributePredicate(null, "custom", "contains", "readingOrder")
        ));

        assertEquals(Set.of("page-2"), result);
        assertEquals(Set.of("page-1"), filter(projectId, matchAll().xmlAttributeFilters(
            new PageFilterIndexService.XmlAttributePredicate("TextLine", "comments", "not_exists", null, true),
            new PageFilterIndexService.XmlAttributePredicate(null, "custom", "contains", "readingOrder", true)
        )));
    }

    @Test
    void filterPages_negativeAttributeOperatorIncludesPagesWithoutXml() {
        String projectId = "project-1";
        when(pageRepository.findByProjectId(projectId)).thenReturn(List.of(
            page("page-with-match", projectId),
            page("page-with-other-value", projectId),
            page("page-without-xml", projectId)
        ));
        when(xmlAttributeIndexRepository.findPageIdsWithAttributeValue(projectId, null, "comments", "reviewed"))
            .thenReturn(List.of("page-with-match"));

        Set<String> result = filter(projectId, matchAll().xmlAttributeFilters(
            new PageFilterIndexService.XmlAttributePredicate(null, "comments", "not_equals", "reviewed")));

        assertEquals(Set.of("page-with-other-value", "page-without-xml"), result);
    }

    @Test
    void filterPages_supportsExactNotExistsAndNotContainsAttributeOperators() {
        String projectId = "project-1";
        when(pageRepository.findByProjectId(projectId)).thenReturn(List.of(
            page("page-1", projectId), page("page-2", projectId), page("page-3", projectId)
        ));
        when(xmlAttributeIndexRepository.findPageIdsWithAttributeValue(projectId, "Page", "imageFilename", "one.png"))
            .thenReturn(List.of("page-1"));
        when(xmlAttributeIndexRepository.findPageIdsWithAttribute(projectId, null, "comments"))
            .thenReturn(List.of("page-1", "page-2"));
        when(xmlAttributeIndexRepository.findPageIdsWithAttributeValueContaining(projectId, "TextLine", "custom", "readingOrder"))
            .thenReturn(List.of("page-2"));

        assertEquals(Set.of("page-1"), filterByXmlPredicate(projectId,
            new PageFilterIndexService.XmlAttributePredicate("Page", "imageFilename", "equals", "one.png")));
        assertEquals(Set.of("page-3"), filterByXmlPredicate(projectId,
            new PageFilterIndexService.XmlAttributePredicate(null, "comments", "not_exists", null)));
        assertEquals(Set.of("page-1", "page-3"), filterByXmlPredicate(projectId,
            new PageFilterIndexService.XmlAttributePredicate("TextLine", "custom", "not_contains", "readingOrder")));
    }

    @Test
    void filterPages_unifiesWorkflowAnnotationAndUserOpenTasksUnderGlobalOr() {
        String projectId = "project-1";
        when(pageRepository.findIdsByProjectIdAndWorkflowStateIn(projectId, Set.of(Page.WorkflowState.DONE)))
            .thenReturn(List.of("done-page"));
        when(pageXmlRepository.findPageIdsByProjectId(projectId)).thenReturn(List.of("xml-page"));

        Set<String> result = service.filterPages(projectId,
            matchAny().workflowStates(List.of("DONE")).annotationPresence("with_xml").onlyWithOpenSubtasks(true).build(),
            Set.of("task-page"), null);

        assertEquals(Set.of("done-page", "xml-page", "task-page"), result);
    }

    @Test
    void filterPages_matchesDifferencesOnTheSameLineUsingProjectTextIndexes() throws Exception {
        String projectId = "project-1";
        Page matchingText = page("same-text", projectId);
        matchingText.getProject().setDefaultGtIndex(3);
        matchingText.getProject().setDefaultRecognitionIndicesList(List.of(4, -1));
        Page emptyRecognition = page("empty-recognition", projectId);
        Page missingGroundTruth = page("missing-gt", projectId);
        Page noXml = page("no-xml", projectId);
        List<Page> pages = List.of(matchingText, emptyRecognition, missingGroundTruth, noXml);
        PageXml matchingTextXml = pageXml(matchingText);
        PageXml emptyRecognitionXml = pageXml(emptyRecognition);
        PageXml missingGroundTruthXml = pageXml(missingGroundTruth);
        when(pageXmlRepository.findByPage_IdIn(pages.stream().map(Page::getId).toList()))
                .thenReturn(List.of(matchingTextXml, emptyRecognitionXml, missingGroundTruthXml));
        when(annotationProcessingService.parsePageXmlForScan(matchingTextXml)).thenReturn(pageWithLines(
                textLine("line-1", null, List.of(variant("same", null, 3), variant("same", null, 4), variant("ignored", null, 1)),
                        List.of(word("word", List.of(variant("ignored word", null, 4)), null, null)), null),
                textLine("line-2", null, List.of(variant("different line", null, 3), variant("different line", null, 4)), null, null),
                textLine("line-3", null, List.of(variant(" ", null, 3), variant(null, null, 4)), null, null)
        ));
        when(annotationProcessingService.parsePageXmlForScan(emptyRecognitionXml)).thenReturn(pageWithLines(
                textLine("line", null, List.of(variant("ground truth", null, 3), variant(null, null, 4)), null, null)
        ));
        when(annotationProcessingService.parsePageXmlForScan(missingGroundTruthXml)).thenReturn(pageWithLines(
                textLine("line", null, List.of(variant("unindexed recognition", null, null)), null, null)
        ));

        assertEquals(Set.of("empty-recognition", "missing-gt"), filterByTextMismatch(projectId, pages, null, "and"));

        when(textContentRepository.findPageIdsByProjectIdAndTextContentContaining(projectId, "search"))
                .thenReturn(List.of("same-text"));
        when(pageXmlRepository.findByPage_IdIn(List.of("same-text"))).thenReturn(List.of(matchingTextXml));
        when(pageXmlRepository.findByPage_IdIn(List.of("empty-recognition", "missing-gt", "no-xml")))
                .thenReturn(List.of(emptyRecognitionXml, missingGroundTruthXml));

        assertEquals(Set.of(), filterByTextMismatch(projectId, pages, "search", "and"));
        assertEquals(Set.of("same-text", "empty-recognition", "missing-gt"),
                filterByTextMismatch(projectId, pages, "search", "or"));
        assertEquals(Set.of("same-text", "no-xml"), service.filterPages(projectId,
                matchAny().textContent("search").hasTextMismatch(true).negated("textMismatch").build(), Set.of(), pages));
        assertEquals(Set.of("empty-recognition", "missing-gt"), service.filterPages(projectId,
                matchAll().textContent("search").hasTextMismatch(true).negated("textContent").build(), Set.of(), pages));
        verify(annotationProcessingService, times(3)).parsePageXmlForScan(any(PageXml.class));
    }

    @Test
    void filterPages_comparesRecognitionAgainstUnindexedGroundTruth() throws Exception {
        String projectId = "project-1";
        Page sameText = page("same-text", projectId);
        sameText.getProject().setDefaultGtIndex(-1);
        sameText.getProject().setDefaultRecognitionIndicesList(List.of(0));
        Page differentText = page("different-text", projectId);
        List<Page> pages = List.of(sameText, differentText);
        PageXml sameTextXml = pageXml(sameText);
        PageXml differentTextXml = pageXml(differentText);
        when(pageXmlRepository.findByPage_IdIn(pages.stream().map(Page::getId).toList()))
                .thenReturn(List.of(sameTextXml, differentTextXml));
        when(annotationProcessingService.parsePageXmlForScan(sameTextXml)).thenReturn(pageWithLines(
                textLine("line", null, List.of(variant("same", null, null), variant("same", null, 0)), null, null)
        ));
        when(annotationProcessingService.parsePageXmlForScan(differentTextXml)).thenReturn(pageWithLines(
                textLine("line", null, List.of(variant("ground truth", null, null), variant("prediction", null, 0)), null, null)
        ));

        assertEquals(Set.of("different-text"), filterByTextMismatch(projectId, pages, null, "and"));
    }

    @Test
    void filterPages_refreshesCachedTextMismatchesWhenTextIndexesOrFileChange() throws Exception {
        String projectId = "project-1";
        Page page = page("page-1", projectId);
        PageXml xml = pageXml(page);
        when(pageXmlRepository.findByPage_IdIn(List.of(page.getId()))).thenReturn(List.of(xml));
        PageDto original = pageWithLines(textLine("line", null,
                List.of(variant("same", null, 0), variant("same", null, 1), variant("different", null, 2)), null, null));
        PageDto updated = pageWithLines(textLine("line", null,
                List.of(variant("same", null, 0), variant("different", null, 1)), null, null));
        when(annotationProcessingService.parsePageXmlForScan(xml)).thenReturn(original, original, updated);

        assertEquals(Set.of(), filterByTextMismatch(projectId, List.of(page), null, "and"));

        page.getProject().setDefaultRecognitionIndicesList(List.of(2));
        assertEquals(Set.of(page.getId()), filterByTextMismatch(projectId, List.of(page), null, "and"));

        page.getProject().setDefaultRecognitionIndicesList(List.of(1));
        Path path = tempDir.resolve(xml.getFilePath());
        FileTime previousModifiedAt = Files.getLastModifiedTime(path);
        Files.writeString(path, "v2");
        Files.setLastModifiedTime(path, FileTime.from(previousModifiedAt.toInstant().plusSeconds(10)));
        assertEquals(Set.of(page.getId()), filterByTextMismatch(projectId, List.of(page), null, "and"));
        verify(annotationProcessingService, times(3)).parsePageXmlForScan(xml);
    }

    private Set<String> filterByTextMismatch(String projectId, List<Page> pages, String text, String operator) {
        return service.filterPages(projectId,
                withOperator(operator).textContent(text).hasTextMismatch(true).build(), Set.of(), pages);
    }

    private PageXml pageXml(Page page) throws Exception {
        PageXml xml = new PageXml();
        xml.setId("xml-" + page.getId());
        xml.setSchema(XmlSchema.PAGE_XML);
        xml.setPage(page);
        xml.setFilePath(xml.getId() + ".xml");
        Files.writeString(tempDir.resolve(xml.getFilePath()), "v1");
        return xml;
    }

    private static PageDto pageWithLines(TextLineDto... lines) {
        return pageDto(List.of(region("region", RegionKind.TextRegion, null, null, null, List.of(lines), null)), null, null);
    }

    @Test
    void getMatchingTextLineIds_skipsBlankQueries() {
        List<String> result = service.getMatchingTextLineIds("page-1", "   ");

        assertTrue(result.isEmpty());
        verify(textContentRepository, never()).findTextLineIdsByPageIdAndTextContentContaining(eq("page-1"), eq("   "));
    }

    @Test
    void getMatchingTextRegionIds_skipsBlankQueries() {
        List<String> result = service.getMatchingTextRegionIds("page-1", "   ");

        assertTrue(result.isEmpty());
        verify(textContentRepository, never()).findRegionIdsByPageIdAndTextContentContaining(eq("page-1"), eq("   "));
    }

    private static Page page(String pageId, String projectId) {
        Project project = new Project();
        project.setId(projectId);

        Page page = new Page();
        page.setId(pageId);
        page.setProject(project);
        page.setTags(new ArrayList<>());
        return page;
    }

    private Set<String> filterByXmlPredicate(
            String projectId,
            PageFilterIndexService.XmlAttributePredicate predicate) {
        return filter(projectId, matchAll().xmlAttributeFilters(predicate));
    }

    private Set<String> filter(String projectId, PageFilterCriteriaBuilder criteria) {
        return service.filterPages(projectId, criteria.build(), Set.of(), null);
    }

    private static PageDto pageDto(List<RegionDto> regions, Double confidence, ReadingOrderDto readingOrder) {
        return new PageDto(
            "image.png",
            1000,
            1000,
            null,
            null,
            null,
            null,
            "pc-1",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            confidence,
            null,
            null,
            regions,
            readingOrder,
            null
        );
    }

    private static RegionDto region(
            String id,
            RegionKind kind,
            String type,
            String custom,
            List<TextContentVariantDto> textVariants,
            List<TextLineDto> textLines,
            Double confidence) {
        return region(id, kind, type, custom, textVariants, textLines, confidence, null);
    }

    private static RegionDto region(
            String id,
            RegionKind kind,
            String type,
            String custom,
            List<TextContentVariantDto> textVariants,
            List<TextLineDto> textLines,
            Double confidence,
            String comments) {
        return new RegionDto(
            id,
            kind,
            null,
            textLines,
            textVariants,
            type,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            confidence,
            custom,
            comments,
            null
        );
    }

    private static TextLineDto textLine(
            String id,
            String custom,
            List<TextContentVariantDto> variants,
            List<WordDto> words,
            Double confidence) {
        return new TextLineDto(
            id,
            null,
            null,
            variants,
            words,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            confidence,
            null,
            custom,
            null
        );
    }

    private static WordDto word(
            String id,
            List<TextContentVariantDto> variants,
            List<GlyphDto> glyphs,
            Double confidence) {
        return new WordDto(
            id,
            null,
            variants,
            glyphs,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            confidence,
            null,
            null
        );
    }

    private static GlyphDto glyph(String id, List<TextContentVariantDto> variants, Double confidence) {
        return new GlyphDto(
            id,
            null,
            variants,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            confidence,
            null,
            null
        );
    }

    private static TextContentVariantDto variant(String unicode, Double confidence, Integer index) {
        return new TextContentVariantDto(unicode, null, confidence, index, null, null, null);
    }

    private static <T> List<T> streamOf(Iterable<T> iterable) {
        return StreamSupport.stream(iterable.spliterator(), false).toList();
    }
}
