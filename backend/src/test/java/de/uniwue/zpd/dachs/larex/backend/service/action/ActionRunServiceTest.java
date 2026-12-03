package de.uniwue.zpd.dachs.larex.backend.service.action;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import de.uniwue.zpd.dachs.larex.backend.config.ActionProperties;
import de.uniwue.zpd.dachs.larex.backend.config.security.GlobalAdminService;
import de.uniwue.zpd.dachs.larex.backend.dto.PageXmlTextDto;
import de.uniwue.zpd.dachs.larex.backend.dto.action.ActionDefinitionDocument;
import de.uniwue.zpd.dachs.larex.backend.dto.action.ActionDto;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionProcessorDefinition;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionProcessorAssignment;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionProcessorDefinition.ActionTarget;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionProcessorDefinition.ExecuteRole;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionProcessorDefinition.LockMode;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionRun;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionRunPageResult;
import de.uniwue.zpd.dachs.larex.backend.entity.Dataset;
import de.uniwue.zpd.dachs.larex.backend.entity.Library;
import de.uniwue.zpd.dachs.larex.backend.entity.Page;
import de.uniwue.zpd.dachs.larex.backend.entity.PageImage;
import de.uniwue.zpd.dachs.larex.backend.entity.PageXml;
import de.uniwue.zpd.dachs.larex.backend.entity.XmlSchema;
import de.uniwue.zpd.dachs.larex.backend.entity.Project;
import de.uniwue.zpd.dachs.larex.backend.entity.StoredFile.StoredFileType;
import de.uniwue.zpd.dachs.larex.backend.exception.ActionRunFailedException;
import de.uniwue.zpd.dachs.larex.backend.exception.ActionScopeLockedException;
import de.uniwue.zpd.dachs.larex.backend.repository.action.ActionProcessorAssignmentRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.action.ActionProcessorDefinitionRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.action.ActionProcessorWorkspaceAvailabilityRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.action.ActionWorkspaceExecuteRoleRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.action.ActionRunDismissalRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.action.ActionRunLogEventRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.action.ActionRunPageResultRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.action.ActionRunRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.action.ActionTrainingInputRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.dataset.DatasetRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageImageRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageXmlRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.project.ProjectRepository;
import de.uniwue.zpd.dachs.larex.backend.service.annotation.application.AnnotationProcessingService;
import de.uniwue.zpd.dachs.larex.backend.service.annotation.cache.AnnotationReadCache;
import de.uniwue.zpd.dachs.larex.backend.service.annotation.io.parser.PageXmlToAnnotationParser;
import de.uniwue.zpd.dachs.larex.backend.service.page.PageOrderService;
import de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterIndexService;
import de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageIndexStatusTracker;
import de.uniwue.zpd.dachs.larex.backend.service.notification.JobRealtimePublisher;
import de.uniwue.zpd.dachs.larex.backend.service.dataset.LinkedDatasetItemSync;
import de.uniwue.zpd.dachs.larex.backend.service.search.SearchLexiconRebuildScheduler;
import de.uniwue.zpd.dachs.larex.backend.service.storage.HierarchicalFileStorageService;
import de.uniwue.zpd.dachs.larex.backend.service.storage.WorkspaceQuotaGuardService;
import de.uniwue.zpd.dachs.larex.backend.service.storage.WorkspaceQuotaRefreshService;
import de.uniwue.zpd.dachs.larex.backend.service.storage.ThumbnailService;
import de.uniwue.zpd.dachs.larex.backend.service.workspace.WorkspaceAccessService;
import de.uniwue.zpd.dachs.larex.backend.service.xml.PageXmlCanonicalizationService;
import de.uniwue.zpd.dachs.larex.backend.service.xml.PageXmlValidationService;
import de.uniwue.zpd.dachs.larex.backend.service.version.PageXmlVersionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.quality.Strictness;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;

