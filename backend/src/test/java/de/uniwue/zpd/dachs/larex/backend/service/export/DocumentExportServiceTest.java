package de.uniwue.zpd.dachs.larex.backend.service.export;

import com.maxnth.page4j.pagexml.PageXmlVersion;
import de.uniwue.zpd.dachs.larex.backend.dto.DocumentExportDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.core.PageDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.geometry.PointDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.geometry.PolygonDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.readingorder.ReadingOrderDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.region.RegionDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.region.RegionKind;
import de.uniwue.zpd.dachs.larex.backend.dto.page.text.TextContentVariantDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.text.TextLineDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.text.WordDto;
import de.uniwue.zpd.dachs.larex.backend.entity.Library;
import de.uniwue.zpd.dachs.larex.backend.entity.Page;
import de.uniwue.zpd.dachs.larex.backend.entity.PageImage;
import de.uniwue.zpd.dachs.larex.backend.entity.PageXml;
import de.uniwue.zpd.dachs.larex.backend.entity.Project;
import de.uniwue.zpd.dachs.larex.backend.entity.XmlSchema;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageXmlRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.project.ProjectRepository;
import de.uniwue.zpd.dachs.larex.backend.service.annotation.application.AnnotationProcessingService;
import de.uniwue.zpd.dachs.larex.backend.service.page.PageOrderService;
import de.uniwue.zpd.dachs.larex.backend.service.workspace.WorkspaceAccessService;
import de.uniwue.zpd.dachs.larex.backend.service.xml.PageXmlConversionService;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DocumentExportServiceTest {

    @TempDir
    Path tempDir;

    @Mock
    private ProjectRepository projectRepository;
    @Mock
    private PageXmlRepository pageXmlRepository;
    @Mock
    private WorkspaceAccessService workspaceAccessService;
    @Mock
    private AnnotationProcessingService annotationProcessingService;
    @Mock
    private PageXmlConversionService pageXmlConversionService;
    @Mock
    private PageOrderService pageOrderService;

    private DocumentExportService service;
    private final Map<String, PageXml> xmlHeadsByPageId = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        lenient().when(pageXmlRepository.findByPage_Id(anyString()))
                .thenAnswer(invocation -> Optional.ofNullable(xmlHeadsByPageId.get(invocation.getArgument(0))));
        lenient().when(pageXmlRepository.findByPage_IdIn(anyList()))
                .thenAnswer(invocation -> invocation.<List<String>>getArgument(0).stream()
                        .map(xmlHeadsByPageId::get)
                        .filter(java.util.Objects::nonNull)
                        .toList());
        service = new DocumentExportService(
                projectRepository,
                pageXmlRepository,
                workspaceAccessService,
                annotationProcessingService,
                pageXmlConversionService,
                pageOrderService,
                new TextDocumentExportWriter(
                        new PlainTextExportWriter(),
                        new DocxExportWriter(),
                        new TeiExportWriter(annotationProcessingService),
                        new PdfExportWriter()
                ),
                new OcrFormatExportWriter(annotationProcessingService),
                new SpreadsheetExportWriter(),
                null,
                JsonMapper.builder().build()
        );
        ReflectionTestUtils.setField(service, "uploadDir", tempDir.toString());
        lenient().when(pageOrderService.projectOrderComparator())
                .thenReturn(Comparator.comparing(Page::getName, String.CASE_INSENSITIVE_ORDER));
    }

    @Test
    void exportProjectTxt_usesReadingOrderAndPageDelimiters() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page alpha = page(project, "page-1", "Alpha", "alpha.xml", null);
        Page beta = page(project, "page-2", "beta", "beta.xml", null);
        project.setPages(new ArrayList<>(List.of(beta, alpha)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "alpha.png",
                List.of(
                        textRegion("r1", List.of(textLine("l1", "first", 0, simpleBaseline(10, 30, 120, 30)))),
                        textRegion("r2", List.of(textLine("l2", "second", 0, simpleBaseline(10, 60, 150, 60))))
                ),
                readingOrder("r2", "r1")
        ));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-2")).thenReturn(pageDto(
                "beta.png",
                List.of(textRegion("r3", List.of(textLine("l3", "beta", 0, simpleBaseline(10, 30, 120, 30))))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportProject(
                "ws-1",
                "project-1",
                "user-1",
                new DocumentExportDto.ProjectExportRequest(DocumentExportDto.ExportFormat.TXT, null, null, true, null, null, null, null, null, null)
        );

        String text = new String(result.bytes(), StandardCharsets.UTF_8);
        assertEquals("Demo Project.txt", result.fileName());
        assertTrue(text.contains("===== Page: Alpha ====="));
        assertTrue(text.indexOf("second") < text.indexOf("first"));
        assertTrue(text.indexOf("===== Page: Alpha =====") < text.indexOf("===== Page: beta ====="));
        verify(workspaceAccessService).requireWorkspaceAccess("ws-1", "user-1");
    }

    @Test
    void exportPageDocx_containsPageHeadingAndText() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", null);
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "alpha.png",
                List.of(textRegion("r1", List.of(textLine("l1", "hello world", 0, simpleBaseline(10, 30, 160, 30))))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.DOCX, null, null, null, null, null, null, null, null)
        );

        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(result.bytes()))) {
            String combinedText = document.getParagraphs().stream()
                    .map(paragraph -> paragraph.getText())
                    .reduce("", (left, right) -> left + "\n" + right);
            assertTrue(combinedText.contains("Alpha"));
            assertTrue(combinedText.contains("hello world"));
        }
    }

    @Test
    void exportPageDocx_withoutPageXmlRendersEmptyPage() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page page = new Page("Alpha", "desc", project);
        page.setId("page-1");
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.DOCX, null, null, null, null, null, null, null, null)
        );

        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(result.bytes()))) {
            String combinedText = document.getParagraphs().stream()
                    .map(paragraph -> paragraph.getText())
                    .reduce("", (left, right) -> left + "\n" + right);
            assertEquals("Alpha.docx", result.fileName());
            assertTrue(combinedText.contains("Alpha"));
            verify(annotationProcessingService, org.mockito.Mockito.never()).parseXmlToAnnotation(anyString());
        }
    }

    @Test
    void exportPageDocx_withMissingXmlFileRendersEmptyPage() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "missing.xml", null);
        Files.deleteIfExists(tempDir.resolve("missing.xml"));
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(
                        DocumentExportDto.ExportFormat.DOCX,
                        null, null, null, null, null, null, null, null
                )
        );

        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(result.bytes()))) {
            String combinedText = document.getParagraphs().stream()
                    .map(paragraph -> paragraph.getText())
                    .reduce("", (left, right) -> left + "\n" + right);
            assertTrue(combinedText.contains("Alpha"));
            verify(annotationProcessingService, org.mockito.Mockito.never()).parseXmlToAnnotation(anyString());
        }
    }

    @Test
    void exportProjectDocx_withoutPageXmlKeepsPageAsEmptyText() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page annotatedPage = page(project, "page-1", "Alpha", "alpha.xml", null);
        Page emptyPage = new Page("Beta", "desc", project);
        emptyPage.setId("page-2");
        project.setPages(new ArrayList<>(List.of(emptyPage, annotatedPage)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "alpha.png",
                List.of(textRegion("r1", List.of(textLine("l1", "annotated text", 0, simpleBaseline(10, 30, 160, 30))))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportProject(
                "ws-1",
                "project-1",
                "user-1",
                new DocumentExportDto.ProjectExportRequest(
                        DocumentExportDto.ExportFormat.DOCX,
                        null,
                        null,
                        false,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null
                )
        );

        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(result.bytes()))) {
            String combinedText = document.getParagraphs().stream()
                    .map(paragraph -> paragraph.getText())
                    .reduce("", (left, right) -> left + "\n" + right);
            assertEquals("Demo Project.docx", result.fileName());
            assertTrue(combinedText.contains("Alpha"));
            assertTrue(combinedText.contains("annotated text"));
            assertTrue(combinedText.contains("Beta"));
            verify(annotationProcessingService).parseXmlToAnnotation("xml-page-1");
        }
    }

    @Test
    void exportPageTei_containsTeiRootAndPageStructure() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", null);
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "alpha.png",
                List.of(textRegion("r1", List.of(textLine("l1", "tei text", 0, simpleBaseline(10, 30, 160, 30))))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.TEI, null, null, null, null, null, null, null, null)
        );

        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setNamespaceAware(true);
        var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(result.bytes()));

        assertEquals("TEI", document.getDocumentElement().getLocalName());
        assertEquals(1, document.getElementsByTagNameNS("http://www.tei-c.org/ns/1.0", "div").getLength());
        assertEquals(1, document.getElementsByTagNameNS("http://www.tei-c.org/ns/1.0", "ab").getLength());
    }

    @Test
    void exportPageTeiLayout_containsFacsimileAndZones() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", null);
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        PageDto dto = pageDto(
                "alpha.png",
                List.of(textRegion("r1", List.of(textLine("l1", "layout text", 0, simpleBaseline(10, 30, 160, 30))))),
                null
        );
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(dto);
        when(annotationProcessingService.exportAnnotationToPageXml(any(PageDto.class), eq(PageXmlVersion.V2019_07_15)))
                .thenReturn("""
                        <PcGts xmlns=\"http://schema.primaresearch.org/PAGE/gts/pagecontent/2019-07-15\">
                          <Page imageFilename=\"alpha.png\" imageWidth=\"400\" imageHeight=\"200\">
                            <TextRegion id=\"r1\">
                              <Coords points=\"10,20 300,20 300,100 10,100\"/>
                              <TextLine id=\"l1\">
                                <Coords points=\"10,20 280,20 280,40 10,40\"/>
                                <Baseline points=\"10,30 160,30\"/>
                                <TextEquiv><Unicode>layout text</Unicode></TextEquiv>
                              </TextLine>
                            </TextRegion>
                          </Page>
                        </PcGts>
                        """);

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.TEI, null, null, null, null, null, DocumentExportDto.TeiProfile.LAYOUT, null, null)
        );

        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setNamespaceAware(true);
        var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(result.bytes()));

        assertEquals(1, document.getElementsByTagNameNS("http://www.tei-c.org/ns/1.0", "facsimile").getLength());
        assertEquals(2, document.getElementsByTagNameNS("http://www.tei-c.org/ns/1.0", "zone").getLength());
    }

    @Test
    void exportPageAlto_returnsAltoXml() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", null);
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        PageDto dto = pageDto(
                "alpha.png",
                List.of(textRegion("r1", List.of(textLine("l1", "alto text", 0, simpleBaseline(10, 30, 160, 30))))),
                null
        );
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(dto);
        when(annotationProcessingService.exportAnnotationToXml(any(PageDto.class), eq(XmlSchema.ALTO_XML), eq("xml-page-1")))
                .thenReturn("<alto xmlns=\"http://www.loc.gov/standards/alto/ns-v4#\"/>");

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.ALTO_XML, null, null, null, null, null, null, null, null)
        );

        assertEquals("Alpha.alto.xml", result.fileName());
        assertTrue(new String(result.bytes(), StandardCharsets.UTF_8).contains("<alto"));
    }

    @Test
    void exportProjectAlto_streamsZipEntriesFromAltoExporter() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page alpha = page(project, "page-1", "Alpha", "alpha.xml", null);
        Page beta = page(project, "page-2", "Beta", "beta.xml", null);
        project.setPages(new ArrayList<>(List.of(beta, alpha)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "alpha.png",
                List.of(textRegion("r1", List.of(textLine("l1", "alpha", 0, simpleBaseline(10, 30, 160, 30))))),
                null
        ));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-2")).thenReturn(pageDto(
                "beta.png",
                List.of(textRegion("r2", List.of(textLine("l2", "beta", 0, simpleBaseline(10, 30, 160, 30))))),
                null
        ));
        when(annotationProcessingService.exportAnnotationToXml(any(PageDto.class), eq(XmlSchema.ALTO_XML), eq("xml-page-1")))
                .thenReturn("<alto>alpha</alto>");
        when(annotationProcessingService.exportAnnotationToXml(any(PageDto.class), eq(XmlSchema.ALTO_XML), eq("xml-page-2")))
                .thenReturn("<alto>beta</alto>");

        DocumentExportService.DocumentExportResult result = service.exportProject(
                "ws-1",
                "project-1",
                "user-1",
                new DocumentExportDto.ProjectExportRequest(DocumentExportDto.ExportFormat.ALTO_XML, null, null, false, null, null, null, null, null, null)
        );

        Map<String, String> entries = zipEntries(result.bytes());
        assertEquals("Demo Project.alto.zip", result.fileName());
        assertEquals("<alto>alpha</alto>", entries.get("Alpha.alto.xml"));
        assertEquals("<alto>beta</alto>", entries.get("Beta.alto.xml"));
        verify(annotationProcessingService).exportAnnotationToXml(any(PageDto.class), eq(XmlSchema.ALTO_XML), eq("xml-page-1"));
        verify(annotationProcessingService).exportAnnotationToXml(any(PageDto.class), eq(XmlSchema.ALTO_XML), eq("xml-page-2"));
    }

    @Test
    void exportPageFineReaderAndHocr_useTheirExtensions() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", null);
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "alpha.png",
                List.of(textRegion("r1", List.of(textLine("l1", "text", 0, simpleBaseline(10, 30, 160, 30))))),
                null
        ));
        when(annotationProcessingService.exportAnnotationToXml(any(PageDto.class), eq(XmlSchema.FINE_READER_XML), eq("xml-page-1")))
                .thenReturn("<document/>");
        when(annotationProcessingService.exportAnnotationToXml(any(PageDto.class), eq(XmlSchema.HOCR), eq("xml-page-1")))
                .thenReturn("<html/>");

        DocumentExportService.DocumentExportResult fineReader = service.exportPage("project-1", "page-1", "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.FINE_READER_XML, null, null, null, null, null, null, null, null));
        DocumentExportService.DocumentExportResult hocr = service.exportPage("project-1", "page-1", "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.HOCR, null, null, null, null, null, null, null, null));

        assertEquals("Alpha.finereader.xml", fineReader.fileName());
        assertEquals("<document/>", new String(fineReader.bytes(), StandardCharsets.UTF_8));
        assertEquals("Alpha.hocr", hocr.fileName());
        assertEquals("<html/>", new String(hocr.bytes(), StandardCharsets.UTF_8));
    }

    @Test
    void exportProjectHocr_streamsZipEntries() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page alpha = page(project, "page-1", "Alpha", "alpha.xml", null);
        Page beta = page(project, "page-2", "Beta", "beta.xml", null);
        project.setPages(new ArrayList<>(List.of(alpha, beta)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation(any())).thenReturn(pageDto(
                "alpha.png",
                List.of(textRegion("r1", List.of(textLine("l1", "alpha", 0, simpleBaseline(10, 30, 160, 30))))),
                null
        ));
        when(annotationProcessingService.exportAnnotationToXml(any(PageDto.class), eq(XmlSchema.HOCR), any()))
                .thenReturn("<html/>");

        DocumentExportService.DocumentExportResult result = service.exportProject("ws-1", "project-1", "user-1",
                new DocumentExportDto.ProjectExportRequest(DocumentExportDto.ExportFormat.HOCR, null, null, false, null, null, null, null, null, null));

        Map<String, String> entries = zipEntries(result.bytes());
        assertEquals("Demo Project.hocr.zip", result.fileName());
        assertEquals(Set.of("Alpha.hocr", "Beta.hocr"), entries.keySet());
    }

    @Test
    void exportPagePdf_containsSelectableText() throws Exception {
        Path imagePath = tempDir.resolve("images/sample.png");
        Files.createDirectories(imagePath.getParent());
        BufferedImage bufferedImage = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < bufferedImage.getHeight(); y++) {
            for (int x = 0; x < bufferedImage.getWidth(); x++) {
                bufferedImage.setRGB(x, y, Color.WHITE.getRGB());
            }
        }
        ImageIO.write(bufferedImage, "png", imagePath.toFile());

        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", "images/sample.png");
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "sample.png",
                List.of(textRegion("r1", List.of(textLine("l1", "searchable text", 0, simpleBaseline(30, 80, 240, 80))))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.PDF, null, null, null, null, null, null, null, null)
        );

        try (var pdf = Loader.loadPDF(result.bytes())) {
            String extracted = new PDFTextStripper().getText(pdf);
            assertTrue(extracted.contains("searchable text"));
        }
    }

    @Test
    void exportPagePdf_fallsBackForGlyphsMissingFromThePrimaryFont() throws Exception {
        Path imagePath = tempDir.resolve("images/script-sample.png");
        Files.createDirectories(imagePath.getParent());
        ImageIO.write(new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB), "png", imagePath.toFile());

        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", "images/script-sample.png");
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "script-sample.png",
                List.of(textRegion("r1", List.of(
                        textLine("l1", "Latin привет", 0, simpleBaseline(10, 30, 140, 30)),
                        textLine("l2", "\u057E\u0561\u0580 tail", 1, simpleBaseline(10, 80, 140, 80)),
                        textLine("l3", "\u05E9\u05DC\u05D5\u05DD \u10E1\u10D0\u10E5 \uD800\uDF30\uD800\uDF31", 2, simpleBaseline(10, 130, 140, 130))
                ))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.PDF, null, null, null, null, null, null, null, null)
        );

        try (var pdf = Loader.loadPDF(result.bytes())) {
            String extracted = new PDFTextStripper().getText(pdf);
            assertTrue(extracted.contains("Latin привет"));
            assertTrue(extracted.contains("\u057E\u0561\u0580 tail"));
            assertTrue(extracted.contains("\u10E1\u10D0\u10E5"));
            assertTrue(extracted.contains("\uD800\uDF30\uD800\uDF31"));
            assertTrue(extracted.contains("\u05E9") && extracted.contains("\u05DD"));
        }
    }

    @Test
    void exportPagePdf_rendersWordsAtTheirOwnPositions() throws Exception {
        Path imagePath = tempDir.resolve("images/word-sample.png");
        Files.createDirectories(imagePath.getParent());
        BufferedImage bufferedImage = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < bufferedImage.getHeight(); y++) {
            for (int x = 0; x < bufferedImage.getWidth(); x++) {
                bufferedImage.setRGB(x, y, Color.WHITE.getRGB());
            }
        }
        ImageIO.write(bufferedImage, "png", imagePath.toFile());

        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", "images/word-sample.png");
        project.setPages(new ArrayList<>(List.of(page)));

        WordDto hello = word("w1", "hello", 10, 20, 60, 40);
        WordDto world = word("w2", "world", 70, 20, 140, 40);
        TextLineDto line = textLineWithWords("l1", "hello world", simpleBaseline(10, 30, 140, 30), List.of(hello, world));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "word-sample.png",
                List.of(textRegion("r1", List.of(line))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.PDF, null, null, null, null, null, null, null, null)
        );

        try (var pdf = Loader.loadPDF(result.bytes())) {
            String extracted = new PDFTextStripper().getText(pdf);
            assertTrue(extracted.contains("hello") && extracted.contains("world"));
        }
    }

    @Test
    void exportPagePdf_imagesOnlyContainsNoExtractableText() throws Exception {
        Path imagePath = tempDir.resolve("images/image-only.png");
        Files.createDirectories(imagePath.getParent());
        BufferedImage bufferedImage = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(bufferedImage, "png", imagePath.toFile());

        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", "images/image-only.png");
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "image-only.png",
                List.of(textRegion("r1", List.of(textLine("l1", "hidden text", 0, simpleBaseline(30, 80, 240, 80))))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.PDF, null, null, null, null, DocumentExportDto.PdfProfile.IMAGES_ONLY, null, null, null)
        );

        try (var pdf = Loader.loadPDF(result.bytes())) {
            String extracted = new PDFTextStripper().getText(pdf).trim();
            assertFalse(extracted.contains("hidden text"));
        }
    }

    @Test
    void exportPagePdf_textPagesContainsOnlyTextWithoutImage() throws Exception {
        Path imagePath = tempDir.resolve("images/text-pages.png");
        Files.createDirectories(imagePath.getParent());
        BufferedImage bufferedImage = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(bufferedImage, "png", imagePath.toFile());

        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", "images/text-pages.png");
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "text-pages.png",
                List.of(textRegion("r1", List.of(
                        textLine("l1", "first line", 0, simpleBaseline(10, 30, 120, 30)),
                        textLine("l2", "second line", 0, simpleBaseline(10, 60, 150, 60))
                ))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.PDF, null, null, null, null, DocumentExportDto.PdfProfile.TEXT_PAGES, null, null, null)
        );

        try (var pdf = Loader.loadPDF(result.bytes())) {
            assertEquals(1, pdf.getNumberOfPages());
            assertNull(firstPdfImage(pdf.getPage(0)));
            assertEquals(org.apache.pdfbox.pdmodel.common.PDRectangle.A4.getWidth(), pdf.getPage(0).getMediaBox().getWidth(), 0.01f);
            assertEquals(org.apache.pdfbox.pdmodel.common.PDRectangle.A4.getHeight(), pdf.getPage(0).getMediaBox().getHeight(), 0.01f);
            String extracted = new PDFTextStripper().getText(pdf);
            assertTrue(extracted.contains("first line"));
            assertTrue(extracted.contains("second line"));
        }
    }

    @Test
    void exportProjectPdf_selectsGlobalAndPerPageImageVariantsWithOptionalFallback() throws Exception {
        writeSolidImage("images/alpha-main.png", Color.RED);
        writeSolidImage("images/alpha-processed.png", Color.BLUE);
        writeSolidImage("images/beta-main.png", Color.RED);

        Project project = project("project-1", "Demo Project");
        Page alpha = page(project, "page-1", "Alpha", "alpha.xml", "images/alpha-main.png");
        addImageVariant(alpha, "img-page-1-processed", "processed", "images/alpha-processed.png");
        Page beta = page(project, "page-2", "Beta", "beta.xml", "images/beta-main.png");
        project.setPages(new ArrayList<>(List.of(alpha, beta)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1"))
                .thenReturn(pageDto("Alpha.png", List.of(), null));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-2"))
                .thenReturn(pageDto("Beta.png", List.of(), null));

        DocumentExportService.DocumentExportResult withoutFallback = service.exportProject(
                "ws-1",
                "project-1",
                "user-1",
                new DocumentExportDto.ProjectExportRequest(
                        DocumentExportDto.ExportFormat.PDF,
                        null,
                        null,
                        null,
                        null,
                        null,
                        DocumentExportDto.PdfProfile.IMAGES_ONLY,
                        null,
                        null,
                        null,
                        new DocumentExportDto.ImageVariantSelection("GLOBAL", "processed", null, false)
                )
        );

        try (var pdf = Loader.loadPDF(withoutFallback.bytes())) {
            assertEquals(1, pdf.getNumberOfPages());
            BufferedImage exportedImage = firstPdfImage(pdf.getPage(0));
            assertNotNull(exportedImage);
            Color exportedColor = new Color(exportedImage.getRGB(0, 0));
            assertTrue(exportedColor.getBlue() > exportedColor.getRed());
        }

        DocumentExportService.DocumentExportResult withFallback = service.exportProject(
                "ws-1",
                "project-1",
                "user-1",
                new DocumentExportDto.ProjectExportRequest(
                        DocumentExportDto.ExportFormat.PDF,
                        null,
                        null,
                        null,
                        null,
                        null,
                        DocumentExportDto.PdfProfile.IMAGES_ONLY,
                        null,
                        null,
                        null,
                        new DocumentExportDto.ImageVariantSelection("GLOBAL", "processed", null, true)
                )
        );
        try (var pdf = Loader.loadPDF(withFallback.bytes())) {
            assertEquals(2, pdf.getNumberOfPages());
        }

        DocumentExportService.DocumentExportResult perPage = service.exportProject(
                "ws-1",
                "project-1",
                "user-1",
                new DocumentExportDto.ProjectExportRequest(
                        DocumentExportDto.ExportFormat.PDF,
                        null,
                        null,
                        null,
                        null,
                        null,
                        DocumentExportDto.PdfProfile.IMAGES_ONLY,
                        null,
                        null,
                        null,
                        new DocumentExportDto.ImageVariantSelection(
                                "PER_PAGE",
                                null,
                                Map.of("page-1", "processed", "page-2", "main"),
                                false
                        )
                )
        );
        try (var pdf = Loader.loadPDF(perPage.bytes())) {
            assertEquals(2, pdf.getNumberOfPages());
        }
    }

    @Test
    void exportPagePdf_pdfaAddsMetadataAndOutputIntent() throws Exception {
        Path imagePath = tempDir.resolve("images/pdfa.png");
        Files.createDirectories(imagePath.getParent());
        BufferedImage bufferedImage = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(bufferedImage, "png", imagePath.toFile());

        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", "images/pdfa.png");
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "pdfa.png",
                List.of(textRegion("r1", List.of(textLine("l1", "pdfa text", 0, simpleBaseline(30, 80, 240, 80))))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.PDF, null, null, null, null, DocumentExportDto.PdfProfile.PDFA_SEARCHABLE, null, null, null)
        );

        try (var pdf = Loader.loadPDF(result.bytes())) {
            assertTrue(pdf.getDocumentCatalog().getMetadata() != null);
            assertFalse(pdf.getDocumentCatalog().getOutputIntents().isEmpty());
        }
    }

    @Test
    void exportProjectTxt_usesRequestedTextLevelAndVariantIndex() throws Exception {
        Project project = project("project-1", "Demo Project");
        project.setDefaultGtIndex(7);
        Page page = page(project, "page-1", "Alpha", "alpha.xml", null);
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "alpha.png",
                List.of(textRegion("r1", List.of(
                        textLine("l1", "zero-one", 0, simpleBaseline(10, 30, 120, 30), "one-one", 1),
                        textLine("l2", "zero-two", 0, simpleBaseline(10, 60, 150, 60), "one-two", 1)
                ))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportProject(
                "ws-1",
                "project-1",
                "user-1",
                new DocumentExportDto.ProjectExportRequest(
                        DocumentExportDto.ExportFormat.TXT,
                        null,
                        null,
                        false,
                        DocumentExportDto.TextLevel.TEXT_LINE,
                        1,
                        null,
                        null,
                        null,
                        null
                )
        );

        assertEquals("one-one\none-two", new String(result.bytes(), StandardCharsets.UTF_8));
    }

    @Test
    void exportProjectTxt_withoutTextIndexUsesGtIndexAndReportsFallbackLines() throws Exception {
        Project project = projectWithMixedTextLines();

        DocumentExportService.StreamingDocumentExportResult result = service.exportProjectStream(
                "ws-1",
                "project-1",
                "user-1",
                txtRequest(null)
        );

        assertEquals("one-one\nzero-two", streamedText(result));
        assertEquals(
                List.of("1 line on 1 page has no text at index 1, so text from another index was used."),
                result.warnings()
        );
    }

    @Test
    void exportProjectTxt_withoutFallbackLeavesLinesWithoutGtEmpty() throws Exception {
        Project project = projectWithMixedTextLines();

        DocumentExportService.StreamingDocumentExportResult result = service.exportProjectStream(
                "ws-1",
                "project-1",
                "user-1",
                txtRequest(false)
        );

        assertEquals("one-one", streamedText(result));
        assertEquals(
                List.of("1 line on 1 page has no text at index 1, so it was exported empty."),
                result.warnings()
        );
    }

    @Test
    void exportPageAlto_withoutFallbackPassesOnlyGtVariantsToTheConverter() throws Exception {
        Project project = projectWithMixedTextLines();
        when(annotationProcessingService.exportAnnotationToXml(any(PageDto.class), eq(XmlSchema.ALTO_XML), eq("xml-page-1")))
                .thenReturn("<alto/>");

        service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(
                        DocumentExportDto.ExportFormat.ALTO_XML, null, null, null, null, null, null, null, null, null, false)
        );

        ArgumentCaptor<PageDto> exported = ArgumentCaptor.forClass(PageDto.class);
        verify(annotationProcessingService).exportAnnotationToXml(exported.capture(), eq(XmlSchema.ALTO_XML), eq("xml-page-1"));
        List<TextLineDto> lines = exported.getValue().regions().getFirst().textLines();
        assertEquals(List.of(new TextContentVariantDto("one-one", null, 1)), lines.get(0).textContentVariants());
        assertEquals(List.of(), lines.get(1).textContentVariants());
    }

    private Project projectWithMixedTextLines() throws IOException {
        Project project = project("project-1", "Demo Project");
        project.setDefaultGtIndex(1);
        Page page = page(project, "page-1", "Alpha", "alpha.xml", null);
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "alpha.png",
                List.of(textRegion("r1", List.of(
                        textLine("l1", "zero-one", 0, simpleBaseline(10, 30, 120, 30), "one-one", 1),
                        textLine("l2", "zero-two", 0, simpleBaseline(10, 60, 150, 60))
                ))),
                null
        ));
        return project;
    }

    private DocumentExportDto.ProjectExportRequest txtRequest(Boolean textFallback) {
        return new DocumentExportDto.ProjectExportRequest(
                DocumentExportDto.ExportFormat.TXT,
                null,
                null,
                false,
                DocumentExportDto.TextLevel.TEXT_LINE,
                null,
                null,
                null,
                null,
                null,
                null,
                textFallback
        );
    }

    private String streamedText(DocumentExportService.StreamingDocumentExportResult result) throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        result.writer().write(output);
        return output.toString(StandardCharsets.UTF_8);
    }

    @Test
    void exportProjectCsv_includesMetadataHeader() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", null);
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "alpha.png",
                List.of(textRegion("r1", List.of(textLine("l1", "csv text", 0, simpleBaseline(10, 30, 120, 30))))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportProject(
                "ws-1",
                "project-1",
                "user-1",
                new DocumentExportDto.ProjectExportRequest(
                        DocumentExportDto.ExportFormat.CSV,
                        null,
                        null,
                        false,
                        null,
                        null,
                        null,
                        null,
                        List.of(DocumentExportDto.SpreadsheetProfile.PAGE_METADATA),
                        null
                )
        );

        String csv = new String(result.bytes(), StandardCharsets.UTF_8);
        assertEquals("Demo Project-page_metadata.csv", result.fileName());
        assertTrue(csv.contains("workspaceId,workspaceName,projectId,projectName,pageId,pageName"));
        assertTrue(csv.contains("project-1"));
    }

    @Test
    void exportProjectCsvWithMultipleProfiles_streamsZipEntries() throws Exception {
        Project project = project("project-1", "Demo Project");
        project.setTags(List.of("project-tag"));
        Page page = page(project, "page-1", "Alpha", "alpha.xml", null);
        page.setTags(List.of("page-tag"));
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "alpha.png",
                List.of(textRegion("r1", List.of(textLine("l1", "csv text", 0, simpleBaseline(10, 30, 120, 30))))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportProject(
                "ws-1",
                "project-1",
                "user-1",
                new DocumentExportDto.ProjectExportRequest(
                        DocumentExportDto.ExportFormat.CSV,
                        null,
                        null,
                        false,
                        null,
                        null,
                        null,
                        null,
                        List.of(DocumentExportDto.SpreadsheetProfile.PAGE_METADATA, DocumentExportDto.SpreadsheetProfile.TAGS),
                        null
                )
        );

        Map<String, String> entries = zipEntries(result.bytes());
        assertEquals("Demo Project-csv.zip", result.fileName());
        assertTrue(entries.get("Demo Project-page_metadata.csv").contains("workspaceId,workspaceName,projectId,projectName,pageId,pageName"));
        assertTrue(entries.get("Demo Project-tags.csv").contains("project-tag"));
        assertTrue(entries.get("Demo Project-tags.csv").contains("page-tag"));
    }

    @Test
    void exportProjectTables_writesOneRowPerCellAsCsvAndASheetPerTableAsXlsx() throws Exception {
        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", null);
        project.setPages(new ArrayList<>(List.of(page)));
        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(tablePage());

        DocumentExportService.DocumentExportResult csv = service.exportProject("ws-1", "project-1", "user-1",
                new DocumentExportDto.ProjectExportRequest(DocumentExportDto.ExportFormat.CSV, null, null, false, null, null, null, null,
                        List.of(DocumentExportDto.SpreadsheetProfile.TABLES), null));
        List<String> lines = new String(csv.bytes(), StandardCharsets.UTF_8).lines().toList();
        assertEquals("Demo Project-tables.csv", csv.fileName());
        assertEquals("workspaceId,projectId,projectName,pageId,pageName,tableId,tableRows,tableColumns,cellId,rowIndex,columnIndex,rowSpan,colSpan,header,text", lines.getFirst());
        assertEquals(List.of("head", "left", "right"), lines.stream().skip(1).map(line -> line.substring(line.lastIndexOf(',') + 1)).toList());
        assertTrue(lines.get(1).contains(",t,2,2,c00,0,0,1,2,true,head"), lines.get(1));

        DocumentExportService.DocumentExportResult xlsx = service.exportProject("ws-1", "project-1", "user-1",
                new DocumentExportDto.ProjectExportRequest(DocumentExportDto.ExportFormat.XLSX, null, null, false, null, null, null, null,
                        List.of(DocumentExportDto.SpreadsheetProfile.TABLES), null));
        try (org.apache.poi.xssf.usermodel.XSSFWorkbook workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new ByteArrayInputStream(xlsx.bytes()))) {
            assertEquals(List.of("Tables", "Alpha t"), List.of(workbook.getSheetName(0), workbook.getSheetName(1)));
            org.apache.poi.ss.usermodel.Sheet table = workbook.getSheetAt(1);
            assertEquals("head", table.getRow(0).getCell(0).getStringCellValue());
            assertTrue(workbook.getFontAt(table.getRow(0).getCell(0).getCellStyle().getFontIndex()).getBold());
            assertEquals("right", table.getRow(1).getCell(1).getStringCellValue());
            assertEquals("A1:B1", table.getMergedRegion(0).formatAsString());
        }
    }

    @Test
    void uniqueSheetNamesStayWithinTheExcelLimit() {
        java.util.Set<String> taken = new HashSet<>();
        String first = SpreadsheetExportWriter.uniqueSheetName("A very long page name that exceeds the limit: t1", taken);
        String second = SpreadsheetExportWriter.uniqueSheetName("A very long page name that exceeds the limit: t1", taken);
        assertEquals(31, first.length());
        assertTrue(second.endsWith(" (2)") && second.length() <= 31, second);
    }

    @Test
    void exportPagePdf_supportsUnicodeText() throws Exception {
        Path imagePath = tempDir.resolve("images/unicode.png");
        Files.createDirectories(imagePath.getParent());
        BufferedImage bufferedImage = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < bufferedImage.getHeight(); y++) {
            for (int x = 0; x < bufferedImage.getWidth(); x++) {
                bufferedImage.setRGB(x, y, Color.WHITE.getRGB());
            }
        }
        ImageIO.write(bufferedImage, "png", imagePath.toFile());

        String unicodeText = "latin \u1EFD text";
        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", "images/unicode.png");
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(annotationProcessingService.parseXmlToAnnotation("xml-page-1")).thenReturn(pageDto(
                "unicode.png",
                List.of(textRegion("r1", List.of(textLine("l1", unicodeText, 0, simpleBaseline(30, 80, 240, 80))))),
                null
        ));

        DocumentExportService.DocumentExportResult result = service.exportPage(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.PDF, null, null, null, null, null, null, null, null)
        );

        try (var pdf = Loader.loadPDF(result.bytes())) {
            String extracted = new PDFTextStripper().getText(pdf);
            assertTrue(extracted.contains(unicodeText));
        }
    }

    @Test
    void exportPagePageXml_usesConversionServiceAndKeepsItsWarnings() throws Exception {
        Path xmlPath = tempDir.resolve("alpha.xml");
        Files.writeString(xmlPath, "<PcGts/>", StandardCharsets.UTF_8);

        Project project = project("project-1", "Demo Project");
        Page page = page(project, "page-1", "Alpha", "alpha.xml", null);
        project.setPages(new ArrayList<>(List.of(page)));

        when(projectRepository.findWithAssociationsById("project-1")).thenReturn(Optional.of(project));
        when(pageXmlConversionService.normalizeTargetVersion("2017-07-15")).thenReturn("2017-07-15");
        when(pageXmlConversionService.exportFileToVersion(xmlPath, "2017-07-15")).thenReturn(
                new PageXmlConversionService.ExportedXml("<converted/>".getBytes(StandardCharsets.UTF_8), List.of("FormRegion 'f1': changed")));

        DocumentExportService.StreamingDocumentExportResult result = service.exportPageStream(
                "project-1",
                "page-1",
                "user-1",
                new DocumentExportDto.PageExportRequest(DocumentExportDto.ExportFormat.PAGE_XML, "2017-07-15", null, null, null, null, null, null, null)
        );
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        result.writer().write(output);

        assertEquals("Alpha.xml", result.fileName());
        assertEquals("<converted/>", output.toString(StandardCharsets.UTF_8));
        assertEquals(List.of("FormRegion 'f1': changed"), result.warnings());
    }

    private Project project(String id, String name) {
        Library library = new Library("ws-1", "Library");
        library.setId("lib-1");

        Project project = new Project(name, "desc", library);
        project.setId(id);
        project.setDefaultGtIndex(0);
        return project;
    }

    private Map<String, String> zipEntries(byte[] zipBytes) throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        try (ZipInputStream zipInputStream = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            var entry = zipInputStream.getNextEntry();
            while (entry != null) {
                entries.put(entry.getName(), new String(zipInputStream.readAllBytes(), StandardCharsets.UTF_8));
                zipInputStream.closeEntry();
                entry = zipInputStream.getNextEntry();
            }
        }
        return entries;
    }

    private Page page(Project project, String id, String name, String xmlRelativePath, String imageRelativePath) {
        Page page = new Page(name, "desc", project);
        page.setId(id);

        PageXml xml = new PageXml();
        xml.setId("xml-" + id);
        xml.setFileName(name + ".xml");
        xml.setFilePath(xmlRelativePath);
        xml.setMimeType("application/xml");
        xml.setSchema(XmlSchema.PAGE_XML);
        xml.setVariant("main");
        xml.setBaseName(name.toLowerCase());
        xml.setPage(page);
        xmlHeadsByPageId.put(id, xml);
        try {
            Path xmlPath = tempDir.resolve(xmlRelativePath);
            if (xmlPath.getParent() != null) {
                Files.createDirectories(xmlPath.getParent());
            }
            Files.writeString(xmlPath, "<PcGts/>", StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }

        if (imageRelativePath != null) {
            PageImage image = new PageImage();
            image.setId("img-" + id);
            image.setFileName(name + ".png");
            image.setFilePath(imageRelativePath);
            image.setMimeType("image/png");
            image.setVariant("main");
            image.setBaseName(name.toLowerCase());
            image.setPage(page);
            page.setImages(new HashSet<>(List.of(image)));
        }

        return page;
    }

    private void writeSolidImage(String relativePath, Color color) throws Exception {
        Path imagePath = tempDir.resolve(relativePath);
        Files.createDirectories(imagePath.getParent());
        BufferedImage image = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, color.getRGB());
            }
        }
        ImageIO.write(image, "png", imagePath.toFile());
    }

    private void addImageVariant(Page page,
                                 String id,
                                 String variant,
                                 String relativePath) {
        PageImage image = new PageImage();
        image.setId(id);
        image.setFileName(page.getName() + "-" + variant + ".png");
        image.setFilePath(relativePath);
        image.setMimeType("image/png");
        image.setVariant(variant);
        image.setBaseName(page.getName().toLowerCase());
        image.setPage(page);
        page.getImages().add(image);
    }

    private BufferedImage firstPdfImage(org.apache.pdfbox.pdmodel.PDPage page) throws Exception {
        for (COSName name : page.getResources().getXObjectNames()) {
            var object = page.getResources().getXObject(name);
            if (object instanceof PDImageXObject image) {
                return image.getImage();
            }
        }
        return null;
    }

    private PageDto tablePage() throws IOException {
        Path source = tempDir.resolve("table.xml");
        Files.writeString(source, """
                <PcGts xmlns="http://schema.primaresearch.org/PAGE/gts/pagecontent/2024-07-15">
                  <Metadata><Creator>tester</Creator><Created>2026-11-20T10:00:00</Created><LastChange>2026-11-20T10:00:00</LastChange></Metadata>
                  <Page imageFilename="alpha.png" imageWidth="1000" imageHeight="1500">
                    <TableRegion id="t" rows="2" columns="2">
                      <Coords points="0,0 200,0 200,200 0,200"/>
                      <TextRegion id="c11"><Coords points="100,100 200,100 200,200 100,200"/>
                        <Roles><TableCellRole rowIndex="1" columnIndex="1"/></Roles>
                        <TextEquiv><Unicode>right</Unicode></TextEquiv></TextRegion>
                      <TextRegion id="c00"><Coords points="0,0 200,0 200,100 0,100"/>
                        <Roles><TableCellRole rowIndex="0" columnIndex="0" colSpan="2" header="true"/></Roles>
                        <TextEquiv><Unicode>head</Unicode></TextEquiv></TextRegion>
                      <TextRegion id="c10"><Coords points="0,100 100,100 100,200 0,200"/>
                        <Roles><TableCellRole rowIndex="1" columnIndex="0"/></Roles>
                        <TextEquiv><Unicode>left</Unicode></TextEquiv></TextRegion>
                      <Grid>
                        <GridPoints index="0" points="0,0 100,0 200,0"/>
                        <GridPoints index="1" points="0,100 100,100 200,100"/>
                        <GridPoints index="2" points="0,200 100,200 200,200"/>
                      </Grid>
                    </TableRegion>
                  </Page>
                </PcGts>
                """);
        return new de.uniwue.zpd.dachs.larex.backend.service.annotation.io.parser.PageXmlToAnnotationParser(
                new de.uniwue.zpd.dachs.larex.backend.service.annotation.mapping.Page4jToDtoMapper()).parse(source, null);
    }

    private PageDto pageDto(String imageFilename, List<RegionDto> regions, ReadingOrderDto readingOrder) {
        return new PageDto(
                imageFilename,
                400,
                200,
                null,
                null,
                null,
                null,
                "pcgts-1",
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
                regions,
                readingOrder,
                "2019-07-15"
        );
    }

    private ReadingOrderDto readingOrder(String... regionIds) {
        List<ReadingOrderDto.GroupMemberDto> members = new ArrayList<>();
        for (int i = 0; i < regionIds.length; i++) {
            members.add(new ReadingOrderDto.RegionRefDto("ref-" + i, regionIds[i], i));
        }
        return new ReadingOrderDto(
                new ReadingOrderDto.GroupDto("root", true, "root", null, members, null, null),
                null
        );
    }

    private RegionDto textRegion(String id, List<TextLineDto> lines) {
        return new RegionDto(
                id,
                RegionKind.TextRegion,
                simplePolygon(10, 20, 300, 100),
                lines,
                null,
                "paragraph",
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
                null,
                null,
                null,
                null
        );
    }

    private TextLineDto textLine(String id, String text, int gtIndex, PolygonDto baseline) {
        return textLine(id, text, gtIndex, baseline, null, null);
    }

    private TextLineDto textLine(String id,
                                 String text,
                                 int gtIndex,
                                 PolygonDto baseline,
                                 String alternateText,
                                 Integer alternateGtIndex) {
        List<TextContentVariantDto> variants = new ArrayList<>();
        variants.add(new TextContentVariantDto(text, null, gtIndex));
        if (alternateText != null && alternateGtIndex != null) {
            variants.add(new TextContentVariantDto(alternateText, null, alternateGtIndex));
        }
        return new TextLineDto(
                id,
                simplePolygon(10, 20, 280, 40),
                baseline,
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
                null,
                null,
                null,
                gtIndex,
                null,
                null
        );
    }

    private TextLineDto textLineWithWords(String id, String text, PolygonDto baseline, List<WordDto> words) {
        return new TextLineDto(
                id,
                simplePolygon(10, 20, 280, 40),
                baseline,
                List.of(new TextContentVariantDto(text, null, 0)),
                words,
                null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null,
                0,
                null,
                null
        );
    }

    private WordDto word(String id, String text, int minX, int minY, int maxX, int maxY) {
        return new WordDto(
                id,
                simplePolygon(minX, minY, maxX, maxY),
                List.of(new TextContentVariantDto(text, null, 0)),
                null,
                null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null
        );
    }

    private PolygonDto simplePolygon(int minX, int minY, int maxX, int maxY) {
        return new PolygonDto(List.of(
                point(minX, minY),
                point(maxX, minY),
                point(maxX, maxY),
                point(minX, maxY)
        ));
    }

    private PolygonDto simpleBaseline(int startX, int startY, int endX, int endY) {
        return new PolygonDto(List.of(point(startX, startY), point(endX, endY)));
    }

    private PointDto point(int pixelX, int pixelY) {
        double worldX = (pixelX / 400d) * 2d - 1d;
        double worldY = 1d - (pixelY / 200d) * 2d;
        return new PointDto(worldX, worldY);
    }
}