import com.sun.net.httpserver.HttpServer;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ActionRunServiceTest {

    private static final String WORKSPACE_ID = "workspace-1";
    private static final String OTHER_WORKSPACE_ID = "workspace-2";
    private static final String OWNER_ID = "owner-1";
    private static final String CURATOR_ID = "curator-1";
    private static final String OUTSIDER_ID = "outsider-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String RUN_SECRET = "run-secret";

    @Mock
    private ActionProcessorDefinitionRepository definitionRepository;
    @Mock
    private ActionProcessorAssignmentRepository assignmentRepository;
    @Mock
    private ActionProcessorWorkspaceAvailabilityRepository availabilityRepository;
    @Mock
    private ActionRunRepository runRepository;
    @Mock
    private ActionRunDismissalRepository runDismissalRepository;
    @Mock
    private ActionRunLogEventRepository logEventRepository;
    @Mock
    private ActionRunPageResultRepository pageResultRepository;
    @Mock
    private ActionTrainingInputRepository trainingInputRepository;
    @Mock
    private DatasetRepository datasetRepository;
    @Mock
    private ProjectRepository projectRepository;
    @Mock
    private PageRepository pageRepository;
    @Mock
    private PageImageRepository pageImageRepository;
    @Mock
    private PageXmlRepository pageXmlRepository;
    @Mock
    private WorkspaceAccessService workspaceAccessService;
    @Mock
    private GlobalAdminService globalAdminService;
    @Mock
    private ActionDefinitionService definitionService;
    @Mock
    private ActionEndpointAuthService endpointAuthService;
    @Mock
    private TaskExecutor importTaskExecutor;
    @Mock
    private TaskScheduler actionResultTaskScheduler;
    @Mock
    private HierarchicalFileStorageService fileStorageService;
    @Mock
    private ThumbnailService thumbnailService;
    @Mock
    private WorkspaceQuotaGuardService workspaceQuotaGuardService;
    @Mock
    private WorkspaceQuotaRefreshService workspaceQuotaRefreshService;
    @Mock
    private PageXmlValidationService pageXmlValidationService;
    @Mock
    private PageXmlCanonicalizationService pageXmlCanonicalizationService;
    @Mock
    private PageXmlVersionService pageXmlVersionService;
    @Mock
    private PageFilterIndexService pageFilterIndexService;
    @Mock
    private PageIndexStatusTracker pageIndexStatusTracker;
    @Mock
    private SearchLexiconRebuildScheduler lexiconRebuildScheduler;
    @Mock
    private LinkedDatasetItemSync linkedDatasetItemSync;
    @Mock
    private AnnotationReadCache annotationReadCache;
    @Mock
    private AnnotationProcessingService annotationProcessingService;
    @Mock
    private PageXmlToAnnotationParser pageXmlToAnnotationParser;
    @Mock
    private PageOrderService pageOrderService;
    @Mock
    private ActionAuditService actionAuditService;
    @Mock
    private ActionRealtimePublisher realtimePublisher;
    @Mock
    private ActionOutputService actionOutputService;
    @Mock
    private ActionTrainingSnapshotService trainingSnapshotService;
    @Mock
    private JobRealtimePublisher jobRealtimePublisher;
    @Mock
    private ActionMetrics actionMetrics;
    @Mock
    private TransactionTemplate transactionTemplate;
    @Mock
    private PlatformTransactionManager transactionManager;
    @Mock
    private TransactionStatus transactionStatus;

    private ActionRunService service;
    private ObjectMapper objectMapper;
    private ActionProperties actionProperties;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        actionProperties = new ActionProperties();
        when(transactionTemplate.getTransactionManager()).thenReturn(transactionManager);
        when(transactionManager.getTransaction(any())).thenReturn(transactionStatus);
        ActionRunPayloadService payloadService = new ActionRunPayloadService(objectMapper);
        ActionRunReportService reportService = new ActionRunReportService(pageResultRepository, pageRepository, payloadService, objectMapper);
        ActionRunResponseMapper responseMapper = new ActionRunResponseMapper(
                runRepository,
                logEventRepository,
                pageResultRepository,
                projectRepository,
                workspaceAccessService,
                globalAdminService,
                definitionService,
                payloadService,
                reportService,
                objectMapper
        );
        ActionResultPageMergeService resultPageMergeService = new ActionResultPageMergeService();
        var imageTypeService = mock(de.uniwue.zpd.dachs.larex.backend.service.image.ImageTypeService.class);
        lenient().when(imageTypeService.typeOf(any(PageImage.class))).thenAnswer(call -> ((PageImage) call.getArgument(0)).getImageType());
        service = new ActionRunService(
                definitionRepository,
                assignmentRepository,
                availabilityRepository,
                new ActionWorkspaceActivationService(availabilityRepository, assignmentRepository, mock(ActionWorkspaceExecuteRoleRepository.class)),
                runRepository,
                runDismissalRepository,
                logEventRepository,
                pageResultRepository,
                trainingInputRepository,
                datasetRepository,
                projectRepository,
                pageRepository,
                pageImageRepository,
                pageXmlRepository,
                workspaceAccessService,
                globalAdminService,
                definitionService,
                endpointAuthService,
                importTaskExecutor,
                actionResultTaskScheduler,
                fileStorageService,
                thumbnailService,
                workspaceQuotaGuardService,
                workspaceQuotaRefreshService,
                pageXmlValidationService,
                pageXmlCanonicalizationService,
                pageXmlVersionService,
                pageFilterIndexService,
                pageIndexStatusTracker,
                lexiconRebuildScheduler,
                annotationReadCache,
                annotationProcessingService,
                pageXmlToAnnotationParser,
                pageOrderService,
                actionAuditService,
                actionProperties,
                payloadService,
                reportService,
                responseMapper,
                resultPageMergeService,
                realtimePublisher,
                actionOutputService,
                trainingSnapshotService,
                jobRealtimePublisher,
                actionMetrics,
                transactionTemplate,
                imageTypeService,
                linkedDatasetItemSync
        );
        when(runDismissalRepository.findRunIdsByUserIdAndRunIds(anyString(), anyCollection())).thenReturn(Set.of());
        when(runRepository.findByStatusInAndLastHeartbeatAtBefore(anyCollection(), any())).thenReturn(List.of());
        when(runRepository.findByStatusInAndCompletedAtBefore(anyCollection(), any())).thenReturn(List.of());
        when(runRepository.findIdsByStatusOrderByCreatedAsc(ActionRun.Status.QUEUED)).thenReturn(List.of());
        lenient().when(runRepository.findByProcessorDefinitionIdInAndStatusOrderByCreatedAsc(
                anyCollection(), eq(ActionRun.Status.QUEUED))).thenReturn(List.of());
        lenient().when(pageResultRepository.findByRunIdAndPageId(anyString(), anyString())).thenReturn(Optional.empty());
        lenient().when(pageResultRepository.findByRunIdOrderByCreatedAsc(anyString())).thenReturn(List.of());
        lenient().when(definitionService.defaultTokenTtlMinutes()).thenReturn(1440);
        lenient().when(pageOrderService.sortPages(anyCollection())).thenAnswer(invocation -> List.copyOf(invocation.getArgument(0)));
        lenient().when(definitionService.readInputRequirements(any(ActionProcessorDefinition.class)))
                .thenAnswer(invocation -> {
                    ActionProcessorDefinition definition = invocation.getArgument(0);
                    return new ActionDto.InputRequirements(
                            new ActionDto.InputRequirement(
                                    definition.isAcceptsImages() ? ActionDto.InputLevel.OPTIONAL : ActionDto.InputLevel.NONE,
                                    List.of()
                            ),
                            new ActionDto.InputRequirement(
                                    definition.isAcceptsXml() ? ActionDto.InputLevel.OPTIONAL : ActionDto.InputLevel.NONE,
                                    List.of()
                            )
                    );
                });
    }

    @Test
    void impactPreviewUsesDeclarationsAndNeverWritesOrLocks() throws Exception {
        ImpactFixture fixture = prepareImpact();
        when(definitionService.readOverwriteDeclarations(fixture.definition())).thenReturn(Map.of(ActionTarget.PAGE,
                List.of(ActionDto.AnnotationLevel.REGIONS)));
        when(annotationProcessingService.parseXmlToAnnotation("xml-1")).thenReturn(objectMapper.readValue(
                "{\"imageWidth\":100,\"imageHeight\":100,\"regions\":[{\"id\":\"region\",\"textLines\":[{\"id\":\"line\",\"textContentVariants\":[{\"unicode\":\"old text\"}]}]}]}",
                de.uniwue.zpd.dachs.larex.backend.dto.page.core.PageDto.class));
        ActionDto.RunImpactResponse impact = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID);
        assertThat(impact.pages()).extracting(ActionDto.ImpactPage::pageId).containsExactly("page-1", "page-2");
        assertThat(impact.pages().getFirst().affectedLevels()).containsExactly(ActionDto.AnnotationLevel.REGIONS,
                ActionDto.AnnotationLevel.TEXT_LINES, ActionDto.AnnotationLevel.TEXT);
        assertThat(impact.pages().getFirst().warningPrecision()).isEqualTo(ActionDto.WarningPrecision.DECLARED);
        assertThat(impact.pages().get(1).affected()).isFalse();
        assertThat(fixture.pages()).noneMatch(Page::isLocked);
        verify(definitionRepository, never()).findByIdForUpdate(anyString());
        verify(projectRepository, never()).findByIdAndLibraryWorkspaceIdForUpdate(anyString(), anyString());
        verify(pageRepository, never()).findByIdInAndProjectIdForUpdate(anyList(), anyString());
        verify(runRepository, never()).save(any());
        verifyNoInteractions(pageXmlVersionService, pageXmlCanonicalizationService, actionAuditService, importTaskExecutor);
        verify(annotationProcessingService, never()).saveAnnotationToXml(anyString(), any(), anyString());
    }

    @Test
    void impactPreviewFallsBackForLegacyActionsAndUnreadableXml() throws Exception {
        ImpactFixture fixture = prepareImpact();
        var legacy = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID);
        assertThat(legacy.pages().getFirst().affected()).isTrue();
        assertThat(legacy.pages().getFirst().warningPrecision()).isEqualTo(ActionDto.WarningPrecision.UNKNOWN);
        verifyNoInteractions(annotationProcessingService);
        when(definitionService.readOverwriteDeclarations(fixture.definition())).thenReturn(Map.of(ActionTarget.PAGE,
                List.of(ActionDto.AnnotationLevel.TEXT)));
        when(annotationProcessingService.parseXmlToAnnotation("xml-1")).thenThrow(new IOException("Malformed XML"));
        var unreadable = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID);
        assertThat(unreadable.pages().getFirst().affected()).isTrue();
        assertThat(unreadable.pages().getFirst().warningPrecision()).isEqualTo(ActionDto.WarningPrecision.UNKNOWN);
        assertThat(unreadable.pages().getFirst().affectedLevels()).isEmpty();
    }

    @Test
    void scopedPreviewIgnoresUnrelatedTextAndWarnsWhenXmlIsUnreadable() throws Exception {
        ImpactFixture fixture = prepareImpact();
        PageXml xml = pageXmlRepository.findByPage_IdIn(List.of("page-1")).getFirst();
        when(pageXmlRepository.findByPage_Id("page-1")).thenReturn(Optional.of(xml));
        var selection = new ActionDto.TargetSelection(ActionTarget.REGION,
                List.of(new ActionDto.TargetSelectionPage("page-1", List.of("selected"), List.of()),
                        new ActionDto.TargetSelectionPage("page-2", List.of("missing"), List.of())));
        var request = new ActionDto.StartRunRequest(fixture.definition().getId(), List.of("page-1", "page-2"), Map.of(), selection, null, false);
        when(definitionService.readOverwriteDeclarations(fixture.definition())).thenReturn(Map.of(ActionTarget.REGION,
                List.of(ActionDto.AnnotationLevel.TEXT)));
        when(annotationProcessingService.parseXmlToAnnotation("xml-1")).thenReturn(objectMapper.readValue(
                "{\"imageWidth\":100,\"imageHeight\":100,\"regions\":[{\"id\":\"selected\",\"textContentVariants\":[{\"unicode\":\"preserved\"}]},{\"id\":\"other\",\"textLines\":[{\"id\":\"line\",\"textContentVariants\":[{\"unicode\":\"unrelated\"}]}]}]}",
                de.uniwue.zpd.dachs.larex.backend.dto.page.core.PageDto.class));
        var preview = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), request, OWNER_ID);
        assertThat(preview.pages()).hasSize(1);
        assertThat(preview.skippedPages()).extracting(ActionDto.SkippedImpactPage::pageId).containsExactly("page-2");
        assertThat(preview.skippedPages().getFirst().reason()).contains("PAGE XML");
        assertThat(preview.pages().getFirst().affected()).isFalse();
        assertThat(preview.pages().getFirst().targetSelection().regionIds()).containsExactly("selected");
        when(annotationProcessingService.parseXmlToAnnotation("xml-1")).thenThrow(new IOException("Unreadable"));
        preview = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), request, OWNER_ID);
        assertThat(preview.pages().getFirst().warningPrecision()).isEqualTo(ActionDto.WarningPrecision.UNKNOWN);
        assertThat(preview.pages().getFirst().affected()).isTrue();
    }

    @Test
    void impactPreviewHandlesEmptyDeclarationsAndNonXmlActions() {
        ImpactFixture fixture = prepareImpact();
        when(definitionService.readOverwriteDeclarations(fixture.definition())).thenReturn(Map.of(ActionTarget.PAGE, List.of()));
        assertThat(service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID).pages())
                .noneMatch(ActionDto.ImpactPage::affected);
        fixture.definition().setOutputsXml(false);
        assertThat(service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID).pages())
                .noneMatch(ActionDto.ImpactPage::affected);
        verifyNoInteractions(annotationProcessingService);
    }

    @Test
    void impactPreviewReturnsSkippedPagesAndRequiresExecuteAccess() {
        ImpactFixture fixture = prepareImpact();
        when(definitionService.readInputRequirements(fixture.definition())).thenReturn(new ActionDto.InputRequirements(
                new ActionDto.InputRequirement(ActionDto.InputLevel.NONE, List.of()),
                new ActionDto.InputRequirement(ActionDto.InputLevel.REQUIRED, List.of())));
        var preview = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID);
        assertThat(preview.pages()).extracting(ActionDto.ImpactPage::pageId).containsExactly("page-1");
        assertThat(preview.skippedPages()).extracting(ActionDto.SkippedImpactPage::pageId).containsExactly("page-2");
        assertThat(preview.skippedPages().getFirst().reason()).contains("XML");
        assertThatThrownBy(() -> service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OUTSIDER_ID))
                .isInstanceOf(SecurityException.class);
        when(assignmentRepository.findExecutableAssignments(eq(WORKSPACE_ID), any())).thenReturn(List.of());
        assertThatThrownBy(() -> service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID))
                .isInstanceOf(SecurityException.class);
    }

    @Test
    void impactPreviewMatchesImageVariantEligibility() {
        ImpactFixture fixture = prepareImpact();
        fixture.definition().setAcceptsImages(true);
        var image = new PageImage("test.png", "test.png", "image/png", 10L, "chosen", "test", fixture.pages().getFirst());
        when(pageImageRepository.findByPageIdIn(anyList())).thenReturn(List.of(image));
        var request = new ActionDto.StartRunRequest(fixture.definition().getId(), List.of("page-1", "page-2"), Map.of(), null,
                new ActionDto.ImageVariantSelection("GLOBAL", "chosen", Map.of(), false), false);
        var preview = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), request, OWNER_ID);
        assertThat(preview.pages()).extracting(ActionDto.ImpactPage::pageId).containsExactly("page-1");
        assertThat(preview.skippedPages().getFirst().reason()).contains("image");
    }

    @Test
    void selectsAllRequestedVariantsAndFallsBackOnlyWhenNoneMatch() {
        PageImage original = new PageImage("original.png", "original.png", "image/png", 10L, "original", "test", null);
        PageImage scan = new PageImage("scan.png", "scan.png", "image/png", 10L, "scan", "test", null);
        PageImage other = new PageImage("other.png", "other.png", "image/png", 10L, "other", "test", null);
        List<PageImage> images = List.of(original, scan, other);
        for (String mode : List.of("GLOBAL", "PER_PAGE")) {
            var selection = new ActionDto.ImageVariantSelection(mode, null, null, true,
                    List.of("original", "scan", "missing"), Map.of("page", List.of("original", "scan", "missing")));
            ActionDto.ImageVariantSelection normalizedSelection = ReflectionTestUtils.invokeMethod(
                    service, "normalizeImageVariantSelection", selection);
            var reader = new ActionRunPayloadService(objectMapper);
            var stored = reader.readImageVariantSelection(reader.readObjectMap(toJson(Map.of(
                    ActionRunPayloadService.IMAGE_VARIANT_SELECTION_PARAMETER_KEY, normalizedSelection))));
            List<PageImage> selected = ReflectionTestUtils.invokeMethod(
                    service, "selectImagesForPage", "page", images, stored, new ActionDto.InputRequirement(ActionDto.InputLevel.REQUIRED, List.of(), true));
            assertThat(selected).containsExactly(original, scan);
        }
        var legacy = new ActionDto.ImageVariantSelection("GLOBAL", " scan ", Map.of(), false);
        ActionDto.ImageVariantSelection normalized = ReflectionTestUtils.invokeMethod(service, "normalizeImageVariantSelection", legacy);
        var payloadReader = new ActionRunPayloadService(objectMapper);
        var restored = payloadReader.readImageVariantSelection(payloadReader.readObjectMap(toJson(Map.of(
                ActionRunPayloadService.IMAGE_VARIANT_SELECTION_PARAMETER_KEY, normalized))));
        List<PageImage> legacySelected = ReflectionTestUtils.invokeMethod(service, "selectImagesForPage", "page", images, restored, new ActionDto.InputRequirement(ActionDto.InputLevel.REQUIRED, List.of()));
        assertThat(legacySelected).containsExactly(scan);
        var missing = new ActionDto.ImageVariantSelection("GLOBAL", null, null, false, List.of("missing"), null);
        List<PageImage> selected = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                service, "selectImagesForPage", "page", images, missing, new ActionDto.InputRequirement(ActionDto.InputLevel.REQUIRED, List.of()));
        assertThat(selected).isEmpty();
        var fallback = new ActionDto.ImageVariantSelection("GLOBAL", null, null, true, List.of("missing"), null);
        selected = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                service, "selectImagesForPage", "page", images, fallback, new ActionDto.InputRequirement(ActionDto.InputLevel.REQUIRED, List.of()));
        assertThat(selected).containsExactly(original);
    }

    @Test
    void filtersImageTypesBeforeVariantMatchingAndFallback() {
        var color = new PageImage("color.png", "color.png", "image/png", 1L, "a-color", "page", null);
        color.setImageType(de.uniwue.zpd.dachs.larex.backend.entity.ImageType.COLOR);
        var binary = new PageImage("binary.png", "binary.png", "image/png", 1L, "z-binary", "page", null);
        binary.setImageType(de.uniwue.zpd.dachs.larex.backend.entity.ImageType.BINARY);
        var unknown = new PageImage("unknown.png", "unknown.png", "image/png", 1L, "unknown", "page", null);
        unknown.setImageType(de.uniwue.zpd.dachs.larex.backend.entity.ImageType.UNKNOWN);
        var requirement = new ActionDto.InputRequirement(ActionDto.InputLevel.REQUIRED, List.of(), false,
                List.of(de.uniwue.zpd.dachs.larex.backend.entity.ImageType.BINARY));
        List<PageImage> automatic = ReflectionTestUtils.invokeMethod(service, "selectImagesForPage", "page", List.of(color, binary, unknown), null, requirement);
        assertThat(automatic).containsExactly(binary);
        var explicit = new ActionDto.ImageVariantSelection("GLOBAL", "a-color", null, false);
        List<PageImage> rejected = ReflectionTestUtils.invokeMethod(service, "selectImagesForPage", "page", List.of(color, binary), explicit, requirement);
        assertThat(rejected).isEmpty();
        var fallback = new ActionDto.ImageVariantSelection("GLOBAL", "a-color", null, true);
        List<PageImage> selected = ReflectionTestUtils.invokeMethod(service, "selectImagesForPage", "page", List.of(color, binary), fallback, requirement);
        assertThat(selected).containsExactly(binary);
        List<PageImage> unavailable = ReflectionTestUtils.invokeMethod(service, "selectImagesForPage", "page", List.of(color, unknown), fallback, requirement);
        assertThat(unavailable).isEmpty();
    }

    @Test
    void automaticSelectionPrefersDeclaredImageType() {
        var binary = new PageImage("binary.png", "binary.png", "image/png", 1L, "a-binary", "page", null);
        binary.setImageType(de.uniwue.zpd.dachs.larex.backend.entity.ImageType.BINARY);
        var gray = new PageImage("gray.png", "gray.png", "image/png", 1L, "z-gray", "page", null);
        gray.setImageType(de.uniwue.zpd.dachs.larex.backend.entity.ImageType.GRAYSCALE);
        var requirement = new ActionDto.InputRequirement(ActionDto.InputLevel.REQUIRED, List.of(), false,
                List.of(de.uniwue.zpd.dachs.larex.backend.entity.ImageType.BINARY, de.uniwue.zpd.dachs.larex.backend.entity.ImageType.GRAYSCALE),
                de.uniwue.zpd.dachs.larex.backend.entity.ImageType.GRAYSCALE);
        List<PageImage> automatic = ReflectionTestUtils.invokeMethod(service, "selectImagesForPage", "page", List.of(binary, gray), null, requirement);
        assertThat(automatic).containsExactly(gray);
        var explicit = new ActionDto.ImageVariantSelection("GLOBAL", "a-binary", null, false);
        List<PageImage> chosen = ReflectionTestUtils.invokeMethod(service, "selectImagesForPage", "page", List.of(binary, gray), explicit, requirement);
        assertThat(chosen).containsExactly(binary);
        List<PageImage> withoutPreferred = ReflectionTestUtils.invokeMethod(service, "selectImagesForPage", "page", List.of(binary), null, requirement);
        assertThat(withoutPreferred).containsExactly(binary);
    }

    @Test
    void workflowTypesOnlyNarrowProcessorRulesAndPromoteOptionalImagesToRequired() {
        var fixture = prepareImpact();
        var binary = de.uniwue.zpd.dachs.larex.backend.entity.ImageType.BINARY;
        var color = de.uniwue.zpd.dachs.larex.backend.entity.ImageType.COLOR;
        when(definitionService.readInputRequirements(fixture.definition())).thenReturn(new ActionDto.InputRequirements(
                new ActionDto.InputRequirement(ActionDto.InputLevel.OPTIONAL, List.of(), true, List.of(binary)),
                new ActionDto.InputRequirement(ActionDto.InputLevel.OPTIONAL, List.of())));
        var effective = service.resolveImageRequirement(fixture.definition(), List.of(binary));
        assertThat(effective.required(ActionTarget.PAGE)).isTrue();
        assertThat(effective.imageTypes()).containsExactly(binary);
        assertThat(effective.multiple()).isTrue();
        assertThatThrownBy(() -> service.resolveImageRequirement(fixture.definition(), List.of(color))).hasMessageContaining("subset");
        assertThatThrownBy(() -> service.resolveImageRequirement(fixture.definition(), List.of())).hasMessageContaining("imageTypes");
    }

    @Test
    void singleImageActionsRejectMultipleSelectionsAndDefaultToOneImage() {
        PageImage original = new PageImage("original.png", "original.png", "image/png", 10L, "original", "test", null);
        PageImage scan = new PageImage("scan.png", "scan.png", "image/png", 10L, "scan", "test", null);
        var single = new ActionDto.InputRequirement(ActionDto.InputLevel.REQUIRED, List.of());
        List<PageImage> defaults = ReflectionTestUtils.invokeMethod(service, "selectImagesForPage", "page", List.of(scan, original), null, single);
        assertThat(defaults).containsExactly(original);
        for (String mode : List.of("GLOBAL", "PER_PAGE")) {
            var selection = new ActionDto.ImageVariantSelection(mode, null, null, false,
                    List.of("original", "scan"), Map.of("page", List.of("original", "scan")));
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "selectImagesForPage", "page", List.of(original, scan), selection, single))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("does not accept multiple image variants");
        }
        ImpactFixture fixture = prepareImpact();
        fixture.definition().setAcceptsImages(true);
        var selection = new ActionDto.ImageVariantSelection("GLOBAL", null, null, false, List.of("original", "scan"), null);
        var request = new ActionDto.StartRunRequest(fixture.definition().getId(), List.of("page-1"), Map.of(), null, selection, false);
        assertThatThrownBy(() -> service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), request, OWNER_ID))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("does not accept multiple image variants");
    }

    @Test
    void retryImpactAndExclusionsPreserveRetainedScope() {
        ImpactFixture fixture = prepareImpact();
        ActionRun source = prepareRetry(fixture);
        fixture.definition().setAcceptsImages(true);
        when(definitionService.readInputRequirements(fixture.definition())).thenReturn(new ActionDto.InputRequirements(
                new ActionDto.InputRequirement(ActionDto.InputLevel.OPTIONAL, List.of(), true),
                new ActionDto.InputRequirement(ActionDto.InputLevel.OPTIONAL, List.of())));
        source.setParametersJson(toJson(Map.of(ActionRunPayloadService.IMAGE_VARIANT_SELECTION_PARAMETER_KEY,
                new ActionDto.ImageVariantSelection("PER_PAGE", null, Map.of("page-1", "chosen", "page-2", "chosen"), false,
                        null, Map.of("page-1", List.of("chosen", "scan"), "page-2", List.of("chosen", "scan"))))));
        when(pageImageRepository.findByPageIdIn(anyList())).thenReturn(fixture.pages().stream()
                .map(page -> new PageImage(page.getName() + ".png", "test.png", "image/png", 10L, "chosen", "test", page)).toList());
        var preview = service.previewRetryImpact(WORKSPACE_ID, fixture.project().getId(), source.getId(), OWNER_ID);
        assertThat(preview.pages()).hasSize(2);
        var response = service.retryRun(WORKSPACE_ID, fixture.project().getId(), source.getId(), false, OWNER_ID,
                "http://app/api", new ActionDto.RetryRunRequest(List.of("page-1")));
        assertThat(response.run().pageIds()).containsExactly("page-2");
        assertThat(response.run().targetSelection().pages()).extracting(ActionDto.TargetSelectionPage::pageId)
                .containsExactly("page-2");
        assertThat(fixture.pages().getFirst().isLocked()).isFalse();
        assertThat(fixture.pages().get(1).isLocked()).isTrue();
        var saved = org.mockito.ArgumentCaptor.forClass(ActionRun.class);
        verify(runRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        var payloadReader = new ActionRunPayloadService(objectMapper);
        assertThat(payloadReader.readImageVariantSelection(payloadReader.readObjectMap(saved.getValue().getParametersJson())).pageVariants())
                .containsOnly(Map.entry("page-2", "chosen"));
        assertThat(payloadReader.readImageVariantSelection(payloadReader.readObjectMap(saved.getValue().getParametersJson())).pageVariantLists())
                .containsOnly(Map.entry("page-2", List.of("chosen", "scan")));
    }

    @Test
    void completedWithIssuesRetryPreviewAndExecutionExcludeSuccessfulPages() {
        ImpactFixture fixture = prepareImpact();
        ActionRun source = prepareRetry(fixture);
        source.setStatus(ActionRun.Status.COMPLETED_WITH_ISSUES);
        ActionRunPageResult success = new ActionRunPageResult();
        success.setPageId("page-1");
        success.setOutcomeJson(toJson(new ActionDto.PageOutcome("page-1", null,
                ActionDto.PageOutcomeStatus.SUCCEEDED, null, null)));
        when(pageResultRepository.findByRunIdOrderByCreatedAsc(source.getId())).thenReturn(List.of(success));
        var preview = service.previewRetryImpact(WORKSPACE_ID, fixture.project().getId(), source.getId(), OWNER_ID);
        assertThat(preview.pages()).extracting(ActionDto.ImpactPage::pageId).containsExactly("page-2");
        var response = service.retryRun(WORKSPACE_ID, fixture.project().getId(), source.getId(), false,
                OWNER_ID, "http://app/api");
        assertThat(response.run().pageIds()).containsExactly("page-2");
        assertThat(fixture.pages().getFirst().isLocked()).isFalse();
        assertThat(fixture.pages().get(1).isLocked()).isTrue();
    }

    @Test
    void retryRejectsAllExcludedAndUnknownPages() {
        ImpactFixture fixture = prepareImpact();
        ActionRun source = prepareRetry(fixture);
        for (List<String> excluded : List.of(List.of("page-1", "page-2"), List.of("outsider-page"))) {
            assertThatThrownBy(() -> service.retryRun(WORKSPACE_ID, fixture.project().getId(), source.getId(), false, OWNER_ID,
                    "http://app/api", new ActionDto.RetryRunRequest(excluded))).isInstanceOf(IllegalArgumentException.class);
        }
        verify(runRepository, never()).save(any());
    }

    private ActionRun prepareRetry(ImpactFixture fixture) {
        ActionRun source = run(fixture.definition(), fixture.project(), OWNER_ID, ActionRun.Status.FAILED, LockMode.PAGES,
                List.of("page-1", "page-2"));
        when(runRepository.findProcessorDefinitionIdById(source.getId())).thenReturn(Optional.of(fixture.definition().getId()));
        when(runRepository.findWithProcessorDefinitionById(source.getId())).thenReturn(Optional.of(source));
        when(definitionRepository.findByIdForUpdate(fixture.definition().getId())).thenReturn(Optional.of(fixture.definition()));
        when(projectRepository.findByIdAndLibraryWorkspaceIdForUpdate(fixture.project().getId(), WORKSPACE_ID))
                .thenReturn(Optional.of(fixture.project()));
        when(pageRepository.findByIdInAndProjectIdForUpdate(anyList(), eq(fixture.project().getId())))
                .thenAnswer(invocation -> fixture.pages().stream().filter(page -> ((List<?>) invocation.getArgument(0)).contains(page.getId())).toList());
        when(definitionService.defaultTokenTtlMinutes()).thenReturn(30);
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> {
            ActionRun saved = invocation.getArgument(0);
            if (saved.getId() == null) saved.setId("retry-1");
            return saved;
        });
        return source;
    }

    @Test
    void impactPreviewSkipsLockedPages() throws Exception {
        ImpactFixture fixture = prepareImpact();
        fixture.pages().getFirst().setLocked(true);
        fixture.pages().getFirst().setLockedReason("Under review");

        var preview = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID);

        assertThat(preview.pages()).extracting(ActionDto.ImpactPage::pageId).containsExactly("page-2");
        assertThat(preview.skippedPages()).singleElement().satisfies(page -> {
            assertThat(page.pageId()).isEqualTo("page-1");
            assertThat(page.reason()).containsIgnoringCase("locked").contains("Under review");
        });
        verify(annotationProcessingService, never()).parseXmlToAnnotation(anyString());
        verify(runRepository, never()).save(any());
    }

    @Test
    void impactPreviewSkipsDonePagesAndProjectLocks() {
        ImpactFixture fixture = prepareImpact();
        fixture.pages().getFirst().setWorkflowState(Page.WorkflowState.DONE);

        var preview = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID);
        assertThat(preview.pages()).extracting(ActionDto.ImpactPage::pageId).containsExactly("page-2");
        assertThat(preview.skippedPages()).singleElement().satisfies(page ->
                assertThat(page.reason()).contains("locked", "Done"));

        fixture.project().setLocked(true);
        fixture.project().setLockedReason("Maintenance");
        preview = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID);
        assertThat(preview.pages()).isEmpty();
        assertThat(preview.skippedPages()).hasSize(2).allSatisfy(page ->
                assertThat(page.reason()).contains("locked", "Maintenance"));
    }

    @Test
    void impactPreviewSkipsPagesInReviewForEditorsButNotForCurators() {
        ImpactFixture fixture = prepareImpact();
        fixture.pages().getFirst().setWorkflowState(Page.WorkflowState.IN_REVIEW);

        var editorPreview = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID);
        assertThat(editorPreview.pages()).extracting(ActionDto.ImpactPage::pageId).containsExactly("page-2");
        assertThat(editorPreview.skippedPages()).singleElement().satisfies(page ->
                assertThat(page.reason()).contains("locked", "in review"));

        when(workspaceAccessService.canReviewPages(WORKSPACE_ID, OWNER_ID)).thenReturn(true);
        var curatorPreview = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID);
        assertThat(curatorPreview.pages()).extracting(ActionDto.ImpactPage::pageId).containsExactlyInAnyOrder("page-1", "page-2");
        assertThat(curatorPreview.skippedPages()).isEmpty();
    }

    @Test
    void integrationPreviewKeepsLockedPagesBecauseItDoesNotModifyThem() {
        ImpactFixture fixture = prepareImpact();
        fixture.definition().setActionKind(ActionProcessorDefinition.ActionKind.INTEGRATION);
        fixture.definition().setOutputsXml(false);
        fixture.definition().setAcceptsXml(true);
        fixture.project().setLocked(true);

        var preview = service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID);

        assertThat(preview.pages()).extracting(ActionDto.ImpactPage::pageId).containsExactly("page-1");
        assertThat(preview.skippedPages()).singleElement().satisfies(page -> {
            assertThat(page.pageId()).isEqualTo("page-2");
            assertThat(page.reason()).doesNotContain("locked");
        });
    }

    @Test
    void startRejectsAPageLockedAfterReviewWithoutCreatingARun() {
        ImpactFixture fixture = prepareImpact();
        prepareRetry(fixture);
        assertThat(service.previewRunImpact(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID).pages()).hasSize(2);
        fixture.pages().getFirst().setLocked(true);
        fixture.pages().getFirst().setLockedReason("Under review");

        assertThatThrownBy(() -> service.startRun(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID, "http://app/api"))
                .isInstanceOf(ActionScopeLockedException.class)
                .hasMessageContaining("First")
                .hasMessageContaining("Under review")
                .hasMessageContaining("Review the pages again");
        verify(runRepository, never()).save(any());
    }

    @Test
    void startRejectsAProjectLockedAfterReviewWithoutCreatingARun() {
        ImpactFixture fixture = prepareImpact();
        prepareRetry(fixture);
        fixture.project().setLocked(true);
        fixture.project().setLockedReason("Maintenance");

        assertThatThrownBy(() -> service.startRun(WORKSPACE_ID, fixture.project().getId(), fixture.request(), OWNER_ID, "http://app/api"))
                .isInstanceOf(ActionScopeLockedException.class)
                .hasMessageContaining("project is locked")
                .hasMessageContaining("Maintenance");
        verify(runRepository, never()).save(any());
    }

    @Test
    void retryReviewSkipsLockedPagesAndRetriesOnlyTheRemainingPages() {
        ImpactFixture fixture = prepareImpact();
        ActionRun source = prepareRetry(fixture);
        fixture.pages().getFirst().setLocked(true);
        fixture.pages().getFirst().setLockedReason("Under review");

        var preview = service.previewRetryImpact(WORKSPACE_ID, fixture.project().getId(), source.getId(), OWNER_ID);
        assertThat(preview.pages()).extracting(ActionDto.ImpactPage::pageId).containsExactly("page-2");
        assertThat(preview.skippedPages()).extracting(ActionDto.SkippedImpactPage::pageId).containsExactly("page-1");
        var response = service.retryRun(WORKSPACE_ID, fixture.project().getId(), source.getId(), false, OWNER_ID,
                "http://app/api", new ActionDto.RetryRunRequest(List.of("page-1")));
        assertThat(response.run().pageIds()).containsExactly("page-2");
        assertThat(fixture.pages().getFirst().isLocked()).isTrue();
    }

    private ImpactFixture prepareImpact() {
        Project project = project("impact-project", WORKSPACE_ID, "Impact Project");
        List<Page> pages = List.of(new Page("First", null, project), new Page("Second", null, project));
        pages.getFirst().setId("page-1");
        pages.get(1).setId("page-2");
        ActionProcessorDefinition definition = definition("impact");
        definition.setEnabled(true);
        definition.setGlobalAvailable(true);
        definition.setActionKind(ActionProcessorDefinition.ActionKind.PROCESSING);
        definition.setOutputsXml(true);
        when(definitionRepository.findById(definition.getId())).thenReturn(Optional.of(definition));
        when(projectRepository.findByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(Optional.of(project));
        when(pageRepository.findByIdInAndProjectId(anyList(), eq(project.getId()))).thenAnswer(invocation ->
                pages.stream().filter(page -> ((List<?>) invocation.getArgument(0)).contains(page.getId())).toList());
        when(assignmentRepository.findExecutableAssignments(eq(WORKSPACE_ID), any()))
                .thenReturn(List.of(activationAssignment(definition, project.getId(), true)));
        when(workspaceAccessService.canManageProjects(WORKSPACE_ID, OWNER_ID)).thenReturn(true);
        when(definitionService.readTargetTypes(definition)).thenReturn(List.of(ActionTarget.PAGE, ActionTarget.REGION, ActionTarget.TEXT_LINE));
        when(definitionService.readParsedDocument(definition)).thenReturn(parsedDefinition(definition.getProcessorKey(), "PROJECT", true));
        PageXml xml = mock(PageXml.class);
        when(xml.getId()).thenReturn("xml-1");
        when(xml.getSchema()).thenReturn(XmlSchema.PAGE_XML);
        when(xml.getPage()).thenReturn(pages.getFirst());
        when(pageXmlRepository.findByPage_IdIn(anyList())).thenReturn(List.of(xml));
        return new ImpactFixture(project, definition, pages, new ActionDto.StartRunRequest(definition.getId(),
                List.of("page-1", "page-2"), Map.of(), null, null, false));
    }

    private record ImpactFixture(Project project, ActionProcessorDefinition definition, List<Page> pages,
                                  ActionDto.StartRunRequest request) {}

    @Test
    void projectIntegrationFreezesInputsWithoutChangingExistingLocks() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        Page includedPage = new Page("0015", null, project);
        includedPage.setId("page-1");
        Page skippedPage = new Page("0016", null, project);
        skippedPage.setId("page-2");
        PageImage selectedImage = new PageImage(
                "0015.png", "images/0015.png", "image/png", 10L, "action-copy", "0015", includedPage);
        selectedImage.setId("image-1");
        ActionProcessorDefinition definition = definition("processor-image-scope");
        definition.setEnabled(true);
        definition.setGlobalAvailable(true);
        ActionProcessorAssignment activation = new ActionProcessorAssignment();
        activation.setProcessorDefinition(definition);
        activation.setWorkspaceId(WORKSPACE_ID);
        when(assignmentRepository.findExecutableAssignments(eq(WORKSPACE_ID), any()))
                .thenReturn(List.of(activation));
        definition.setAcceptsImages(true);
        definition.setActionKind(ActionProcessorDefinition.ActionKind.INTEGRATION);
        definition.setLockMode(LockMode.NONE);
        project.setLocked(true);
        includedPage.setLocked(true);
        includedPage.setLockedByActionRunId("another-run");

        when(definitionRepository.findByIdForUpdate(definition.getId())).thenReturn(Optional.of(definition));
        when(definitionRepository.findById(definition.getId())).thenReturn(Optional.of(definition));
        when(projectRepository.findByIdAndLibraryWorkspaceIdForUpdate(project.getId(), WORKSPACE_ID))
                .thenReturn(Optional.of(project));
        when(pageRepository.findByIdInAndProjectId(anyList(), eq(project.getId())))
                .thenReturn(List.of(includedPage, skippedPage));
        when(pageRepository.findByIdInAndProjectIdForUpdate(anyList(), eq(project.getId())))
                .thenReturn(List.of(includedPage, skippedPage));
        when(pageImageRepository.findByPageIdIn(anyList())).thenReturn(List.of(selectedImage));
        when(definitionService.readTargetTypes(definition)).thenReturn(List.of(ActionTarget.PAGE));
        when(definitionService.readParsedDocument(definition))
                .thenReturn(parsedDefinition(definition.getProcessorKey(), "PROJECT", true));
        when(definitionService.defaultTokenTtlMinutes()).thenReturn(30);
        when(workspaceAccessService.canManageProjects(WORKSPACE_ID, OWNER_ID)).thenReturn(true);
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> {
            ActionRun saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId("run-1");
            }
            return saved;
        });

        ActionDto.StartRunResponse response = service.startRun(
                WORKSPACE_ID,
                project.getId(),
                new ActionDto.StartRunRequest(
                        definition.getId(),
                        List.of(includedPage.getId(), skippedPage.getId()),
                        Map.of(),
                        null,
                        new ActionDto.ImageVariantSelection("GLOBAL", "action-copy", Map.of(), false),
                        false
                ),
                OWNER_ID,
                "http://app:8080/api/v1"
        );

        assertThat(response.run().createdByUserId()).isEqualTo(OWNER_ID);
        assertThat(response.run().pageIds()).containsExactly(includedPage.getId());
        assertThat(response.run().targetSelection().pages())
                .extracting(ActionDto.TargetSelectionPage::pageId)
                .containsExactly(includedPage.getId());
        assertThat(response.run().kind()).isEqualTo(ActionRun.Kind.INTEGRATION);
        verify(trainingSnapshotService).createProjectIntegrationSnapshot(any(ActionRun.class), argThat(inputs ->
                inputs.size() == 1 && inputs.getFirst().images().getFirst().id().equals("image-1")));
        verifyNoInteractions(actionOutputService);
        verify(pageRepository, never()).saveAll(any());
        assertThat(includedPage.getLockedByActionRunId()).isEqualTo("another-run");
        assertThat(includedPage.isLocked()).isTrue();
        assertThat(skippedPage.isLocked()).isFalse();
    }

    @Test
    void startRunRestrictsScopeToPagesWithSelectedImageVariant() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        Page includedPage = new Page("0015", null, project);
        includedPage.setId("page-1");
        Page skippedPage = new Page("0016", null, project);
        skippedPage.setId("page-2");
        PageImage selectedImage = new PageImage(
                "0015.png", "images/0015.png", "image/png", 10L, "action-copy", "0015", includedPage);
        selectedImage.setId("image-1");
        ActionProcessorDefinition definition = definition("processor-image-scope");
        definition.setEnabled(true);
        definition.setGlobalAvailable(true);
        ActionProcessorAssignment activation = new ActionProcessorAssignment();
        activation.setProcessorDefinition(definition);
        activation.setWorkspaceId(WORKSPACE_ID);
        when(assignmentRepository.findExecutableAssignments(eq(WORKSPACE_ID), any()))
                .thenReturn(List.of(activation));
        definition.setAcceptsImages(true);

        when(definitionRepository.findByIdForUpdate(definition.getId())).thenReturn(Optional.of(definition));
        when(definitionRepository.findById(definition.getId())).thenReturn(Optional.of(definition));
        when(projectRepository.findByIdAndLibraryWorkspaceIdForUpdate(project.getId(), WORKSPACE_ID))
                .thenReturn(Optional.of(project));
        when(pageRepository.findByIdInAndProjectId(anyList(), eq(project.getId())))
                .thenReturn(List.of(includedPage, skippedPage));
        when(pageRepository.findByIdInAndProjectIdForUpdate(anyList(), eq(project.getId())))
                .thenReturn(List.of(includedPage, skippedPage));
        when(pageImageRepository.findByPageIdIn(anyList())).thenReturn(List.of(selectedImage));
        when(definitionService.readTargetTypes(definition)).thenReturn(List.of(ActionTarget.PAGE));
        when(definitionService.readParsedDocument(definition))
                .thenReturn(parsedDefinition(definition.getProcessorKey(), "PROJECT", true));
        when(definitionService.defaultTokenTtlMinutes()).thenReturn(30);
        when(workspaceAccessService.canManageProjects(WORKSPACE_ID, OWNER_ID)).thenReturn(true);
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> {
            ActionRun saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId("run-1");
            }
            return saved;
        });

        ActionDto.StartRunResponse response = service.startRun(
                WORKSPACE_ID,
                project.getId(),
                new ActionDto.StartRunRequest(
                        definition.getId(),
                        List.of(includedPage.getId(), skippedPage.getId()),
                        Map.of(),
                        null,
                        new ActionDto.ImageVariantSelection("GLOBAL", "action-copy", Map.of(), false),
                        false
                ),
                OWNER_ID,
                "http://app:8080/api/v1"
        );

        assertThat(response.run().createdByUserId()).isEqualTo(OWNER_ID);
        assertThat(response.run().pageIds()).containsExactly(includedPage.getId());
        assertThat(response.run().targetSelection().pages())
                .extracting(ActionDto.TargetSelectionPage::pageId)
                .containsExactly(includedPage.getId());
        assertThat(includedPage.isLocked()).isTrue();
        assertThat(skippedPage.isLocked()).isFalse();
    }

    @Test
    void startIntegrationRunCreatesDatasetSnapshotWithoutDraftOrLocks() throws Exception {
        Dataset dataset = new Dataset();
        dataset.setId("dataset-1");
        dataset.setWorkspaceId(WORKSPACE_ID);
        dataset.setName("Layout training data");
        ActionProcessorDefinition definition = definition("kraken-layout-training");
        definition.setEnabled(true);
        definition.setGlobalAvailable(true);
        ActionProcessorAssignment activation = new ActionProcessorAssignment();
        activation.setProcessorDefinition(definition);
        activation.setWorkspaceId(WORKSPACE_ID);
        when(assignmentRepository.findExecutableAssignments(eq(WORKSPACE_ID), any()))
                .thenReturn(List.of(activation));
        definition.setActionKind(ActionProcessorDefinition.ActionKind.INTEGRATION);
        when(definitionRepository.findByIdForUpdate(definition.getId())).thenReturn(Optional.of(definition));
        definition.setLockMode(LockMode.NONE);

        when(datasetRepository.findByIdAndWorkspaceId(dataset.getId(), WORKSPACE_ID)).thenReturn(Optional.of(dataset));
        when(definitionRepository.findById(definition.getId())).thenReturn(Optional.of(definition));
        when(workspaceAccessService.canManageProjects(WORKSPACE_ID, CURATOR_ID)).thenReturn(true);
        when(definitionService.readParsedDocument(definition))
                .thenReturn(parsedDefinition(definition.getProcessorKey(), "WORKSPACE", false));
        when(definitionService.readTargetTypes(definition)).thenReturn(List.of(ActionTarget.PAGE));
        when(definitionService.readInputRequirements(definition)).thenReturn(new ActionDto.InputRequirements(
                new ActionDto.InputRequirement(ActionDto.InputLevel.NONE, List.of()),
                new ActionDto.InputRequirement(ActionDto.InputLevel.REQUIRED, List.of())));
        when(definitionService.defaultTokenTtlMinutes()).thenReturn(30);
        org.mockito.Mockito.doAnswer(call -> { ((ActionRun) call.getArgument(0)).setInputCount(3); return null; })
                .when(trainingSnapshotService).createDatasetIntegrationSnapshot(any(), eq(dataset), any(), any());
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> {
            ActionRun saved = invocation.getArgument(0);
            if (saved.getId() == null) saved.setId("training-run-1");
            return saved;
        });

        ActionDto.StartRunResponse response = service.startIntegrationRun(
                WORKSPACE_ID,
                dataset.getId(),
                new ActionDto.StartTrainingRunRequest(
                        definition.getId(),
                        new ActionDto.TrainingSelection("ALL", List.of()),
                        new ActionDto.TrainingImageSelection("original", Map.of()),
                        Map.of(),
                        false),
                CURATOR_ID,
                "http://app:8080/api/v1");

        assertThat(response.run().createdByUserId()).isEqualTo(CURATOR_ID);
        assertThat(response.run().kind()).isEqualTo(ActionRun.Kind.INTEGRATION);
        assertThat(response.run().projectId()).isNull();
        assertThat(response.run().datasetId()).isEqualTo(dataset.getId());
        assertThat(response.run().inputCount()).isEqualTo(3);
        assertThat(response.run().lockMode()).isEqualTo(LockMode.NONE);
        verify(actionOutputService, never()).createDraft(any(), any());
        verify(pageRepository, never()).saveAll(any());
    }

    @Test
    void startTrainingRunCreatesDatasetScopedRunWithoutDraftOrLocks() throws Exception {
        Dataset dataset = new Dataset();
        dataset.setId("dataset-1");
        dataset.setWorkspaceId(WORKSPACE_ID);
        dataset.setName("Layout training data");
        ActionProcessorDefinition definition = definition("kraken-layout-training");
        definition.setEnabled(true);
        definition.setGlobalAvailable(true);
        ActionProcessorAssignment activation = new ActionProcessorAssignment();
        activation.setProcessorDefinition(definition);
        activation.setWorkspaceId(WORKSPACE_ID);
        when(assignmentRepository.findExecutableAssignments(eq(WORKSPACE_ID), any()))
                .thenReturn(List.of(activation));
        definition.setActionKind(ActionProcessorDefinition.ActionKind.TRAINING);
        when(definitionRepository.findByIdForUpdate(definition.getId())).thenReturn(Optional.of(definition));
        definition.setLockMode(LockMode.NONE);

        when(datasetRepository.findByIdAndWorkspaceId(dataset.getId(), WORKSPACE_ID)).thenReturn(Optional.of(dataset));
        when(definitionRepository.findById(definition.getId())).thenReturn(Optional.of(definition));
        when(workspaceAccessService.canManageProjects(WORKSPACE_ID, CURATOR_ID)).thenReturn(true);
        when(definitionService.readParsedDocument(definition))
                .thenReturn(parsedDefinition(definition.getProcessorKey(), "WORKSPACE", false));
        when(definitionService.readTrainingSplitRequirements(definition)).thenReturn(
                new ActionDto.TrainingSplitRequirements(ActionDto.InputLevel.REQUIRED, ActionDto.InputLevel.OPTIONAL, ActionDto.InputLevel.NONE));
        when(definitionService.defaultTokenTtlMinutes()).thenReturn(30);
        when(trainingSnapshotService.createSnapshot(eq(WORKSPACE_ID), eq(dataset), any(ActionRun.class), any(), any(), any()))
                .thenReturn(new ActionTrainingSnapshotService.SnapshotResult(3, Map.of("TRAIN", 2L, "VAL", 1L)));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> {
            ActionRun saved = invocation.getArgument(0);
            if (saved.getId() == null) saved.setId("training-run-1");
            return saved;
        });

        ActionDto.StartRunResponse response = service.startTrainingRun(
                WORKSPACE_ID,
                dataset.getId(),
                new ActionDto.StartTrainingRunRequest(
                        definition.getId(),
                        new ActionDto.TrainingSelection("ALL", List.of()),
                        new ActionDto.TrainingImageSelection("original", Map.of()),
                        Map.of(),
                        false),
                CURATOR_ID,
                "http://app:8080/api/v1");

        assertThat(response.run().createdByUserId()).isEqualTo(CURATOR_ID);
        assertThat(response.run().kind()).isEqualTo(ActionRun.Kind.TRAINING);
        assertThat(response.run().projectId()).isNull();
        assertThat(response.run().datasetId()).isEqualTo(dataset.getId());
        assertThat(response.run().inputCount()).isEqualTo(3);
        assertThat(response.run().splitCounts()).containsEntry("TRAIN", 2L).containsEntry("VAL", 1L);
        assertThat(response.run().lockMode()).isEqualTo(LockMode.NONE);
        verify(actionOutputService, never()).createDraft(any(), any());
        verify(pageRepository, never()).saveAll(any());
    }

    @Test
    void eligibleProcessorPagesHonorTargetSpecificRequiredInputs() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        Page completePage = new Page("0015", null, project);
        completePage.setId("page-1");
        Page missingImagePage = new Page("0016", null, project);
        missingImagePage.setId("page-2");
        Page missingXmlPage = new Page("0017", null, project);
        missingXmlPage.setId("page-3");
        PageImage image = new PageImage(
                "0015.png", "images/0015.png", "image/png", 10L, "original", "0015", completePage);
        PageImage imageWithoutXml = new PageImage(
                "0017.png", "images/0017.png", "image/png", 10L, "original", "0017", missingXmlPage);
        PageXml xml = mock(PageXml.class);
        when(xml.getPage()).thenReturn(completePage);

        ActionProcessorDefinition definition = definition("processor-required-inputs");
        ActionDto.InputRequirements requirements = new ActionDto.InputRequirements(
                new ActionDto.InputRequirement(ActionDto.InputLevel.REQUIRED, List.of()),
                new ActionDto.InputRequirement(ActionDto.InputLevel.OPTIONAL, List.of(ActionTarget.REGION))
        );
        when(definitionService.readInputRequirements(definition)).thenReturn(requirements);
        when(pageImageRepository.findByPageIdIn(anyList())).thenReturn(List.of(image, imageWithoutXml));
        when(pageXmlRepository.findByPage_IdIn(anyList())).thenReturn(List.of(xml));

        assertThat(service.eligibleProcessorPageIds(
                List.of(completePage.getId(), missingImagePage.getId(), missingXmlPage.getId()),
                definition,
                ActionTarget.PAGE,
                null
        )).containsExactly(completePage.getId(), missingXmlPage.getId());

        assertThat(service.eligibleProcessorPageIds(
                List.of(completePage.getId(), missingImagePage.getId(), missingXmlPage.getId()),
                definition,
                ActionTarget.REGION,
                null
        )).containsExactly(completePage.getId());
    }

    @Test
    void resolveRunParametersAppliesValidatedOverridesToDefaults() {
        ActionProcessorDefinition definition = definition("processor-parameters");
        Map<String, ActionDefinitionDocument.Parameter> parameterDefinitions = Map.of(
                "threshold", new ActionDefinitionDocument.Parameter("number", 0.5, 0.0, 1.0, null, false),
                "iterations", new ActionDefinitionDocument.Parameter("integer", 1, 1.0, 10.0, null, false),
                "enabled", new ActionDefinitionDocument.Parameter("boolean", true, null, null, null, false),
                "label", new ActionDefinitionDocument.Parameter("string", "default", null, null, null, false)
        );
        when(definitionService.readParsedDocument(definition))
                .thenReturn(parsedDefinition(definition.getProcessorKey(), "PROJECT", false, parameterDefinitions));

        Map<String, Object> resolved = service.resolveRunParameters(
                definition,
                Map.of(
                        "threshold", "0.75",
                        "iterations", "3",
                        "enabled", "false",
                        "label", 42
                ),
                null
        );

        assertThat(resolved).containsEntry("threshold", 0.75);
        assertThat(resolved).containsEntry("iterations", 3);
        assertThat(resolved).containsEntry("enabled", false);
        assertThat(resolved).containsEntry("label", "42");
    }

    @Test
    void resolveRunParametersCoercesMultipleValuesToTypedLists() {
        ActionProcessorDefinition definition = definition("processor-multiple-parameters");
        ActionDefinitionDocument.AllowedValues models = new ActionDefinitionDocument.AllowedValues(null, "models");
        Map<String, ActionDefinitionDocument.Parameter> parameterDefinitions = Map.of(
                "models", new ActionDefinitionDocument.Parameter(
                        "string", null, null, null, null, true, models, true),
                "passes", new ActionDefinitionDocument.Parameter(
                        "integer", List.of(1), null, null, null, false, models, true)
        );
        when(definitionService.readParsedDocument(definition))
                .thenReturn(parsedDefinition(definition.getProcessorKey(), "PROJECT", false, parameterDefinitions));

        Map<String, Object> resolved = service.resolveRunParameters(
                definition,
                Map.of("models", List.of("a", "b")),
                null
        );

        assertThat(resolved).containsEntry("models", List.of("a", "b"));
        assertThat(resolved).containsEntry("passes", List.of(1));
        assertThatThrownBy(() -> service.resolveRunParameters(definition, Map.of("models", "a"), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Action parameter models must be a list");
        assertThatThrownBy(() -> service.resolveRunParameters(definition, Map.of("models", List.of("a", "a")), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Action parameter models must not contain duplicate values");
        assertThatThrownBy(() -> service.resolveRunParameters(definition, Map.of("models", List.of()), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Action parameter models is required");
    }

    @Test
    void resolveRunParametersRejectsUnknownAndOutOfRangeOverrides() {
        ActionProcessorDefinition definition = definition("processor-parameter-validation");
        Map<String, ActionDefinitionDocument.Parameter> parameterDefinitions = Map.of(
                "threshold", new ActionDefinitionDocument.Parameter("number", 0.5, 0.0, 1.0, null, false)
        );
        when(definitionService.readParsedDocument(definition))
                .thenReturn(parsedDefinition(definition.getProcessorKey(), "PROJECT", false, parameterDefinitions));

        assertThatThrownBy(() -> service.resolveRunParameters(
                definition,
                Map.of("missing", "value"),
                null
        ))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown Action parameter missing");

        assertThatThrownBy(() -> service.resolveRunParameters(
                definition,
                Map.of("threshold", 1.5),
                null
        ))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Action parameter threshold must be less than or equal to 1.0");
    }

    @Test
    void creatorCanCancelOwnRunWithoutCuratorRole() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-own-cancel");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));

        when(projectRepository.findByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(Optional.of(project));
        when(projectRepository.findById(project.getId())).thenReturn(Optional.of(project));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(pageRepository.findAllByIdIn(anyCollection())).thenReturn(List.of());
        when(workspaceAccessService.canManageProjects(WORKSPACE_ID, OWNER_ID)).thenReturn(false);
        when(workspaceAccessService.hasWorkspaceAccess(WORKSPACE_ID, OWNER_ID)).thenReturn(true);
        when(globalAdminService.isGlobalAdmin()).thenReturn(false);

        ActionDto.RunResponse response = service.cancelRun(WORKSPACE_ID, project.getId(), run.getId(), OWNER_ID, false);

        assertThat(response.status()).isEqualTo(ActionRun.Status.CANCEL_REQUESTED);
        assertThat(run.getStatus()).isEqualTo(ActionRun.Status.CANCEL_REQUESTED);
        assertThat(run.isCancelRequested()).isTrue();
        assertThat(run.getCancelRequestedAt()).isNotNull();
    }

    @Test
    void repeatedCancellationDoesNotExtendDeadline() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionRun run = run(definition("processor-repeat-cancel"), project, OWNER_ID,
                ActionRun.Status.CANCEL_REQUESTED, LockMode.PAGES, List.of("page-1"));
        LocalDateTime requestedAt = LocalDateTime.now().minusMinutes(10);
        run.setCancelRequestedAt(requestedAt);
        when(projectRepository.findByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(Optional.of(project));
        when(projectRepository.findById(project.getId())).thenReturn(Optional.of(project));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(workspaceAccessService.hasWorkspaceAccess(WORKSPACE_ID, OWNER_ID)).thenReturn(true);

        service.cancelRun(WORKSPACE_ID, project.getId(), run.getId(), OWNER_ID, false);

        assertThat(run.getCancelRequestedAt()).isEqualTo(requestedAt);
    }

    @Test
    void forceCancelImmediatelyFinalizesAndRevokesRun() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionRun run = run(definition("processor-force-cancel"), project, OWNER_ID,
                ActionRun.Status.CANCEL_REQUESTED, LockMode.PAGES, List.of("page-1"));
        when(projectRepository.findByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(Optional.of(project));
        when(projectRepository.findById(project.getId())).thenReturn(Optional.of(project));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(workspaceAccessService.hasWorkspaceAccess(WORKSPACE_ID, OWNER_ID)).thenReturn(true);

        ActionDto.RunResponse response = service.cancelRun(WORKSPACE_ID, project.getId(), run.getId(), OWNER_ID, true);

        assertThat(response.status()).isEqualTo(ActionRun.Status.CANCELLED);
        assertThat(run.getCompletedAt()).isNotNull();
        assertThat(run.getSecretExpiresAt()).isBeforeOrEqualTo(LocalDateTime.now());
        verify(actionOutputService).discardDraft(run.getId());
        verify(actionAuditService).record(eq("ACTION_RUN_FORCE_CANCEL"), eq("SUCCESS"), eq(OWNER_ID),
                any(), eq(run.getId()), eq(WORKSPACE_ID), eq(project.getId()), any());
    }

    @Test
    void forceUnlockCancelsOwnerRunBeforeReleasingItsPage() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionRun run = run(definition("processor-locked-page"), project, OWNER_ID,
                ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        Page page = page("page-1", project, run);
        when(projectRepository.existsByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(true);
        when(projectRepository.findByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(Optional.of(project));
        when(projectRepository.findById(project.getId())).thenReturn(Optional.of(project));
        when(pageRepository.findActionLockOwner(project.getId(), page.getId())).thenReturn(Optional.of(run.getId()));
        when(pageRepository.findByIdAndProjectIdForUpdate(page.getId(), project.getId())).thenReturn(Optional.of(page));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(pageRepository.findAllByIdIn(anyCollection())).thenReturn(List.of(page));
        when(pageRepository.findByProjectIdAndLockedByActionRunId(project.getId(), run.getId())).thenReturn(List.of());

        service.forceUnlockPage(WORKSPACE_ID, project.getId(), page.getId(), CURATOR_ID);

        assertThat(run.getStatus()).isEqualTo(ActionRun.Status.CANCELLED);
        assertThat(run.getSecretExpiresAt()).isBeforeOrEqualTo(LocalDateTime.now());
        assertThat(page.isLocked()).isFalse();
        assertThat(page.getLockedByActionRunId()).isNull();
        assertThatThrownBy(() -> service.heartbeat(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.HeartbeatRequest(50, null, null, null, "running", null)))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("expired");
        verify(workspaceAccessService).requireManageProjectsAccess(WORKSPACE_ID, CURATOR_ID);
    }

    @Test
    void forceUnlockClearsOrphanedActionLocksButRejectsOtherLocks() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionRun run = run(definition("processor-orphaned-lock"), project, OWNER_ID,
                ActionRun.Status.CANCELLED, LockMode.PROJECT, List.of("page-1"));
        Page page = page("page-1", project, run);
        project.setLocked(true);
        project.setLockedByActionRunId(run.getId());
        when(projectRepository.existsByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(true);
        when(projectRepository.findByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(Optional.of(project));
        when(projectRepository.findById(project.getId())).thenReturn(Optional.of(project));
        when(pageRepository.findActionLockOwner(project.getId(), page.getId())).thenReturn(Optional.of(run.getId()));
        when(pageRepository.findByIdAndProjectIdForUpdate(page.getId(), project.getId())).thenReturn(Optional.of(page));
        when(pageRepository.findByProjectIdAndLockedByActionRunId(project.getId(), run.getId())).thenReturn(List.of(page));

        service.forceUnlockPage(WORKSPACE_ID, project.getId(), page.getId(), CURATOR_ID);

        assertThat(page.isLocked()).isFalse();
        assertThat(project.isLocked()).isFalse();
        assertThatThrownBy(() -> service.forceUnlockPage(WORKSPACE_ID, project.getId(), "manual-lock", CURATOR_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not locked by an Action run");
        verify(runRepository).findWithProcessorDefinitionByIdForUpdate(run.getId());
    }

    @Test
    void forceUnlockCanRecoverPageBlockedByProjectWideActionLock() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionRun run = run(definition("processor-project-lock"), project, OWNER_ID,
                ActionRun.Status.CANCELLED, LockMode.PROJECT, List.of("page-2"));
        Page page = new Page("page-1", null, project);
        page.setId("page-1");
        project.setLocked(true);
        project.setLockedByActionRunId(run.getId());
        when(projectRepository.existsByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(true);
        when(projectRepository.findActionLockOwner(project.getId(), WORKSPACE_ID)).thenReturn(Optional.of(run.getId()));
        when(projectRepository.findByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(Optional.of(project));
        when(projectRepository.findById(project.getId())).thenReturn(Optional.of(project));
        when(pageRepository.findByIdAndProjectIdForUpdate(page.getId(), project.getId())).thenReturn(Optional.of(page));
        when(pageRepository.findByProjectIdAndLockedByActionRunId(project.getId(), run.getId())).thenReturn(List.of());

        service.forceUnlockPage(WORKSPACE_ID, project.getId(), page.getId(), CURATOR_ID);

        assertThat(project.isLocked()).isFalse();
        assertThat(page.isLocked()).isFalse();
    }

    @Test
    void forceUnlockRequiresCuratorAccess() {
        when(projectRepository.existsByIdAndLibraryWorkspaceId("project-1", WORKSPACE_ID)).thenReturn(true);
        org.mockito.Mockito.doThrow(new SecurityException("Project management access required"))
                .when(workspaceAccessService).requireManageProjectsAccess(WORKSPACE_ID, OUTSIDER_ID);

        assertThatThrownBy(() -> service.forceUnlockPage(WORKSPACE_ID, "project-1", "page-1", OUTSIDER_ID))
                .isInstanceOf(SecurityException.class);
        verify(pageRepository, org.mockito.Mockito.never()).findActionLockOwner(any(), any());
    }

    @Test
    void outsiderCannotCancelSomeoneElsesRun() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-outsider-cancel");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));

        when(projectRepository.findByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(Optional.of(project));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(workspaceAccessService.canManageProjects(WORKSPACE_ID, OUTSIDER_ID)).thenReturn(false);
        when(workspaceAccessService.hasWorkspaceAccess(WORKSPACE_ID, OUTSIDER_ID)).thenReturn(true);
        when(globalAdminService.isGlobalAdmin()).thenReturn(false);

        assertThatThrownBy(() -> service.cancelRun(WORKSPACE_ID, project.getId(), run.getId(), OUTSIDER_ID, false))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("permission");
    }

    @Test
    void curatorCanCancelAnyWorkspaceRun() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-curator-cancel");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));

        when(projectRepository.findByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(Optional.of(project));
        when(projectRepository.findById(project.getId())).thenReturn(Optional.of(project));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(pageRepository.findAllByIdIn(anyCollection())).thenReturn(List.of());
        when(workspaceAccessService.canManageProjects(WORKSPACE_ID, CURATOR_ID)).thenReturn(true);
        when(globalAdminService.isGlobalAdmin()).thenReturn(false);

        ActionDto.RunResponse response = service.cancelRun(WORKSPACE_ID, project.getId(), run.getId(), CURATOR_ID, false);

        assertThat(response.status()).isEqualTo(ActionRun.Status.CANCEL_REQUESTED);
    }

    @Test
    void globalAdminCanBulkCancelActiveRunsForDefinition() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-admin-bulk-cancel");
        ActionRun runningRun = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        ActionRun queuedRun = run(definition, project, OWNER_ID, ActionRun.Status.QUEUED, LockMode.PAGES, List.of("page-2"));

        when(globalAdminService.isGlobalAdmin()).thenReturn(true);
        when(definitionRepository.findById(definition.getId())).thenReturn(Optional.of(definition));
        when(runRepository.findByProcessorDefinitionIdAndStatusInForUpdate(eq(definition.getId()), anyCollection()))
                .thenReturn(List.of(runningRun, queuedRun));
        when(projectRepository.findByIdAndLibraryWorkspaceId(project.getId(), WORKSPACE_ID)).thenReturn(Optional.of(project));
        when(projectRepository.findById(project.getId())).thenReturn(Optional.of(project));
        when(runRepository.findWithProcessorDefinitionById(runningRun.getId())).thenReturn(Optional.of(runningRun));
        when(runRepository.findWithProcessorDefinitionById(queuedRun.getId())).thenReturn(Optional.of(queuedRun));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(pageRepository.findAllByIdIn(anyCollection())).thenReturn(List.of());

        ActionDto.BulkCancelRunsResponse response = service.cancelActiveAdminRuns(definition.getId(), ADMIN_ID);

        assertThat(response.cancelledCount()).isEqualTo(2);
        assertThat(runningRun.getStatus()).isEqualTo(ActionRun.Status.CANCEL_REQUESTED);
        assertThat(queuedRun.getStatus()).isEqualTo(ActionRun.Status.CANCELLED);
    }

    @Test
    void cancelledHeartbeatFinalizesRunAndReleasesProjectLock() {
        Project project = project("project-1", WORKSPACE_ID, "Locked Project");
        ActionProcessorDefinition definition = definition("processor-heartbeat-cancelled");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PROJECT, List.of());
        project.setLocked(true);
        project.setLockedReason("LAREX Action running");
        project.setLockedByActionRunId(run.getId());
        project.setLockedAt(LocalDateTime.now().minusMinutes(1));

        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(projectRepository.findById(project.getId())).thenReturn(Optional.of(project));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(pageRepository.findAllByIdIn(anyCollection())).thenReturn(List.of());

        ActionDto.HeartbeatResponse response = service.heartbeat(
                run.getId(),
                "Bearer " + RUN_SECRET,
                new ActionDto.HeartbeatRequest(87, "Cancelled by operator", "Stopping now", "INFO", "cancelled", null)
        );

        assertThat(response.cancelRequested()).isTrue();
        assertThat(run.getStatus()).isEqualTo(ActionRun.Status.CANCELLED);
        assertThat(run.isCancelRequested()).isTrue();
        assertThat(run.getStatusMessage()).isEqualTo("Cancelled by operator");
        assertThat(run.getCompletedAt()).isNotNull();
        assertThat(run.getSecretExpiresAt()).isBeforeOrEqualTo(LocalDateTime.now());
        assertThat(project.isLocked()).isFalse();
        assertThat(project.getLockedByActionRunId()).isNull();
    }

    @Test
    void cancelledRunsRejectResultUploads() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-result-reject");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.CANCEL_REQUESTED, LockMode.PAGES, List.of("page-1"));
        run.setCancelRequested(true);

        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));

        assertThatThrownBy(() -> service.receiveResults(
                run.getId(),
                "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", "Done", null, List.of(), List.of()),
                new LinkedMultiValueMap<>()
        )).isInstanceOf(SecurityException.class)
                .hasMessageContaining("cancelled");
    }

    @Test
    void completedResultCallbackCanBeSafelyReplayedWithOriginalSecret() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-replay");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.COMPLETED, LockMode.PAGES,
                List.of("page-1"));
        run.setSecretExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));

        ActionDto.RunResponse response = service.receiveResults(
                run.getId(),
                "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", "Done", null, List.of(), List.of()),
                new LinkedMultiValueMap<>()
        );

        assertThat(response.status()).isEqualTo(ActionRun.Status.COMPLETED);
        verify(runRepository, never()).save(any(ActionRun.class));
    }

    @Test
    void completedResultCallbackReplayStillRejectsWrongSecret() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-replay-secret");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.COMPLETED, LockMode.PAGES,
                List.of("page-1"));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));

        assertThatThrownBy(() -> service.receiveResults(
                run.getId(),
                "Bearer wrong-secret",
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(), List.of()),
                new LinkedMultiValueMap<>()
        )).isInstanceOf(SecurityException.class)
                .hasMessageContaining("Invalid Action run secret");
    }

    @Test
    void incrementalEmptyPageResultUnlocksImmediatelyAndIsIdempotent() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-incremental");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES,
                List.of("page-1", "page-2"));
        Page page = page("page-1", project, run);
        List<ActionRunPageResult> importedPages = new ArrayList<>();

        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.saveAndFlush(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(pageRepository.findByIdAndProjectId(page.getId(), project.getId())).thenReturn(Optional.of(page));
        when(pageResultRepository.findByRunIdAndPageId(run.getId(), page.getId())).thenAnswer(invocation ->
                importedPages.stream().filter(result -> page.getId().equals(result.getPageId())).findFirst());
        when(pageResultRepository.saveAndFlush(any(ActionRunPageResult.class))).thenAnswer(invocation -> {
            ActionRunPageResult result = invocation.getArgument(0);
            result.setCreated(LocalDateTime.now());
            importedPages.add(result);
            return result;
        });
        when(pageResultRepository.findByRunIdOrderByCreatedAsc(run.getId())).thenAnswer(invocation -> List.copyOf(importedPages));
        when(pageResultRepository.countByRunId(run.getId())).thenAnswer(invocation -> (long) importedPages.size());
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return null;
        }).when(importTaskExecutor).execute(any(Runnable.class));

        ActionDto.ResultManifest manifest = new ActionDto.ResultManifest(
                1, "running", "Page ready", page.getId(), List.of(), List.of());
        ActionDto.RunResponse first = service.receiveResults(
                run.getId(), "Bearer " + RUN_SECRET, manifest, new LinkedMultiValueMap<>());
        ActionDto.RunResponse duplicate = service.receiveResults(
                run.getId(), "Bearer " + RUN_SECRET, manifest, new LinkedMultiValueMap<>());

        assertThat(first.status()).isEqualTo(ActionRun.Status.RUNNING);
        assertThat(first.progressPercent()).isEqualTo(50);
        assertThat(first.completedPageIds()).containsExactly(page.getId());
        assertThat(page.isLocked()).isFalse();
        assertThat(page.getLockedByActionRunId()).isNull();
        assertThat(duplicate.completedPageIds()).containsExactly(page.getId());
        verify(pageResultRepository, times(1)).saveAndFlush(any(ActionRunPageResult.class));
        verify(pageRepository, times(1)).save(page);
        verify(realtimePublisher).publishPageResult(eq(run), eq(page.getId()), anySet());
    }

    @Test
    void incrementalFinalizationRequiresEveryPageAndReleasesProjectLock() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-project-incremental");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PROJECT,
                List.of("page-1", "page-2"));
        project.setLocked(true);
        project.setLockedReason("LAREX Action running");
        project.setLockedByActionRunId(run.getId());
        project.setLockedAt(LocalDateTime.now());
        List<ActionRunPageResult> importedPages = new ArrayList<>();

        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.saveAndFlush(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(projectRepository.findById(project.getId())).thenReturn(Optional.of(project));
        when(pageRepository.findByIdAndProjectId(anyString(), eq(project.getId()))).thenReturn(Optional.empty());
        when(pageRepository.findAllByIdIn(anyCollection())).thenReturn(List.of());
        when(pageResultRepository.existsByRunId(run.getId())).thenAnswer(invocation -> !importedPages.isEmpty());
        when(pageResultRepository.findByRunIdAndPageId(eq(run.getId()), anyString())).thenAnswer(invocation -> {
            String pageId = invocation.getArgument(1);
            return importedPages.stream().filter(result -> pageId.equals(result.getPageId())).findFirst();
        });
        when(pageResultRepository.saveAndFlush(any(ActionRunPageResult.class))).thenAnswer(invocation -> {
            ActionRunPageResult result = invocation.getArgument(0);
            result.setCreated(LocalDateTime.now());
            importedPages.add(result);
            return result;
        });
        when(pageResultRepository.findByRunIdOrderByCreatedAsc(run.getId())).thenAnswer(invocation -> List.copyOf(importedPages));
        when(pageResultRepository.countByRunId(run.getId())).thenAnswer(invocation -> (long) importedPages.size());

        service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "running", null, "page-1", List.of(), List.of()),
                new LinkedMultiValueMap<>());
        assertThat(project.isLocked()).isTrue();

        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(), List.of()),
                new LinkedMultiValueMap<>()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("every page");

        service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "running", null, "page-2", List.of(), List.of()),
                new LinkedMultiValueMap<>());
        ActionDto.RunResponse completed = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", "Done", null, List.of(), List.of()),
                new LinkedMultiValueMap<>());

        assertThat(completed.status()).isEqualTo(ActionRun.Status.COMPLETED);
        assertThat(completed.progressPercent()).isEqualTo(100);
        assertThat(project.isLocked()).isFalse();
        assertThat(run.getSecretExpiresAt()).isBeforeOrEqualTo(LocalDateTime.now());
    }

    @Test
    void incrementalPageImportsXmlAndImageWhenPostCommitExecutorIsSaturated() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-files");
        definition.setOutputsXml(true);
        definition.setOutputsImages(true);
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        Page page = page("page-1", project, run);
        List<ActionRunPageResult> importedPages = new ArrayList<>();

        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.saveAndFlush(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(pageRepository.findByIdAndProjectId(page.getId(), project.getId())).thenReturn(Optional.of(page));
        when(pageRepository.findById(page.getId())).thenReturn(Optional.of(page));
        when(pageXmlValidationService.validatePageXml(any(org.springframework.core.io.Resource.class))).thenReturn(
                new PageXmlTextDto.XmlValidationResult(true, List.of(), "2019-07-15", "urn:page"));
        when(pageXmlRepository.findByPage_Id(page.getId())).thenReturn(Optional.empty());
        when(pageXmlRepository.save(any(PageXml.class))).thenAnswer(invocation -> {
            PageXml xml = invocation.getArgument(0);
            xml.setId("xml-result");
            return xml;
        });
        when(definitionService.readOutputImageVariants(definition)).thenReturn(List.of("processed"));
        when(pageImageRepository.findByPageIdAndVariant(page.getId(), "processed")).thenReturn(List.of());
        when(pageImageRepository.save(any(PageImage.class))).thenAnswer(invocation -> {
            PageImage image = invocation.getArgument(0);
            image.setId("image-result");
            return image;
        });
        when(fileStorageService.storeMultipartFile(any(), eq(WORKSPACE_ID), eq(project.getId()), eq(StoredFileType.XML), eq(OWNER_ID)))
                .thenReturn(new HierarchicalFileStorageService.StoredFileDescriptor(
                        "stored-xml", "xml/page.xml", "page.xml", "application/xml", "xml", 8, "checksum", StoredFileType.XML));
        when(fileStorageService.storeMultipartFile(any(), eq(WORKSPACE_ID), eq(project.getId()), eq(StoredFileType.IMG), eq(OWNER_ID)))
                .thenReturn(new HierarchicalFileStorageService.StoredFileDescriptor(
                        "stored-image", "img/page.png", "page.png", "image/png", "png", 32, "checksum", StoredFileType.IMG));
        when(pageResultRepository.saveAndFlush(any(ActionRunPageResult.class))).thenAnswer(invocation -> {
            ActionRunPageResult result = invocation.getArgument(0);
            result.setCreated(LocalDateTime.now());
            importedPages.add(result);
            return result;
        });
        when(pageResultRepository.findByRunIdOrderByCreatedAsc(run.getId())).thenAnswer(invocation -> List.copyOf(importedPages));
        when(pageResultRepository.countByRunId(run.getId())).thenAnswer(invocation -> (long) importedPages.size());
        doThrow(new TaskRejectedException("queue full"))
                .when(importTaskExecutor).execute(any(Runnable.class));

        ByteArrayOutputStream pngBytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), "png", pngBytes);
        LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile> files = new LinkedMultiValueMap<>();
        files.add("xml-result", new MockMultipartFile("xml-result", "page.xml", "application/xml", "<PcGts/>".getBytes(StandardCharsets.UTF_8)));
        files.add("image-result", new MockMultipartFile("image-result", "page.png", "image/png", pngBytes.toByteArray()));
        ActionDto.ResultManifest manifest = new ActionDto.ResultManifest(1, "running", null, page.getId(), List.of(
                new ActionDto.ResultFile("xml-result", page.getId(), "xml", null, "page.xml"),
                new ActionDto.ResultFile("image-result", page.getId(), "image", "processed", "page.png")
        ), List.of());

        ActionDto.RunResponse response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET, manifest, files);

        assertThat(response.completedPageIds()).containsExactly(page.getId());
        assertThat(run.getResultSummaryJson()).contains("xml-result", "image-result");
        verify(pageXmlRepository).save(any(PageXml.class));
        verify(pageXmlCanonicalizationService).canonicalizeAtIngest(any(PageXml.class), eq(OWNER_ID), eq("LAREX Action " + run.getId()), eq(false));
        verify(pageImageRepository).save(any(PageImage.class));
        verify(pageFilterIndexService).indexPageFromXml(page);
        verify(transactionManager).commit(transactionStatus);
    }

    @Test
    void incrementalPageImportsSeveralImageVariants() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("binarizer");
        definition.setOutputsImages(true);
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        Page page = page("page-1", project, run);
        recordPageResults(run);
        when(definitionService.readOutputImageVariants(definition)).thenReturn(List.of("binary", "grayscale"));
        when(pageRepository.findByIdAndProjectId(page.getId(), project.getId())).thenReturn(Optional.of(page));
        when(pageImageRepository.findByPageIdAndVariant(eq(page.getId()), anyString())).thenReturn(List.of());
        List<PageImage> savedImages = new ArrayList<>();
        when(pageImageRepository.save(any(PageImage.class))).thenAnswer(invocation -> {
            PageImage image = invocation.getArgument(0);
            image.setId("image-" + image.getVariant());
            savedImages.add(image);
            return image;
        });
        when(fileStorageService.storeMultipartFile(any(), eq(WORKSPACE_ID), eq(project.getId()), eq(StoredFileType.IMG), eq(OWNER_ID)))
                .thenAnswer(invocation -> {
                    var file = (org.springframework.web.multipart.MultipartFile) invocation.getArgument(0);
                    return new HierarchicalFileStorageService.StoredFileDescriptor("stored-" + file.getOriginalFilename(),
                            "img/" + file.getOriginalFilename(), file.getOriginalFilename(), "image/png", "png", 32, "checksum", StoredFileType.IMG);
                });

        LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile> files = new LinkedMultiValueMap<>();
        files.add("binary", new MockMultipartFile("binary", "page.bin.png", "image/png", pngBytes()));
        files.add("gray", new MockMultipartFile("gray", "page.nrm.png", "image/png", pngBytes()));
        ActionDto.ResultManifest manifest = new ActionDto.ResultManifest(1, "running", null, page.getId(), List.of(
                new ActionDto.ResultFile("binary", page.getId(), "image", "binary", "page.bin.png"),
                new ActionDto.ResultFile("gray", page.getId(), "image", "grayscale", "page.nrm.png")
        ), List.of());

        ActionDto.RunResponse response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET, manifest, files);

        assertThat(response.completedPageIds()).containsExactly(page.getId());
        assertThat(savedImages).extracting(PageImage::getVariant).containsExactly("binary", "grayscale");
        assertThat(savedImages).extracting(PageImage::getFileName).containsExactly("page.bin.png", "page.nrm.png");
    }

    @Test
    void imageResultsRejectDuplicateAndUndeclaredVariants() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("binarizer");
        definition.setOutputsImages(true);
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        recordPageResults(run);
        when(definitionService.readOutputImageVariants(definition)).thenReturn(List.of("binary", "grayscale"));

        LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile> files = new LinkedMultiValueMap<>();
        files.add("a", new MockMultipartFile("a", "a.png", "image/png", pngBytes()));
        files.add("b", new MockMultipartFile("b", "b.png", "image/png", pngBytes()));

        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "running", null, "page-1", List.of(
                        new ActionDto.ResultFile("a", "page-1", "image", "binary", "a.png"),
                        new ActionDto.ResultFile("b", "page-1", "image", "binary", "b.png")), List.of()), files))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Duplicate image result variant binary");
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "running", null, "page-1", List.of(
                        new ActionDto.ResultFile("a", "page-1", "image", "deskewed", "a.png")), List.of()), files))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("deskewed is not declared");
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "running", null, "page-1", List.of(
                        new ActionDto.ResultFile("a", "page-1", "image", null, "a.png")), List.of()), files))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must name one of the declared variants");
        verify(pageImageRepository, never()).save(any(PageImage.class));
    }

    private static byte[] pngBytes() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), "png", bytes);
        return bytes.toByteArray();
    }

    private List<ActionRunPageResult> recordPageResults(ActionRun run) {
        List<ActionRunPageResult> results = new ArrayList<>();
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.saveAndFlush(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(pageResultRepository.findByRunIdOrderByCreatedAsc(run.getId())).thenAnswer(ignored -> List.copyOf(results));
        when(pageResultRepository.findByRunIdAndPageId(eq(run.getId()), anyString())).thenAnswer(invocation ->
                results.stream().filter(result -> result.getPageId().equals(invocation.getArgument(1))).findFirst());
        when(pageResultRepository.saveAndFlush(any(ActionRunPageResult.class))).thenAnswer(invocation -> {
            results.add(invocation.getArgument(0));
            return invocation.getArgument(0);
        });
        when(pageResultRepository.countByRunId(run.getId())).thenAnswer(ignored -> (long) results.size());
        when(pageResultRepository.existsByRunId(run.getId())).thenAnswer(ignored -> !results.isEmpty());
        return results;
    }

    @Test
    void mixedIncrementalOutcomesFinalizeOutputsAndRemainTerminal() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("mixed");
        definition.setOutputsFiles(true);
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("p1", "p2"));
        recordPageResults(run);
        service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "running", null, "p1", List.of(), List.of()), new LinkedMultiValueMap<>());
        service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "running", null, "p2", List.of(), List.of(), null,
                        new ActionDto.PageOutcome("p2", null, ActionDto.PageOutcomeStatus.FAILED, "Invalid input", null), null),
                new LinkedMultiValueMap<>());
        ActionDto.RunResponse response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(), List.of()), new LinkedMultiValueMap<>());
        assertThat(response.status()).isEqualTo(ActionRun.Status.COMPLETED_WITH_ISSUES);
        assertThat(response.reportCounts()).isEqualTo(new ActionDto.ReportCounts(2, 1, 1, 0, 0, 0));
        assertThat(response.completedPageIds()).containsExactly("p1");
        assertThat(response.settledPageIds()).containsExactly("p1", "p2");
        assertThat(response.retryablePageCount()).isEqualTo(1);
        assertThat(response.progressPercent()).isEqualTo(100);
        verify(actionOutputService).finalizeDraft(eq(run.getId()), any());
        verify(actionOutputService, never()).discardDraft(anyString());
        assertThatThrownBy(() -> service.heartbeat(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.HeartbeatRequest(10, "late", null, null, "failed", "late")))
                .isInstanceOf(SecurityException.class);
        assertThat(run.getStatus()).isEqualTo(ActionRun.Status.COMPLETED_WITH_ISSUES);
    }

    @Test
    void invalidPageOutputIsSettledWithoutStoringAnyFilesAndReplaysRejection() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("invalid-output");
        definition.setOutputsXml(true);
        definition.setOutputsFiles(true);
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("p1", "p2"));
        Page page = page("p1", project, run);
        recordPageResults(run);
        when(pageRepository.findByIdAndProjectId("p1", project.getId())).thenReturn(Optional.of(page));
        when(pageXmlValidationService.validatePageXml(any(org.springframework.core.io.Resource.class))).thenReturn(
                new PageXmlTextDto.XmlValidationResult(false, List.of(), null, null));
        var files = new LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile>();
        files.add("file", new MockMultipartFile("file", "before.txt", "text/plain", new byte[]{1}));
        files.add("xml", new MockMultipartFile("xml", "bad.xml", "application/xml", new byte[]{1}));
        var manifest = new ActionDto.ResultManifest(1, "running", null, "p1", List.of(
                new ActionDto.ResultFile("file", "p1", "file", null, "before.txt"),
                new ActionDto.ResultFile("xml", "p1", "xml", null, "bad.xml")), List.of());
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET, manifest, files))
                    .isInstanceOf(de.uniwue.zpd.dachs.larex.backend.exception.ActionPageResultRejectedException.class);
        }
        assertThat(run.getStatus()).isEqualTo(ActionRun.Status.RUNNING);
        assertThat(page.isLocked()).isFalse();
        assertThat(objectMapper.readTree(run.getRunReportJson()).get("counts").get("failed").asInt()).isEqualTo(1);
        verify(pageResultRepository, times(1)).saveAndFlush(any());
        verifyNoInteractions(actionOutputService, fileStorageService);
        verify(realtimePublisher).publishPageSettled(run, "p1");
        verify(realtimePublisher, never()).publishPageResult(any(), any(), any());
    }

    @Test
    void bulkReportWithFailedAndSkippedPagesDerivesCountsAndKeepsSuccessfulResults() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("bulk-report");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("p1", "p2", "p3"));
        recordPageResults(run);
        var report = new ActionDto.RunReport(1, List.of(
                new ActionDto.PageOutcome("p1", null, ActionDto.PageOutcomeStatus.SUCCEEDED, null, null),
                new ActionDto.PageOutcome("p2", null, ActionDto.PageOutcomeStatus.FAILED, "Invalid input", null),
                new ActionDto.PageOutcome("p3", null, ActionDto.PageOutcomeStatus.SKIPPED, "No eligible content", null)), List.of(), null);
        var response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(), List.of(), null, null, report),
                new LinkedMultiValueMap<>());
        assertThat(response.status()).isEqualTo(ActionRun.Status.COMPLETED_WITH_ISSUES);
        assertThat(response.reportCounts()).isEqualTo(new ActionDto.ReportCounts(3, 1, 1, 1, 0, 0));
        assertThat(response.retryablePageCount()).isEqualTo(1);
    }

    @Test
    void allFailedPagesFinishAtFullProgressButDiscardOutputDraft() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionRun run = run(definition("all-failed"), project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("p1"));
        recordPageResults(run);
        service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "running", null, "p1", List.of(), List.of(), null,
                        new ActionDto.PageOutcome("p1", null, ActionDto.PageOutcomeStatus.FAILED, "Invalid input", null), null),
                new LinkedMultiValueMap<>());
        var response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(), List.of()), new LinkedMultiValueMap<>());
        assertThat(response.status()).isEqualTo(ActionRun.Status.FAILED);
        assertThat(response.progressPercent()).isEqualTo(100);
        verify(actionOutputService).discardDraft(run.getId());
    }

    @Test
    void bulkInvalidPageDoesNotStoreItsOtherFilesOrUndoAnotherPage() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("bulk-invalid");
        definition.setOutputsXml(true);
        definition.setOutputsFiles(true);
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("p1", "p2"));
        recordPageResults(run);
        when(pageXmlValidationService.validatePageXml(any(org.springframework.core.io.Resource.class))).thenReturn(
                new PageXmlTextDto.XmlValidationResult(false, List.of(), null, null));
        var badFile = new ActionDto.ResultFile("bad-file", "p1", "file", null, "bad.txt");
        var badXml = new ActionDto.ResultFile("bad-xml", "p1", "xml", null, "bad.xml");
        var goodFile = new ActionDto.ResultFile("good-file", "p2", "file", null, "good.txt");
        var files = new LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile>();
        files.add("bad-file", new MockMultipartFile("bad-file", "bad.txt", "text/plain", new byte[]{1}));
        files.add("bad-xml", new MockMultipartFile("bad-xml", "bad.xml", "application/xml", new byte[]{1}));
        files.add("good-file", new MockMultipartFile("good-file", "good.txt", "text/plain", new byte[]{3, 4}));
        when(actionOutputService.storeResultFile(eq(run), eq(goodFile), any())).thenReturn(Map.of("fileName", "good.txt"));
        var response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(badFile, badXml, goodFile), List.of()), files);
        assertThat(response.status()).isEqualTo(ActionRun.Status.COMPLETED_WITH_ISSUES);
        assertThat(response.reportCounts()).isEqualTo(new ActionDto.ReportCounts(2, 1, 1, 0, 0, 0));
        assertThat(run.getResultSummaryJson()).contains("good.txt").doesNotContain("bad.txt");
        verify(actionOutputService, never()).storeResultFile(eq(run), eq(badFile), any());
        verify(workspaceQuotaGuardService).reserveBytesOrThrow(WORKSPACE_ID, 2L, "larex-action-result");
        verifyNoInteractions(fileStorageService);
    }

    @Test
    void scopedOutputMissingSelectedRegionIsRecoverableBeforeAnnotationWrite() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("scoped-invalid");
        definition.setOutputsXml(true);
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("p1"));
        run.setTargetSelectionJson(toJson(new ActionDto.TargetSelection(ActionTarget.REGION,
                List.of(new ActionDto.TargetSelectionPage("p1", List.of("r42"), List.of())))));
        recordPageResults(run);
        PageXml existing = mock(PageXml.class);
        when(existing.getId()).thenReturn("existing");
        when(existing.getSchema()).thenReturn(XmlSchema.PAGE_XML);
        when(pageXmlRepository.findByPage_Id("p1")).thenReturn(Optional.of(existing));
        var empty = objectMapper.readValue("{\"imageWidth\":100,\"imageHeight\":100,\"regions\":[]}", de.uniwue.zpd.dachs.larex.backend.dto.page.core.PageDto.class);
        when(annotationProcessingService.parseXmlToAnnotation("existing")).thenReturn(empty);
        when(pageXmlToAnnotationParser.parse(any(java.nio.file.Path.class), eq(existing))).thenReturn(empty);
        when(pageXmlValidationService.validatePageXml(any(org.springframework.core.io.Resource.class))).thenReturn(
                new PageXmlTextDto.XmlValidationResult(true, List.of(), "2019-07-15", "urn:page"));
        var files = new LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile>();
        files.add("xml", new MockMultipartFile("xml", "page.xml", "application/xml", "<PcGts/>".getBytes(StandardCharsets.UTF_8)));
        var manifest = new ActionDto.ResultManifest(1, "running", null, "p1",
                List.of(new ActionDto.ResultFile("xml", "p1", "xml", null, "page.xml")), List.of());
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET, manifest, files))
                .isInstanceOf(de.uniwue.zpd.dachs.larex.backend.exception.ActionPageResultRejectedException.class)
                .hasMessageContaining("r42");
        verify(annotationProcessingService, never()).saveAnnotationToXml(any(), any(), any());
    }

    @Test
    void heartbeatProgressNeverMovesBackwards() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-progress");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        run.setProgressPercent(70);
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.heartbeat(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.HeartbeatRequest(25, null, null, null, "running", null));

        assertThat(run.getProgressPercent()).isEqualTo(70);
    }

    @Test
    void livenessHeartbeatWithinCoalesceWindowSkipsLockWriteAndPublish() {
        ActionRun run = run(definition("processor-coalesce"), project("project-1", WORKSPACE_ID, "Project A"), OWNER_ID,
                ActionRun.Status.CANCEL_REQUESTED, LockMode.NONE, List.of());
        run.setCancelRequested(true);
        run.setLastHeartbeatAt(LocalDateTime.now().minusSeconds(1));
        when(runRepository.findHeartbeatStateById(run.getId())).thenReturn(Optional.of(heartbeatState(run)));

        ActionDto.HeartbeatResponse response = service.heartbeat(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.HeartbeatRequest(null, null, null, null, "running", null));

        assertThat(response.cancelRequested()).isTrue();
        verify(runRepository, never()).findWithProcessorDefinitionByIdForUpdate(anyString());
        verify(runRepository, never()).save(any());
        verifyNoInteractions(realtimePublisher);
    }

    @Test
    void livenessHeartbeatWithinCoalesceWindowStillRejectsInvalidSecrets() {
        ActionRun run = run(definition("processor-coalesce-auth"), project("project-1", WORKSPACE_ID, "Project A"), OWNER_ID,
                ActionRun.Status.RUNNING, LockMode.NONE, List.of());
        run.setLastHeartbeatAt(LocalDateTime.now().minusSeconds(1));
        when(runRepository.findHeartbeatStateById(run.getId())).thenReturn(Optional.of(heartbeatState(run)));
        ActionDto.HeartbeatRequest request = new ActionDto.HeartbeatRequest(null, null, null, null, null, null);

        assertThatThrownBy(() -> service.heartbeat(run.getId(), "Bearer wrong-secret", request))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("Invalid");
        assertThatThrownBy(() -> service.heartbeat(run.getId(), null, request))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("Missing");
        run.setSecretExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(runRepository.findHeartbeatStateById(run.getId())).thenReturn(Optional.of(heartbeatState(run)));
        assertThatThrownBy(() -> service.heartbeat(run.getId(), "Bearer " + RUN_SECRET, request))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("expired");
        verify(runRepository, never()).findWithProcessorDefinitionByIdForUpdate(anyString());
    }

    @Test
    void livenessHeartbeatAfterCoalesceWindowRecordsLivenessWithoutPublishing() {
        ActionRun run = run(definition("processor-liveness"), project("project-1", WORKSPACE_ID, "Project A"), OWNER_ID,
                ActionRun.Status.RUNNING, LockMode.NONE, List.of());
        LocalDateTime previousHeartbeat = LocalDateTime.now().minus(ActionRunService.HEARTBEAT_COALESCE_WINDOW).minusSeconds(1);
        run.setLastHeartbeatAt(previousHeartbeat);
        when(runRepository.findHeartbeatStateById(run.getId())).thenReturn(Optional.of(heartbeatState(run)));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ActionDto.HeartbeatResponse response = service.heartbeat(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.HeartbeatRequest(null, null, null, null, "running", null));

        assertThat(response.cancelRequested()).isFalse();
        assertThat(run.getLastHeartbeatAt()).isAfter(previousHeartbeat);
        verify(runRepository).save(run);
        verify(realtimePublisher, never()).publishRunUpdated(any());
    }

    @Test
    void heartbeatPublishesRunUpdatesOnlyForVisibleChanges() {
        ActionRun run = run(definition("processor-visible"), project("project-1", WORKSPACE_ID, "Project A"), OWNER_ID,
                ActionRun.Status.RUNNING, LockMode.NONE, List.of());
        run.setProgressPercent(40);
        run.setStatusMessage("Working");
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.heartbeat(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.HeartbeatRequest(40, "Working", null, null, "running", null));
        verify(realtimePublisher, never()).publishRunUpdated(any());

        service.heartbeat(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.HeartbeatRequest(41, "Working", null, null, "running", null));
        verify(realtimePublisher, times(1)).publishRunUpdated(run);

        service.heartbeat(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.HeartbeatRequest(41, "Working", "Loaded model", "INFO", "running", null));
        verify(realtimePublisher, times(2)).publishRunUpdated(run);

        service.heartbeat(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.HeartbeatRequest(41, "Training", null, null, "running", null));
        verify(realtimePublisher, times(3)).publishRunUpdated(run);
    }

    @Test
    void heartbeatExtendsRunSecretForProjectProcessingRuns() {
        ActionRun run = run(definition("processor-long-running"), project("project-1", WORKSPACE_ID, "Project A"), OWNER_ID,
                ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        run.setSecretExpiresAt(LocalDateTime.now().plusMinutes(5));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.heartbeat(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.HeartbeatRequest(10, "Training epoch 1", null, null, "running", null));

        assertThat(run.getKind()).isEqualTo(ActionRun.Kind.PROCESSING);
        assertThat(run.getSecretExpiresAt()).isAfter(LocalDateTime.now().plusHours(23));
    }

    @Test
    void dispatchAdvertisesHeartbeatTimeout() throws Exception {
        actionProperties.getTimeout().setHeartbeatMinutes(45);
        AtomicReference<String> body = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/dispatch", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
        });
        server.start();
        ActionRun run = fileEvaluationRun();
        try {
            run.setStatus(ActionRun.Status.DISPATCHING);
            ActionProcessorDefinition definition = run.getProcessorDefinition();
            definition.setEndpointUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/dispatch");
            when(runRepository.findProcessorDefinitionIdById(run.getId())).thenReturn(Optional.of(definition.getId()));
            when(definitionRepository.findByIdForUpdate(definition.getId())).thenReturn(Optional.of(definition));
            when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
            when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
            when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
            when(definitionService.readParsedDocument(definition))
                    .thenReturn(parsedDefinition(definition.getProcessorKey(), "WORKSPACE"));
            when(endpointAuthService.buildDispatchHeaders(any(), any(), any(), any(), any(), any())).thenReturn(Map.of());
            doAnswer(invocation -> {
                org.springframework.transaction.support.TransactionCallback<?> callback = invocation.getArgument(0);
                return callback.doInTransaction(transactionStatus);
            }).when(transactionTemplate).execute(any());

            ReflectionTestUtils.invokeMethod(service, "dispatch", run.getId(), "secret", "http://app/api", 1, 1);
        } finally {
            server.stop(0);
        }

        assertThat(run.getStatus()).isEqualTo(ActionRun.Status.RUNNING);
        var payload = objectMapper.readTree(body.get());
        assertThat(payload.get("protocolVersion").asInt()).isEqualTo(1);
        assertThat(payload.get("heartbeatTimeoutSeconds").asLong()).isEqualTo(2700);
    }

    private ActionRunRepository.HeartbeatState heartbeatState(ActionRun run) {
        String secretHash = run.getSecretHash();
        LocalDateTime secretExpiresAt = run.getSecretExpiresAt();
        ActionRun.Status status = run.getStatus();
        LocalDateTime lastHeartbeatAt = run.getLastHeartbeatAt();
        boolean cancelRequested = run.isCancelRequested();
        return new ActionRunRepository.HeartbeatState() {
            @Override
            public String getSecretHash() {
                return secretHash;
            }

            @Override
            public LocalDateTime getSecretExpiresAt() {
                return secretExpiresAt;
            }

            @Override
            public ActionRun.Status getStatus() {
                return status;
            }

            @Override
            public LocalDateTime getLastHeartbeatAt() {
                return lastHeartbeatAt;
            }

            @Override
            public boolean getCancelRequested() {
                return cancelRequested;
            }
        };
    }

    @Test
    void dispatchFailureReleasesActionPageLocks() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-dispatch-failure");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.DISPATCHING, LockMode.PAGES, List.of("page-1"));
        Page page = page("page-1", project, run);

        when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
        when(pageRepository.findAllByIdIn(anyCollection())).thenReturn(List.of(page));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(transactionStatus);
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());

        ReflectionTestUtils.invokeMethod(service, "markDispatchFailed", run.getId(), new IOException("HTTP 502"));

        assertThat(run.getStatus()).isEqualTo(ActionRun.Status.FAILED);
        assertThat(page.isLocked()).isFalse();
        assertThat(page.getLockedByActionRunId()).isNull();
        verify(pageRepository).saveAll(List.of(page));
    }

    @Test
    void legacyEmptyBulkCompletionRemainsSupported() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-bulk");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.saveAndFlush(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(pageRepository.findAllByIdIn(anyCollection())).thenReturn(List.of());

        ActionDto.RunResponse response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", "Done", null, List.of(), List.of()),
                new LinkedMultiValueMap<>());

        assertThat(response.status()).isEqualTo(ActionRun.Status.COMPLETED);
        assertThat(response.progressPercent()).isEqualTo(100);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void integrationCompletesWithFeedbackAndNoDraftOrLocks(boolean datasetScope) throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("integration");
        definition.setActionKind(ActionProcessorDefinition.ActionKind.INTEGRATION);
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.NONE, List.of("page-1"));
        run.setKind(ActionRun.Kind.INTEGRATION);
        if (datasetScope) { run.setProjectId(null); run.setDatasetId("dataset-1"); }
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        ActionDto.RunResponse response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", "Exported to external API", null, List.of(), List.of()), new LinkedMultiValueMap<>());
        assertThat(response.status()).isEqualTo(ActionRun.Status.COMPLETED);
        assertThat(response.statusMessage()).isEqualTo("Exported to external API");
        assertThat(response.progressPercent()).isEqualTo(100);
        verify(trainingSnapshotService).cleanupSnapshot(run);
        verifyNoInteractions(actionOutputService);
        verify(pageRepository, never()).saveAll(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = ActionRun.Kind.class, names = {"TRAINING", "EVALUATION"})
    void datasetMachineInputGroupsMultipleImagesUnderOneItem(ActionRun.Kind kind) {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("training");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.NONE, List.of());
        run.setKind(kind); run.setProjectId(null); run.setDatasetId("dataset");
        run.setInputRequirementsJson("{\"images\":{\"level\":\"REQUIRED\",\"multiple\":true},\"xml\":{\"level\":\"REQUIRED\"}}");
        List<de.uniwue.zpd.dachs.larex.backend.entity.ActionTrainingInput> inputs = new ArrayList<>();
        for (String variant : List.of("original", "scan")) {
            var input = new de.uniwue.zpd.dachs.larex.backend.entity.ActionTrainingInput();
            ReflectionTestUtils.setField(input, "id", variant);
            input.setDatasetItemId("item"); input.setSourcePageId("page"); input.setPageName("Page");
            input.setSplit(de.uniwue.zpd.dachs.larex.backend.entity.DatasetItem.Split.TRAIN);
            input.setImageVariant(variant); input.setImageFileName(variant + ".png"); input.setXmlFileName("page.xml");
            inputs.add(input);
        }
        when(runRepository.findWithProcessorDefinitionById(run.getId())).thenReturn(Optional.of(run));
        when(trainingInputRepository.findByRunIdOrderByCreatedAsc(run.getId())).thenReturn(inputs);
        var payload = service.buildMachineInput(run.getId(), "Bearer " + RUN_SECRET, "http://app");
        assertThat(payload.pages()).hasSize(1);
        var page = payload.pages().getFirst();
        assertThat(page.id()).isEqualTo("item");
        assertThat(page.images()).extracting(ActionDto.MachinePageFile::variant).containsExactly("original", "scan");
        assertThat(page.xml()).hasSize(1);
        assertThat(payload.inputRequirements().images().multiple()).isTrue();
        assertThat(page.images()).extracting(ActionDto.MachinePageFile::downloadUrl)
                .containsExactly("http://app/public/actions/runs/" + run.getId() + "/files/images/original",
                        "http://app/public/actions/runs/" + run.getId() + "/files/images/scan");
    }

    private ActionRun fileEvaluationRun() {
        ActionRun run = run(definition("evaluation-files"), project("project", WORKSPACE_ID, "Project"),
                OWNER_ID, ActionRun.Status.RUNNING, LockMode.NONE, List.of());
        run.setKind(ActionRun.Kind.EVALUATION);
        run.setProjectId(null);
        run.setDatasetId("dataset");
        run.setEvaluationOutputMode(ActionDto.EvaluationOutputMode.FILES);
        return run;
    }

    @Test
    void fileEvaluationUsesSnapshottedModeInMachineInput() {
        ActionRun run = fileEvaluationRun();
        when(runRepository.findWithProcessorDefinitionById(run.getId())).thenReturn(Optional.of(run));
        var input = service.buildMachineInput(run.getId(), "Bearer " + RUN_SECRET, "http://app");
        assertThat(input.evaluationOutputMode()).isEqualTo(ActionDto.EvaluationOutputMode.FILES);
        assertThat(input.capabilities().customFileResults()).isTrue();
        assertThat(input.capabilities().evaluationReports()).isFalse();
    }

    @Test
    void fileEvaluationStoresMultipleOpaqueFilesAndTerminalReplayDoesNotDuplicateThem() throws Exception {
        ActionRun run = fileEvaluationRun();
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(run)).thenReturn(run);
        var first = new ActionDto.ResultFile("csv", null, "file", null, "metrics.csv");
        var second = new ActionDto.ResultFile("pdf", null, "file", null, "report.pdf");
        var files = new LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile>();
        files.add("csv", new MockMultipartFile("csv", "metrics.csv", "text/csv", "score,1".getBytes()));
        files.add("pdf", new MockMultipartFile("pdf", "report.pdf", "application/pdf", new byte[]{1, 2}));
        files.add("manifest", new MockMultipartFile("manifest", "manifest.json", "application/json", "{}".getBytes()));
        when(actionOutputService.storeResultFile(eq(run), any(), any())).thenReturn(Map.of("type", "file"));
        var manifest = new ActionDto.ResultManifest(1, "completed", "Done", null, List.of(first, second), List.of());
        assertThat(service.receiveResults(run.getId(), "Bearer " + RUN_SECRET, manifest, files).status())
                .isEqualTo(ActionRun.Status.COMPLETED);
        service.receiveResults(run.getId(), "Bearer " + RUN_SECRET, manifest, files);
        verify(actionOutputService, times(2)).storeResultFile(eq(run), any(), any());
        verify(actionOutputService).finalizeDraft(eq(run.getId()), any());
        verify(pageRepository, never()).saveAll(any());
    }

    @Test
    void fileEvaluationRejectsInvalidUploadsBeforeStoringAnything() throws Exception {
        ActionRun run = fileEvaluationRun();
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        var file = new ActionDto.ResultFile("file", null, "file", null, "results.bin");
        var parts = new LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile>();
        parts.add("file", new MockMultipartFile("file", new byte[]{1}));
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(), List.of()), parts))
                .hasMessageContaining("at least one file");
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(file), List.of(), Map.of("title", "Report")), parts))
                .hasMessageContaining("must not return evaluationReport");
        var pageFile = new ActionDto.ResultFile("file", "page", "file", null, "results.bin");
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(pageFile), List.of()), parts))
                .hasMessageContaining("run-level");
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(file), List.of()), new LinkedMultiValueMap<>()))
                .isInstanceOf(IllegalArgumentException.class);
        parts.add("extra", new MockMultipartFile("extra", new byte[]{2}));
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(file), List.of()), parts))
                .hasMessageContaining("Unexpected");
        parts.remove("extra"); parts.add("file", new MockMultipartFile("file", new byte[]{2}));
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(file), List.of()), parts))
                .hasMessageContaining("duplicate");
        verifyNoInteractions(actionOutputService);
    }

    @Test
    void failedFileEvaluationNeedsNoFilesAndDiscardsDraft() throws Exception {
        ActionRun run = fileEvaluationRun();
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(run)).thenReturn(run);
        var result = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "failed", "Failed", null, List.of(), List.of()), new LinkedMultiValueMap<>());
        assertThat(result.status()).isEqualTo(ActionRun.Status.FAILED);
        verify(actionOutputService).discardDraft(run.getId());
    }

    @Test
    void resultUploadToFailedRunIsRejectedWithTheFailureReason() {
        ActionRun run = fileEvaluationRun();
        run.setStatus(ActionRun.Status.FAILED);
        run.setErrorMessage("Action heartbeat timed out");
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        var file = new ActionDto.ResultFile("csv", null, "file", null, "metrics.csv");
        var files = new LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile>();
        files.add("csv", new MockMultipartFile("csv", "metrics.csv", "text/csv", "score,1".getBytes()));

        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", "Done", null, List.of(file), List.of()), files))
                .isInstanceOf(ActionRunFailedException.class)
                .hasMessage("This Action run has already failed and no longer accepts results: Action heartbeat timed out");
        verifyNoInteractions(actionOutputService);
        verify(runRepository, never()).save(any());
    }

    @Test
    void incrementalPageResultToFailedRunIsRejected() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionRun run = run(definition("processor-incremental"), project, OWNER_ID, ActionRun.Status.FAILED,
                LockMode.PAGES, List.of("page-1"));
        run.setStatusMessage("Action heartbeat timed out");
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));

        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "running", "Page ready", "page-1", List.of(), List.of()),
                new LinkedMultiValueMap<>()))
                .isInstanceOf(ActionRunFailedException.class)
                .hasMessageContaining("Action heartbeat timed out");
        verify(pageResultRepository, never()).saveAndFlush(any());
    }

    @Test
    void repeatedFailureReportToFailedRunIsStillAccepted() throws Exception {
        ActionRun run = fileEvaluationRun();
        run.setStatus(ActionRun.Status.FAILED);
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));

        var result = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "failed", "Failed", null, List.of(), List.of()), new LinkedMultiValueMap<>());

        assertThat(result.status()).isEqualTo(ActionRun.Status.FAILED);
        verify(runRepository, never()).save(any());
    }

    @Test
    void fileEvaluationsEnforceUploadLimitsBeforeStoring() {
        ActionRun run = fileEvaluationRun();
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        var file = new ActionDto.ResultFile("file", null, "file", null, "report.bin");
        var parts = new LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile>();
        parts.add("file", new MockMultipartFile("file", new byte[]{1, 2}));
        var manifest = new ActionDto.ResultManifest(1, "completed", null, null, List.of(file), List.of());
        actionProperties.getResults().setMaxFileBytes(1);
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET, manifest, parts))
                .hasMessageContaining("size limit");
        actionProperties.getResults().setMaxFileBytes(10);
        actionProperties.getResults().setMaxTotalBytes(1);
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET, manifest, parts))
                .hasMessageContaining("total size limit");
        actionProperties.getResults().setMaxTotalBytes(10);
        actionProperties.getResults().setMaxFiles(0);
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET, manifest, parts))
                .hasMessageContaining("Too many");
        verifyNoInteractions(actionOutputService);
    }

    @Test
    void cancelledFileEvaluationDiscardsDraftAndRejectsLateUploads() throws Exception {
        ActionRun run = fileEvaluationRun();
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        service.heartbeat(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.HeartbeatRequest(50, "Cancelled", null, null, "cancelled", null));
        verify(actionOutputService).discardDraft(run.getId());
        assertThat(run.getStatus()).isEqualTo(ActionRun.Status.CANCELLED);
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(), List.of()), new LinkedMultiValueMap<>()))
                .isInstanceOf(SecurityException.class);
    }

    @Test
    void fileEvaluationHasNoBaselinesAndCannotBeCompared() {
        ActionRun run = fileEvaluationRun();
        run.setStatus(ActionRun.Status.COMPLETED);
        when(runRepository.findWithProcessorDefinitionById(run.getId())).thenReturn(Optional.of(run));
        assertThat(service.listEvaluationBaselines(WORKSPACE_ID, run.getId(), OWNER_ID)).isEmpty();
        assertThatThrownBy(() -> service.compareEvaluationRuns(WORKSPACE_ID, run.getId(), run.getId(), OWNER_ID))
                .hasMessageContaining("not strictly compatible");
        assertThatThrownBy(() -> service.getEvaluationReport(WORKSPACE_ID, run.getId(), OWNER_ID))
                .hasMessageContaining("does not contain");
    }

    @Test
    void integrationInputUsesOnlyFrozenMetadataEvenWhenDefinitionChanges() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("integration");
        definition.setAcceptsXml(false);
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.NONE, List.of("page-1"));
        run.setKind(ActionRun.Kind.INTEGRATION);
        run.setInputRequirementsJson("{\"images\":{\"level\":\"NONE\",\"requiredForTargets\":[]},\"xml\":{\"level\":\"REQUIRED\",\"requiredForTargets\":[]}}");
        var file = new de.uniwue.zpd.dachs.larex.backend.entity.ActionInputSnapshot();
        ReflectionTestUtils.setField(file, "id", "snapshot-1");
        file.setRun(run); file.setInputId("page-1"); file.setSourcePageId("page-1"); file.setPageName("Original name");
        file.setFileType("xml"); file.setFileName("page.xml"); file.setSnapshotPath("actions/integration/run/page.xml");
        when(runRepository.findWithProcessorDefinitionById(run.getId())).thenReturn(Optional.of(run));
        when(trainingSnapshotService.integrationInputs(run.getId())).thenReturn(List.of(file));
        var input = service.buildMachineInput(run.getId(), "Bearer " + RUN_SECRET, "http://app");
        assertThat(input.kind()).isEqualTo(ActionRun.Kind.INTEGRATION);
        assertThat(input.pages().getFirst().name()).isEqualTo("Original name");
        assertThat(input.pages().getFirst().xml().getFirst().downloadUrl()).contains("/files/xml/snapshot-1");
        assertThat(input.inputRequirements().xml().level()).isEqualTo(ActionDto.InputLevel.REQUIRED);
        assertThat(input.capabilities()).isEqualTo(new ActionDto.MachineCapabilities(false, false, false));
        verifyNoInteractions(pageImageRepository, pageXmlRepository);
    }

    @Test
    void integrationRejectsUploadsReportsAndIncrementalResults() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("integration");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.NONE, List.of("page-1"));
        run.setKind(ActionRun.Kind.INTEGRATION);
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile> files = new LinkedMultiValueMap<>();
        files.add("file", new MockMultipartFile("file", new byte[]{1}));
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(), List.of()), files))
                .hasMessageContaining("cannot upload result files");
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "running", null, null, List.of(), List.of()), new LinkedMultiValueMap<>()))
                .hasMessageContaining("heartbeats");
        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(), List.of(), Map.of("title", "Report")), new LinkedMultiValueMap<>()))
                .hasMessageContaining("must not return evaluationReport");
    }

    @Test
    void integrationFailureReturnsFeedbackAndCleansSnapshot() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionRun run = run(definition("integration"), project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.NONE, List.of("page-1"));
        run.setKind(ActionRun.Kind.INTEGRATION);
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        ActionDto.RunResponse response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "failed", "External API rejected the request", null, List.of(), List.of()), new LinkedMultiValueMap<>());
        assertThat(response.status()).isEqualTo(ActionRun.Status.FAILED);
        assertThat(response.errorMessage()).isEqualTo("External API rejected the request");
        verify(trainingSnapshotService).cleanupSnapshot(run);
        verifyNoInteractions(actionOutputService);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = ActionRun.Status.class,
            names = {"DISPATCHING", "RUNNING", "CANCEL_REQUESTED"})
    void integrationWatchdogCleansSnapshotsOnEveryTimeout(ActionRun.Status status) {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionRun run = run(definition("integration"), project, OWNER_ID, status, LockMode.NONE, List.of("page-1"));
        run.setKind(ActionRun.Kind.INTEGRATION);
        if (status == ActionRun.Status.DISPATCHING) {
            when(runRepository.findByStatusInAndUpdatedBefore(anyCollection(), any())).thenReturn(List.of(run));
        } else if (status == ActionRun.Status.RUNNING) {
            when(runRepository.findByStatusInAndLastHeartbeatAtBefore(anyCollection(), any())).thenReturn(List.of(run));
        } else {
            when(runRepository.findByStatusInAndCancelRequestedAtBefore(anyCollection(), any())).thenReturn(List.of(run));
        }
        service.reconcileStaleRuns();
        assertThat(run.getStatus()).isEqualTo(status == ActionRun.Status.CANCEL_REQUESTED
                ? ActionRun.Status.CANCELLED : ActionRun.Status.FAILED);
        verify(trainingSnapshotService).cleanupSnapshot(run);
        verifyNoInteractions(actionOutputService);
        verify(pageRepository, never()).saveAll(any());
    }

    @Test
    void trainingCompletionIgnoresMultipartManifestPart() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-training");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.NONE, List.of());
        run.setKind(ActionRun.Kind.TRAINING);
        run.setDatasetId("dataset-1");
        run.setDatasetLabel("Dataset A");
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));

        LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile> files = new LinkedMultiValueMap<>();
        files.add("manifest", new MockMultipartFile(
                "manifest", "manifest.json", "application/json", "{}".getBytes(StandardCharsets.UTF_8)));

        ActionDto.RunResponse response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", "Training done", null, List.of(), List.of()), files);

        assertThat(response.status()).isEqualTo(ActionRun.Status.COMPLETED);
        assertThat(response.progressPercent()).isEqualTo(100);
        verify(trainingSnapshotService).cleanupSnapshot(run);
    }

    @Test
    void trainingCompletionStillRejectsUploadedFileParts() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-training-upload");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.NONE, List.of());
        run.setKind(ActionRun.Kind.TRAINING);
        run.setDatasetId("dataset-1");
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));

        LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile> files = new LinkedMultiValueMap<>();
        files.add("manifest", new MockMultipartFile(
                "manifest", "manifest.json", "application/json", "{}".getBytes(StandardCharsets.UTF_8)));
        files.add("model", new MockMultipartFile(
                "model", "model.bin", "application/octet-stream", new byte[]{1}));

        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(), List.of()), files))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot upload result files");
    }

    @Test
    void bulkCustomFileAllowsProjectLevelResultAndPublishesOutput() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-custom-output");
        definition.setOutputsFiles(true);
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.saveAndFlush(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(pageRepository.findAllByIdIn(anyCollection())).thenReturn(List.of());
        when(actionOutputService.storeResultFile(eq(run), any(ActionDto.ResultFile.class), any()))
                .thenReturn(Map.of("type", "file", "fileName", "entities.jsonl"));

        LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile> files = new LinkedMultiValueMap<>();
        files.add("custom-result", new MockMultipartFile(
                "custom-result", "entities.jsonl", "application/x-ndjson", "{}\n".getBytes(StandardCharsets.UTF_8)));
        ActionDto.ResultManifest manifest = new ActionDto.ResultManifest(1, "completed", "Done", null, List.of(
                new ActionDto.ResultFile("custom-result", null, "file", null, "entities.jsonl")
        ), List.of());

        ActionDto.RunResponse response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET, manifest, files);

        assertThat(response.status()).isEqualTo(ActionRun.Status.COMPLETED);
        verify(actionOutputService).storeResultFile(eq(run), any(ActionDto.ResultFile.class), any());
        verify(actionOutputService).finalizeDraft(eq(run.getId()), any(LocalDateTime.class));
    }

    @Test
    void bulkCustomFileAllowsEmptyResultAndPublishesOutput() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-empty-custom-output");
        definition.setOutputsFiles(true);
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.saveAndFlush(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(pageRepository.findAllByIdIn(anyCollection())).thenReturn(List.of());
        when(actionOutputService.storeResultFile(eq(run), any(ActionDto.ResultFile.class), any()))
                .thenReturn(Map.of("type", "file", "fileName", "empty.txt"));

        LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile> files = new LinkedMultiValueMap<>();
        files.add("custom-result", new MockMultipartFile(
                "custom-result", "empty.txt", "text/plain", new byte[0]));
        ActionDto.ResultManifest manifest = new ActionDto.ResultManifest(1, "completed", "Done", null, List.of(
                new ActionDto.ResultFile("custom-result", null, "file", null, "empty.txt")
        ), List.of());

        ActionDto.RunResponse response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET, manifest, files);

        assertThat(response.status()).isEqualTo(ActionRun.Status.COMPLETED);
        verify(actionOutputService).storeResultFile(eq(run), any(ActionDto.ResultFile.class), any());
        verify(actionOutputService).finalizeDraft(eq(run.getId()), any(LocalDateTime.class));
    }

    @Test
    void emptyXmlResultRemainsRejected() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-empty-xml-output");
        definition.setOutputsXml(true);
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));

        LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile> files = new LinkedMultiValueMap<>();
        files.add("xml-result", new MockMultipartFile(
                "xml-result", "page.xml", "application/xml", new byte[0]));

        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(
                        new ActionDto.ResultFile("xml-result", "page-1", "xml", null, "page.xml")
                ), List.of()), files))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Missing result file part: xml-result");
    }

    @Test
    void undeclaredCustomFileResultIsRejected() throws Exception {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-no-custom-output");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.saveAndFlush(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));

        LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile> files = new LinkedMultiValueMap<>();
        files.add("custom-result", new MockMultipartFile(
                "custom-result", "result.bin", "application/octet-stream", new byte[]{1, 2, 3}));

        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(
                        new ActionDto.ResultFile("custom-result", null, "file", null, "result.bin")
                ), List.of()), files))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("not declared");
        verify(actionOutputService, never()).storeResultFile(any(), any(), any());
    }

    @Test
    void bulkFilesAreRejectedAfterIncrementalResults() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-mixed");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(pageResultRepository.existsByRunId(run.getId())).thenReturn(true);

        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", null, null, List.of(
                        new ActionDto.ResultFile("xml-result", "page-1", "xml", null, "page.xml")
                ), List.of()), new LinkedMultiValueMap<>()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Bulk result files");
    }

    @Test
    void undocumentedResultStatusIsRejected() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-status");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of("page-1"));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));

        assertThatThrownBy(() -> service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "success", null, null, List.of(), List.of()),
                new LinkedMultiValueMap<>()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported Action result status");
    }

    @Test
    void staleCancellationRequestsAreFinalizedByWatchdog() {
        Project project = project("project-1", WORKSPACE_ID, "Project A");
        ActionProcessorDefinition definition = definition("processor-watchdog-cancel");
        ActionRun run = run(definition, project, OWNER_ID, ActionRun.Status.CANCEL_REQUESTED, LockMode.PAGES, List.of("page-1"));
        run.setCancelRequested(true);

        run.setCancelRequestedAt(LocalDateTime.now().minusMinutes(10));
        run.setUpdated(LocalDateTime.now());
        when(runRepository.findByStatusInAndCancelRequestedAtBefore(anyCollection(), any()))
                .thenReturn(List.of(run));
        when(projectRepository.findById(project.getId())).thenReturn(Optional.of(project));
        when(runRepository.save(any(ActionRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(pageRepository.findAllByIdIn(anyCollection())).thenReturn(List.of());

        service.reconcileStaleRuns();

        assertThat(run.getStatus()).isEqualTo(ActionRun.Status.CANCELLED);
        assertThat(run.getCompletedAt()).isNotNull();
        assertThat(run.getStatusMessage()).isEqualTo("Action cancellation timed out");
        verify(runRepository).findByStatusInAndCancelRequestedAtBefore(
                eq(List.of(ActionRun.Status.CANCEL_REQUESTED)),
                org.mockito.ArgumentMatchers.argThat(cutoff -> cutoff.isBefore(LocalDateTime.now().minusMinutes(4))
                        && cutoff.isAfter(LocalDateTime.now().minusMinutes(6))));
    }

    @Test
    void workspaceRunDetailsExposeLogsToWorkspaceMembersIncludingForWorkspaceLevelRuns() {
        Project project = project("project-logs", WORKSPACE_ID, "Project");
        ActionRun run = run(definition("logs"), project, OWNER_ID, ActionRun.Status.COMPLETED,
                LockMode.PAGES, List.of());
        run.setProjectId(null);
        run.setLogText("Legacy processor output");
        when(runRepository.findWithProcessorDefinitionById(run.getId())).thenReturn(Optional.of(run));

        ActionDto.RunDetailResponse detail = service.getWorkspaceRunDetail(WORKSPACE_ID, run.getId(), CURATOR_ID);

        assertThat(detail.logText()).isEqualTo("Legacy processor output");
        assertThat(detail.run().id()).isEqualTo(run.getId());
        verify(workspaceAccessService).requireWorkspaceAccess(WORKSPACE_ID, CURATOR_ID);
    }

    @Test
    void workspaceRunLogsRejectRunsFromAnotherWorkspace() {
        Project project = project("project-logs", OTHER_WORKSPACE_ID, "Project");
        ActionRun run = run(definition("other-logs"), project, OWNER_ID, ActionRun.Status.COMPLETED,
                LockMode.PAGES, List.of());
        when(runRepository.findWithProcessorDefinitionById(run.getId())).thenReturn(Optional.of(run));

        assertThatThrownBy(() -> service.getWorkspaceRunDetail(WORKSPACE_ID, run.getId(), CURATOR_ID))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Action run not found");
        verifyNoInteractions(logEventRepository);
    }

    @Test
    void workspaceRunLogsRequireWorkspaceAccessBeforeReadingRunOrLogs() {
        doThrow(new SecurityException("Forbidden")).when(workspaceAccessService)
                .requireWorkspaceAccess(WORKSPACE_ID, CURATOR_ID);

        assertThatThrownBy(() -> service.getWorkspaceRunDetail(WORKSPACE_ID, "run", CURATOR_ID))
                .isInstanceOf(SecurityException.class);
        verifyNoInteractions(runRepository, logEventRepository);
    }

    @Test
    void workspaceRunListingBatchesQueuePositionLookupsPerDefinition() {
        Project projectOne = project("project-1", WORKSPACE_ID, "Project A");
        Project projectTwo = project("project-2", WORKSPACE_ID, "Project B");
        Project otherProject = project("project-3", OTHER_WORKSPACE_ID, "Project C");
        ActionProcessorDefinition definition = definition("processor-workspace-queue");
        ActionRun first = run(definition, projectOne, OWNER_ID, ActionRun.Status.QUEUED, LockMode.PAGES, List.of("page-1"));
        ActionRun second = run(definition, projectTwo, OWNER_ID, ActionRun.Status.QUEUED, LockMode.PAGES, List.of("page-2"));
        ActionRun otherWorkspaceRun = run(definition, otherProject, OWNER_ID, ActionRun.Status.QUEUED, LockMode.PAGES, List.of("page-3"));

        when(runRepository.findByWorkspaceIdOrderByCreatedDesc(
                eq(WORKSPACE_ID), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(List.of(second, first));
        when(projectRepository.findByLibraryWorkspaceId(WORKSPACE_ID)).thenReturn(List.of(projectOne, projectTwo));
        when(runRepository.findByProcessorDefinitionIdInAndStatusOrderByCreatedAsc(
                anyCollection(), eq(ActionRun.Status.QUEUED)))
                .thenReturn(List.of(first, second, otherWorkspaceRun));
        when(definitionService.readParsedDocument(definition)).thenReturn(parsedDefinition(definition.getProcessorKey(), "WORKSPACE"));
        when(workspaceAccessService.hasWorkspaceAccess(WORKSPACE_ID, OWNER_ID)).thenReturn(true);
        when(workspaceAccessService.canManageProjects(WORKSPACE_ID, OWNER_ID)).thenReturn(false);
        when(globalAdminService.isGlobalAdmin()).thenReturn(false);

        List<ActionDto.RunResponse> runs = service.listWorkspaceRuns(WORKSPACE_ID, OWNER_ID);

        assertThat(runs).filteredOn(run -> run.id().equals(first.getId())).singleElement()
                .extracting(ActionDto.RunResponse::queuePosition)
                .isEqualTo(1);
        assertThat(runs).filteredOn(run -> run.id().equals(second.getId())).singleElement()
                .extracting(ActionDto.RunResponse::queuePosition)
                .isEqualTo(2);
        verify(runRepository, times(1))
                .findByProcessorDefinitionIdInAndStatusOrderByCreatedAsc(
                        anyCollection(), eq(ActionRun.Status.QUEUED));
        verify(runRepository, never()).findByWorkspaceIdAndProjectIdOrderByCreatedDesc(anyString(), anyString());
    }

    @Test
    void evaluationRunListingKeepsRunsDismissedFromTheQueue() {
        Project project = project("project-eval", WORKSPACE_ID, "Project");
        ActionProcessorDefinition definition = definition("processor-evaluation-list");
        ActionRun evaluation = run(definition, project, OWNER_ID, ActionRun.Status.COMPLETED, LockMode.PAGES, List.of("page-1"));
        evaluation.setKind(ActionRun.Kind.EVALUATION);
        when(runRepository.findByWorkspaceIdAndKindOrderByCreatedDesc(
                eq(WORKSPACE_ID), eq(ActionRun.Kind.EVALUATION), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(List.of(evaluation));
        when(runDismissalRepository.findRunIdsByUserIdAndRunIds(anyString(), anyCollection()))
                .thenReturn(Set.of(evaluation.getId()));

        List<ActionDto.RunResponse> runs = service.listWorkspaceRunsOfKind(WORKSPACE_ID, ActionRun.Kind.EVALUATION, CURATOR_ID, 200);

        assertThat(runs).extracting(ActionDto.RunResponse::id).containsExactly(evaluation.getId());
        verify(workspaceAccessService).requireWorkspaceAccess(WORKSPACE_ID, CURATOR_ID);
    }

    @Test
    void alreadyDispatchedRunCanCompleteAfterDefinitionAndScopeAreDisabled() throws Exception {
        Project project = project("project", WORKSPACE_ID, "Project");
        ActionProcessorDefinition definition = definition("revoked-running");
        definition.setEnabled(false);
        definition.setGlobalAvailable(false);
        ActionRun run = run(definition, project, CURATOR_ID, ActionRun.Status.RUNNING, LockMode.PAGES, List.of());
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runRepository.saveAndFlush(run)).thenReturn(run);
        when(runRepository.save(run)).thenReturn(run);
        ActionDto.RunResponse response = service.receiveResults(run.getId(), "Bearer " + RUN_SECRET,
                new ActionDto.ResultManifest(1, "completed", "Done", null, List.of(), List.of()),
                new LinkedMultiValueMap<>());
        assertThat(response.status()).isEqualTo(ActionRun.Status.COMPLETED);
        assertThat(run.getCompletedAt()).isNotNull();
        verifyNoInteractions(assignmentRepository, availabilityRepository);
    }

    @Test
    void globalActionCannotStartWithoutManualActivation() {
        ActionProcessorDefinition definition = definition("unassigned-global");
        definition.setEnabled(true);
        definition.setGlobalAvailable(true);
        when(definitionRepository.findByIdForUpdate(definition.getId())).thenReturn(Optional.of(definition));
        when(definitionRepository.findById(definition.getId())).thenReturn(Optional.of(definition));
        assertThatThrownBy(() -> service.startRun(WORKSPACE_ID, "project", new ActionDto.StartRunRequest(
                definition.getId(), List.of(), Map.of(), null, null, false), CURATOR_ID, "http://app/api"))
                .isInstanceOf(SecurityException.class).hasMessageContaining("not enabled");
        verifyNoInteractions(projectRepository, importTaskExecutor);
    }

    @Test
    void parameterDiscoveryCannotBypassManualActivation() {
        ActionProcessorDefinition definition = definition("unassigned-parameters");
        definition.setEnabled(true);
        definition.setGlobalAvailable(true);
        Project project = project("project", WORKSPACE_ID, "Project");
        when(definitionRepository.findById(definition.getId())).thenReturn(Optional.of(definition));
        when(projectRepository.findByIdAndLibraryWorkspaceId("project", WORKSPACE_ID)).thenReturn(Optional.of(project));
        assertThatThrownBy(() -> service.discoverParameterValues(WORKSPACE_ID, "project", definition.getId(), CURATOR_ID))
                .isInstanceOf(SecurityException.class);
        verifyNoInteractions(definitionService);
    }

    @Test
    void revokedScopeCannotAppearInExecutionListsEvenWithAssignment() {
        ActionProcessorDefinition definition = definition("revoked-scope");
        definition.setEnabled(true);
        ActionProcessorAssignment assignment = new ActionProcessorAssignment();
        assignment.setProcessorDefinition(definition);
        when(assignmentRepository.findExecutableAssignments(WORKSPACE_ID, "project")).thenReturn(List.of(assignment));
        when(projectRepository.findByIdAndLibraryWorkspaceId("project", WORKSPACE_ID))
                .thenReturn(Optional.of(project("project", WORKSPACE_ID, "Project")));
        assertThat(service.listExecutableProcessors(WORKSPACE_ID, "project", CURATOR_ID)).isEmpty();
    }

    @Test
    void datasetAndInferenceListsRequireWorkspaceActivation() {
        assertThat(service.listTrainingProcessors(WORKSPACE_ID, CURATOR_ID)).isEmpty();
        assertThat(service.listEvaluationProcessors(WORKSPACE_ID, CURATOR_ID)).isEmpty();
        assertThat(service.listInferenceProcessors(WORKSPACE_ID, CURATOR_ID)).isEmpty();
        verifyNoInteractions(definitionRepository);
    }

    @Test
    void datasetParameterDiscoveryRequiresWorkspaceActivation() {
        ActionProcessorDefinition definition = definition("unassigned-dataset");
        definition.setEnabled(true);
        definition.setGlobalAvailable(true);
        definition.setActionKind(ActionProcessorDefinition.ActionKind.TRAINING);
        when(definitionRepository.findById(definition.getId())).thenReturn(Optional.of(definition));
        assertThatThrownBy(() -> service.discoverTrainingParameterValues(WORKSPACE_ID, definition.getId(), CURATOR_ID))
                .isInstanceOf(SecurityException.class);
        definition.setActionKind(ActionProcessorDefinition.ActionKind.EVALUATION);
        assertThatThrownBy(() -> service.discoverEvaluationParameterValues(WORKSPACE_ID, definition.getId(), CURATOR_ID))
                .isInstanceOf(SecurityException.class);
        verifyNoInteractions(definitionService);
    }

    @Test
    void retryCannotBypassRevokedActivation() {
        ActionProcessorDefinition definition = definition("revoked-retry");
        definition.setEnabled(true);
        definition.setGlobalAvailable(true);
        Project project = project("project", WORKSPACE_ID, "Project");
        ActionRun run = run(definition, project, CURATOR_ID, ActionRun.Status.FAILED, LockMode.PAGES, List.of());
        when(projectRepository.findByIdAndLibraryWorkspaceId("project", WORKSPACE_ID)).thenReturn(Optional.of(project));
        when(runRepository.findProcessorDefinitionIdById(run.getId())).thenReturn(Optional.of(definition.getId()));
        when(runRepository.findWithProcessorDefinitionById(run.getId())).thenReturn(Optional.of(run));
        when(definitionRepository.findByIdForUpdate(definition.getId())).thenReturn(Optional.of(definition));
        when(definitionRepository.findById(definition.getId())).thenReturn(Optional.of(definition));
        assertThatThrownBy(() -> service.retryRun(WORKSPACE_ID, "project", run.getId(), false, CURATOR_ID, "http://app/api"))
                .isInstanceOf(SecurityException.class);
        verify(runRepository, never()).save(any());
    }

    @Test
    void revokedQueuedRunFailsBeforeConcurrencyChecks() {
        ActionProcessorDefinition definition = definition("revoked-queued");
        definition.setEnabled(true);
        definition.setGlobalAvailable(true);
        Project project = project("project", WORKSPACE_ID, "Project");
        ActionRun run = run(definition, project, CURATOR_ID, ActionRun.Status.QUEUED, LockMode.PAGES, List.of());
        when(runRepository.findProcessorDefinitionIdById(run.getId())).thenReturn(Optional.of(definition.getId()));
        when(runRepository.claimQueuedRunId(run.getId())).thenReturn(Optional.of(run.getId()));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(definitionRepository.findByIdForUpdate(definition.getId())).thenReturn(Optional.of(definition));
        when(runRepository.save(run)).thenReturn(run);
        doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(transactionStatus);
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
        ReflectionTestUtils.invokeMethod(service, "tryActivateQueuedRun", run.getId());
        assertThat(run.getStatus()).isEqualTo(ActionRun.Status.FAILED);
        assertThat(run.getErrorMessage()).contains("no longer assigned");
        assertThat(run.getSecretExpiresAt()).isBeforeOrEqualTo(LocalDateTime.now());
        verify(actionOutputService).discardDraft(run.getId());
        verify(projectRepository, never()).findByIdAndLibraryWorkspaceIdForUpdate(anyString(), anyString());
        verifyNoInteractions(importTaskExecutor);
    }

    @Test
    void revokedPendingRunFailsBeforeDispatchAndReleasesLocks() {
        ActionProcessorDefinition definition = definition("revoked-pending");
        definition.setEnabled(true);
        definition.setGlobalAvailable(true);
        Project project = project("project", WORKSPACE_ID, "Project");
        ActionRun run = run(definition, project, CURATOR_ID, ActionRun.Status.PENDING, LockMode.PAGES, List.of("page"));
        Page page = page("page", project, run);
        when(runRepository.findProcessorDefinitionIdById(run.getId())).thenReturn(Optional.of(definition.getId()));
        when(runRepository.findWithProcessorDefinitionByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(definitionRepository.findByIdForUpdate(definition.getId())).thenReturn(Optional.of(definition));
        when(pageRepository.findAllByIdIn(anyCollection())).thenReturn(List.of(page));
        when(runRepository.save(run)).thenReturn(run);
        doAnswer(invocation -> {
            org.springframework.transaction.support.TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(transactionStatus);
        }).when(transactionTemplate).execute(any());
        ReflectionTestUtils.invokeMethod(service, "dispatch", run.getId(), "secret", "http://app/api", 1, 1);
        assertThat(run.getStatus()).isEqualTo(ActionRun.Status.FAILED);
        assertThat(page.isLocked()).isFalse();
        verify(actionOutputService).discardDraft(run.getId());
        verifyNoInteractions(endpointAuthService);
    }

    @Test
    void allScopesListsEveryAssignmentAndRejectsProjectFilter() {
        ActionProcessorAssignment assignment = activationAssignment(definition("all"), "project", true);
        when(assignmentRepository.findByWorkspaceIdOrderByCreatedAsc(WORKSPACE_ID)).thenReturn(List.of(assignment));
        assertThat(service.listAssignments(WORKSPACE_ID, null, true, OWNER_ID)).hasSize(1);
        assertThatThrownBy(() -> service.listAssignments(WORKSPACE_ID, "project", true, OWNER_ID))
                .isInstanceOf(IllegalArgumentException.class);
        service.listAssignments(WORKSPACE_ID, null, false, OWNER_ID);
        verify(assignmentRepository).findByWorkspaceIdAndProjectIdIsNullOrderByCreatedAsc(WORKSPACE_ID);
    }

    @Test
    void activationReplacesWorkspaceScopeWithUniqueProjectsAndRetainsExistingRows() {
        ActionProcessorDefinition definition = activationDefinition("scopes");
        ActionProcessorAssignment workspace = activationAssignment(definition, null, true);
        ActionProcessorAssignment retained = activationAssignment(definition, "a", true);
        when(assignmentRepository.findByWorkspaceIdOrderByCreatedAsc(WORKSPACE_ID)).thenReturn(List.of(workspace, retained));
        for (String id : List.of("a", "b")) {
            when(projectRepository.findByIdAndLibraryWorkspaceId(id, WORKSPACE_ID))
                    .thenReturn(Optional.of(project(id, WORKSPACE_ID, id)));
        }
        when(assignmentRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var result = service.updateActivation(WORKSPACE_ID, definition.getId(),
                new ActionDto.ActivationRequest(ActionDto.ActivationScope.PROJECTS, List.of("a", "b", "a"), false), OWNER_ID);
        assertThat(result).extracting(ActionDto.AssignmentResponse::projectId).containsExactly("a", "b");
        assertThat(result).allMatch(a -> !a.enabled());
        verify(assignmentRepository).deleteAll(List.of(workspace));
        verify(assignmentRepository).save(retained);
        verify(assignmentRepository, times(2)).save(any());
    }

    @Test
    void activationCanReturnToWorkspaceScopeAndReenableWithoutDuplicating() {
        ActionProcessorDefinition definition = activationDefinition("workspace-scope");
        ActionProcessorAssignment workspace = activationAssignment(definition, null, false);
        ActionProcessorAssignment project = activationAssignment(definition, "a", true);
        when(assignmentRepository.findByWorkspaceIdOrderByCreatedAsc(WORKSPACE_ID)).thenReturn(List.of(workspace, project));
        when(assignmentRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var result = service.updateActivation(WORKSPACE_ID, definition.getId(),
                new ActionDto.ActivationRequest(ActionDto.ActivationScope.WORKSPACE, List.of(), true), OWNER_ID);
        assertThat(result).hasSize(1);
        assertThat(result.getFirst().projectId()).isNull();
        assertThat(result.getFirst().enabled()).isTrue();
        verify(assignmentRepository).deleteAll(List.of(project));
        verify(assignmentRepository).save(workspace);
    }

    @Test
    void batchActivationEnablesEachUniqueActionForTheWorkspace() {
        ActionProcessorDefinition first = activationDefinition("batch-a");
        ActionProcessorDefinition second = activationDefinition("batch-b");
        when(assignmentRepository.findByWorkspaceIdOrderByCreatedAsc(WORKSPACE_ID)).thenReturn(List.of());
        when(assignmentRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var result = service.updateActivations(WORKSPACE_ID, new ActionDto.BatchActivationRequest(
                List.of(second.getId(), first.getId(), second.getId()),
                new ActionDto.ActivationRequest(ActionDto.ActivationScope.WORKSPACE, List.of(), true)), OWNER_ID);
        assertThat(result).hasSize(2);
        assertThat(result).allMatch(a -> a.projectId() == null && a.enabled());
        verify(assignmentRepository, times(2)).save(any());
    }

    @Test
    void batchActivationRejectsEmptySelectionAndUnavailableActions() {
        ActionProcessorDefinition available = activationDefinition("batch-ok");
        ActionProcessorDefinition unavailable = activationDefinition("batch-unavailable");
        unavailable.setGlobalAvailable(false);
        when(assignmentRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var workspaceScope = new ActionDto.ActivationRequest(ActionDto.ActivationScope.WORKSPACE, List.of(), true);
        assertThatThrownBy(() -> service.updateActivations(WORKSPACE_ID,
                new ActionDto.BatchActivationRequest(List.of(), workspaceScope), OWNER_ID))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.updateActivations(WORKSPACE_ID,
                new ActionDto.BatchActivationRequest(List.of(available.getId(), unavailable.getId()), workspaceScope), OWNER_ID))
                .isInstanceOf(SecurityException.class);
    }

    @Test
    void activationValidatesCompleteScopeBeforeMutating() {
        ActionProcessorDefinition definition = activationDefinition("invalid-project");
        when(projectRepository.findByIdAndLibraryWorkspaceId("outside", WORKSPACE_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateActivation(WORKSPACE_ID, definition.getId(),
                new ActionDto.ActivationRequest(ActionDto.ActivationScope.PROJECTS, List.of("outside"), true), OWNER_ID))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.updateActivation(WORKSPACE_ID, definition.getId(),
                new ActionDto.ActivationRequest(ActionDto.ActivationScope.PROJECTS, List.of(), true), OWNER_ID))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.updateActivation(WORKSPACE_ID, definition.getId(),
                new ActionDto.ActivationRequest(ActionDto.ActivationScope.WORKSPACE, List.of("a"), true), OWNER_ID))
                .isInstanceOf(IllegalArgumentException.class);
        verify(assignmentRepository, never()).deleteAll(anyList());
        verify(assignmentRepository, never()).save(any());
    }

    @Test
    void datasetActionsRejectProjectScope() {
        ActionProcessorDefinition definition = activationDefinition("dataset-scope");
        when(projectRepository.findByIdAndLibraryWorkspaceId("a", WORKSPACE_ID))
                .thenReturn(Optional.of(project("a", WORKSPACE_ID, "A")));
        for (var kind : List.of(ActionProcessorDefinition.ActionKind.TRAINING, ActionProcessorDefinition.ActionKind.EVALUATION)) {
            definition.setActionKind(kind);
            assertThatThrownBy(() -> service.updateActivation(WORKSPACE_ID, definition.getId(),
                    new ActionDto.ActivationRequest(ActionDto.ActivationScope.PROJECTS, List.of("a"), true), OWNER_ID))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        verify(assignmentRepository, never()).save(any());
    }

    @Test
    void activationRequiresPermissionAndAvailability() {
        ActionProcessorDefinition definition = activationDefinition("permission");
        definition.setGlobalAvailable(false);
        assertThatThrownBy(() -> service.updateActivation(WORKSPACE_ID, definition.getId(),
                new ActionDto.ActivationRequest(ActionDto.ActivationScope.WORKSPACE, List.of(), true), OWNER_ID))
                .isInstanceOf(SecurityException.class);
        doThrow(new SecurityException("Forbidden")).when(workspaceAccessService)
                .requireManageProjectsAccess(WORKSPACE_ID, OWNER_ID);
        assertThatThrownBy(() -> service.updateActivation(WORKSPACE_ID, definition.getId(),
                new ActionDto.ActivationRequest(ActionDto.ActivationScope.WORKSPACE, List.of(), true), OWNER_ID))
                .isInstanceOf(SecurityException.class);
        verify(assignmentRepository, never()).save(any());
    }

    @Test
    void failedActivationSaveRollsBackTransaction() {
        ActionProcessorDefinition definition = activationDefinition("rollback");
        when(assignmentRepository.save(any())).thenThrow(new IllegalStateException("Database failed"));
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        TransactionStatus status = mock(TransactionStatus.class);
        when(manager.getTransaction(any())).thenReturn(status);
        var interceptor = new org.springframework.transaction.interceptor.TransactionInterceptor();
        interceptor.setTransactionManager(manager);
        interceptor.setTransactionAttributeSource(new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource());
        var factory = new org.springframework.aop.framework.ProxyFactory(service);
        factory.setProxyTargetClass(true);
        factory.addAdvice(interceptor);
        ActionRunService transactional = (ActionRunService) factory.getProxy();
        assertThatThrownBy(() -> transactional.updateActivation(WORKSPACE_ID, definition.getId(),
                new ActionDto.ActivationRequest(ActionDto.ActivationScope.WORKSPACE, List.of(), true), OWNER_ID))
                .isInstanceOf(IllegalStateException.class);
        verify(manager).rollback(status);
        verify(manager, never()).commit(any());
    }

    @Test
    void removingActivationDeletesEveryScopeOnlyForTheSelectedAction() {
        ActionProcessorDefinition definition = activationDefinition("remove");
        definition.setEnabled(false);
        definition.setGlobalAvailable(false);
        var workspace = activationAssignment(definition, null, true);
        var project = activationAssignment(definition, "a", false);
        var otherAction = activationAssignment(definition("keep"), "a", true);
        when(assignmentRepository.findByWorkspaceIdOrderByCreatedAsc(WORKSPACE_ID))
                .thenReturn(List.of(workspace, project, otherAction));
        service.removeActivation(WORKSPACE_ID, definition.getId(), OWNER_ID);
        verify(assignmentRepository).deleteAll(List.of(workspace, project));
        verify(actionAuditService).record("ACTION_ACTIVATION_DELETE", "SUCCESS", OWNER_ID, definition.getId(), null,
                WORKSPACE_ID, null, Map.of("assignmentCount", 2));
        verifyNoInteractions(availabilityRepository);
    }

    @Test
    void removingActivationRequiresWorkspaceManagementPermission() {
        doThrow(new SecurityException("Forbidden")).when(workspaceAccessService)
                .requireManageProjectsAccess(WORKSPACE_ID, OWNER_ID);
        assertThatThrownBy(() -> service.removeActivation(WORKSPACE_ID, "action", OWNER_ID))
                .isInstanceOf(SecurityException.class);
        verifyNoInteractions(definitionRepository, assignmentRepository);
    }

    @Test
    void removingActivationWithoutAssignmentsIsIdempotent() {
        ActionProcessorDefinition definition = activationDefinition("remove-empty");
        when(assignmentRepository.findByWorkspaceIdOrderByCreatedAsc(WORKSPACE_ID)).thenReturn(List.of());
        service.removeActivation(WORKSPACE_ID, definition.getId(), OWNER_ID);
        verify(assignmentRepository).deleteAll(List.of());
    }

    private ActionProcessorDefinition activationDefinition(String key) {
        ActionProcessorDefinition definition = definition(key);
        definition.setEnabled(true);
        definition.setGlobalAvailable(true);
        definition.setActionKind(ActionProcessorDefinition.ActionKind.PROCESSING);
        when(definitionRepository.findByIdForUpdate(definition.getId())).thenReturn(Optional.of(definition));
        return definition;
    }

    private ActionProcessorAssignment activationAssignment(ActionProcessorDefinition definition, String projectId, boolean enabled) {
        ActionProcessorAssignment assignment = new ActionProcessorAssignment();
        assignment.setId(projectId == null ? "workspace" : projectId);
        assignment.setWorkspaceId(WORKSPACE_ID);
        assignment.setProcessorDefinition(definition);
        assignment.setProjectId(projectId);
        assignment.setEnabled(enabled);
        return assignment;
    }

    private ActionProcessorDefinition definition(String processorKey) {
        ActionProcessorDefinition definition = new ActionProcessorDefinition();
        definition.setId(processorKey + "-id");
        definition.setProcessorKey(processorKey);
        definition.setName(processorKey);
        definition.setExecuteRole(ExecuteRole.CURATOR);
        definition.setLockMode(LockMode.PAGES);
        return definition;
    }

    private Project project(String projectId, String workspaceId, String name) {
        Library library = new Library(workspaceId, "Library " + workspaceId);
        library.setId("lib-" + workspaceId);
        Project project = new Project(name, null, library);
        project.setId(projectId);
        return project;
    }

    private Page page(String pageId, Project project, ActionRun run) {
        Page page = new Page(pageId, null, project);
        page.setId(pageId);
        page.setLocked(true);
        page.setLockedReason("LAREX Action running");
        page.setLockedByActionRunId(run.getId());
        page.setLockedAt(LocalDateTime.now());
        return page;
    }

    private ActionRun run(
            ActionProcessorDefinition definition,
            Project project,
            String createdByUserId,
            ActionRun.Status status,
            LockMode lockMode,
            List<String> pageIds
    ) {
        ActionRun run = new ActionRun();
        run.setId(definition.getProcessorKey() + "-" + project.getId() + "-" + status.name());
        run.setProcessorDefinition(definition);
        run.setWorkspaceId(project.getLibrary().getWorkspaceId());
        run.setProjectId(project.getId());
        run.setCreatedByUserId(createdByUserId);
        run.setStatus(status);
        run.setLockMode(lockMode);
        run.setPageIdsJson(toJson(pageIds));
        run.setParametersJson("{}");
        run.setSecretHash(sha256(RUN_SECRET));
        run.setSecretPrefix("lrx_act_test");
        run.setSecretExpiresAt(LocalDateTime.now().plusHours(1));
        run.setStatusMessage(status.name());
        run.setCreated(LocalDateTime.now());
        run.setUpdated(LocalDateTime.now());
        return run;
    }

    private ActionDefinitionDocument parsedDefinition(String processorKey, String scope) {
        return parsedDefinition(processorKey, scope, false);
    }

    private ActionDefinitionDocument parsedDefinition(String processorKey, String scope, boolean acceptsImages) {
        return parsedDefinition(processorKey, scope, acceptsImages, Map.of());
    }

    private ActionDefinitionDocument parsedDefinition(String processorKey,
                                                      String scope,
                                                      boolean acceptsImages,
                                                      Map<String, ActionDefinitionDocument.Parameter> parameters) {
        return new ActionDefinitionDocument(
                1,
                processorKey,
                processorKey,
                "test",
                null,
                List.of(),
                List.of("PAGE"),
                new ActionDefinitionDocument.Endpoint("https://processor.example/dispatch", 30, null, null, null),
                new ActionDefinitionDocument.Access("CURATOR"),
                new ActionDefinitionDocument.Locking("PAGES"),
                new ActionDefinitionDocument.Inputs(acceptsImages, true),
                new ActionDefinitionDocument.Outputs(
                        new ActionDefinitionDocument.OutputTarget(true, null),
                        null,
                        null
                ),
                new ActionDefinitionDocument.Concurrency(1, scope),
                null,
                null,
                parameters
        );
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new IllegalStateException(e);
        }
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
