package de.uniwue.zpd.dachs.larex.backend.service.action;

import de.uniwue.zpd.dachs.larex.backend.service.image.ImageTypeService;
import de.uniwue.zpd.dachs.larex.backend.entity.ImageType;
import de.uniwue.zpd.dachs.larex.backend.config.ActionProperties;
import de.uniwue.zpd.dachs.larex.backend.config.security.GlobalAdminService;
import de.uniwue.zpd.dachs.larex.backend.dto.action.ActionDefinitionDocument;
import de.uniwue.zpd.dachs.larex.backend.dto.action.ActionDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.core.PageDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.geometry.PolygonDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.region.RegionDto;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionProcessorAssignment;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionProcessorDefinition;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionProcessorDefinition.ActionTarget;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionProcessorDefinition.ExecuteRole;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionProcessorDefinition.LockMode;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionRun;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionInputSnapshot;
import de.uniwue.zpd.dachs.larex.backend.entity.DatasetItem;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionRunPageResult;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionRunDismissal;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionRunLogEvent;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionRun.Status;
import de.uniwue.zpd.dachs.larex.backend.entity.ActionTrainingInput;
import de.uniwue.zpd.dachs.larex.backend.entity.Dataset;
import de.uniwue.zpd.dachs.larex.backend.entity.Page;
import de.uniwue.zpd.dachs.larex.backend.entity.PageImage;
import de.uniwue.zpd.dachs.larex.backend.entity.PageXml;
import de.uniwue.zpd.dachs.larex.backend.entity.Project;
import de.uniwue.zpd.dachs.larex.backend.entity.StoredFile.StoredFileType;
import de.uniwue.zpd.dachs.larex.backend.entity.XmlSchema;
import de.uniwue.zpd.dachs.larex.backend.exception.ActionConcurrencyLimitException;
import de.uniwue.zpd.dachs.larex.backend.exception.ActionScopeLockedException;
import de.uniwue.zpd.dachs.larex.backend.exception.ActionPageResultRejectedException;
import de.uniwue.zpd.dachs.larex.backend.exception.ActionRunFailedException;
import de.uniwue.zpd.dachs.larex.backend.dto.action.ActionDto.PageOutcome;
import de.uniwue.zpd.dachs.larex.backend.dto.action.ActionDto.PageOutcomeStatus;
import de.uniwue.zpd.dachs.larex.backend.repository.action.ActionProcessorAssignmentRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.action.ActionProcessorDefinitionRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.action.ActionProcessorWorkspaceAvailabilityRepository;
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
import de.uniwue.zpd.dachs.larex.backend.service.storage.ThumbnailService;
import de.uniwue.zpd.dachs.larex.backend.service.storage.WorkspaceQuotaGuardService;
import de.uniwue.zpd.dachs.larex.backend.service.storage.WorkspaceQuotaRefreshService;
import de.uniwue.zpd.dachs.larex.backend.service.version.PageXmlVersionService;
import de.uniwue.zpd.dachs.larex.backend.service.workspace.WorkspaceAccessService;
import de.uniwue.zpd.dachs.larex.backend.service.xml.PageXmlCanonicalizationService;
import de.uniwue.zpd.dachs.larex.backend.service.xml.PageXmlValidationService;
import de.uniwue.zpd.dachs.larex.backend.util.ImageFileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.MultiValueMap;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

@Service
@Transactional
public class ActionRunService {

    private static final Logger log = LoggerFactory.getLogger(ActionRunService.class);
    private static final int ACTION_PROTOCOL_VERSION = 1;
    static final Duration HEARTBEAT_COALESCE_WINDOW = Duration.ofSeconds(5);
    private static final int DEFAULT_RUN_HISTORY_LIMIT = 200;
    private static final int MAX_RUN_HISTORY_LIMIT = 1000;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Pattern ACTION_RUN_SECRET_PATTERN = Pattern.compile("lrx_act_[A-Za-z0-9_-]{20,}");
    private static final Pattern BEARER_TOKEN_PATTERN = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+\\-/]+=*");

    private final ImageTypeService imageTypes;
    private final ActionProcessorDefinitionRepository definitionRepository;
    private final ActionProcessorAssignmentRepository assignmentRepository;
    private final ActionWorkspaceActivationService activationService;
    private final ActionProcessorWorkspaceAvailabilityRepository availabilityRepository;
    private final ActionRunRepository runRepository;
    private final ActionRunDismissalRepository runDismissalRepository;
    private final ActionRunLogEventRepository logEventRepository;
    private final ActionRunPageResultRepository pageResultRepository;
    private final ActionTrainingInputRepository trainingInputRepository;
    private final DatasetRepository datasetRepository;
    private final ProjectRepository projectRepository;
    private final PageRepository pageRepository;
    private final PageImageRepository pageImageRepository;
    private final PageXmlRepository pageXmlRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final GlobalAdminService globalAdminService;
    private final ActionDefinitionService definitionService;
    private final ActionEndpointAuthService endpointAuthService;
    private final TaskExecutor importTaskExecutor;
    private final TaskScheduler actionResultTaskScheduler;
    private final HierarchicalFileStorageService fileStorageService;
    private final ThumbnailService thumbnailService;
    private final WorkspaceQuotaGuardService workspaceQuotaGuardService;
    private final WorkspaceQuotaRefreshService workspaceQuotaRefreshService;
    private final PageXmlValidationService pageXmlValidationService;
    private final PageXmlCanonicalizationService pageXmlCanonicalizationService;
    private final PageXmlVersionService pageXmlVersionService;
    private final PageFilterIndexService pageFilterIndexService;
    private final PageIndexStatusTracker pageIndexStatusTracker;
    private final SearchLexiconRebuildScheduler lexiconRebuildScheduler;
    private final LinkedDatasetItemSync linkedDatasetItemSync;
    private final AnnotationReadCache annotationReadCache;
    private final AnnotationProcessingService annotationProcessingService;
    private final PageXmlToAnnotationParser pageXmlToAnnotationParser;
    private final PageOrderService pageOrderService;
    private final ActionAuditService actionAuditService;
    private final ActionProperties actionProperties;
    private final ActionRunPayloadService payloadService;
    private final ActionRunReportService reportService;
    private final ActionRunResponseMapper responseMapper;
    private final ActionResultPageMergeService resultPageMergeService;
    private final ActionRealtimePublisher realtimePublisher;
    private final ActionOutputService actionOutputService;
    private final ActionTrainingSnapshotService trainingSnapshotService;
    private final JobRealtimePublisher jobRealtimePublisher;
    private final ActionMetrics metrics;
    private final HttpClient httpClient;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate resultImportTransactionTemplate;

    public ActionRunService(ActionProcessorDefinitionRepository definitionRepository,
                            ActionProcessorAssignmentRepository assignmentRepository,
                            ActionProcessorWorkspaceAvailabilityRepository availabilityRepository,
                            ActionWorkspaceActivationService activationService,
                            ActionRunRepository runRepository,
                            ActionRunDismissalRepository runDismissalRepository,
                            ActionRunLogEventRepository logEventRepository,
                            ActionRunPageResultRepository pageResultRepository,
                            ActionTrainingInputRepository trainingInputRepository,
                            DatasetRepository datasetRepository,
                            ProjectRepository projectRepository,
                            PageRepository pageRepository,
                            PageImageRepository pageImageRepository,
                            PageXmlRepository pageXmlRepository,
                            WorkspaceAccessService workspaceAccessService,
                            GlobalAdminService globalAdminService,
                            ActionDefinitionService definitionService,
                            ActionEndpointAuthService endpointAuthService,
                            @org.springframework.beans.factory.annotation.Qualifier("importTaskExecutor") TaskExecutor importTaskExecutor,
                            @org.springframework.beans.factory.annotation.Qualifier("actionResultTaskScheduler") TaskScheduler actionResultTaskScheduler,
                            HierarchicalFileStorageService fileStorageService,
                            ThumbnailService thumbnailService,
                            WorkspaceQuotaGuardService workspaceQuotaGuardService,
                            WorkspaceQuotaRefreshService workspaceQuotaRefreshService,
                            PageXmlValidationService pageXmlValidationService,
                            PageXmlCanonicalizationService pageXmlCanonicalizationService,
                            PageXmlVersionService pageXmlVersionService,
                            PageFilterIndexService pageFilterIndexService,
                            PageIndexStatusTracker pageIndexStatusTracker,
                            SearchLexiconRebuildScheduler lexiconRebuildScheduler,
                            AnnotationReadCache annotationReadCache,
                            AnnotationProcessingService annotationProcessingService,
                            PageXmlToAnnotationParser pageXmlToAnnotationParser,
                            PageOrderService pageOrderService,
                            ActionAuditService actionAuditService,
                            ActionProperties actionProperties,
                            ActionRunPayloadService payloadService,
                            ActionRunReportService reportService,
                            ActionRunResponseMapper responseMapper,
                            ActionResultPageMergeService resultPageMergeService,
                            ActionRealtimePublisher realtimePublisher,
                            ActionOutputService actionOutputService,
                            ActionTrainingSnapshotService trainingSnapshotService,
                            JobRealtimePublisher jobRealtimePublisher,
                            ActionMetrics metrics,
                            TransactionTemplate transactionTemplate, ImageTypeService imageTypes,
                            LinkedDatasetItemSync linkedDatasetItemSync) {
        this.imageTypes = imageTypes;
        this.definitionRepository = definitionRepository;
        this.assignmentRepository = assignmentRepository;
        this.availabilityRepository = availabilityRepository;
        this.activationService = activationService;
        this.runRepository = runRepository;
        this.runDismissalRepository = runDismissalRepository;
        this.logEventRepository = logEventRepository;
        this.pageResultRepository = pageResultRepository;
        this.trainingInputRepository = trainingInputRepository;
        this.datasetRepository = datasetRepository;
        this.projectRepository = projectRepository;
        this.pageRepository = pageRepository;
        this.pageImageRepository = pageImageRepository;
        this.pageXmlRepository = pageXmlRepository;
        this.workspaceAccessService = workspaceAccessService;
        this.globalAdminService = globalAdminService;
        this.definitionService = definitionService;
        this.endpointAuthService = endpointAuthService;
        this.importTaskExecutor = importTaskExecutor;
        this.actionResultTaskScheduler = actionResultTaskScheduler;
        this.fileStorageService = fileStorageService;
        this.thumbnailService = thumbnailService;
        this.workspaceQuotaGuardService = workspaceQuotaGuardService;
        this.workspaceQuotaRefreshService = workspaceQuotaRefreshService;
        this.pageXmlValidationService = pageXmlValidationService;
        this.pageXmlCanonicalizationService = pageXmlCanonicalizationService;
        this.pageXmlVersionService = pageXmlVersionService;
        this.pageFilterIndexService = pageFilterIndexService;
        this.pageIndexStatusTracker = pageIndexStatusTracker;
        this.lexiconRebuildScheduler = lexiconRebuildScheduler;
        this.annotationReadCache = annotationReadCache;
        this.annotationProcessingService = annotationProcessingService;
        this.pageXmlToAnnotationParser = pageXmlToAnnotationParser;
        this.pageOrderService = pageOrderService;
        this.actionAuditService = actionAuditService;
        this.actionProperties = actionProperties;
        this.payloadService = payloadService;
        this.reportService = reportService;
        this.responseMapper = responseMapper;
        this.resultPageMergeService = resultPageMergeService;
        this.realtimePublisher = realtimePublisher;
        this.actionOutputService = actionOutputService;
        this.trainingSnapshotService = trainingSnapshotService;
        this.jobRealtimePublisher = jobRealtimePublisher;
        this.metrics = metrics;
        this.transactionTemplate = transactionTemplate;
        this.linkedDatasetItemSync = linkedDatasetItemSync;
        this.resultImportTransactionTemplate = new TransactionTemplate(Objects.requireNonNull(
                transactionTemplate.getTransactionManager(), "Transaction manager is required"));
        this.resultImportTransactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Transactional(readOnly = true)
    public List<ActionDto.DefinitionResponse> listAvailableDefinitions(String workspaceId, String userId) {
        workspaceAccessService.requireManageProjectsAccess(workspaceId, userId);
        LinkedHashMap<String, ActionProcessorDefinition> available = new LinkedHashMap<>();
        definitionRepository.findByEnabledTrueAndGlobalAvailableTrueOrderByNameAsc()
                .forEach(definition -> available.put(definition.getId(), definition));
        availabilityRepository.findByWorkspaceIdAndEnabledTrueOrderByCreatedAsc(workspaceId).stream()
                .map(availability -> availability.getProcessorDefinition())
                .filter(ActionProcessorDefinition::isEnabled)
                .filter(definition -> !definition.isGlobalAvailable())
                .forEach(definition -> available.putIfAbsent(definition.getId(), definition));
        return available.values().stream()
                .sorted(Comparator.comparing(ActionProcessorDefinition::getName, String.CASE_INSENSITIVE_ORDER))
                .map(definition -> definitionService.toDefinitionResponse(definition, workspaceId))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ActionDto.AssignmentResponse> listAssignments(String workspaceId, String projectId, String userId) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        List<ActionProcessorAssignment> assignments = projectId == null || projectId.isBlank()
                ? assignmentRepository.findByWorkspaceIdAndProjectIdIsNullOrderByCreatedAsc(workspaceId)
                : assignmentRepository.findByWorkspaceIdAndProjectIdOrderByCreatedAsc(workspaceId, projectId);
        Map<String, ExecuteRole> overrides = activationService.executeRoleOverrides(workspaceId);
        return assignments.stream().map(assignment -> toAssignmentResponse(assignment, overrides)).toList();
    }

    @Transactional(readOnly = true)
    public List<ActionDto.AssignmentResponse> listAssignments(String workspaceId, String projectId,
                                                              boolean allScopes, String userId) {
        if (!allScopes) return listAssignments(workspaceId, projectId, userId);
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        if (projectId != null) {
            throw new IllegalArgumentException("allScopes cannot be combined with projectId");
        }
        Map<String, ExecuteRole> overrides = activationService.executeRoleOverrides(workspaceId);
        return assignmentRepository.findByWorkspaceIdOrderByCreatedAsc(workspaceId).stream()
                .map(assignment -> toAssignmentResponse(assignment, overrides)).toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public List<ActionDto.AssignmentResponse> updateActivation(String workspaceId, String definitionId,
                                                               ActionDto.ActivationRequest request, String userId) {
        workspaceAccessService.requireManageProjectsAccess(workspaceId, userId);
        if (request.scope() == null || request.projectIds() == null || request.enabled() == null) {
            throw new IllegalArgumentException("Scope, projectIds and enabled are required");
        }
        if (request.projectIds().stream().anyMatch(id -> id == null || id.isBlank())) {
            throw new IllegalArgumentException("Project IDs must not be blank");
        }
        List<String> projectIds = request.projectIds().stream().distinct().toList();
        if (request.scope() == ActionDto.ActivationScope.WORKSPACE && !projectIds.isEmpty()) {
            throw new IllegalArgumentException("Workspace scope cannot include project IDs");
        }
        if (request.scope() == ActionDto.ActivationScope.PROJECTS && projectIds.isEmpty()) {
            throw new IllegalArgumentException("Select at least one project");
        }
        ActionProcessorDefinition definition = definitionRepository.findByIdForUpdate(definitionId)
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        activationService.requireAssignable(definition, workspaceId, null);
        for (String projectId : projectIds) {
            requireProject(workspaceId, projectId);
            activationService.requireAssignable(definition, workspaceId, projectId);
        }
        List<ActionProcessorAssignment> existing = assignmentRepository.findByWorkspaceIdOrderByCreatedAsc(workspaceId)
                .stream().filter(a -> a.getProcessorDefinition().getId().equals(definitionId)).toList();
        List<String> targets = request.scope() == ActionDto.ActivationScope.WORKSPACE
                ? java.util.Collections.singletonList(null) : projectIds;
        assignmentRepository.deleteAll(existing.stream().filter(a -> !targets.contains(a.getProjectId())).toList());
        List<ActionProcessorAssignment> result = new ArrayList<>();
        for (String projectId : targets) {
            ActionProcessorAssignment assignment = existing.stream()
                    .filter(a -> java.util.Objects.equals(a.getProjectId(), projectId)).findFirst()
                    .orElseGet(ActionProcessorAssignment::new);
            assignment.setProcessorDefinition(definition);
            assignment.setWorkspaceId(workspaceId);
            assignment.setProjectId(projectId);
            assignment.setEnabled(request.enabled());
            if (assignment.getCreatedByUserId() == null) assignment.setCreatedByUserId(userId);
            result.add(assignmentRepository.save(assignment));
        }
        actionAuditService.record("ACTION_ACTIVATION_UPDATE", "SUCCESS", userId, definitionId, null,
                workspaceId, null, Map.of("scope", request.scope().name(), "projectIds", projectIds,
                        "enabled", request.enabled()));
        Map<String, ExecuteRole> overrides = activationService.executeRoleOverrides(workspaceId);
        return result.stream().map(assignment -> toAssignmentResponse(assignment, overrides)).toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public List<ActionDto.AssignmentResponse> updateActivations(String workspaceId,
                                                                ActionDto.BatchActivationRequest request, String userId) {
        if (request.processorDefinitionIds() == null || request.processorDefinitionIds().isEmpty()) {
            throw new IllegalArgumentException("Select at least one Action");
        }
        if (request.processorDefinitionIds().stream().anyMatch(id -> id == null || id.isBlank())) {
            throw new IllegalArgumentException("Action IDs must not be blank");
        }
        List<ActionDto.AssignmentResponse> result = new ArrayList<>();
        for (String definitionId : request.processorDefinitionIds().stream().distinct().sorted().toList()) {
            result.addAll(updateActivation(workspaceId, definitionId, request.activation(), userId));
        }
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public List<ActionDto.AssignmentResponse> updateExecuteRole(String workspaceId, String definitionId,
                                                                ActionDto.ExecuteRoleRequest request, String userId) {
        workspaceAccessService.requireManageProjectsAccess(workspaceId, userId);
        ActionProcessorDefinition definition = definitionRepository.findByIdForUpdate(definitionId)
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        if (definition.isWorkflow()) {
            throw new IllegalArgumentException("Workflows follow the strictest role of their steps");
        }
        List<ActionProcessorAssignment> assignments = assignmentRepository.findByWorkspaceIdOrderByCreatedAsc(workspaceId)
                .stream().filter(assignment -> assignment.getProcessorDefinition().getId().equals(definitionId)).toList();
        if (assignments.isEmpty()) {
            throw new IllegalArgumentException("Add the Action to this workspace before changing who can run it");
        }
        activationService.setExecuteRoleOverride(definitionId, workspaceId, request.executeRole(), userId);
        actionAuditService.record("ACTION_EXECUTE_ROLE_UPDATE", "SUCCESS", userId, definitionId, null,
                workspaceId, null, Map.of("executeRole", request.executeRole() == null ? "DEFAULT" : request.executeRole().name()));
        Map<String, ExecuteRole> overrides = activationService.executeRoleOverrides(workspaceId);
        return assignments.stream().map(assignment -> toAssignmentResponse(assignment, overrides)).toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public void removeActivation(String workspaceId, String definitionId, String userId) {
        workspaceAccessService.requireManageProjectsAccess(workspaceId, userId);
        definitionRepository.findByIdForUpdate(definitionId)
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        List<ActionProcessorAssignment> assignments = assignmentRepository.findByWorkspaceIdOrderByCreatedAsc(workspaceId)
                .stream().filter(assignment -> assignment.getProcessorDefinition().getId().equals(definitionId)).toList();
        assignmentRepository.deleteAll(assignments);
        activationService.setExecuteRoleOverride(definitionId, workspaceId, null, userId);
        actionAuditService.record("ACTION_ACTIVATION_DELETE", "SUCCESS", userId, definitionId, null,
                workspaceId, null, Map.of("assignmentCount", assignments.size()));
    }

    public ActionDto.AssignmentResponse assignProcessor(String workspaceId, ActionDto.AssignmentRequest request, String userId) {
        workspaceAccessService.requireManageProjectsAccess(workspaceId, userId);
        String projectId = normalizeOptional(request.projectId());
        if (projectId != null) {
            requireProject(workspaceId, projectId);
        }

        ActionProcessorDefinition definition = definitionRepository.findByIdForUpdate(request.processorDefinitionId())
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        activationService.requireAssignable(definition, workspaceId, projectId);
        ActionProcessorAssignment assignment = projectId == null
                ? assignmentRepository.findWorkspaceAssignment(definition.getId(), workspaceId).orElseGet(ActionProcessorAssignment::new)
                : assignmentRepository.findByProcessorDefinitionIdAndWorkspaceIdAndProjectId(definition.getId(), workspaceId, projectId)
                .orElseGet(ActionProcessorAssignment::new);
        assignment.setProcessorDefinition(definition);
        assignment.setWorkspaceId(workspaceId);
        assignment.setProjectId(projectId);
        assignment.setEnabled(request.enabled() == null || request.enabled());
        if (assignment.getCreatedByUserId() == null) {
            assignment.setCreatedByUserId(userId);
        }
        ActionProcessorAssignment saved = assignmentRepository.save(assignment);
        actionAuditService.record("ACTION_ASSIGNMENT_CREATE", "SUCCESS", userId, definition.getId(), null,
                workspaceId, projectId, Map.of("enabled", saved.isEnabled()));
        return toAssignmentResponse(saved);
    }

    public void unassignProcessor(String workspaceId, String assignmentId, String userId) {
        workspaceAccessService.requireManageProjectsAccess(workspaceId, userId);
        ActionProcessorAssignment assignment = assignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new IllegalArgumentException("Action processor assignment not found"));
        if (!workspaceId.equals(assignment.getWorkspaceId())) {
            throw new IllegalArgumentException("Action processor assignment not found");
        }
        String definitionId = assignment.getProcessorDefinition().getId();
        definitionRepository.findByIdForUpdate(definitionId).orElseThrow();
        String projectId = assignment.getProjectId();
        assignmentRepository.delete(assignment);
        actionAuditService.record("ACTION_ASSIGNMENT_DELETE", "SUCCESS", userId, definitionId, null,
                workspaceId, projectId, Map.of());
    }

    @Transactional(readOnly = true)
    public List<ActionDto.ExecutableProcessorResponse> listExecutableProcessors(String workspaceId, String projectId, String userId) {
        return listExecutableProcessors(workspaceId, projectId, userId, null);
    }

    @Transactional(readOnly = true)
    public List<ActionDto.ExecutableProcessorResponse> listExecutableProcessors(String workspaceId, String projectId, String userId, ActionTarget target) {
        Project project = requireProject(workspaceId, projectId);
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        LinkedHashMap<String, ActionDto.ExecutableProcessorResponse> executable = new LinkedHashMap<>();
        assignmentRepository.findExecutableAssignments(workspaceId, projectId).stream()
                .filter(assignment -> isProjectKind(assignment.getProcessorDefinition()))
                .filter(assignment -> target == null || definitionService.readTargetTypes(assignment.getProcessorDefinition()).contains(target))
                .filter(assignment -> activationService.isEligible(assignment.getProcessorDefinition(), workspaceId))
                .sorted(Comparator.comparing((ActionProcessorAssignment assignment) -> projectId.equals(assignment.getProjectId()) ? 1 : 0)
                        .thenComparing(ActionProcessorAssignment::getCreated))
                .forEach(assignment -> executable.put(assignment.getProcessorDefinition().getId(),
                        toExecutableResponse(assignment, assignment.getProcessorDefinition(), workspaceId, project, userId)));
        return executable.values().stream()
                .sorted(Comparator.comparing(response -> response.processor().name(), String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    @Transactional(readOnly = true)
    public ActionDto.ExecutableProcessorResponse workflowProcessor(String workspaceId, String projectId,
                                                                    String workflowId, String definitionId, String userId) {
        // Report a missing role as a blocked step instead of failing, so callers can say which step needs whom.
        // Starting the workflow still rejects blocked steps.
        var definition = requireWorkflowProcessor(workspaceId, projectId, workflowId, definitionId, userId, false);
        return toExecutableResponse(null, definition, workspaceId, requireProject(workspaceId, projectId), userId);
    }

    @Transactional(readOnly = true)
    public ActionDto.ParameterValuesResponse discoverWorkflowParameterValues(String workspaceId, String projectId,
                                                                              String workflowId, String definitionId, String userId) {
        return definitionService.discoverParameterValues(requireWorkflowProcessor(workspaceId, projectId, workflowId, definitionId, userId, true));
    }

    private ActionProcessorDefinition requireWorkflowProcessor(String workspaceId, String projectId, String workflowId,
                                                                String definitionId, String userId, boolean enforceExecuteAccess) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        requireProject(workspaceId, projectId);
        var workflow = definitionRepository.findByWorkflow_Id(workflowId)
                .orElseThrow(() -> new IllegalArgumentException("Workflow not found"));
        activationService.requireActivated(workflow, workspaceId, projectId);
        if (payloadService.readObjectList(workflow.getWorkflow().getStepsJson()).stream()
                .noneMatch(step -> definitionId.equals(step.get("processorDefinitionId"))))
            throw new SecurityException("Processor does not belong to this workflow");
        var definition = requireDefinition(definitionId);
        if (definition.isWorkflow() || definition.getActionKind() != ActionProcessorDefinition.ActionKind.PROCESSING)
            throw new IllegalArgumentException("Invalid workflow processor");
        activationService.requireAssignable(definition, workspaceId, projectId);
        if (enforceExecuteAccess) requireExecuteAccess(definition, workspaceId, userId);
        return definition;
    }

    @Transactional(readOnly = true)
    public List<ActionDto.DefinitionResponse> listTrainingProcessors(String workspaceId, String userId) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        return activationService.listActivatedDefinitions(workspaceId, null).stream()
                .filter(definition -> definition.getActionKind() == ActionProcessorDefinition.ActionKind.TRAINING)
                .filter(definition -> canExecute(definition, workspaceId, userId))
                .sorted(Comparator.comparing(ActionProcessorDefinition::getName, String.CASE_INSENSITIVE_ORDER))
                .map(definition -> definitionService.toDefinitionResponse(definition, workspaceId))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ActionDto.DefinitionResponse> listEvaluationProcessors(String workspaceId, String userId) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        return activationService.listActivatedDefinitions(workspaceId, null).stream()
                .filter(definition -> definition.getActionKind() == ActionProcessorDefinition.ActionKind.EVALUATION)
                .filter(definition -> canExecute(definition, workspaceId, userId))
                .sorted(Comparator.comparing(ActionProcessorDefinition::getName, String.CASE_INSENSITIVE_ORDER))
                .map(definition -> definitionService.toDefinitionResponse(definition, workspaceId))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ActionDto.DefinitionResponse> listInferenceProcessors(String workspaceId, String userId) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        return activationService.listActivatedDefinitions(workspaceId, null).stream()
                .filter(definition -> definition.getActionKind() == ActionProcessorDefinition.ActionKind.PROCESSING)
                .filter(definition -> !definition.isWorkflow())
                .filter(definition -> canExecute(definition, workspaceId, userId))
                .sorted(Comparator.comparing(ActionProcessorDefinition::getName, String.CASE_INSENSITIVE_ORDER))
                .map(definition -> definitionService.toDefinitionResponse(definition, workspaceId))
                .toList();
    }

    @Transactional(readOnly = true)
    public ActionDto.ParameterValuesResponse discoverTrainingParameterValues(String workspaceId,
                                                                              String definitionId,
                                                                              String userId) {
        ActionProcessorDefinition definition = requireTrainingDefinition(workspaceId, definitionId);
        requireExecuteAccess(definition, workspaceId, userId);
        return definitionService.discoverParameterValues(definition);
    }

    @Transactional(readOnly = true)
    public ActionDto.ParameterValuesResponse discoverEvaluationParameterValues(String workspaceId,
                                                                                String definitionId,
                                                                                String userId) {
        ActionProcessorDefinition definition = requireEvaluationDefinition(workspaceId, definitionId);
        requireExecuteAccess(definition, workspaceId, userId);
        return definitionService.discoverParameterValues(definition);
    }

    @Transactional(readOnly = true)
    public ActionDto.TrainingInputResponse listTrainingInputs(String workspaceId, String datasetId, String userId) {
        return trainingSnapshotService.listInputs(workspaceId, datasetId, userId);
    }

    @Transactional(readOnly = true)
    public ActionDto.TrainingInputResponse listIntegrationInputs(String workspaceId, String datasetId, String userId) {
        return trainingSnapshotService.listInputs(workspaceId, datasetId, userId);
    }

    @Transactional(readOnly = true)
    public ActionDto.TrainingInputResponse listEvaluationInputs(String workspaceId, String datasetId, String userId) {
        return trainingSnapshotService.listEvaluationInputs(workspaceId, datasetId, userId);
    }

    @Transactional(rollbackFor = Exception.class)
    public ActionDto.StartRunResponse startIntegrationRun(String workspaceId,
                                                       String datasetId,
                                                       ActionDto.StartTrainingRunRequest request,
                                                       String userId,
                                                       String publicApiBaseUrl) throws IOException {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        Dataset dataset = datasetRepository.findByIdAndWorkspaceId(datasetId, workspaceId)
                .orElseThrow(() -> new IllegalArgumentException("Dataset not found"));
        definitionRepository.findByIdForUpdate(request.processorDefinitionId())
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        ActionProcessorDefinition definition = requireIntegrationDefinition(workspaceId, request.processorDefinitionId());
        requireExecuteAccess(definition, workspaceId, userId);
        ConcurrencyDecision concurrency = evaluateConcurrency(definition, workspaceId, null);
        boolean dispatchImmediately = concurrency.available();
        if (!dispatchImmediately && !Boolean.TRUE.equals(request.enqueueIfBusy())) {
            throw new ActionConcurrencyLimitException(concurrency.message());
        }

        ActionRun run = new ActionRun();
        run.setKind(ActionRun.Kind.INTEGRATION);
        run.setProcessorDefinition(definition);
        run.setWorkspaceId(workspaceId);
        run.setDatasetId(dataset.getId());
        run.setDatasetLabel(dataset.getDisplayName());
        run.setCreatedByUserId(userId);
        run.setStatus(dispatchImmediately ? Status.PENDING : Status.QUEUED);
        run.setStatusMessage(dispatchImmediately ? "Freezing integration inputs" : "Freezing integration inputs before queueing");
        run.setLockMode(LockMode.NONE);
        run.setPageIdsJson("[]");
        run.setParametersJson(payloadService.writeJson(resolveRunParameters(definition, request.parameters(), null)));
        run.setPublicApiBaseUrl(publicApiBaseUrl);
        String rawSecret = issueRunSecret(run);
        run = runRepository.save(run);

        ActionDto.InputRequirements requirements = resolvedInputRequirements(definitionService.readInputRequirements(definition), ActionTarget.PAGE);
        run.setInputRequirementsJson(payloadService.writeJson(requirements));
        trainingSnapshotService.createDatasetIntegrationSnapshot(run, dataset, request, requirements);
        run.setStatusMessage(dispatchImmediately ? "Created" : "Queued; waiting for an available slot");
        ActionRun saved = runRepository.save(run);
        actionAuditService.record("ACTION_INTEGRATION_RUN_START", "SUCCESS", userId, definition.getId(), saved.getId(),
                workspaceId, null, Map.of("datasetId", datasetId, "inputCount", saved.getInputCount(), "queued", !dispatchImmediately));
        publishActionRunUpdatedAfterCommit(saved);
        if (dispatchImmediately) {
            dispatchAfterCommit(saved.getId(), rawSecret, publicApiBaseUrl);
        } else {
            dispatchQueuedRunsAfterCommit();
        }
        return new ActionDto.StartRunResponse(responseMapper.toRunResponse(saved, null, userId));
    }

    public ActionDto.StartRunResponse startTrainingRun(String workspaceId,
                                                       String datasetId,
                                                       ActionDto.StartTrainingRunRequest request,
                                                       String userId,
                                                       String publicApiBaseUrl) throws IOException {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        Dataset dataset = datasetRepository.findByIdAndWorkspaceId(datasetId, workspaceId)
                .orElseThrow(() -> new IllegalArgumentException("Dataset not found"));
        definitionRepository.findByIdForUpdate(request.processorDefinitionId())
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        ActionProcessorDefinition definition = requireTrainingDefinition(workspaceId, request.processorDefinitionId());
        requireExecuteAccess(definition, workspaceId, userId);
        ConcurrencyDecision concurrency = evaluateConcurrency(definition, workspaceId, null);
        boolean dispatchImmediately = concurrency.available();
        if (!dispatchImmediately && !Boolean.TRUE.equals(request.enqueueIfBusy())) {
            throw new ActionConcurrencyLimitException(concurrency.message());
        }

        ActionRun run = new ActionRun();
        run.setKind(ActionRun.Kind.TRAINING);
        run.setProcessorDefinition(definition);
        run.setWorkspaceId(workspaceId);
        run.setDatasetId(dataset.getId());
        run.setDatasetLabel(dataset.getDisplayName());
        run.setCreatedByUserId(userId);
        run.setStatus(dispatchImmediately ? Status.PENDING : Status.QUEUED);
        run.setStatusMessage(dispatchImmediately ? "Freezing training inputs" : "Freezing training inputs before queueing");
        run.setLockMode(LockMode.NONE);
        run.setPageIdsJson("[]");
        run.setParametersJson(payloadService.writeJson(resolveRunParameters(definition, request.parameters(), null)));
        run.setPublicApiBaseUrl(publicApiBaseUrl);
        run.setInputRequirementsJson(payloadService.writeJson(resolvedInputRequirements(
                definitionService.readInputRequirements(definition), ActionTarget.PAGE)));
        String rawSecret = issueRunSecret(run);
        run = runRepository.save(run);

        ActionTrainingSnapshotService.SnapshotResult snapshot = trainingSnapshotService.createSnapshot(
                workspaceId, dataset, run, request, definitionService.readTrainingSplitRequirements(definition),
                definitionService.readInputRequirements(definition).images());
        run.setInputCount(snapshot.inputCount());
        run.setSplitCountsJson(payloadService.writeJson(snapshot.splitCounts()));
        run.setStatusMessage(dispatchImmediately ? "Created" : "Queued; waiting for an available slot");
        ActionRun saved = runRepository.save(run);
        actionAuditService.record("ACTION_TRAINING_RUN_START", "SUCCESS", userId, definition.getId(), saved.getId(),
                workspaceId, null, Map.of("datasetId", datasetId, "inputCount", saved.getInputCount(), "queued", !dispatchImmediately));
        publishActionRunUpdatedAfterCommit(saved);
        if (dispatchImmediately) {
            dispatchAfterCommit(saved.getId(), rawSecret, publicApiBaseUrl);
        } else {
            dispatchQueuedRunsAfterCommit();
        }
        return new ActionDto.StartRunResponse(responseMapper.toRunResponse(saved, null, userId));
    }

    public ActionDto.StartRunResponse startEvaluationRun(String workspaceId,
                                                         String datasetId,
                                                         ActionDto.StartEvaluationRunRequest request,
                                                         String userId,
                                                         String publicApiBaseUrl) throws IOException {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        Dataset dataset = datasetRepository.findByIdAndWorkspaceId(datasetId, workspaceId)
                .orElseThrow(() -> new IllegalArgumentException("Dataset not found"));
        definitionRepository.findByIdForUpdate(request.processorDefinitionId())
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        ActionProcessorDefinition definition = requireEvaluationDefinition(workspaceId, request.processorDefinitionId());
        requireExecuteAccess(definition, workspaceId, userId);
        ConcurrencyDecision concurrency = evaluateConcurrency(definition, workspaceId, null);
        boolean dispatchImmediately = concurrency.available();
        if (!dispatchImmediately && !Boolean.TRUE.equals(request.enqueueIfBusy())) {
            throw new ActionConcurrencyLimitException(concurrency.message());
        }
        ActionRun run = new ActionRun();
        run.setKind(ActionRun.Kind.EVALUATION);
        run.setEvaluationOutputMode(definitionService.readEvaluationDefinition(definition).outputMode());
        run.setProcessorDefinition(definition);
        run.setWorkspaceId(workspaceId);
        run.setDatasetId(dataset.getId());
        run.setDatasetLabel(dataset.getDisplayName());
        run.setCreatedByUserId(userId);
        run.setStatus(dispatchImmediately ? Status.PENDING : Status.QUEUED);
        run.setStatusMessage(dispatchImmediately ? "Freezing evaluation inputs" : "Freezing evaluation inputs before queueing");
        run.setLockMode(LockMode.NONE);
        run.setPageIdsJson("[]");
        run.setParametersJson(payloadService.writeJson(resolveRunParameters(definition, request.parameters(), null)));
        run.setPublicApiBaseUrl(publicApiBaseUrl);
        run.setInputRequirementsJson(payloadService.writeJson(resolvedInputRequirements(
                definitionService.readInputRequirements(definition), ActionTarget.PAGE)));
        String rawSecret = issueRunSecret(run);
        run = runRepository.save(run);
        actionOutputService.createEvaluationDraft(run, dataset);
        ActionTrainingSnapshotService.SnapshotResult snapshot = trainingSnapshotService.createEvaluationSnapshot(
                workspaceId, dataset, run, request, definitionService.readEvaluationDefinition(definition).splits(),
                definitionService.readInputRequirements(definition).images());
        run.setInputCount(snapshot.inputCount());
        run.setSplitCountsJson(payloadService.writeJson(snapshot.splitCounts()));
        run.setStatusMessage(dispatchImmediately ? "Created" : "Queued; waiting for an available slot");
        ActionRun saved = runRepository.save(run);
        actionAuditService.record("ACTION_EVALUATION_RUN_START", "SUCCESS", userId, definition.getId(), saved.getId(),
                workspaceId, null, Map.of("datasetId", datasetId, "inputCount", saved.getInputCount(), "queued", !dispatchImmediately));
        publishActionRunUpdatedAfterCommit(saved);
        if (dispatchImmediately) {
            dispatchAfterCommit(saved.getId(), rawSecret, publicApiBaseUrl);
        } else {
            dispatchQueuedRunsAfterCommit();
        }
        return new ActionDto.StartRunResponse(responseMapper.toRunResponse(saved, null, userId));
    }

    @Transactional(readOnly = true)
    public ActionDto.RunImpactResponse previewRunImpact(String workspaceId, String projectId,
                                                        ActionDto.StartRunRequest request, String userId) {
        ActionProcessorDefinition definition = requireImpactDefinition(workspaceId, projectId,
                request.processorDefinitionId(), userId);
        return previewStepImpact(workspaceId, projectId, request, definition, userId);
    }

    @Transactional(readOnly = true)
    public ActionDto.RunImpactResponse previewWorkflowStepImpact(String workspaceId, String projectId, String workflowId,
                                                                  ActionDto.StartRunRequest request, String userId) {
        var definition = requireWorkflowProcessor(workspaceId, projectId, workflowId, request.processorDefinitionId(), userId, true);
        return previewStepImpact(workspaceId, projectId, request, definition, userId);
    }

    private ActionDto.RunImpactResponse previewStepImpact(String workspaceId, String projectId,
                                                           ActionDto.StartRunRequest request, ActionProcessorDefinition definition,
                                                           String userId) {
        requireProject(workspaceId, projectId);
        ActionDto.TargetSelection selection = normalizeTargetSelection(request, projectId, true);
        requireTargetSupported(definition, selection.type());
        requireImageTypeInputEnabled(definition, selection.type(), request.imageTypes());
        Map<String, Object> parameters = resolveRunParameters(definition, request.parameters(), request.imageVariantSelection(), request.imageTypes());
        List<Page> pages = resolveRunPages(projectId, selection.pages().stream()
                .map(ActionDto.TargetSelectionPage::pageId).toList());
        return buildRunImpact(definition, selection, pages, parameters,
                workspaceAccessService.canReviewPages(workspaceId, userId));
    }

    @Transactional(readOnly = true)
    public ActionDto.RunImpactResponse previewRetryImpact(String workspaceId, String projectId,
                                                          String runId, String userId) {
        requireProject(workspaceId, projectId);
        ActionRun source = requireRun(workspaceId, projectId, runId);
        if (source.getKind() == ActionRun.Kind.INTEGRATION) {
            throw new IllegalArgumentException("Integration runs cannot be retried");
        }
        if (source.getStatus() != Status.FAILED && source.getStatus() != Status.CANCELLED && source.getStatus() != Status.COMPLETED_WITH_ISSUES) {
            throw new IllegalStateException("Only failed, cancelled, or completed-with-issues Action runs can be retried");
        }
        ActionProcessorDefinition definition = requireImpactDefinition(workspaceId, projectId,
                source.getProcessorDefinition().getId(), userId);
        List<String> retryPageIds = reportService.retryablePageIds(source);
        if (retryPageIds.isEmpty()) throw new IllegalArgumentException("No failed or unfinished pages to retry");
        List<Page> retryPages = resolveRunPages(projectId, retryPageIds);
        ActionDto.TargetSelection selection = restrictTargetSelection(payloadService.readTargetSelection(source), retryPages);
        requireTargetSupported(definition, selection.type());
        Map<String, Object> parameters = payloadService.readObjectMap(source.getParametersJson());
        definitionService.validateAllowedParameterValues(definition, parameters);
        List<Page> pages = retryPages;
        validateTargetSelection(projectId, selection.type(), selection.pages(), true);
        return buildRunImpact(definition, selection, pages, parameters,
                workspaceAccessService.canReviewPages(workspaceId, userId));
    }

    private ActionProcessorDefinition requireImpactDefinition(String workspaceId, String projectId,
                                                               String definitionId, String userId) {
        ActionProcessorDefinition definition = definitionRepository.findById(definitionId)
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        if (definition.isWorkflow()) throw new IllegalArgumentException("Review workflows through the workflow run endpoint");
        if (!definition.isEnabled()) throw new IllegalArgumentException("Action processor is disabled");
        if (!isProjectKind(definition)) {
            throw new IllegalArgumentException("This Action cannot run on project pages");
        }
        requireAssigned(workspaceId, projectId, definitionId);
        requireExecuteAccess(definition, workspaceId, userId);
        return definition;
    }

    private ActionDto.RunImpactResponse buildRunImpact(ActionProcessorDefinition definition,
                                                       ActionDto.TargetSelection selection, List<Page> pages,
                                                       Map<String, Object> parameters,
                                                       boolean canReviewPages) {
        Set<String> eligible = new LinkedHashSet<>(eligibleProcessorPageIds(pages.stream().map(Page::getId).toList(),
                definition, selection.type(), payloadService.readImageVariantSelection(parameters), effectiveInputRequirements(definition, parameters)));
        Map<String, PageXml> xmlByPage = pageXmlRepository.findByPage_IdIn(pages.stream().map(Page::getId).toList())
                .stream().collect(Collectors.toMap(xml -> xml.getPage().getId(), xml -> xml));
        // Scoped import requires existing PAGE XML even when YAML makes XML input optional.
        if (selection.type() != ActionTarget.PAGE) {
            eligible.removeIf(id -> !xmlByPage.containsKey(id) || xmlByPage.get(id).getSchema() != XmlSchema.PAGE_XML);
        }
        Map<String, ActionDto.TargetSelectionPage> targets = selection.pages().stream()
                .collect(Collectors.toMap(ActionDto.TargetSelectionPage::pageId, page -> page));
        Map<ActionTarget, List<ActionDto.AnnotationLevel>> declarations = definition.isOutputsXml()
                ? definitionService.readOverwriteDeclarations(definition) : Map.of();
        ActionDto.InputRequirements requirements = effectiveInputRequirements(definition, parameters);
        List<ActionDto.ImpactPage> impacts = new ArrayList<>();
        List<ActionDto.SkippedImpactPage> skipped = new ArrayList<>();
        for (Page page : pages) {
            if (definition.getActionKind() == ActionProcessorDefinition.ActionKind.PROCESSING && page.isLockedFor(canReviewPages)) {
                skipped.add(new ActionDto.SkippedImpactPage(page.getId(), page.getName(), actionPageLockReason(page, canReviewPages)));
                continue;
            }
            if (!eligible.contains(page.getId())) {
                boolean missingXml = requirements.xml().required(selection.type())
                        && !xmlByPage.containsKey(page.getId());
                boolean missingScopedXml = selection.type() != ActionTarget.PAGE
                        && (!xmlByPage.containsKey(page.getId()) || xmlByPage.get(page.getId()).getSchema() != XmlSchema.PAGE_XML);
                skipped.add(new ActionDto.SkippedImpactPage(page.getId(), page.getName(), missingScopedXml
                        ? "Required PAGE XML for the selected target is missing" : missingXml
                        ? "Required XML input is missing" : "Required image input or selected image variant is missing" + (requirements.images().imageTypes().isEmpty() ? "" : "; accepted types: " + requirements.images().imageTypes())));
                continue;
            }
            List<ActionDto.AnnotationLevel> levels = List.of();
            ActionDto.WarningPrecision precision = ActionDto.WarningPrecision.DECLARED;
            boolean affected = false;
            PageXml xml = xmlByPage.get(page.getId());
            if (definition.isOutputsXml() && xml != null) {
                List<ActionDto.AnnotationLevel> declared = declarations.get(selection.type());
                if (declared == null) {
                    precision = ActionDto.WarningPrecision.UNKNOWN;
                    affected = true;
                } else if (!declared.isEmpty()) {
                    try {
                        PageDto annotation = annotationProcessingService.parseXmlToAnnotation(xml.getId());
                        levels = ActionAnnotationImpact.affectedLevels(annotation, selection.type(), targets.get(page.getId()), declared);
                        affected = !levels.isEmpty();
                    } catch (IOException | RuntimeException e) {
                        precision = ActionDto.WarningPrecision.UNKNOWN;
                        affected = true;
                        log.debug("Could not inspect annotations for Action impact on page {}", page.getId(), e);
                    }
                }
            }
            impacts.add(new ActionDto.ImpactPage(page.getId(), page.getName(), targets.get(page.getId()), levels, precision, affected));
        }
        return new ActionDto.RunImpactResponse(selection.type(), impacts, skipped);
    }

    public ActionDto.StartRunResponse startRun(String workspaceId,
                                               String projectId,
                                               ActionDto.StartRunRequest request,
                                               String userId,
                                               String publicApiBaseUrl) {
        return startRunInternal(workspaceId, projectId, request, userId, publicApiBaseUrl, null);
    }

    public ActionDto.StartRunResponse startWorkflowStep(de.uniwue.zpd.dachs.larex.backend.entity.ActionWorkflowRun workflowRun,
                                                        ActionDto.StartRunRequest request) {
        var workflow = definitionRepository.findByWorkflowIdForUpdate(workflowRun.getWorkflowId())
                .orElseThrow(() -> new IllegalArgumentException("Workflow no longer exists"));
        activationService.requireActivated(workflow, workflowRun.getWorkspaceId(), workflowRun.getProjectId());
        boolean included = payloadService.readObjectList(workflowRun.getStepsJson()).stream()
                .anyMatch(step -> request.processorDefinitionId().equals(step.get("processorDefinitionId")));
        if (!"RUNNING".equals(workflowRun.getStatus()) || !included) throw new SecurityException("Invalid workflow step");
        return startRunInternal(workflowRun.getWorkspaceId(), workflowRun.getProjectId(), request,
                workflowRun.getCreatedByUserId(), workflowRun.getPublicApiBaseUrl(), workflowRun.getId());
    }

    private ActionDto.StartRunResponse startRunInternal(String workspaceId, String projectId, ActionDto.StartRunRequest request,
                                                         String userId, String publicApiBaseUrl, String workflowRunId) {
        boolean workflowStep = workflowRunId != null;
        ActionProcessorDefinition definition = definitionRepository.findByIdForUpdate(request.processorDefinitionId())
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        if (definition.isWorkflow()) throw new IllegalArgumentException("Start workflows through the workflow run endpoint");
        if (!definition.isEnabled()) {
            throw new IllegalArgumentException("Action processor is disabled");
        }
        if (!isProjectKind(definition)) {
            throw new IllegalArgumentException("This Action must be started from a dataset");
        }
        if (workflowStep) activationService.requireAssignable(definition, workspaceId, projectId);
        else requireAssigned(workspaceId, projectId, definition.getId());
        requireExecuteAccess(definition, workspaceId, userId);

        Project project = requireProjectForUpdate(workspaceId, projectId);
        ActionDto.TargetSelection targetSelection = normalizeTargetSelection(request, projectId);
        requireTargetSupported(definition, targetSelection.type());
        requireImageTypeInputEnabled(definition, targetSelection.type(), request.imageTypes());
        List<Page> pages = resolveRunPagesForUpdate(projectId, targetSelection.pages().stream()
                .map(ActionDto.TargetSelectionPage::pageId)
                .toList());
        Map<String, Object> parameters = resolveRunParameters(
                definition,
                request.parameters(),
                request.imageVariantSelection(), request.imageTypes()
        );
        if (workflowStep) {
            parameters.put(ActionRunPayloadService.REQUIRE_ALL_PAGES_PARAMETER_KEY, true);
            var eligible = eligibleProcessorPageIds(pages.stream().map(Page::getId).toList(), definition,
                    targetSelection.type(), payloadService.readImageVariantSelection(parameters), effectiveInputRequirements(definition, parameters));
            var missing = pages.stream().filter(page -> !eligible.contains(page.getId())).map(Page::getName).toList();
            if (!missing.isEmpty()) throw new IllegalArgumentException("Workflow step " + definition.getName()
                    + " requires image types " + effectiveInputRequirements(definition, parameters).images().imageTypes()
                    + " and its declared inputs for every page; incompatible pages: " + missing);
        }
        pages = processorPages(pages, definition, parameters, targetSelection.type());
        targetSelection = restrictTargetSelection(targetSelection, pages);
        ConcurrencyDecision concurrency = evaluateConcurrency(definition, workspaceId, projectId);
        boolean dispatchImmediately = concurrency.available();
        if (!dispatchImmediately && !Boolean.TRUE.equals(request.enqueueIfBusy())) {
            throw new ActionConcurrencyLimitException(concurrency.message());
        }
        if (dispatchImmediately && definition.getActionKind() == ActionProcessorDefinition.ActionKind.PROCESSING) {
            validateLocks(project, pages, workspaceAccessService.canReviewPages(workspaceId, userId));
        }
        var created = createRun(
                workspaceId,
                projectId,
                project,
                definition,
                pages,
                targetSelection,
                userId,
                publicApiBaseUrl,
                parameters,
                dispatchImmediately ? Status.PENDING : Status.QUEUED,
                dispatchImmediately ? "Created" : "Queued; waiting for an available slot",
                "ACTION_RUN_START",
                Map.of(
                        "targetType", targetSelection.type().name(),
                        "queued", !dispatchImmediately
                ),
                dispatchImmediately
        );
        if (workflowRunId != null) {
            var child = runRepository.findById(created.run().id()).orElseThrow();
            child.setWorkflowRunId(workflowRunId);
            return new ActionDto.StartRunResponse(responseMapper.toRunResponse(child, project.getName(), userId));
        }
        return created;
    }

    @Transactional(readOnly = true)
    public ActionDto.ParameterValuesResponse discoverParameterValues(String workspaceId,
                                                                     String projectId,
                                                                     String definitionId,
                                                                     String userId) {
        ActionProcessorDefinition definition = definitionRepository.findById(definitionId)
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        if (!definition.isEnabled()) {
            throw new IllegalArgumentException("Action processor is disabled");
        }
        if (!isProjectKind(definition)) {
            throw new IllegalArgumentException("This Action requires dataset parameter discovery");
        }
        requireProject(workspaceId, projectId);
        requireAssigned(workspaceId, projectId, definitionId);
        requireExecuteAccess(definition, workspaceId, userId);
        return definitionService.discoverParameterValues(definition);
    }

    private ActionDto.StartRunResponse createRun(String workspaceId,
                                                 String projectId,
                                                 Project project,
                                                 ActionProcessorDefinition definition,
                                                 List<Page> pages,
                                                 ActionDto.TargetSelection targetSelection,
                                                 String userId,
                                                 String publicApiBaseUrl,
                                                 Map<String, Object> parameters,
                                                 Status initialStatus,
                                                 String initialStatusMessage,
                                                 String auditAction,
                                                 Map<String, ?> auditDetails,
                                                 boolean dispatchImmediately) {
        ActionRun run = new ActionRun();
        run.setKind(ActionRun.Kind.valueOf(definition.getActionKind().name()));
        run.setProcessorDefinition(definition);
        run.setWorkspaceId(workspaceId);
        run.setProjectId(projectId);
        run.setCreatedByUserId(userId);
        run.setStatus(initialStatus);
        run.setLockMode(definition.getLockMode());
        run.setPageIdsJson(payloadService.writeJson(pages.stream().map(Page::getId).toList()));
        run.setTargetSelectionJson(payloadService.writeJson(targetSelection));
        run.setParametersJson(payloadService.writeJson(parameters));
        run.setInputRequirementsJson(payloadService.writeJson(resolvedInputRequirements(effectiveInputRequirements(definition, parameters), targetSelection.type())));
        run.setPublicApiBaseUrl(publicApiBaseUrl);
        String rawSecret = issueRunSecret(run);
        run.setStatusMessage(initialStatusMessage);
        run = runRepository.save(run);
        if (run.getKind() == ActionRun.Kind.INTEGRATION) {
            try {
                trainingSnapshotService.createProjectIntegrationSnapshot(run, buildProjectMachineInput(run, publicApiBaseUrl).pages());
            } catch (IOException error) {
                throw new java.io.UncheckedIOException("Could not freeze Integration inputs", error);
            }
        } else {
            actionOutputService.createDraft(run, project);
        }

        if (dispatchImmediately && run.getKind() == ActionRun.Kind.PROCESSING) {
            applyLocks(project, pages, run);
        }
        ActionRun savedRun = runRepository.save(run);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("pageCount", pages.size());
        details.put("targetType", targetSelection.type().name());
        if (auditDetails != null) {
            details.putAll(auditDetails);
        }
        actionAuditService.record(auditAction, "SUCCESS", userId, definition.getId(), savedRun.getId(),
                workspaceId, projectId, details);
        publishActionRunUpdatedAfterCommit(savedRun);
        if (dispatchImmediately) {
            dispatchAfterCommit(savedRun.getId(), rawSecret, publicApiBaseUrl);
        } else {
            dispatchQueuedRunsAfterCommit();
        }
        return new ActionDto.StartRunResponse(responseMapper.toRunResponse(savedRun, project.getName(), userId));
    }

    @Transactional(readOnly = true)
    public List<ActionDto.RunResponse> listRuns(String workspaceId, String projectId, String userId) {
        return listRuns(workspaceId, projectId, userId, DEFAULT_RUN_HISTORY_LIMIT);
    }

    @Transactional(readOnly = true)
    public List<ActionDto.RunResponse> listRuns(String workspaceId, String projectId, String userId, int limit) {
        Project project = requireProject(workspaceId, projectId);
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        List<ActionRun> runs = runRepository.findByWorkspaceIdAndProjectIdOrderByCreatedDesc(
                workspaceId, projectId, PageRequest.of(0, runHistoryLimit(limit)));
        Set<String> dismissedRunIds = dismissedTerminalRunIds(userId, runs);
        Map<String, Integer> queuePositions = responseMapper.queuePositionsByRunId(runs);
        Map<String, ActionRunResponseMapper.PageProgress> completedPageIds = responseMapper.completedPageIdsByRunId(runs);
        return runs.stream()
                .filter(run -> !dismissedRunIds.contains(run.getId()))
                .map(run -> responseMapper.toRunResponse(run, project.getName(), userId, queuePositions, completedPageIds))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ActionDto.RunResponse> listTrainingRuns(String workspaceId, String datasetId, String userId, int limit) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        Dataset dataset = datasetRepository.findByIdAndWorkspaceId(datasetId, workspaceId)
                .orElseThrow(() -> new IllegalArgumentException("Dataset not found"));
        List<ActionRun> runs = runRepository.findByWorkspaceIdAndDatasetIdAndKindOrderByCreatedDesc(
                workspaceId, datasetId, ActionRun.Kind.TRAINING, PageRequest.of(0, runHistoryLimit(limit)));
        Map<String, Integer> queuePositions = responseMapper.queuePositionsByRunId(runs);
        return runs.stream()
                .map(run -> responseMapper.toRunResponse(run, null, userId, queuePositions, Map.of()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ActionDto.RunResponse> listEvaluationRuns(String workspaceId, String datasetId, String userId, int limit) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        Dataset dataset = datasetRepository.findByIdAndWorkspaceId(datasetId, workspaceId)
                .orElseThrow(() -> new IllegalArgumentException("Dataset not found"));
        List<ActionRun> runs = runRepository.findByWorkspaceIdAndDatasetIdAndKindOrderByCreatedDesc(
                workspaceId, datasetId, ActionRun.Kind.EVALUATION, PageRequest.of(0, runHistoryLimit(limit)));
        Map<String, Integer> queuePositions = responseMapper.queuePositionsByRunId(runs);
        return runs.stream()
                .map(run -> responseMapper.toRunResponse(run, null, userId, queuePositions, Map.of()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ActionDto.RunResponse> listWorkspaceRunsOfKind(String workspaceId, ActionRun.Kind kind, String userId, int limit) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        List<ActionRun> runs = runRepository.findByWorkspaceIdAndKindOrderByCreatedDesc(
                workspaceId, kind, PageRequest.of(0, runHistoryLimit(limit)));
        Map<String, Integer> queuePositions = responseMapper.queuePositionsByRunId(runs);
        return runs.stream()
                .map(run -> responseMapper.toRunResponse(run, null, userId, queuePositions, Map.of()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ActionDto.RunResponse> listEvaluationBaselines(String workspaceId, String runId, String userId) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        ActionRun current = requireWorkspaceRun(workspaceId, runId);
        if (current.getKind() != ActionRun.Kind.EVALUATION || current.isFileEvaluation() || !current.getStatus().isCompleted()) {
            return List.of();
        }
        List<ActionRun> candidates = runRepository.findByWorkspaceIdAndDatasetIdAndKindOrderByCreatedDesc(
                workspaceId, current.getDatasetId(), ActionRun.Kind.EVALUATION, PageRequest.of(0, MAX_RUN_HISTORY_LIMIT));
        Map<String, Integer> queuePositions = responseMapper.queuePositionsByRunId(candidates);
        return candidates.stream()
                .filter(run -> run.getKind() == ActionRun.Kind.EVALUATION)
                .filter(run -> run.getStatus().isCompleted())
                .filter(run -> !run.isFileEvaluation())
                .filter(run -> !run.getId().equals(current.getId()))
                .filter(run -> Objects.equals(run.getDatasetInputFingerprint(), current.getDatasetInputFingerprint()))
                .filter(run -> compatibleEvaluationProfiles(current, run))
                .map(run -> responseMapper.toRunResponse(run, null, userId, queuePositions, Map.of()))
                .toList();
    }

    @Transactional(readOnly = true)
    public Object getEvaluationReport(String workspaceId, String runId, String userId) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        ActionRun run = requireWorkspaceRun(workspaceId, runId);
        if (run.getKind() != ActionRun.Kind.EVALUATION || run.isFileEvaluation()) {
            throw new IllegalArgumentException("Action run does not contain an evaluation report");
        }
        return payloadService.readObjectMap(run.getResultSummaryJson());
    }

    @Transactional(readOnly = true)
    public ActionDto.EvaluationComparisonResponse compareEvaluationRuns(String workspaceId, String runId,
                                                                          String baselineRunId, String userId) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        ActionRun current = requireWorkspaceRun(workspaceId, runId);
        ActionRun baseline = requireWorkspaceRun(workspaceId, baselineRunId);
        if (current.isFileEvaluation() || baseline.isFileEvaluation()
                || current.getKind() != ActionRun.Kind.EVALUATION || baseline.getKind() != ActionRun.Kind.EVALUATION
                || !current.getStatus().isCompleted() || !baseline.getStatus().isCompleted()
                || !Objects.equals(current.getDatasetId(), baseline.getDatasetId())
                || !Objects.equals(current.getDatasetInputFingerprint(), baseline.getDatasetInputFingerprint())
                || !compatibleEvaluationProfiles(current, baseline)) {
            throw new IllegalArgumentException("Evaluation runs are not strictly compatible for comparison");
        }
        Map<String, Object> currentReport = payloadService.readObjectMap(current.getResultSummaryJson());
        Map<String, Object> baselineReport = payloadService.readObjectMap(baseline.getResultSummaryJson());
        Map<String, Map<String, Object>> baselineMetrics = summaryMetrics(baselineReport);
        List<ActionDto.EvaluationMetricComparison> metrics = new ArrayList<>();
        Object currentSummary = currentReport.get("summary");
        if (currentSummary instanceof List<?> values) {
            for (Object value : values) {
                if (!(value instanceof Map<?, ?> metric)) continue;
                String key = Objects.toString(metric.get("key"), "");
                Map<String, Object> base = baselineMetrics.get(key);
                if (base == null || !(metric.get("value") instanceof Number currentValue)
                        || !(base.get("value") instanceof Number baselineValue)
                        || !Objects.equals(Objects.toString(metric.get("format"), "NUMBER"), Objects.toString(base.get("format"), "NUMBER"))
                        || !Objects.equals(metric.get("unit"), base.get("unit"))
                        || !Objects.equals(Objects.toString(metric.get("direction"), "NEUTRAL"),
                        Objects.toString(base.get("direction"), "NEUTRAL"))) continue;
                double delta = currentValue.doubleValue() - baselineValue.doubleValue();
                String direction = Objects.toString(metric.get("direction"), "NEUTRAL");
                String state = Math.abs(delta) < 1e-12 ? "NEUTRAL"
                        : ("HIGHER_IS_BETTER".equals(direction) ? (delta > 0 ? "IMPROVED" : "REGRESSED")
                        : "LOWER_IS_BETTER".equals(direction) ? (delta < 0 ? "IMPROVED" : "REGRESSED") : "NEUTRAL");
                metrics.add(new ActionDto.EvaluationMetricComparison(key,
                        Objects.toString(metric.get("label"), key), currentValue, baselineValue, delta,
                        Objects.toString(metric.get("format"), "NUMBER"),
                        metric.get("unit") == null ? null : Objects.toString(metric.get("unit")), direction, state));
            }
        }
        return new ActionDto.EvaluationComparisonResponse(current.getId(), baseline.getId(), metrics,
                currentReport, baselineReport);
    }

    private boolean compatibleEvaluationProfiles(ActionRun left, ActionRun right) {
        Map<String, Object> a = payloadService.readObjectMap(left.getResultSummaryJson());
        Map<String, Object> b = payloadService.readObjectMap(right.getResultSummaryJson());
        return Objects.equals(a.get("schemaVersion"), b.get("schemaVersion"))
                && Objects.equals(a.get("profile"), b.get("profile"))
                && Objects.equals(a.get("profileVersion"), b.get("profileVersion"));
    }

    private Map<String, Map<String, Object>> summaryMetrics(Map<String, Object> report) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        if (report.get("summary") instanceof List<?> values) {
            for (Object value : values) {
                if (value instanceof Map<?, ?> metric && metric.get("key") != null) {
                    result.put(Objects.toString(metric.get("key")), metric.entrySet().stream()
                            .collect(Collectors.toMap(entry -> Objects.toString(entry.getKey()), Map.Entry::getValue,
                                    (left, right) -> right, LinkedHashMap::new)));
                }
            }
        }
        return result;
    }

    @Transactional(readOnly = true)
    public List<ActionDto.RunResponse> listWorkspaceRuns(String workspaceId, String userId) {
        return listWorkspaceRuns(workspaceId, userId, DEFAULT_RUN_HISTORY_LIMIT);
    }

    @Transactional(readOnly = true)
    public List<ActionDto.RunResponse> listWorkspaceRuns(String workspaceId, String userId, int limit) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        List<ActionRun> runs = runRepository.findByWorkspaceIdOrderByCreatedDesc(
                workspaceId, PageRequest.of(0, runHistoryLimit(limit)));
        Set<String> dismissedRunIds = dismissedTerminalRunIds(userId, runs);
        Map<String, String> projectLabels = projectLabelsById(workspaceId);
        Map<String, Integer> queuePositions = responseMapper.queuePositionsByRunId(runs);
        Map<String, ActionRunResponseMapper.PageProgress> completedPageIds = responseMapper.completedPageIdsByRunId(runs);
        return runs.stream()
                .filter(run -> !dismissedRunIds.contains(run.getId()))
                .map(run -> responseMapper.toRunResponse(
                        run,
                        projectLabels.getOrDefault(run.getProjectId(), run.getProjectId()),
                        userId,
                        queuePositions,
                        completedPageIds
                ))
                .toList();
    }

    @Transactional(readOnly = true)
    public ActionDto.RunDetailResponse getRunDetail(String workspaceId, String projectId, String runId, String userId) {
        Project project = requireProject(workspaceId, projectId);
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        ActionRun run = requireRun(workspaceId, projectId, runId);
        return responseMapper.toRunDetailResponse(run, project.getName(), userId);
    }

    @Transactional(readOnly = true)
    public ActionDto.RunDetailResponse getWorkspaceRunDetail(String workspaceId, String runId, String userId) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        ActionRun run = runRepository.findWithProcessorDefinitionById(runId)
                .orElseThrow(() -> new IllegalArgumentException("Action run not found"));
        if (!workspaceId.equals(run.getWorkspaceId())) {
            throw new IllegalArgumentException("Action run not found");
        }
        ActionDto.RunDetailResponse detail = responseMapper.toRunDetailResponse(run, resolveProjectLabel(run.getProjectId()), userId);
        if (!run.isFileEvaluation()) return detail;
        return new ActionDto.RunDetailResponse(detail.run(), detail.logText(), detail.logEvents(), detail.resultSummary(),
                detail.durationSeconds(), null, detail.runReport(), run.getEvaluationOutputMode(),
                actionOutputService.evaluationOutput(run.getId()));
    }

    public ActionDto.StartRunResponse retryRun(String workspaceId,
                                               String projectId,
                                               String runId,
                                               boolean enqueueIfBusy,
                                               String userId,
                                               String publicApiBaseUrl) {
        return retryRun(workspaceId, projectId, runId, enqueueIfBusy, userId, publicApiBaseUrl, null);
    }

    public ActionDto.StartRunResponse retryRun(String workspaceId, String projectId, String runId,
                                               boolean enqueueIfBusy, String userId, String publicApiBaseUrl,
                                               ActionDto.RetryRunRequest request) {
        Project project = requireProject(workspaceId, projectId);
        String definitionId = runRepository.findProcessorDefinitionIdById(runId)
                .orElseThrow(() -> new IllegalArgumentException("Action run not found"));
        ActionProcessorDefinition definition = definitionRepository.findByIdForUpdate(definitionId)
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        ActionRun sourceRun = requireRun(workspaceId, projectId, runId);
        if (sourceRun.getKind() == ActionRun.Kind.INTEGRATION) {
            throw new IllegalArgumentException("Start a new Integration run to create a fresh snapshot");
        }
        if (sourceRun.getStatus() != Status.FAILED && sourceRun.getStatus() != Status.CANCELLED && sourceRun.getStatus() != Status.COMPLETED_WITH_ISSUES) {
            throw new IllegalStateException("Only failed, cancelled, or completed-with-issues Action runs can be retried");
        }

        if (!definition.isEnabled()) {
            throw new IllegalArgumentException("Action processor is disabled");
        }
        requireAssigned(workspaceId, projectId, definition.getId());
        requireExecuteAccess(definition, workspaceId, userId);

        project = requireProjectForUpdate(workspaceId, projectId);
        ActionDto.TargetSelection targetSelection = payloadService.readTargetSelection(sourceRun);
        requireTargetSupported(definition, targetSelection.type());
        List<String> sourcePageIds = payloadService.readPageIds(sourceRun);
        Set<String> excluded = new LinkedHashSet<>(request == null ? List.of() : safeList(request.excludedPageIds()));
        if (!sourcePageIds.containsAll(excluded)) {
            throw new IllegalArgumentException("Excluded pages must belong to the source run");
        }
        List<String> retainedPageIds = reportService.retryablePageIds(sourceRun).stream().filter(id -> !excluded.contains(id)).toList();
        if (retainedPageIds.isEmpty()) throw new IllegalArgumentException("No pages selected for retry");
        List<Page> pages = resolveRunPagesForUpdate(projectId, retainedPageIds);
        Map<String, Object> parameters = payloadService.readObjectMap(sourceRun.getParametersJson());
        definitionService.validateAllowedParameterValues(definition, parameters);
        pages = processorPages(pages, definition, parameters, targetSelection.type());
        targetSelection = restrictTargetSelection(targetSelection, pages);
        parameters = restrictImageVariantParameters(parameters, pages);
        ConcurrencyDecision concurrency = evaluateConcurrency(definition, workspaceId, projectId);
        boolean dispatchImmediately = concurrency.available();
        if (!dispatchImmediately && !enqueueIfBusy) {
            throw new ActionConcurrencyLimitException(concurrency.message());
        }
        if (dispatchImmediately) {
            validateLocks(project, pages, workspaceAccessService.canReviewPages(workspaceId, userId));
        }
        return createRun(
                workspaceId,
                projectId,
                project,
                definition,
                pages,
                targetSelection,
                userId,
                publicApiBaseUrl,
                parameters,
                dispatchImmediately ? Status.PENDING : Status.QUEUED,
                dispatchImmediately ? "Created" : "Queued; waiting for an available slot",
                "ACTION_RUN_RETRY",
                Map.of(
                        "sourceRunId", sourceRun.getId(),
                        "queued", !dispatchImmediately
                ),
                dispatchImmediately
        );
    }

    @Transactional(readOnly = true)
    public List<ActionDto.AdminRunResponse> listAdminRuns(String definitionId) {
        return listAdminRuns(definitionId, DEFAULT_RUN_HISTORY_LIMIT);
    }

    @Transactional(readOnly = true)
    public List<ActionDto.AdminRunResponse> listAdminRuns(String definitionId, int limit) {
        requireGlobalAdmin();
        requireDefinition(definitionId);
        List<ActionRun> runs = runRepository.findByProcessorDefinitionIdOrderByCreatedDesc(
                definitionId, PageRequest.of(0, runHistoryLimit(limit)));
        Map<String, Integer> queuePositions = responseMapper.queuePositionsByRunId(runs);
        return runs.stream()
                .map(run -> responseMapper.toAdminRunResponse(run, queuePositions))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ActionDto.AdminRunResponse> listAllAdminRuns() {
        return listAllAdminRuns(DEFAULT_RUN_HISTORY_LIMIT);
    }

    @Transactional(readOnly = true)
    public List<ActionDto.AdminRunResponse> listAllAdminRuns(int limit) {
        requireGlobalAdmin();
        List<ActionRun> runs = runRepository.findAllByOrderByCreatedDesc(PageRequest.of(0, runHistoryLimit(limit)));
        Map<String, Integer> queuePositions = responseMapper.queuePositionsByRunId(runs);
        return runs.stream()
                .map(run -> responseMapper.toAdminRunResponse(run, queuePositions))
                .toList();
    }

    @Transactional(readOnly = true)
    public ActionDto.RunReport getAdminRunReport(String runId) {
        requireGlobalAdmin();
        ActionRun run = runRepository.findWithProcessorDefinitionById(runId)
                .orElseThrow(() -> new IllegalArgumentException("Action run not found"));
        return reportService.report(run, true);
    }

    public ActionDto.BulkCancelRunsResponse cancelActiveAdminRuns(String definitionId, String userId) {
        requireGlobalAdmin();
        requireDefinition(definitionId);
        List<ActionRun> runs = runRepository.findByProcessorDefinitionIdAndStatusInForUpdate(definitionId, cancelableStatuses());
        int cancelledCount = 0;
        for (ActionRun run : runs) {
            ActionRun result = cancelRunInternal(run, userId, "ACTION_RUN_ADMIN_CANCEL");
            if (result.getStatus() == Status.CANCELLED || result.getStatus() == Status.CANCEL_REQUESTED) {
                cancelledCount += 1;
            }
        }
        return new ActionDto.BulkCancelRunsResponse(cancelledCount);
    }

    @Transactional(readOnly = true)
    public ActionDto.AdminRunResponse getAdminRun(String definitionId, String runId) {
        requireGlobalAdmin();
        ActionRun run = runRepository.findWithProcessorDefinitionById(runId)
                .orElseThrow(() -> new IllegalArgumentException("Action run not found"));
        if (!definitionId.equals(run.getProcessorDefinition().getId())) {
            throw new IllegalArgumentException("Action run not found");
        }
        return responseMapper.toAdminRunResponse(run);
    }

    public ActionDto.ClearRunsResponse clearTerminalAdminRuns(String definitionId) {
        requireGlobalAdmin();
        requireDefinition(definitionId);
        List<ActionRun> terminalRuns = runRepository.findByProcessorDefinitionIdAndStatusIn(definitionId, terminalStatuses());
        int deleted = deleteRunsWithLogs(terminalRuns);
        return new ActionDto.ClearRunsResponse(deleted);
    }

    public ActionDto.ClearRunsResponse clearProjectRunHistory(String workspaceId, String projectId, String userId) {
        requireProject(workspaceId, projectId);
        workspaceAccessService.requireManageProjectsAccess(workspaceId, userId);
        List<ActionRun> historyRuns = runRepository.findByWorkspaceIdAndProjectIdAndStatusIn(
                workspaceId,
                projectId,
                List.of(Status.COMPLETED, Status.COMPLETED_WITH_ISSUES, Status.FAILED)
        );
        int deleted = deleteRunsWithLogs(historyRuns);
        actionAuditService.record("ACTION_RUN_HISTORY_CLEAR", "SUCCESS", userId, null, null,
                workspaceId, projectId, Map.of("deletedCount", deleted));
        return new ActionDto.ClearRunsResponse(deleted);
    }

    public void dismissRun(String workspaceId, String projectId, String runId, String userId) {
        requireProject(workspaceId, projectId);
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        ActionRun run = requireRun(workspaceId, projectId, runId);
        if (!terminalStatuses().contains(run.getStatus())) {
            throw new IllegalStateException("Only completed Action runs can be dismissed");
        }
        dismissRuns(List.of(run), userId);
    }

    public ActionDto.ClearRunsResponse dismissProjectRunHistory(String workspaceId, String projectId, String userId) {
        requireProject(workspaceId, projectId);
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        List<ActionRun> terminalRuns = runRepository.findByWorkspaceIdAndProjectIdAndStatusIn(
                workspaceId,
                projectId,
                terminalStatuses()
        );
        int dismissed = dismissRuns(terminalRuns, userId);
        return new ActionDto.ClearRunsResponse(dismissed);
    }

    public ActionDto.ClearRunsResponse dismissWorkspaceRunHistory(String workspaceId, String userId) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        List<ActionRun> terminalRuns = runRepository.findByWorkspaceIdAndStatusIn(workspaceId, terminalStatuses());
        int dismissed = dismissRuns(terminalRuns, userId);
        return new ActionDto.ClearRunsResponse(dismissed);
    }

    @Scheduled(
            fixedDelayString = "${larex.actions.watchdog-interval-ms:60000}",
            scheduler = "coordinationTaskScheduler"
    )
    public void reconcileStaleRuns() {
        LocalDateTime now = LocalDateTime.now();
        expireDispatchingRuns(now.minusMinutes(Math.max(1, actionProperties.getTimeout().getDispatchMinutes())));
        expireHeartbeatRuns(now.minus(heartbeatTimeout()));
        expireCancellationRuns(now.minusMinutes(Math.max(1, actionProperties.getTimeout().getCancellationMinutes())));
        pruneTerminalRuns(now.minusDays(Math.max(1, actionProperties.getRetention().getTerminalDays())));
        dispatchQueuedRunsAsync();
    }

    public ActionDto.RunResponse cancelRun(String workspaceId, String projectId, String runId, String userId, boolean force) {
        requireProject(workspaceId, projectId);
        // Cooperative cancellation must serialize with callbacks just like force cancellation.
        ActionRun run = requireRun(workspaceId, projectId, runId, true);
        requireCancelAccess(workspaceId, run, userId);
        ActionRun saved = force ? forceCancelRunInternal(run, userId) : cancelRunInternal(run, userId, "ACTION_RUN_CANCEL");
        return responseMapper.toRunResponse(saved, resolveProjectLabel(saved.getProjectId()), userId);
    }

    public ActionDto.RunResponse cancelWorkspaceRun(String workspaceId, String runId, String userId, boolean force) {
        ActionRun run = requireWorkspaceRun(workspaceId, runId, true);
        requireCancelAccess(workspaceId, run, userId);
        ActionRun saved = force ? forceCancelRunInternal(run, userId) : cancelRunInternal(run, userId, "ACTION_RUN_CANCEL");
        return responseMapper.toRunResponse(saved, resolveProjectLabel(saved.getProjectId()), userId);
    }

    public void forceUnlockPage(String workspaceId, String projectId, String pageId, String userId) {
        if (!projectRepository.existsByIdAndLibraryWorkspaceId(projectId, workspaceId)) {
            throw new IllegalArgumentException("Project not found");
        }
        workspaceAccessService.requireManageProjectsAccess(workspaceId, userId);
        String runId = pageRepository.findActionLockOwner(projectId, pageId)
                .orElseGet(() -> projectRepository.findActionLockOwner(projectId, workspaceId).orElse(null));
        if (runId == null) {
            throw new IllegalStateException("Page is not locked by an Action run");
        }
        ActionRun run = runRepository.findWithProcessorDefinitionByIdForUpdate(runId).orElse(null);
        if (run != null && (!workspaceId.equals(run.getWorkspaceId()) || !projectId.equals(run.getProjectId()))) {
            throw new IllegalStateException("Page Action lock belongs to another project");
        }
        Page page = pageRepository.findByIdAndProjectIdForUpdate(pageId, projectId)
                .orElseThrow(() -> new IllegalArgumentException("Page not found"));
        if (!runId.equals(page.getLockedByActionRunId())
                && !runId.equals(page.getProject().getLockedByActionRunId())) {
            throw new IllegalStateException("Page lock changed; refresh and try again");
        }
        if (run != null) {
            if (terminalStatuses().contains(run.getStatus())) {
                releaseLocks(run);
            } else {
                forceCancelRunInternal(run, userId);
            }
        }
        clearActionLocks(projectId, runId);
        actionAuditService.record("ACTION_PAGE_FORCE_UNLOCK", "SUCCESS", userId,
                run == null ? null : run.getProcessorDefinition().getId(), runId, workspaceId, projectId,
                Map.of("pageId", pageId));
    }

    public void dismissWorkspaceRun(String workspaceId, String runId, String userId) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        ActionRun run = requireWorkspaceRun(workspaceId, runId);
        if (!terminalStatuses().contains(run.getStatus())) {
            throw new IllegalStateException("Only completed Action runs can be dismissed");
        }
        dismissRuns(List.of(run), userId);
    }

    @Transactional(readOnly = true)
    public ActionDto.MachineInputResponse buildMachineInput(String runId, String authorizationHeader, String publicApiBaseUrl) {
        ActionRun run = authenticateRun(runId, authorizationHeader);
        ActionProcessorDefinition definition = run.getProcessorDefinition();
        if (run.getKind() == ActionRun.Kind.INTEGRATION) {
            return buildIntegrationMachineInput(run, publicApiBaseUrl);
        }
        if (isDatasetAction(run)) {
            Map<String, List<ActionTrainingInput>> inputsByItem = trainingInputRepository.findByRunIdOrderByCreatedAsc(runId).stream()
                    .collect(Collectors.groupingBy(ActionTrainingInput::getDatasetItemId, LinkedHashMap::new, Collectors.toList()));
            List<ActionDto.MachinePageInput> pages = inputsByItem.values().stream().map(inputs -> {
                ActionTrainingInput first = inputs.getFirst();
                return new ActionDto.MachinePageInput(
                        first.getDatasetItemId(), first.getPageName(), first.getSourcePageId(), first.getSplit(),
                        inputs.stream().filter(input -> input.getImageFileName() != null).map(input -> new ActionDto.MachinePageFile(
                                input.getId(), input.getImageFileName(), input.getImageVariant(), input.getImageMimeType(),
                                input.getImageFileSize(), machineFileUrl(publicApiBaseUrl, runId, "images", input.getId()), imageTypes.typeOf(input))).toList(),
                        List.of(new ActionDto.MachinePageFile(
                                first.getId(), first.getXmlFileName(), null, first.getXmlMimeType(),
                                first.getXmlFileSize(), machineFileUrl(publicApiBaseUrl, runId, "xml", first.getId()))));
            }).toList();
            return new ActionDto.MachineInputResponse(
                    ACTION_PROTOCOL_VERSION, run.getId(), definition.getProcessorKey(), run.getKind(), null,
                    run.getDatasetId(), payloadService.processorParameters(payloadService.readObjectMap(run.getParametersJson())),
                    pages, null, datasetInputRequirements(run),
                    null, new ActionDto.MachineCapabilities(false, run.isFileEvaluation(),
                            run.getKind() == ActionRun.Kind.EVALUATION && !run.isFileEvaluation()), run.isCancelRequested(),
                    run.getKind() == ActionRun.Kind.EVALUATION ? run.getEvaluationOutputMode() : null);
        }
        return buildProjectMachineInput(run, publicApiBaseUrl);
    }

    private ActionDto.MachineInputResponse buildProjectMachineInput(ActionRun run, String publicApiBaseUrl) {
        String runId = run.getId();
        ActionProcessorDefinition definition = run.getProcessorDefinition();
        List<String> pageIds = payloadService.readPageIds(run);
        Map<String, Object> parameters = payloadService.readObjectMap(run.getParametersJson());
        ActionDto.ImageVariantSelection imageVariantSelection = payloadService.readImageVariantSelection(parameters);
        ActionDto.TargetSelection targetSelection = payloadService.readTargetSelection(run);
        ActionDto.InputRequirements inputRequirements = inputRequirementsForRun(run);

        Map<String, List<PageImage>> imagesByPage = inputRequirements.images().accepts(targetSelection.type())
                ? pageImageRepository.findByPageIdIn(pageIds).stream().collect(Collectors.groupingBy(image -> image.getPage().getId()))
                : Map.of();
        Map<String, PageXml> xmlByPage = inputRequirements.xml().accepts(targetSelection.type())
                ? pageXmlRepository.findByPage_IdIn(pageIds).stream()
                        .collect(Collectors.toMap(xml -> xml.getPage().getId(), xml -> xml))
                : Map.of();

        List<ActionDto.MachinePageInput> pages = pageOrderService.sortPages(pageRepository.findByIdInAndProjectId(pageIds, run.getProjectId())).stream()
                .map(page -> toMachinePageInput(
                        page,
                        imagesByPage,
                        xmlByPage,
                        imageVariantSelection,
                        inputRequirements,
                        targetSelection.type(),
                        publicApiBaseUrl,
                        runId
                ))
                .flatMap(Optional::stream)
                .toList();
        Set<String> includedPageIds = pages.stream()
                .map(ActionDto.MachinePageInput::id)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (Boolean.TRUE.equals(parameters.get(ActionRunPayloadService.REQUIRE_ALL_PAGES_PARAMETER_KEY))
                && !includedPageIds.equals(new LinkedHashSet<>(pageIds))) {
            var missing = pageIds.stream().filter(id -> !includedPageIds.contains(id)).toList();
            throw new IllegalStateException("Workflow step " + definition.getName() + " requires image types "
                    + inputRequirements.images().imageTypes() + " and other declared inputs for every page; missing pages: " + missing);
        }

        return new ActionDto.MachineInputResponse(
                ACTION_PROTOCOL_VERSION,
                run.getId(),
                definition.getProcessorKey(),
                run.getKind(),
                run.getProjectId(),
                run.getDatasetId(),
                payloadService.processorParameters(parameters),
                pages,
                buildMachineTargetSelection(run, includedPageIds),
                resolvedInputRequirements(inputRequirements, targetSelection.type()),
                imageVariantSelection,
                new ActionDto.MachineCapabilities(true, true, false),
                run.isCancelRequested()
        );
    }

    private ActionDto.MachineInputResponse buildIntegrationMachineInput(ActionRun run, String baseUrl) {
        Map<String, List<ActionInputSnapshot>> grouped = trainingSnapshotService.integrationInputs(run.getId()).stream()
                .collect(Collectors.groupingBy(ActionInputSnapshot::getInputId, LinkedHashMap::new, Collectors.toList()));
        List<ActionDto.MachinePageInput> pages = grouped.values().stream().map(files -> {
            ActionInputSnapshot first = files.getFirst();
            return new ActionDto.MachinePageInput(first.getInputId(), first.getPageName(), first.getSourcePageId(),
                    first.getSplit() == null ? null : DatasetItem.Split.valueOf(first.getSplit()),
                    integrationMachineFiles(files, "images", baseUrl, run.getId()),
                    integrationMachineFiles(files, "xml", baseUrl, run.getId()));
        }).toList();
        return new ActionDto.MachineInputResponse(ACTION_PROTOCOL_VERSION, run.getId(), run.getProcessorDefinition().getProcessorKey(),
                run.getKind(), run.getProjectId(), run.getDatasetId(),
                payloadService.processorParameters(payloadService.readObjectMap(run.getParametersJson())), pages,
                isDatasetAction(run) ? null : buildMachineTargetSelection(run, pages.stream().map(ActionDto.MachinePageInput::id).collect(Collectors.toSet())),
                payloadService.readSnapshotInputRequirements(run),
                null, new ActionDto.MachineCapabilities(false, false, false), run.isCancelRequested());
    }

    private List<ActionDto.MachinePageFile> integrationMachineFiles(List<ActionInputSnapshot> files, String type,
                                                                   String baseUrl, String runId) {
        return files.stream().filter(file -> type.equals(file.getFileType())).map(file -> new ActionDto.MachinePageFile(
                file.getId(), file.getFileName(), file.getVariant(), file.getMimeType(), file.getFileSize(),
                machineFileUrl(baseUrl, runId, type, file.getId()), imageTypes.typeOf(file))).toList();
    }

    @Transactional(readOnly = true)
    public MachineFile resolveMachineFile(String runId, String authorizationHeader, String type, String fileId) {
        ActionRun run = authenticateRun(runId, authorizationHeader);
        if (run.getKind() == ActionRun.Kind.INTEGRATION) {
            ActionInputSnapshot file = trainingSnapshotService.integrationFile(runId, type, fileId);
            return new MachineFile(file.getSnapshotPath(), file.getFileName(), file.getMimeType());
        }
        if (isDatasetAction(run)) {
            ActionTrainingInput input = trainingInputRepository.findById(fileId)
                    .filter(value -> value.getRun() != null && runId.equals(value.getRun().getId()))
                    .orElseThrow(() -> new IllegalArgumentException("Training input file not found"));
            return switch (type) {
                case "images" -> {
                    if (input.getImageSnapshotPath() == null) throw new IllegalArgumentException("Training input file not found");
                    yield new MachineFile(input.getImageSnapshotPath(), input.getImageFileName(), input.getImageMimeType());
                }
                case "xml" -> new MachineFile(input.getXmlSnapshotPath(), input.getXmlFileName(), input.getXmlMimeType());
                default -> throw new IllegalArgumentException("Unsupported file type");
            };
        }
        List<String> pageIds = payloadService.readPageIds(run);
        ActionTarget target = payloadService.readTargetSelection(run).type();
        ActionDto.InputRequirements inputRequirements = inputRequirementsForRun(run);
        if ("images".equals(type)) {
            if (!inputRequirements.images().accepts(target)) {
                throw new SecurityException("Image inputs are not allowed for this run");
            }
            PageImage image = pageImageRepository.findById(fileId)
                    .orElseThrow(() -> new IllegalArgumentException("Image not found"));
            if (image.getPage() == null || !pageIds.contains(image.getPage().getId())) {
                throw new SecurityException("Image is outside this run scope");
            }
            var selected = selectImagesForPage(image.getPage().getId(), pageImageRepository.findByPageId(image.getPage().getId()),
                    payloadService.readImageVariantSelection(payloadService.readObjectMap(run.getParametersJson())), inputRequirements.images());
            if (selected.stream().noneMatch(file -> fileId.equals(file.getId()))) throw new SecurityException("Image is not selected or has an incompatible type");
            return new MachineFile(image.getFilePath(), image.getFileName(), image.getMimeType(),
                    image.isRemote() ? image : null);
        }
        if ("xml".equals(type)) {
            if (!inputRequirements.xml().accepts(target)) {
                throw new SecurityException("XML inputs are not allowed for this run");
            }
            PageXml xml = pageXmlRepository.findById(fileId)
                    .orElseThrow(() -> new IllegalArgumentException("XML not found"));
            if (xml.getPage() == null || !pageIds.contains(xml.getPage().getId())) {
                throw new SecurityException("XML is outside this run scope");
            }
            return new MachineFile(xml.getFilePath(), xml.getFileName(), xml.getMimeType());
        }
        throw new IllegalArgumentException("Unsupported file type");
    }

    @Transactional(readOnly = true)
    public void authenticateMachineRun(String runId, String authorizationHeader) {
        authenticateRun(runId, authorizationHeader);
    }

    public ActionDto.HeartbeatResponse heartbeat(String runId, String authorizationHeader, ActionDto.HeartbeatRequest request) {
        if (isLivenessOnlyHeartbeat(request)) {
            var state = runRepository.findHeartbeatStateById(runId).orElse(null);
            if (state != null) {
                requireValidRunSecret(extractBearerToken(authorizationHeader), state.getSecretHash(),
                        state.getStatus(), state.getSecretExpiresAt());
                if (heartbeatRecentlyRecorded(state)) {
                    return new ActionDto.HeartbeatResponse(state.getCancelRequested());
                }
            }
        }
        ActionRun run = authenticateRunForUpdate(runId, authorizationHeader);
        if (run.getStatus().isTerminal()) {
            return new ActionDto.HeartbeatResponse(run.isCancelRequested());
        }
        Status previousStatus = run.getStatus();
        int previousProgress = run.getProgressPercent();
        String previousStatusMessage = run.getStatusMessage();
        if (run.getStatus() != Status.CANCEL_REQUESTED
                && run.getStatus() != Status.CANCELLED
                && run.getStatus() != Status.IMPORTING_RESULTS) {
            run.setStatus(Status.RUNNING);
        }
        run.setLastHeartbeatAt(LocalDateTime.now());
        if (request.runReport() != null) {
            reportService.setIssues(run, reportService.validateReport(run, request.runReport(), true));
            reportService.refresh(run);
        }
        if (request.progressPercent() != null) {
            run.setProgressPercent(Math.max(
                    Math.min(run.getProgressPercent(), 99),
                    Math.max(0, Math.min(99, request.progressPercent()))
            ));
        }
        if (request.statusMessage() != null) {
            run.setStatusMessage(limit(redactProcessorSecrets(request.statusMessage()), 2000));
        }
        appendLog(run, request.logLevel(), request.log());
        if ("cancelled".equalsIgnoreCase(request.status())) {
            int cancelledProgress = request.progressPercent() == null
                    ? run.getProgressPercent()
                    : Math.max(0, Math.min(99, request.progressPercent()));
            run.setProgressPercent(Math.max(Math.min(run.getProgressPercent(), 99), cancelledProgress));
            run.setStatusMessage(limit(redactProcessorSecrets(
                    request.statusMessage() == null || request.statusMessage().isBlank() ? "Cancelled" : request.statusMessage()
            ), 2000));
            finalizeCancelledRun(run, run.getStatusMessage());
            runRepository.save(run);
            publishActionRunUpdatedAfterCommit(run);
            actionAuditService.record("ACTION_RUN_HEARTBEAT_CANCELLED", "SUCCESS", run.getCreatedByUserId(),
                    run.getProcessorDefinition().getId(), run.getId(), run.getWorkspaceId(), run.getProjectId(), Map.of());
            dispatchQueuedRunsAfterCommit();
            return new ActionDto.HeartbeatResponse(true);
        }
        if ("failed".equalsIgnoreCase(request.status())) {
            run.setStatus(Status.FAILED);
            run.setErrorMessage(limit(redactProcessorSecrets(request.errorMessage()), 4000));
            run.setCompletedAt(LocalDateTime.now());
            expireRunSecret(run);
            releaseLocks(run);
            if (run.getKind() == ActionRun.Kind.PROCESSING || run.isFileEvaluation()) {
                actionOutputService.discardDraft(run.getId());
            }
            actionAuditService.record("ACTION_RUN_HEARTBEAT_FAILED", "FAILURE", run.getCreatedByUserId(),
                    run.getProcessorDefinition().getId(), run.getId(), run.getWorkspaceId(), run.getProjectId(),
                    Map.of("error", limit(Objects.toString(redactProcessorSecrets(request.errorMessage()), ""), 1000)));
        }
        if (!terminalStatuses().contains(run.getStatus())) {
            run.setSecretExpiresAt(LocalDateTime.now().plusMinutes(definitionService.defaultTokenTtlMinutes()));
        }
        runRepository.save(run);
        if (run.getStatus() != previousStatus
                || run.getProgressPercent() != previousProgress
                || !Objects.equals(run.getStatusMessage(), previousStatusMessage)
                || request.runReport() != null
                || (request.log() != null && !request.log().isBlank())) {
            publishActionRunUpdatedAfterCommit(run);
        }
        if (run.getStatus() == Status.FAILED || run.getStatus() == Status.CANCELLED) {
            dispatchQueuedRunsAfterCommit();
        }
        return new ActionDto.HeartbeatResponse(run.isCancelRequested());
    }

    private static boolean isLivenessOnlyHeartbeat(ActionDto.HeartbeatRequest request) {
        return request.progressPercent() == null
                && request.statusMessage() == null
                && (request.log() == null || request.log().isBlank())
                && request.runReport() == null
                && request.errorMessage() == null
                && (request.status() == null || "running".equalsIgnoreCase(request.status()));
    }

    private static boolean heartbeatRecentlyRecorded(ActionRunRepository.HeartbeatState state) {
        return Set.of(Status.RUNNING, Status.CANCEL_REQUESTED, Status.IMPORTING_RESULTS).contains(state.getStatus())
                && state.getLastHeartbeatAt() != null
                && state.getLastHeartbeatAt().isAfter(LocalDateTime.now().minus(HEARTBEAT_COALESCE_WINDOW));
    }

    @Transactional(rollbackFor = Exception.class, noRollbackFor = ActionPageResultRejectedException.class)
    public ActionDto.RunResponse receiveResults(String runId,
                                                String authorizationHeader,
                                                ActionDto.ResultManifest manifest,
                                                MultiValueMap<String, MultipartFile> files) throws IOException {
        ActionRun run = authenticateResultRunForUpdate(runId, authorizationHeader);
        if (run.getStatus() == Status.FAILED && !"failed".equals(requestedResultStatus(manifest))) {
            throw new ActionRunFailedException(failedRunResultMessage(run));
        }
        if (run.getStatus().isTerminal() && run.getStatus() != Status.CANCELLED) {
            metrics.recordTerminalResultReplay();
            return responseMapper.toRunResponse(run);
        }
        if (run.isCancelRequested() || run.getStatus() == Status.CANCELLED || run.getStatus() == Status.CANCEL_REQUESTED) {
            throw new SecurityException("This run has been cancelled");
        }
        if (manifest.protocolVersion() != null && manifest.protocolVersion() != ACTION_PROTOCOL_VERSION) {
            throw new IllegalArgumentException("Unsupported Action result protocol version");
        }

        List<String> pageIds = payloadService.readPageIds(run);
        Set<String> pageIdSet = new LinkedHashSet<>(pageIds);
        List<ActionDto.ResultFile> resultFiles = manifest.files() == null ? List.of() : manifest.files();
        List<ActionDto.ResultPatch> resultPatches = manifest.patches() == null ? List.of() : manifest.patches();
        if (!resultPatches.isEmpty()) {
            throw new IllegalArgumentException("Result patches are no longer supported; return PAGE XML as an XML result file");
        }
        String resultStatus = requestedResultStatus(manifest);
        if (!Set.of("running", "completed", "failed").contains(resultStatus)) {
            throw new IllegalArgumentException("Unsupported Action result status: " + manifest.status());
        }

        if (manifest.pageOutcome() != null && !"running".equals(resultStatus)) {
            throw new IllegalArgumentException("pageOutcome is only allowed with incremental page results");
        }
        if (manifest.runReport() != null && "running".equals(resultStatus)) {
            throw new IllegalArgumentException("runReport is only allowed with terminal results");
        }
        boolean incremental = pageResultRepository.existsByRunId(run.getId());
        ActionDto.RunReport report = reportService.validateReport(run, manifest.runReport(), incremental);
        reportService.setIssues(run, report);

        if (run.getKind() != ActionRun.Kind.PROCESSING) {
            if (manifest.pageOutcome() != null || manifest.pageId() != null) {
                throw new IllegalArgumentException("Only processing Actions accept page outcomes");
            }
            if ("running".equals(resultStatus)) {
                throw new IllegalArgumentException("Status-only Action progress must be reported through heartbeats");
            }
            if (run.isFileEvaluation()) {
                return receiveEvaluationFiles(run, manifest, resultFiles, files, resultStatus);
            }
            if (!resultFiles.isEmpty() || !resultPatches.isEmpty() || hasResultFileParts(files)) {
                throw new IllegalArgumentException("This Action kind cannot upload result files");
            }
            if (run.getKind() == ActionRun.Kind.EVALUATION) {
                if ("completed".equals(resultStatus) && manifest.evaluationReport() == null) {
                    throw new IllegalArgumentException("Completed evaluation Actions must return exactly one evaluationReport");
                }
                if (manifest.evaluationReport() != null) {
                    validateEvaluationReport(run, manifest.evaluationReport());
                    run.setResultSummaryJson(payloadService.writeJson(manifest.evaluationReport()));
                }
            } else if (manifest.evaluationReport() != null) {
                throw new IllegalArgumentException("This Action kind must not return evaluationReport");
            }
            return finalizeResultRun(run, "failed".equals(resultStatus) ? Status.FAILED : Status.COMPLETED,
                    manifest.message(), 0);
        }

        if (manifest.evaluationReport() != null) {
            throw new IllegalArgumentException("Processing Actions must not return evaluationReport");
        }
        if ("running".equals(resultStatus)) {
            return receiveIncrementalPageResult(run, manifest, resultFiles, files, pageIdSet);
        }

        boolean hasIncrementalResults = incremental;
        if (hasIncrementalResults) {
            if (!resultFiles.isEmpty()) {
                throw new IllegalStateException("Bulk result files cannot be uploaded after incremental page results");
            }
            validateResultManifest(resultFiles, files);
            if ("failed".equals(resultStatus)) {
                return finalizeResultRun(run, Status.FAILED, manifest.message(), 0);
            }
            long completedPages = pageResultRepository.countByRunId(run.getId());
            if (completedPages != pageIds.size()) {
                throw new IllegalStateException("Cannot complete incremental Action run before every page result was submitted");
            }
            return finalizeResultRun(run, Status.COMPLETED, manifest.message(), 0);
        }

        return receiveLegacyBulkResults(run, manifest, resultFiles, files, pageIdSet, resultStatus, report);
    }

    private String requestedResultStatus(ActionDto.ResultManifest manifest) {
        return manifest.status() == null || manifest.status().isBlank() ? "completed" : normalize(manifest.status());
    }

    private String failedRunResultMessage(ActionRun run) {
        String reason = run.getErrorMessage() == null || run.getErrorMessage().isBlank()
                ? run.getStatusMessage()
                : run.getErrorMessage();
        String message = "This Action run has already failed and no longer accepts results";
        return reason == null || reason.isBlank() ? message : message + ": " + limit(reason, 1000);
    }

    private ActionDto.RunResponse receiveEvaluationFiles(ActionRun run, ActionDto.ResultManifest manifest,
            List<ActionDto.ResultFile> resultFiles, MultiValueMap<String, MultipartFile> files, String resultStatus) throws IOException {
        if (manifest.evaluationReport() != null) throw new IllegalArgumentException("File evaluations must not return evaluationReport");
        if ("completed".equals(resultStatus) && resultFiles.isEmpty()) throw new IllegalArgumentException("Completed file evaluations must return at least one file");
        for (ActionDto.ResultFile file : resultFiles) {
            if (!Set.of("file", "files").contains(normalize(file.type())) || file.pageId() != null || file.variant() != null
                    || "manifest".equals(file.fieldName())) {
                throw new IllegalArgumentException("Evaluation files must be run-level file outputs without pageId or variant");
            }
        }
        validateResultManifest(resultFiles, files);
        Set<String> expectedParts = resultFiles.stream().map(ActionDto.ResultFile::fieldName).collect(Collectors.toSet());
        if (files != null && files.entrySet().stream().anyMatch(entry -> !"manifest".equals(entry.getKey())
                && (!expectedParts.contains(entry.getKey()) || entry.getValue().size() != 1))) {
            throw new IllegalArgumentException("Unexpected or duplicate evaluation result file part");
        }
        if ("failed".equals(resultStatus)) return finalizeResultRun(run, Status.FAILED, manifest.message(), 0);
        long reservedBytes = 0L;
        try {
            reservedBytes = workspaceQuotaGuardService.reserveBytesOrThrow(run.getWorkspaceId(),
                    resultUploadBytes(resultFiles, files), "larex-evaluation-result");
            List<Map<String, Object>> stored = new ArrayList<>();
            for (ActionDto.ResultFile resultFile : resultFiles) {
                stored.add(actionOutputService.storeResultFile(run, resultFile, resolveMultipart(files, resultFile.fieldName())));
            }
            run.setResultSummaryJson(payloadService.writeJson(stored));
            return finalizeResultRun(run, Status.COMPLETED, manifest.message(), stored.size());
        } catch (IOException | RuntimeException error) {
            scheduleResultImportFailureAfterRollback(run.getId(), describeException(error));
            throw error;
        } finally {
            workspaceQuotaGuardService.syncUsageAndReleaseReservation(run.getWorkspaceId(), reservedBytes);
        }
    }

    private boolean hasResultFileParts(MultiValueMap<String, MultipartFile> files) {
        if (files == null || files.isEmpty()) {
            return false;
        }
        // Spring includes the required JSON manifest part in @RequestParam's
        // multipart map. It is protocol metadata, not an uploaded Action result.
        return files.keySet().stream().anyMatch(fieldName -> !"manifest".equals(fieldName));
    }

    @SuppressWarnings("unchecked")
    private void validateEvaluationReport(ActionRun run, Object rawReport) {
        if (!(rawReport instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException("evaluationReport must be a JSON object");
        }
        Map<String, Object> report = rawMap.entrySet().stream()
                .collect(Collectors.toMap(entry -> Objects.toString(entry.getKey()), Map.Entry::getValue,
                        (left, right) -> right, LinkedHashMap::new));
        ActionDto.EvaluationDefinition expected = definitionService.readEvaluationDefinition(run.getProcessorDefinition());
        if (!Objects.equals(expected.profile(), Objects.toString(report.get("profile"), null))) {
            throw new IllegalArgumentException("Evaluation report profile does not match the Action definition");
        }
        if (Objects.toString(report.get("title"), "").isBlank()) {
            throw new IllegalArgumentException("Evaluation reports require a title");
        }
        Object version = report.get("profileVersion");
        if (!(version instanceof Number number) || !isWholeNumber(number)
                || number.intValue() != expected.profileVersion()) {
            throw new IllegalArgumentException("Evaluation report profileVersion does not match the Action definition");
        }
        Object schema = report.get("schemaVersion");
        if (!(schema instanceof Number schemaNumber) || !isWholeNumber(schemaNumber)
                || schemaNumber.intValue() != 1) {
            throw new IllegalArgumentException("Unsupported evaluation report schemaVersion");
        }
        if (!(report.get("summary") instanceof List<?> summary) || summary.isEmpty()) {
            throw new IllegalArgumentException("Evaluation reports require at least one summary metric");
        }
        Set<String> keys = new LinkedHashSet<>();
        for (Object value : summary) {
            if (!(value instanceof Map<?, ?> metric)
                    || Objects.toString(metric.get("key"), "").isBlank()
                    || Objects.toString(metric.get("label"), "").isBlank()
                    || !(metric.get("value") instanceof Number metricNumber)
                    || !Double.isFinite(metricNumber.doubleValue())
                    || !validMetricFormat(metric.get("format"))
                    || !validMetricDirection(metric.get("direction"))) {
                throw new IllegalArgumentException("Evaluation summary metrics must contain finite numeric values");
            }
            if (!keys.add(Objects.toString(metric.get("key")))) {
                throw new IllegalArgumentException("Evaluation summary metric keys must be unique");
            }
        }
        validateEvaluationTables(report.get("tables"));
        Set<String> inputIds = trainingInputRepository.findByRunIdOrderByCreatedAsc(run.getId()).stream()
                .map(ActionTrainingInput::getDatasetItemId)
                .collect(Collectors.toSet());
        Object samplesValue = report.get("samples");
        if (samplesValue instanceof List<?> samples) {
            Set<String> sampleIds = new LinkedHashSet<>();
            for (Object value : samples) {
                String sampleId = value instanceof Map<?, ?> sampleValue
                        ? Objects.toString(sampleValue.get("id"), "") : "";
                if (!(value instanceof Map<?, ?> sample)
                        || sampleId.isBlank()
                        || !sampleIds.add(sampleId)
                        || !inputIds.contains(Objects.toString(sample.get("inputId"), ""))
                        || !validSampleStatus(sample.get("status"))) {
                    throw new IllegalArgumentException("Evaluation samples must have unique IDs and valid inputId references");
                }
                validateJsonValue(sample.get("fields"), "sample fields");
                validateJsonValue(sample.get("metrics"), "sample metrics");
            }
        } else if (samplesValue != null) {
            throw new IllegalArgumentException("Evaluation samples must be an array");
        }
        validateStringList(report.get("warnings"), "evaluation warnings");
        if (report.get("metadata") != null && !(report.get("metadata") instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("Evaluation metadata must be an object");
        }
        validateJsonValue(report.get("metadata"), "evaluation metadata");
        validateJsonValue(report, "evaluation report");
        String serialized = payloadService.writeJson(report);
        if (serialized.getBytes(StandardCharsets.UTF_8).length > 10 * 1024 * 1024) {
            throw new IllegalArgumentException("Evaluation report must not exceed 10 MiB");
        }
    }

    private boolean validMetricFormat(Object value) {
        return value == null || Set.of("NUMBER", "INTEGER", "PERCENT").contains(Objects.toString(value));
    }

    private boolean validMetricDirection(Object value) {
        return value == null || Set.of("HIGHER_IS_BETTER", "LOWER_IS_BETTER", "NEUTRAL").contains(Objects.toString(value));
    }

    private boolean isWholeNumber(Number value) {
        return Double.isFinite(value.doubleValue()) && value.doubleValue() == Math.rint(value.doubleValue());
    }

    private boolean validSampleStatus(Object value) {
        return value == null || Set.of("OK", "SKIPPED", "FAILED").contains(Objects.toString(value));
    }

    private void validateEvaluationTables(Object rawTables) {
        if (rawTables == null) return;
        if (!(rawTables instanceof List<?> tables)) {
            throw new IllegalArgumentException("Evaluation tables must be an array");
        }
        Set<String> tableKeys = new LinkedHashSet<>();
        for (Object value : tables) {
            if (!(value instanceof Map<?, ?> table)
                    || Objects.toString(table.get("key"), "").isBlank()
                    || Objects.toString(table.get("title"), "").isBlank()
                    || !tableKeys.add(Objects.toString(table.get("key")))) {
                throw new IllegalArgumentException("Evaluation tables require unique keys, titles, and columns");
            }
            Object rawColumns = table.get("columns");
            if (rawColumns instanceof List<?> columns) {
                Set<String> columnKeys = new LinkedHashSet<>();
                for (Object columnValue : columns) {
                    if (!(columnValue instanceof Map<?, ?> column)
                            || Objects.toString(column.get("key"), "").isBlank()
                            || Objects.toString(column.get("label"), "").isBlank()
                            || !validTableColumnType(column.get("type"))
                            || !columnKeys.add(Objects.toString(column.get("key")))) {
                        throw new IllegalArgumentException("Evaluation table columns must have unique keys and labels");
                    }
                }
            } else if (rawColumns != null) {
                throw new IllegalArgumentException("Evaluation table columns must be an array");
            }
            Object rows = table.get("rows");
            if (rows != null && !(rows instanceof List<?>)) {
                throw new IllegalArgumentException("Evaluation table rows must be an array");
            }
            if (rows instanceof List<?> rowList) {
                for (Object row : rowList) {
                    if (!(row instanceof Map<?, ?>)) {
                        throw new IllegalArgumentException("Evaluation table rows must be objects");
                    }
                }
            }
            if (table.get("totalRows") != null
                    && (!(table.get("totalRows") instanceof Number totalRows) || !isWholeNumber(totalRows)
                    || totalRows.longValue() < 0
                    || rows instanceof List<?> rowList && totalRows.longValue() < rowList.size())) {
                throw new IllegalArgumentException("Evaluation table totalRows must cover all serialized rows");
            }
            if (table.get("truncated") != null && !(table.get("truncated") instanceof Boolean)) {
                throw new IllegalArgumentException("Evaluation table truncated must be boolean");
            }
            validateJsonValue(table, "evaluation table");
        }
    }

    private boolean validTableColumnType(Object value) {
        return value == null || Set.of("STRING", "NUMBER", "INTEGER", "BOOLEAN").contains(Objects.toString(value));
    }

    @SuppressWarnings("unchecked")
    private void validateJsonValue(Object value, String field) {
        if (value == null || value instanceof String || value instanceof Boolean) return;
        if (value instanceof Number number) {
            if (!Double.isFinite(number.doubleValue())) {
                throw new IllegalArgumentException(field + " must contain finite numbers");
            }
            return;
        }
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key) || key.isBlank()) {
                    throw new IllegalArgumentException(field + " object keys must be nonblank strings");
                }
                validateJsonValue(entry.getValue(), field + "." + key);
            }
            return;
        }
        if (value instanceof List<?> list) {
            for (Object item : list) validateJsonValue(item, field);
            return;
        }
        throw new IllegalArgumentException(field + " must contain JSON values");
    }

    private void validateStringList(Object value, String field) {
        if (value == null) {
            return;
        }
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException(field + " must be an array");
        }
        for (Object item : list) {
            if (!(item instanceof String)) {
                throw new IllegalArgumentException(field + " must contain strings");
            }
        }
    }

    private ActionDto.RunResponse receiveIncrementalPageResult(ActionRun run,
                                                               ActionDto.ResultManifest manifest,
                                                               List<ActionDto.ResultFile> resultFiles,
                                                               MultiValueMap<String, MultipartFile> files,
                                                               Set<String> pageIds) throws IOException {
        String pageId = manifest.pageId();
        if (pageId == null || pageId.isBlank()) {
            throw new IllegalArgumentException("Incremental page results require pageId");
        }
        if (!pageIds.contains(pageId)) {
            throw new SecurityException("Result page is outside this run scope");
        }
        Optional<ActionRunPageResult> previous = pageResultRepository.findByRunIdAndPageId(run.getId(), pageId);
        if (previous.isPresent()) {
            metrics.recordDuplicatePageSubmission();
            if (previous.get().isValidationRejected()) {
                throw new ActionPageResultRejectedException(pageId, reportService.outcome(previous.get()).message());
            }
            return responseMapper.toRunResponse(run);
        }
        if (resultFiles.stream().anyMatch(file -> !pageId.equals(file.pageId()))) {
            throw new IllegalArgumentException("Every incremental result file must match manifest pageId");
        }
        PageOutcome outcome = reportService.validateOutcome(manifest.pageOutcome(), pageId);
        if (outcome.status() != PageOutcomeStatus.SUCCEEDED && !resultFiles.isEmpty()) {
            throw new IllegalArgumentException("Failed and skipped page results cannot contain files");
        }

        validateResultManifest(resultFiles, files);
        validateResultAuthorization(run, resultFiles, pageIds);
        PreparedResults prepared;
        try {
            prepared = prepareResultFiles(run, resultFiles, files);
        } catch (InvalidPageOutput error) {
            String reason = limit(redactProcessorSecrets(error.getMessage()), 4000);
            reportService.record(run, new PageOutcome(pageId, null, PageOutcomeStatus.FAILED, reason, List.of()), List.of(), true);
            updatePageSettlement(run, pageId, reason);
            throw new ActionPageResultRejectedException(pageId, reason);
        }
        run.setStatus(Status.IMPORTING_RESULTS);
        run.setStatusMessage("Importing page result");
        runRepository.saveAndFlush(run);
        long reservedBytes = 0L;
        long importStartedNanos = System.nanoTime();
        try {
            reservedBytes = workspaceQuotaGuardService.reserveBytesOrThrow(
                    run.getWorkspaceId(),
                    resultUploadBytes(resultFiles, files),
                    "larex-action-result"
            );
            ImportResult imported = importResultFiles(run, resultFiles, files, pageIds, prepared);
            reportService.record(run, outcome, imported.stored());

            List<Map<String, Object>> aggregate = new ArrayList<>(payloadService.readObjectList(run.getResultSummaryJson()));
            aggregate.addAll(imported.stored());
            long completedPages = pageResultRepository.countByRunId(run.getId());
            int pageProgress = Math.min(99, (int) Math.floor((completedPages * 100.0) / pageIds.size()));
            run.setResultSummaryJson(payloadService.writeJson(aggregate));
            reportService.refresh(run);
            run.setStatus(Status.RUNNING);
            run.setStatusMessage(limit(redactProcessorSecrets(
                    manifest.message() == null || manifest.message().isBlank()
                            ? "Imported page " + completedPages + "/" + pageIds.size()
                            : manifest.message()), 2000));
            run.setProgressPercent(Math.max(Math.min(run.getProgressPercent(), 99), pageProgress));
            releasePageLock(run, pageId);
            ActionRun savedRun = runRepository.save(run);
            schedulePageReindexAfterCommit(run.getProjectId(), imported.xmlPageIds());
            actionAuditService.record("ACTION_RUN_PAGE_RESULT_IMPORTED", "SUCCESS",
                    run.getCreatedByUserId(), run.getProcessorDefinition().getId(), run.getId(), run.getWorkspaceId(), run.getProjectId(),
                    Map.of("pageId", pageId, "resultCount", imported.stored().size()));
            if (outcome.status() == PageOutcomeStatus.SUCCEEDED) {
                publishActionPageResultAfterCommit(savedRun, pageId, imported.resultTypes());
            } else {
                realtimePublisher.publishPageSettled(savedRun, pageId);
            }
            metrics.recordPageImport(importStartedNanos, resultFiles.size());
            return responseMapper.toRunResponse(savedRun);
        } catch (IOException | RuntimeException e) {
            scheduleResultImportFailureAfterRollback(run.getId(), describeException(e));
            throw e;
        } finally {
            workspaceQuotaGuardService.syncUsageAndReleaseReservation(run.getWorkspaceId(), reservedBytes);
        }
    }

    private void updatePageSettlement(ActionRun run, String pageId, String message) {
        reportService.refresh(run);
        long settled = pageResultRepository.countByRunId(run.getId());
        int total = payloadService.readPageIds(run).size();
        run.setProgressPercent(Math.max(Math.min(run.getProgressPercent(), 99), (int) Math.min(99, settled * 100 / Math.max(1, total))));
        run.setStatus(Status.RUNNING);
        run.setStatusMessage(message);
        releasePageLock(run, pageId);
        runRepository.saveAndFlush(run);
        realtimePublisher.publishPageSettled(run, pageId);
    }

    private ActionDto.RunResponse receiveLegacyBulkResults(ActionRun run,
                                                           ActionDto.ResultManifest manifest,
                                                           List<ActionDto.ResultFile> resultFiles,
                                                           MultiValueMap<String, MultipartFile> files,
                                                           Set<String> pageIds,
                                                           String resultStatus,
                                                           ActionDto.RunReport report) throws IOException {
        validateResultManifest(resultFiles, files);
        validateResultAuthorization(run, resultFiles, pageIds);
        Map<String, PageOutcome> outcomes = new LinkedHashMap<>();
        if (report != null) report.pageOutcomes().forEach(outcome -> outcomes.put(outcome.pageId(), outcome));
        for (ActionDto.ResultFile file : resultFiles) {
            if (file.pageId() != null) {
                PageOutcome outcome = outcomes.get(file.pageId());
                if (outcome != null && outcome.status() != PageOutcomeStatus.SUCCEEDED) {
                    throw new IllegalArgumentException("Failed and skipped pages cannot return files");
                }
            }
        }
        Map<String, List<ActionDto.ResultFile>> groups = new LinkedHashMap<>();
        resultFiles.forEach(file -> groups.computeIfAbsent(file.pageId(), ignored -> new ArrayList<>()).add(file));
        outcomes.keySet().forEach(id -> groups.computeIfAbsent(id, ignored -> new ArrayList<>()));
        // Prepare every group before storing anything. Only explicit content errors are recoverable.
        Map<String, PreparedResults> prepared = new LinkedHashMap<>();
        Map<String, String> rejected = new LinkedHashMap<>();
        for (var group : groups.entrySet()) {
            try {
                prepared.put(group.getKey(), prepareResultFiles(run, group.getValue(), files));
            } catch (InvalidPageOutput error) {
                if (group.getKey() == null) throw new IllegalArgumentException(error.getMessage());
                String reason = limit(redactProcessorSecrets(error.getMessage()), 4000);
                rejected.put(group.getKey(), reason);
                outcomes.put(group.getKey(), new PageOutcome(group.getKey(), null, PageOutcomeStatus.FAILED, reason, List.of()));
            }
        }
        run.setStatus(Status.IMPORTING_RESULTS);
        run.setStatusMessage("Importing results");
        runRepository.saveAndFlush(run);
        long reservedBytes = 0L;
        try {
            reservedBytes = workspaceQuotaGuardService.reserveBytesOrThrow(
                    run.getWorkspaceId(), resultUploadBytes(resultFiles.stream()
                            .filter(file -> !rejected.containsKey(file.pageId())).toList(), files), "larex-action-result");
            List<Map<String, Object>> stored = new ArrayList<>();
            Set<String> xmlPageIds = new LinkedHashSet<>();
            for (var group : groups.entrySet()) {
                String id = group.getKey();
                ImportResult imported = rejected.containsKey(id)
                        ? new ImportResult(List.of(), Set.of(), Set.of())
                        : importResultFiles(run, group.getValue(), files, pageIds, prepared.get(id));
                stored.addAll(imported.stored());
                xmlPageIds.addAll(imported.xmlPageIds());
                if (id != null) {
                    PageOutcome outcome = outcomes.getOrDefault(id, reportService.validateOutcome(null, id));
                    reportService.record(run, outcome, imported.stored(), rejected.containsKey(id));
                }
            }
            run.setResultSummaryJson(payloadService.writeJson(stored));
            schedulePageReindexAfterCommit(run.getProjectId(), xmlPageIds);
            return finalizeResultRun(run, "failed".equals(resultStatus) ? Status.FAILED : Status.COMPLETED,
                    manifest.message(), stored.size());
        } catch (IOException | RuntimeException error) {
            scheduleResultImportFailureAfterRollback(run.getId(), describeException(error));
            throw error;
        } finally {
            workspaceQuotaGuardService.syncUsageAndReleaseReservation(run.getWorkspaceId(), reservedBytes);
        }
    }

    private void validateResultAuthorization(ActionRun run, List<ActionDto.ResultFile> files, Set<String> pageIds) {
        Set<String> imageKeys = new HashSet<>();
        List<String> declaredVariants = null;
        for (ActionDto.ResultFile file : files) {
            String type = normalize(file.type());
            switch (type) {
                case "xml" -> {
                    requireResultPageInScope(file.pageId(), pageIds);
                    if (!run.getProcessorDefinition().isOutputsXml()) throw new SecurityException("XML outputs are not declared for this processor");
                }
                case "image", "images" -> {
                    requireResultPageInScope(file.pageId(), pageIds);
                    if (!run.getProcessorDefinition().isOutputsImages()) throw new SecurityException("Image outputs are not declared for this processor");
                    if (declaredVariants == null) declaredVariants = definitionService.readOutputImageVariants(run.getProcessorDefinition());
                    String variant = resolveImageVariant(file, declaredVariants);
                    if (!imageKeys.add(file.pageId() + "\u0000" + variant)) {
                        throw new IllegalArgumentException("Duplicate image result variant " + variant + " for page " + file.pageId());
                    }
                }
                case "file", "files" -> {
                    if (!run.getProcessorDefinition().isOutputsFiles()) throw new SecurityException("File outputs are not declared for this processor");
                    if (file.pageId() != null) requireResultPageInScope(file.pageId(), pageIds);
                }
                default -> throw new IllegalArgumentException("Unsupported result type: " + file.type());
            }
        }
    }

    private PreparedResults prepareResultFiles(ActionRun run, List<ActionDto.ResultFile> results,
                                               MultiValueMap<String, MultipartFile> files) throws IOException {
        Map<String, String> versions = new LinkedHashMap<>();
        Map<String, PageDto> scoped = new LinkedHashMap<>();
        for (ActionDto.ResultFile result : results) {
            MultipartFile file = resolveMultipart(files, result.fieldName());
            String type = normalize(result.type());
            if ("xml".equals(type)) {
                var validation = pageXmlValidationService.validatePageXml(file.getResource());
                if (!validation.valid()) {
                    if (validation.errors().stream().anyMatch(error -> Set.of("XML_READ_ERROR", "XSD_NOT_AVAILABLE").contains(error.code()))) {
                        throw new IOException("PAGE XML validation infrastructure unavailable");
                    }
                    String details = validation.errors().stream().limit(3)
                            .map(error -> "line " + error.line() + ": " + error.message()).collect(Collectors.joining("; "));
                    throw new InvalidPageOutput("Result XML is invalid" + (details.isBlank() ? "" : ": " + details));
                }
                versions.put(result.fieldName(), validation.pageVersion());
                if (payloadService.readTargetSelection(run).type() != ActionTarget.PAGE) {
                    scoped.put(result.fieldName(), prepareScopedXmlResult(run, result, file));
                }
            } else if ("image".equals(type) || "images".equals(type)) {
                if (file.getContentType() == null || !file.getContentType().startsWith("image/")) {
                    throw new InvalidPageOutput("Image result has an invalid content type");
                }
                try (var stream = file.getInputStream()) {
                    if (ImageIO.read(stream) == null) throw new InvalidPageOutput("Image result could not be decoded");
                } catch (javax.imageio.IIOException error) {
                    throw new InvalidPageOutput("Image result could not be decoded");
                }
            }
        }
        return new PreparedResults(versions, scoped);
    }

    private record PreparedResults(Map<String, String> xmlVersions, Map<String, PageDto> scopedXml) {}

    private static class InvalidPageOutput extends RuntimeException {
        InvalidPageOutput(String message) { super(message); }
    }

    private ImportResult importResultFiles(ActionRun run,
                                           List<ActionDto.ResultFile> resultFiles,
                                           MultiValueMap<String, MultipartFile> files,
                                           Set<String> pageIds, PreparedResults prepared) throws IOException {
        ActionProcessorDefinition definition = run.getProcessorDefinition();
        List<Map<String, Object>> stored = new ArrayList<>();
        Set<String> xmlPageIds = new LinkedHashSet<>();
        Set<String> resultTypes = new LinkedHashSet<>();
        for (ActionDto.ResultFile resultFile : resultFiles) {
            MultipartFile file = resolveMultipart(files, resultFile.fieldName());
            String type = normalize(resultFile.type());
            if ("xml".equals(type)) {
                requireResultPageInScope(resultFile.pageId(), pageIds);
                if (!definition.isOutputsXml()) {
                    throw new SecurityException("XML outputs are not declared for this processor");
                }
                stored.add(storeXmlResult(run, resultFile, file, prepared.xmlVersions().get(resultFile.fieldName()), prepared.scopedXml().get(resultFile.fieldName())));
                xmlPageIds.add(resultFile.pageId());
                resultTypes.add("xml");
            } else if ("image".equals(type) || "images".equals(type)) {
                requireResultPageInScope(resultFile.pageId(), pageIds);
                if (!definition.isOutputsImages()) {
                    throw new SecurityException("Image outputs are not declared for this processor");
                }
                stored.add(storeImageResult(run, resultFile, file));
                resultTypes.add("image");
            } else if ("file".equals(type) || "files".equals(type)) {
                if (!definition.isOutputsFiles()) {
                    throw new SecurityException("File outputs are not declared for this processor");
                }
                if (resultFile.pageId() != null && !pageIds.contains(resultFile.pageId())) {
                    throw new SecurityException("Result page is outside this run scope");
                }
                stored.add(actionOutputService.storeResultFile(run, resultFile, file));
                resultTypes.add("file");
            } else {
                throw new IllegalArgumentException("Unsupported result type: " + resultFile.type());
            }
        }
        return new ImportResult(stored, xmlPageIds, resultTypes);
    }

    private void requireResultPageInScope(String pageId, Set<String> pageIds) {
        if (pageId == null || !pageIds.contains(pageId)) {
            throw new SecurityException("Result page is outside this run scope");
        }
    }

    private ActionDto.RunResponse finalizeResultRun(ActionRun run, Status status, String message, int resultCount) {
        boolean processingFinished = status == Status.COMPLETED;
        if (processingFinished) status = reportService.completionStatus(run);
        run.setStatus(status);
        if (run.getRunReportJson() != null || pageResultRepository.existsByRunId(run.getId())) reportService.refresh(run);
        String safeMessage = limit(redactProcessorSecrets(message), 2000);
        run.setStatusMessage(safeMessage);
        if (status == Status.FAILED) {
            run.setErrorMessage(limit(
                    safeMessage == null || safeMessage.isBlank() ? "Processor reported a failed result" : safeMessage,
                    4000
            ));
        }
        run.setProgressPercent(processingFinished ? 100 : run.getProgressPercent());
        run.setCompletedAt(LocalDateTime.now());
        if (run.getKind() == ActionRun.Kind.PROCESSING || run.isFileEvaluation()) {
            if (status.isCompleted()) {
                actionOutputService.finalizeDraft(run.getId(), run.getCompletedAt());
            } else {
                actionOutputService.discardDraft(run.getId());
            }
        }
        expireRunSecret(run);
        releaseLocks(run);
        ActionRun savedRun = runRepository.save(run);
        actionAuditService.record(status.isCompleted() ? "ACTION_RUN_COMPLETE" : "ACTION_RUN_RESULT_FAILED",
                status == Status.COMPLETED_WITH_ISSUES ? "WARNING" : status.isCompleted() ? "SUCCESS" : "FAILURE",
                run.getCreatedByUserId(), run.getProcessorDefinition().getId(), run.getId(), run.getWorkspaceId(), run.getProjectId(),
                Map.of("resultCount", resultCount));
        publishActionRunUpdatedAfterCommit(savedRun);
        dispatchQueuedRunsAfterCommit();
        return responseMapper.toRunResponse(savedRun);
    }

    private Map<String, Object> storeXmlResult(ActionRun run, ActionDto.ResultFile resultFile, MultipartFile file,
                                                String pageVersion, PageDto scopedXml) throws IOException {
        ActionDto.TargetSelection targetSelection = payloadService.readTargetSelection(run);
        if (targetSelection.type() != ActionTarget.PAGE) {
            PageXml existingXml = primaryPageXml(resultFile.pageId());
            annotationProcessingService.saveAnnotationToXml(existingXml.getId(), scopedXml, run.getCreatedByUserId());
            workspaceQuotaRefreshService.scheduleUsageRefresh(run.getWorkspaceId());
            return Map.of("type", "xml", "scope", targetSelection.type().name(), "pageId", resultFile.pageId(), "fileId", existingXml.getId());
        }
        Page page = pageRepository.findByIdAndProjectId(resultFile.pageId(), run.getProjectId())
                .orElseThrow(() -> new IllegalArgumentException("Page not found"));
        String originalName = chooseFileName(resultFile.fileName(), file.getOriginalFilename(), page.getName() + ".xml");
        Optional<PageXml> existing = pageXmlRepository.findByPage_Id(page.getId());
        var storedFile = fileStorageService.storeMultipartFile(new RenamedMultipartFile(file, originalName, "application/xml"),
                run.getWorkspaceId(), run.getProjectId(), StoredFileType.XML, run.getCreatedByUserId());
        String baseName = baseName(storedFile.originalFilename());

        PageXml pageXml;
        if (existing.isEmpty()) {
            pageXml = new PageXml(
                    storedFile.originalFilename(),
                    storedFile.storagePath(),
                    storedFile.mimeType(),
                    storedFile.sizeBytes(),
                    "original",
                    baseName,
                    XmlSchema.PAGE_XML,
                    pageVersion,
                    page
            );
        } else {
            pageXml = existing.orElseThrow();
            String previousPath = pageXml.getFilePath();
            pageXmlVersionService.createVersion(pageXml.getId(), run.getCreatedByUserId(), "Before LAREX Action " + run.getId());
            pageXml.setFileName(storedFile.originalFilename());
            pageXml.setFilePath(storedFile.storagePath());
            pageXml.setMimeType(storedFile.mimeType());
            pageXml.setFileSize(storedFile.sizeBytes());
            pageXml.setVariant("original");
            pageXml.setBaseName(baseName);
            pageXml.setSchema(XmlSchema.PAGE_XML);
            pageXml.setSchemaVersion(pageVersion);
            pageXml.setPage(page);
            annotationReadCache.evict(pageXml.getId());
            deleteStoredFilesAfterCommit(List.of(previousPath));
        }

        pageXml = pageXmlRepository.save(pageXml);
        pageXmlCanonicalizationService.canonicalizeAtIngest(pageXml, run.getCreatedByUserId(), "LAREX Action " + run.getId(), false);
        linkedDatasetItemSync.relink(pageXml);
        workspaceQuotaRefreshService.scheduleUsageRefresh(run.getWorkspaceId());
        return Map.of("type", "xml", "pageId", page.getId(), "fileId", pageXml.getId(), "variant", pageXml.getVariant());
    }

    private PageDto prepareScopedXmlResult(ActionRun run, ActionDto.ResultFile resultFile, MultipartFile file) throws IOException {
        ActionDto.TargetSelection targetSelection = payloadService.readTargetSelection(run);
        PageXml existingXml = primaryPageXml(resultFile.pageId());
        PageDto existing = annotationProcessingService.parseXmlToAnnotation(existingXml.getId());
        PageDto incoming = parseResultPageXml(file, existingXml);
        PageDto merged;
        if (targetSelection.type() == ActionTarget.REGION) {
            Set<String> selectedRegionIds = targetSelection.pages().stream()
                    .filter(page -> resultFile.pageId().equals(page.pageId()))
                    .flatMap(page -> safeList(page.regionIds()).stream())
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            if (selectedRegionIds.isEmpty()) {
                throw new SecurityException("Scoped XML result has no selected region target scope");
            }
            try {
                merged = resultPageMergeService.replaceTargetRegions(existing, incoming, selectedRegionIds);
            } catch (IllegalArgumentException error) { throw new InvalidPageOutput(error.getMessage()); }
        } else if (targetSelection.type() == ActionTarget.TEXT_LINE) {
            Set<String> selectedTextLineIds = targetSelection.pages().stream()
                    .filter(page -> resultFile.pageId().equals(page.pageId()))
                    .flatMap(page -> safeList(page.textLineIds()).stream())
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            if (selectedTextLineIds.isEmpty()) {
                throw new SecurityException("Scoped XML result has no selected textline target scope");
            }
            try {
                merged = resultPageMergeService.replaceTargetTextLines(existing, incoming, selectedTextLineIds);
            } catch (IllegalArgumentException error) { throw new InvalidPageOutput(error.getMessage()); }
        } else {
            merged = incoming;
        }
        return merged;
    }

    private void schedulePageReindexAfterCommit(String projectId, Set<String> pageIds) {
        if (pageIds == null || pageIds.isEmpty()) {
            return;
        }
        Set<String> ids = new LinkedHashSet<>(pageIds);
        Runnable task = () -> {
            for (String pageId : ids) {
                boolean acquiredIndexingSlot = pageIndexStatusTracker.markIndexingIfAbsent(pageId);
                String finalStatus = "UNINDEXED";
                try {
                    if (acquiredIndexingSlot) {
                        publishIndexUpdate(projectId, pageId, "INDEXING");
                    }
                    Page page = pageRepository.findById(pageId).orElse(null);
                    if (page != null) {
                        pageFilterIndexService.indexPageFromXml(page);
                        finalStatus = "INDEXED";
                    }
                } catch (Exception e) {
                    log.warn("Failed to index page {} after LAREX Action result import: {}", pageId, e.getMessage(), e);
                } finally {
                    if (acquiredIndexingSlot) {
                        pageIndexStatusTracker.clearIndexing(pageId);
                        publishIndexUpdate(projectId, pageId, finalStatus);
                    }
                }
            }
            lexiconRebuildScheduler.scheduleRebuild(projectId);
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    executeResultImportTaskWithBackpressure(task, "page reindex", true);
                }
            });
        } else {
            executeResultImportTaskWithBackpressure(task, "page reindex", true);
        }
    }

    private void publishIndexUpdate(String projectId, String pageId, String status) {
        jobRealtimePublisher.publish("PAGE_INDEX", pageId, null, projectId, status, null);
    }

    private void deleteStoredFilesAfterCommit(Collection<String> storagePaths) {
        if (storagePaths == null || storagePaths.isEmpty()) {
            return;
        }
        List<String> paths = storagePaths.stream()
                .filter(path -> path != null && !path.isBlank())
                .distinct()
                .toList();
        if (paths.isEmpty()) {
            return;
        }
        Runnable task = () -> fileStorageService.deleteUnreferencedStoredFiles(paths);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    executeResultImportTaskWithBackpressure(task, "replaced file cleanup", false);
                }
            });
        } else {
            task.run();
        }
    }

    private void scheduleResultImportFailureAfterRollback(String runId, String failureMessage) {
        Runnable task = () -> persistResultImportFailure(runId, failureMessage);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == TransactionSynchronization.STATUS_ROLLED_BACK) {
                        executeResultImportTaskWithBackpressure(task, "result import failure persistence", true);
                    }
                }
            });
        } else {
            task.run();
        }
    }

    private void executeResultImportTaskWithBackpressure(Runnable task,
                                                         String taskDescription,
                                                         boolean requiresNewTransaction) {
        try {
            importTaskExecutor.execute(task);
        } catch (TaskRejectedException rejected) {
            log.warn("Import task executor saturated while scheduling LAREX Action {}; running on the caller thread",
                    taskDescription);
            try {
                if (requiresNewTransaction) {
                    resultImportTransactionTemplate.executeWithoutResult(status -> task.run());
                } else {
                    task.run();
                }
            } catch (RuntimeException taskFailure) {
                log.error("LAREX Action {} failed while running on the caller thread: {}",
                        taskDescription, describeException(taskFailure), taskFailure);
            }
        }
    }

    private void persistResultImportFailure(String runId, String failureMessage) {
        try {
            ActionRun run = runRepository.findWithProcessorDefinitionById(runId).orElse(null);
            if (run == null || run.getStatus().isTerminal()) {
                return;
            }
            run.setStatus(Status.FAILED);
            run.setStatusMessage("Result import failed");
            run.setErrorMessage(limit(failureMessage, 4000));
            run.setCompletedAt(LocalDateTime.now());
            expireRunSecret(run);
            releaseLocks(run);
            actionOutputService.discardDraft(run.getId());
            runRepository.save(run);
            publishActionRunUpdatedAfterCommit(run);
            actionAuditService.record("ACTION_RUN_RESULT_IMPORT_FAILED", "FAILURE", run.getCreatedByUserId(),
                    run.getProcessorDefinition().getId(), run.getId(), run.getWorkspaceId(), run.getProjectId(),
                    Map.of("error", limit(failureMessage, 1000)));
            dispatchQueuedRunsAsync();
        } catch (Exception persistFailure) {
            log.warn("Failed to persist LAREX Action result import failure for run {}: {}",
                    runId, describeException(persistFailure), persistFailure);
        }
    }

    private Map<String, Object> storeImageResult(ActionRun run, ActionDto.ResultFile resultFile, MultipartFile file) throws IOException {
        Page page = pageRepository.findByIdAndProjectId(resultFile.pageId(), run.getProjectId())
                .orElseThrow(() -> new IllegalArgumentException("Page not found"));
        String variant = resolveImageVariant(resultFile, definitionService.readOutputImageVariants(run.getProcessorDefinition()));
        String originalName = chooseFileName(resultFile.fileName(), file.getOriginalFilename(), page.getName() + "-" + variant);
        var storedFile = fileStorageService.storeMultipartFile(new RenamedMultipartFile(file, originalName, file.getContentType()),
                run.getWorkspaceId(), run.getProjectId(), StoredFileType.IMG, run.getCreatedByUserId());
        List<PageImage> existing = pageImageRepository.findByPageIdAndVariant(page.getId(), variant);
        List<String> replacedStoragePaths = new ArrayList<>();
        for (PageImage image : existing) {
            replacedStoragePaths.add(image.getFilePath());
            if (image.getThumbnailPath() != null) {
                replacedStoragePaths.add(image.getThumbnailPath());
            }
            pageImageRepository.delete(image);
        }
        deleteStoredFilesAfterCommit(replacedStoragePaths);

        ImageFileUtils.ImageNameInfo nameInfo = ImageFileUtils.parseImageName(storedFile.originalFilename());
        PageImage pageImage = new PageImage(
                storedFile.originalFilename(),
                storedFile.storagePath(),
                storedFile.mimeType(),
                storedFile.sizeBytes(),
                variant,
                nameInfo.baseName(),
                page
        );
        pageImage.setImageType(storedFile.imageType());
        pageImage = pageImageRepository.save(pageImage);
        String thumbnailPath = thumbnailService.generateThumbnail(storedFile.storagePath());
        if (thumbnailPath != null) {
            pageImage.setThumbnailPath(thumbnailPath);
            pageImage = pageImageRepository.save(pageImage);
        }
        workspaceQuotaRefreshService.scheduleUsageRefresh(run.getWorkspaceId());
        return Map.of("type", "image", "pageId", page.getId(), "fileId", pageImage.getId(), "variant", variant);
    }

    private PageDto parseResultPageXml(MultipartFile file, PageXml existingXml) throws IOException {
        Path tempPath = Files.createTempFile("larex-action-layout-", ".xml");
        try {
            file.transferTo(tempPath);
            return pageXmlToAnnotationParser.parse(tempPath, existingXml);
        } finally {
            Files.deleteIfExists(tempPath);
        }
    }

    private PageXml primaryPageXml(String pageId) {
        return pageXmlRepository.findByPage_Id(pageId)
                .filter(xml -> xml.getSchema() == XmlSchema.PAGE_XML)
                .orElseThrow(() -> new IllegalArgumentException("No PAGE XML found for page " + pageId));
    }

    private void dispatchQueuedRunsAsync() {
        importTaskExecutor.execute(() -> {
            for (String runId : runRepository.findIdsByStatusOrderByCreatedAsc(Status.QUEUED)) {
                try {
                    tryActivateQueuedRun(runId);
                } catch (RuntimeException error) {
                    log.warn("Failed to promote queued LAREX Action run {}: {}", runId, describeException(error), error);
                }
            }
        });
    }

    private void dispatchQueuedRunsAfterCommit() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            dispatchQueuedRunsAsync();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                dispatchQueuedRunsAsync();
            }
        });
    }

    private void tryActivateQueuedRun(String runId) {
        transactionTemplate.executeWithoutResult(status -> {
            String definitionId = runRepository.findProcessorDefinitionIdById(runId).orElse(null);
            if (definitionId == null) {
                return;
            }
            ActionProcessorDefinition definition = definitionRepository.findByIdForUpdate(definitionId).orElseThrow();
            if (runRepository.claimQueuedRunId(runId).isEmpty()) {
                return;
            }

            ActionRun run = runRepository.findWithProcessorDefinitionByIdForUpdate(runId).orElse(null);
            if (run == null || run.getStatus() != Status.QUEUED) {
                return;
            }
            if (run.isCancelRequested() || run.getStatus() == Status.CANCELLED) {
                return;
            }

            run.setProcessorDefinition(definition);
            if (!isRunActivated(run)) {
                failWaitingRun(run);
                return;
            }

            Project project = isDatasetAction(run) || run.getKind() == ActionRun.Kind.INTEGRATION
                    ? null : requireProjectForUpdate(run.getWorkspaceId(), run.getProjectId());
            List<Page> pages = isDatasetAction(run) || run.getKind() == ActionRun.Kind.INTEGRATION
                    ? List.of() : resolveRunPagesForUpdate(run.getProjectId(), payloadService.readPageIds(run));
            ConcurrencyDecision concurrency = evaluateConcurrency(definition, run.getWorkspaceId(), run.getProjectId());
            if (!concurrency.available() || (run.getKind() == ActionRun.Kind.PROCESSING && hasBlockingLocks(project, pages,
                    workspaceAccessService.canReviewPages(run.getWorkspaceId(), run.getCreatedByUserId())))) {
                return;
            }
            if (run.getPublicApiBaseUrl() == null || run.getPublicApiBaseUrl().isBlank()) {
                run.setStatus(Status.FAILED);
                run.setStatusMessage("Queued run failed");
                run.setErrorMessage("Queued Action run is missing its public API base URL");
                run.setCompletedAt(LocalDateTime.now());
                expireRunSecret(run);
                if (run.getKind() == ActionRun.Kind.PROCESSING || run.isFileEvaluation()) {
                    actionOutputService.discardDraft(run.getId());
                }
                releaseLocks(run);
                runRepository.save(run);
                publishActionRunUpdatedAfterCommit(run);
                actionAuditService.record("ACTION_RUN_QUEUE_FAILED", "FAILURE", run.getCreatedByUserId(),
                        run.getProcessorDefinition().getId(), run.getId(), run.getWorkspaceId(), run.getProjectId(),
                        Map.of("error", "Queued Action run is missing its public API base URL"));
                return;
            }

            String rawSecret = issueRunSecret(run);
            run.setStatus(Status.PENDING);
            run.setStatusMessage("Created");
            if (run.getKind() == ActionRun.Kind.PROCESSING) {
                applyLocks(project, pages, run);
            }
            ActionRun savedRun = runRepository.saveAndFlush(run);
            publishActionRunUpdatedAfterCommit(savedRun);
            actionAuditService.record("ACTION_RUN_QUEUE_DEQUEUED", "SUCCESS", run.getCreatedByUserId(),
                    definition.getId(), run.getId(), run.getWorkspaceId(), run.getProjectId(),
                    Map.of("pageCount", pages.size()));
            dispatchAfterCommit(savedRun.getId(), rawSecret, savedRun.getPublicApiBaseUrl());
        });
    }

    private boolean isRunActivated(ActionRun run) {
        return activationService.isActivated(run.getProcessorDefinition(), run.getWorkspaceId(),
                isDatasetAction(run) ? null : run.getProjectId());
    }

    private void failWaitingRun(ActionRun run) {
        run.setStatus(Status.FAILED);
        run.setStatusMessage("Action is no longer enabled");
        run.setErrorMessage("Action is disabled, outside workspace scope, or no longer assigned to this workspace or project");
        run.setCompletedAt(LocalDateTime.now());
        expireRunSecret(run);
        releaseLocks(run);
        if (run.getKind() == ActionRun.Kind.PROCESSING || run.isFileEvaluation()) {
            actionOutputService.discardDraft(run.getId());
        }
        runRepository.save(run);
        publishActionRunUpdatedAfterCommit(run);
        actionAuditService.record("ACTION_RUN_ACTIVATION_REVOKED", "FAILURE", run.getCreatedByUserId(),
                run.getProcessorDefinition().getId(), run.getId(), run.getWorkspaceId(), run.getProjectId(), Map.of());
    }

    private void dispatchAsync(String runId, String rawSecret, String publicApiBaseUrl) {
        dispatchAttemptAsync(runId, rawSecret, publicApiBaseUrl, 1,
                Math.max(1, actionProperties.getDispatch().getMaxAttempts()));
    }

    private void dispatchAttemptAsync(String runId, String rawSecret, String publicApiBaseUrl, int attempt, int attempts) {
        importTaskExecutor.execute(() -> {
            try {
                dispatch(runId, rawSecret, publicApiBaseUrl, attempt, attempts);
            } catch (Exception error) {
                log.warn("Failed to dispatch LAREX Action run {} on attempt {}/{}: {}",
                        runId, attempt, attempts, describeException(error), error);
                if (attempt < attempts && !isRunCancelled(runId)) {
                    actionResultTaskScheduler.schedule(
                            () -> dispatchAttemptAsync(runId, rawSecret, publicApiBaseUrl, attempt + 1, attempts),
                            java.time.Instant.now().plusMillis(Math.max(0, actionProperties.getDispatch().getRetryBackoffMs()))
                    );
                    return;
                }
                markDispatchFailed(runId, error);
            }
        });
    }

    private void dispatchAfterCommit(String runId, String rawSecret, String publicApiBaseUrl) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            dispatchAsync(runId, rawSecret, publicApiBaseUrl);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                dispatchAsync(runId, rawSecret, publicApiBaseUrl);
            }
        });
    }

    private void dispatch(String runId, String rawSecret, String publicApiBaseUrl, int attempt, int attempts) throws IOException, InterruptedException {
        ActionRun run = transactionTemplate.execute(status -> {
            String definitionId = runRepository.findProcessorDefinitionIdById(runId)
                    .orElseThrow(() -> new IllegalStateException("Action run not found"));
            ActionProcessorDefinition definition = definitionRepository.findByIdForUpdate(definitionId).orElseThrow();
            ActionRun lockedRun = runRepository.findWithProcessorDefinitionByIdForUpdate(runId)
                    .orElseThrow(() -> new IllegalStateException("Action run not found"));
            if (lockedRun.getStatus() == Status.PENDING) {
                lockedRun.setProcessorDefinition(definition);
                if (!isRunActivated(lockedRun)) {
                    failWaitingRun(lockedRun);
                    return null;
                }
                lockedRun.setStatus(Status.DISPATCHING);
                lockedRun.setStatusMessage("Dispatching");
                runRepository.save(lockedRun);
                publishActionRunUpdatedAfterCommit(lockedRun);
            }
            return lockedRun;
        });
        if (run == null) return;
        if (run.getStatus().isTerminal()) {
            if (run.getStatus() == Status.CANCELLED) dispatchQueuedRunsAsync();
            return;
        }
        if (run.isCancelRequested() || run.getStatus() == Status.CANCEL_REQUESTED) {
            finalizeCancelledRun(run, "Cancelled");
            runRepository.save(run);
            publishActionRunUpdatedAfterCommit(run);
            dispatchQueuedRunsAsync();
            return;
        }
        ActionProcessorDefinition definition = run.getProcessorDefinition();
        Map<String, Object> runParameters = payloadService.readObjectMap(run.getParametersJson());
        boolean datasetAction = isDatasetAction(run);
        ActionDto.ImageVariantSelection imageVariantSelection = datasetAction ? null : payloadService.readImageVariantSelection(runParameters);
        ActionTarget target = datasetAction ? null : payloadService.readTargetSelection(run).type();
        ActionDto.InputRequirements inputRequirements = datasetAction ? null : inputRequirementsForRun(run);
        List<String> processorPageIds = datasetAction ? List.of() : run.getKind() == ActionRun.Kind.INTEGRATION
                ? payloadService.readPageIds(run) : processorPageIds(run, definition, imageVariantSelection, target);
        if (Boolean.TRUE.equals(runParameters.get(ActionRunPayloadService.REQUIRE_ALL_PAGES_PARAMETER_KEY))
                && !new LinkedHashSet<>(processorPageIds).equals(new LinkedHashSet<>(payloadService.readPageIds(run)))) {
            var missing = payloadService.readPageIds(run).stream().filter(id -> !processorPageIds.contains(id)).toList();
            markDispatchFailed(runId, new IllegalStateException("Workflow step " + definition.getName()
                    + " no longer has required image types " + inputRequirements.images().imageTypes() + " or other inputs for pages: " + missing));
            return;
        }
        Set<String> processorPageIdSet = new LinkedHashSet<>(processorPageIds);
        if (attempt > 1 && run.getStatus() == Status.DISPATCHING) {
            run.setStatusMessage("Dispatching (attempt " + attempt + "/" + attempts + ")");
            runRepository.save(run);
            publishActionRunUpdatedAfterCommit(run);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", run.getId());
        payload.put("protocolVersion", ACTION_PROTOCOL_VERSION);
        payload.put("processorId", definition.getProcessorKey());
        payload.put("workspaceId", run.getWorkspaceId());
        payload.put("kind", run.getKind().name());
        payload.put("projectId", run.getProjectId());
        payload.put("datasetId", run.getDatasetId());
        payload.put("pageIds", processorPageIds);
        payload.put("datasetItemIds", run.getKind() == ActionRun.Kind.INTEGRATION
                ? (datasetAction ? trainingSnapshotService.integrationInputs(run.getId()).stream().map(ActionInputSnapshot::getInputId).distinct().toList() : List.of())
                : trainingInputRepository.findByRunIdOrderByCreatedAsc(run.getId()).stream().map(ActionTrainingInput::getDatasetItemId).distinct().toList());
        payload.put("targetSelection", datasetAction ? null : buildMachineTargetSelection(run, processorPageIdSet));
        payload.put("parameters", payloadService.processorParameters(runParameters));
        payload.put("inputRequirements", run.getKind() == ActionRun.Kind.INTEGRATION
                ? payloadService.readSnapshotInputRequirements(run)
                : datasetAction ? datasetInputRequirements(run) : resolvedInputRequirements(inputRequirements, target));
        payload.put("imageVariantSelection", imageVariantSelection);
        payload.put("capabilities", Map.of(
                "incrementalPageResults", run.getKind() == ActionRun.Kind.PROCESSING,
                "customFileResults", run.getKind() == ActionRun.Kind.PROCESSING || run.isFileEvaluation(),
                "evaluationReports", run.getKind() == ActionRun.Kind.EVALUATION && !run.isFileEvaluation(),
                "runReports", true));
        if (run.getKind() == ActionRun.Kind.EVALUATION) payload.put("evaluationOutputMode", run.getEvaluationOutputMode());
        payload.put("secret", rawSecret);
        payload.put("pullUrl", publicApiBaseUrl + "/public/actions/runs/" + run.getId() + "/input");
        payload.put("heartbeatUrl", publicApiBaseUrl + "/public/actions/runs/" + run.getId() + "/heartbeat");
        payload.put("heartbeatTimeoutSeconds", heartbeatTimeout().toSeconds());
        payload.put("resultUrl", publicApiBaseUrl + "/public/actions/runs/" + run.getId() + "/results");

        definitionService.requireEndpointUrlAllowed(definition.getEndpointUrl());
        URI endpointUri = URI.create(definition.getEndpointUrl());
        String body = payloadService.writeJson(payload);
        Map<String, String> authHeaders = endpointAuthService.buildDispatchHeaders(
                definitionService.readParsedDocument(definition).endpoint().auth(),
                definition.getProcessorKey(),
                run.getId(),
                endpointUri,
                generateOpaqueToken(18),
                body
        );

        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(endpointUri)
                .version(HttpClient.Version.HTTP_1_1)
                .timeout(Duration.ofSeconds(definition.getEndpointTimeoutSeconds()))
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        authHeaders.forEach(requestBuilder::header);
        HttpRequest request = requestBuilder.build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IOException("Could not connect to Action endpoint " + endpointUri + ": " + describeException(e), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedException("Interrupted while dispatching Action endpoint " + endpointUri);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Processor dispatch to " + endpointUri + " failed with HTTP " + response.statusCode());
        }

        run = runRepository.findById(runId).orElseThrow();
        if (run.getStatus().isTerminal()) {
            if (run.getStatus() == Status.CANCELLED) dispatchQueuedRunsAsync();
            return;
        }
        if (run.isCancelRequested() || run.getStatus() == Status.CANCEL_REQUESTED) {
            run.setStatus(Status.CANCEL_REQUESTED);
            run.setStatusMessage("Cancellation requested");
            runRepository.save(run);
            publishActionRunUpdatedAfterCommit(run);
            return;
        }
        run.setStatus(Status.RUNNING);
        run.setStatusMessage("Dispatched");
        run.setLastHeartbeatAt(LocalDateTime.now());
        runRepository.save(run);
        publishActionRunUpdatedAfterCommit(run);
        actionAuditService.record("ACTION_RUN_DISPATCH", "SUCCESS", run.getCreatedByUserId(), definition.getId(), run.getId(),
                run.getWorkspaceId(), run.getProjectId(), Map.of("attempt", attempt));
    }

    private void markDispatchFailed(String runId, Exception e) {
        transactionTemplate.executeWithoutResult(status -> markDispatchFailedInTransaction(runId, e));
    }

    private void markDispatchFailedInTransaction(String runId, Exception e) {
        ActionRun run = runRepository.findById(runId).orElse(null);
        if (run == null) {
            return;
        }
        if (run.getStatus().isTerminal()) {
            return;
        }
        if (run.isCancelRequested() || run.getStatus() == Status.CANCEL_REQUESTED) {
            run.setStatus(Status.CANCEL_REQUESTED);
            run.setStatusMessage("Cancellation requested");
            runRepository.save(run);
            publishActionRunUpdatedAfterCommit(run);
            return;
        }
        run.setStatus(Status.FAILED);
        run.setErrorMessage(limit(describeException(e), 4000));
        run.setStatusMessage("Dispatch failed");
        run.setCompletedAt(LocalDateTime.now());
        expireRunSecret(run);
        releaseLocks(run);
        if (run.getKind() == ActionRun.Kind.PROCESSING || run.isFileEvaluation()) {
            actionOutputService.discardDraft(run.getId());
        }
        runRepository.save(run);
        publishActionRunUpdatedAfterCommit(run);
        actionAuditService.record("ACTION_RUN_DISPATCH_FAILED", "FAILURE", run.getCreatedByUserId(), run.getProcessorDefinition().getId(), run.getId(),
                run.getWorkspaceId(), run.getProjectId(), Map.of("error", limit(describeException(e), 1000)));
        dispatchQueuedRunsAfterCommit();
    }

    private boolean isRunCancelled(String runId) {
        return runRepository.findById(runId)
                .map(run -> run.isCancelRequested() || run.getStatus() == Status.CANCELLED)
                .orElse(true);
    }

    private String describeException(Exception e) {
        if (e.getMessage() != null && !e.getMessage().isBlank()) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        Throwable cause = e.getCause();
        if (cause != null && cause.getMessage() != null && !cause.getMessage().isBlank()) {
            return e.getClass().getSimpleName() + " caused by " + cause.getClass().getSimpleName() + ": " + cause.getMessage();
        }
        return e.getClass().getSimpleName();
    }

    private String machineFileUrl(String publicApiBaseUrl, String runId, String type, String fileId) {
        return publicApiBaseUrl + "/public/actions/runs/" + runId + "/files/" + type + "/" + fileId;
    }

    private void applyLocks(Project project, List<Page> pages, ActionRun run) {
        LocalDateTime now = LocalDateTime.now();
        if (run.getLockMode() == LockMode.PROJECT) {
            project.setLocked(true);
            project.setLockedReason("LAREX Action running: " + run.getProcessorDefinition().getName());
            project.setLockedByActionRunId(run.getId());
            project.setLockedAt(now);
            projectRepository.save(project);
        }
        for (Page page : pages) {
            page.setLocked(true);
            page.setLockedReason("LAREX Action running: " + run.getProcessorDefinition().getName());
            page.setLockedByActionRunId(run.getId());
            page.setLockedAt(now);
        }
        pageRepository.saveAll(pages);
    }

    private void releaseLocks(ActionRun run) {
        if (isDatasetAction(run) || run.getKind() == ActionRun.Kind.INTEGRATION) {
            trainingSnapshotService.cleanupSnapshot(run);
            return;
        }
        Project project = projectRepository.findById(run.getProjectId()).orElse(null);
        if (project != null && run.getId().equals(project.getLockedByActionRunId())) {
            project.setLocked(false);
            project.setLockedReason(null);
            project.setLockedByActionRunId(null);
            project.setLockedAt(null);
            projectRepository.save(project);
        }
        List<Page> pages = pageRepository.findAllByIdIn(payloadService.readPageIds(run));
        for (Page page : pages) {
            if (run.getId().equals(page.getLockedByActionRunId())) {
                page.setLocked(false);
                page.setLockedReason(null);
                page.setLockedByActionRunId(null);
                page.setLockedAt(null);
            }
        }
        pageRepository.saveAll(pages);
    }

    private void clearActionLocks(String projectId, String runId) {
        Project project = projectRepository.findById(projectId).orElse(null);
        if (project != null && runId.equals(project.getLockedByActionRunId())) {
            project.setLocked(false);
            project.setLockedReason(null);
            project.setLockedByActionRunId(null);
            project.setLockedAt(null);
            projectRepository.save(project);
        }
        List<Page> pages = pageRepository.findByProjectIdAndLockedByActionRunId(projectId, runId);
        for (Page page : pages) {
            page.setLocked(false);
            page.setLockedReason(null);
            page.setLockedByActionRunId(null);
            page.setLockedAt(null);
        }
        pageRepository.saveAll(pages);
    }

    private void releasePageLock(ActionRun run, String pageId) {
        Page page = pageRepository.findByIdAndProjectId(pageId, run.getProjectId()).orElse(null);
        if (page == null || !run.getId().equals(page.getLockedByActionRunId())) {
            return;
        }
        page.setLocked(false);
        page.setLockedReason(null);
        page.setLockedByActionRunId(null);
        page.setLockedAt(null);
        pageRepository.save(page);
    }

    private void publishActionRunUpdatedAfterCommit(ActionRun run) {
        realtimePublisher.publishRunUpdated(run);
    }

    private void publishActionPageResultAfterCommit(ActionRun run, String pageId, Set<String> resultTypes) {
        realtimePublisher.publishPageResult(run, pageId, resultTypes);
    }

    private void validateLocks(Project project, List<Page> pages, boolean canReviewPages) {
        if (project.isLocked()) {
            String reason = project.getLockedReason();
            throw new ActionScopeLockedException("Cannot start this Action because the project is locked. "
                    + (reason == null || reason.isBlank() ? "" : "Reason: " + reason + ". ")
                    + "Unlock the project before trying again.");
        }
        for (Page page : pages) {
            if (page.isLockedFor(canReviewPages)) {
                throw new ActionScopeLockedException("Cannot start this Action on \"" + page.getName() + "\": "
                        + actionPageLockReason(page, canReviewPages) + ". Review the pages again to skip locked pages.");
            }
        }
    }

    private String actionPageLockReason(Page page, boolean canReviewPages) {
        String reason = page.getLockedReasonFor(canReviewPages);
        return "Page is locked" + (reason == null || reason.isBlank() ? "" : ": " + reason);
    }

    private boolean hasBlockingLocks(Project project, List<Page> pages, boolean canReviewPages) {
        if (project.isLocked()) {
            return true;
        }
        return pages.stream().anyMatch(page -> page.isLockedFor(canReviewPages));
    }

    private List<Page> resolveRunPages(String projectId, List<String> requestedPageIds) {
        List<Page> pages;
        if (requestedPageIds == null || requestedPageIds.isEmpty()) {
            pages = pageRepository.findByProjectId(projectId);
        } else {
            List<String> normalized = requestedPageIds.stream()
                    .filter(id -> id != null && !id.isBlank())
                    .distinct()
                    .toList();
            pages = pageRepository.findByIdInAndProjectId(normalized, projectId);
            if (pages.size() != normalized.size()) {
                throw new IllegalArgumentException("One or more pages do not belong to this project");
            }
        }
        if (pages.isEmpty()) {
            throw new IllegalArgumentException("No pages selected");
        }
        return pageOrderService.sortPages(pages);
    }

    private List<Page> resolveRunPagesForUpdate(String projectId, List<String> requestedPageIds) {
        List<Page> pages;
        if (requestedPageIds == null || requestedPageIds.isEmpty()) {
            pages = pageRepository.findByProjectIdForUpdate(projectId);
        } else {
            List<String> normalized = requestedPageIds.stream()
                    .filter(id -> id != null && !id.isBlank())
                    .distinct()
                    .toList();
            pages = pageRepository.findByIdInAndProjectIdForUpdate(normalized, projectId);
            if (pages.size() != normalized.size()) {
                throw new IllegalArgumentException("One or more pages do not belong to this project");
            }
        }
        if (pages.isEmpty()) {
            throw new IllegalArgumentException("No pages selected");
        }
        return pageOrderService.sortPages(pages);
    }

    private void requireAssigned(String workspaceId, String projectId, String definitionId) {
        ActionProcessorDefinition definition = requireDefinition(definitionId);
        activationService.requireActivated(definition, workspaceId, projectId);
    }

    private String issueRunSecret(ActionRun run) {
        String rawSecret = "lrx_act_" + generateOpaqueToken(32);
        run.setSecretHash(sha256(rawSecret));
        run.setSecretPrefix(rawSecret.substring(0, Math.min(rawSecret.length(), 12)));
        run.setSecretExpiresAt(LocalDateTime.now().plusMinutes(definitionService.defaultTokenTtlMinutes()));
        return rawSecret;
    }

    private ConcurrencyDecision evaluateConcurrency(ActionProcessorDefinition definition, String workspaceId, String projectId) {
        ActionDefinitionDocument.Concurrency concurrency = definitionService.readParsedDocument(definition).concurrency();
        int maxActiveRuns = concurrency == null || concurrency.maxActiveRuns() == null ? 1 : concurrency.maxActiveRuns();
        String scope = concurrency == null || concurrency.scope() == null || concurrency.scope().isBlank()
                ? (definition.getActionKind() == ActionProcessorDefinition.ActionKind.PROCESSING ? "PROJECT" : "WORKSPACE")
                : concurrency.scope().trim().toUpperCase(Locale.ROOT);
        long active = switch (scope) {
            case "GLOBAL" -> runRepository.countByProcessorDefinitionIdAndStatusIn(definition.getId(), activeStatuses());
            case "WORKSPACE" -> runRepository.countByProcessorDefinitionIdAndWorkspaceIdAndStatusIn(definition.getId(), workspaceId, activeStatuses());
            default -> runRepository.countByProcessorDefinitionIdAndWorkspaceIdAndProjectIdAndStatusIn(definition.getId(), workspaceId, projectId, activeStatuses());
        };
        return new ConcurrencyDecision(active < maxActiveRuns, active, maxActiveRuns, scope);
    }

    private void requireGlobalAdmin() {
        if (!globalAdminService.isGlobalAdmin()) {
            throw new SecurityException("Global administrator access is required");
        }
    }

    private ActionProcessorDefinition requireDefinition(String definitionId) {
        return definitionRepository.findById(definitionId)
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
    }

    private void requireExecuteAccess(ActionProcessorDefinition definition, String workspaceId, String userId) {
        if (!canExecute(definition, workspaceId, userId)) {
            throw new SecurityException("You do not have permission to execute this Action");
        }
    }

    /** Whether the user holds the role the definition needs. Workflows need the strictest role of their steps. */
    boolean canExecute(ActionProcessorDefinition definition, String workspaceId, String userId) {
        return definitionService.effectiveExecuteRole(definition, workspaceId) == ExecuteRole.EDITOR
                ? workspaceAccessService.hasWorkspaceAccess(workspaceId, userId)
                : workspaceAccessService.canManageProjects(workspaceId, userId);
    }

    private String curatorAccessRequiredReason(ActionProcessorDefinition definition, String workspaceId) {
        List<String> steps = definition.isWorkflow() ? definitionService.curatorOnlyStepLabels(definition, workspaceId) : List.of();
        return steps.isEmpty() ? "Curator access is required" : "Curator access is required for " + String.join(", ", steps);
    }

    private ActionProcessorDefinition requireTrainingDefinition(String workspaceId, String definitionId) {
        ActionProcessorDefinition definition = definitionRepository.findById(definitionId)
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        if (!definition.isEnabled() || definition.getActionKind() != ActionProcessorDefinition.ActionKind.TRAINING) {
            throw new IllegalArgumentException("Training Action processor not found");
        }
        activationService.requireActivated(definition, workspaceId, null);
        return definition;
    }

    private ActionProcessorDefinition requireEvaluationDefinition(String workspaceId, String definitionId) {
        ActionProcessorDefinition definition = definitionRepository.findById(definitionId)
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        if (!definition.isEnabled() || definition.getActionKind() != ActionProcessorDefinition.ActionKind.EVALUATION) {
            throw new IllegalArgumentException("Evaluation Action processor not found");
        }
        activationService.requireActivated(definition, workspaceId, null);
        return definition;
    }

    private boolean isProjectKind(ActionProcessorDefinition definition) {
        return definition.getActionKind() == ActionProcessorDefinition.ActionKind.PROCESSING
                || definition.getActionKind() == ActionProcessorDefinition.ActionKind.INTEGRATION;
    }

    private ActionProcessorDefinition requireIntegrationDefinition(String workspaceId, String definitionId) {
        ActionProcessorDefinition definition = definitionRepository.findById(definitionId)
                .orElseThrow(() -> new IllegalArgumentException("Action processor definition not found"));
        if (!definition.isEnabled() || definition.getActionKind() != ActionProcessorDefinition.ActionKind.INTEGRATION) {
            throw new IllegalArgumentException("Integration Action processor not found");
        }
        requireTargetSupported(definition, ActionTarget.PAGE);
        activationService.requireActivated(definition, workspaceId, null);
        return definition;
    }

    @Transactional(readOnly = true)
    public List<ActionDto.DefinitionResponse> listIntegrationProcessors(String workspaceId, String userId) {
        workspaceAccessService.requireWorkspaceAccess(workspaceId, userId);
        return activationService.listActivatedDefinitions(workspaceId, null).stream()
                .filter(definition -> definition.getActionKind() == ActionProcessorDefinition.ActionKind.INTEGRATION)
                .filter(definition -> definitionService.readTargetTypes(definition).contains(ActionTarget.PAGE))
                .filter(definition -> canExecute(definition, workspaceId, userId))
                .sorted(Comparator.comparing(ActionProcessorDefinition::getName, String.CASE_INSENSITIVE_ORDER))
                .map(definition -> definitionService.toDefinitionResponse(definition, workspaceId)).toList();
    }

    @Transactional(readOnly = true)
    public ActionDto.ParameterValuesResponse discoverIntegrationParameterValues(String workspaceId, String definitionId, String userId) {
        ActionProcessorDefinition definition = requireIntegrationDefinition(workspaceId, definitionId);
        requireExecuteAccess(definition, workspaceId, userId);
        return definitionService.discoverParameterValues(definition);
    }

    @Transactional(readOnly = true)
    public List<ActionDto.RunResponse> listIntegrationRuns(String workspaceId, String datasetId, String userId, int limit) {
        trainingSnapshotService.listInputs(workspaceId, datasetId, userId);
        return runRepository.findByWorkspaceIdAndDatasetIdAndKindOrderByCreatedDesc(
                workspaceId, datasetId, ActionRun.Kind.INTEGRATION, PageRequest.of(0, runHistoryLimit(limit))).stream()
                .map(run -> responseMapper.toRunResponse(run, null, userId)).toList();
    }

    private boolean isDatasetAction(ActionRun run) {
        return run.getDatasetId() != null;
    }

    private Project requireProject(String workspaceId, String projectId) {
        return projectRepository.findByIdAndLibraryWorkspaceId(projectId, workspaceId)
                .orElseThrow(() -> new IllegalArgumentException("Project not found"));
    }

    private Project requireProjectForUpdate(String workspaceId, String projectId) {
        return projectRepository.findByIdAndLibraryWorkspaceIdForUpdate(projectId, workspaceId)
                .orElseThrow(() -> new IllegalArgumentException("Project not found"));
    }

    private ActionRun requireRun(String workspaceId, String projectId, String runId) {
        return requireRun(workspaceId, projectId, runId, false);
    }

    private ActionRun requireRun(String workspaceId, String projectId, String runId, boolean forUpdate) {
        ActionRun run = (forUpdate ? runRepository.findWithProcessorDefinitionByIdForUpdate(runId)
                : runRepository.findWithProcessorDefinitionById(runId))
                .orElseThrow(() -> new IllegalArgumentException("Action run not found"));
        if (!workspaceId.equals(run.getWorkspaceId()) || !projectId.equals(run.getProjectId())) {
            throw new IllegalArgumentException("Action run not found");
        }
        return run;
    }

    private ActionRun requireWorkspaceRun(String workspaceId, String runId) {
        return requireWorkspaceRun(workspaceId, runId, false);
    }

    private ActionRun requireWorkspaceRun(String workspaceId, String runId, boolean forUpdate) {
        ActionRun run = (forUpdate ? runRepository.findWithProcessorDefinitionByIdForUpdate(runId)
                : runRepository.findWithProcessorDefinitionById(runId))
                .orElseThrow(() -> new IllegalArgumentException("Action run not found"));
        if (!workspaceId.equals(run.getWorkspaceId())) {
            throw new IllegalArgumentException("Action run not found");
        }
        return run;
    }

    private void expireDispatchingRuns(LocalDateTime cutoff) {
        List<ActionRun> stale = runRepository.findByStatusInAndUpdatedBefore(
                List.of(Status.PENDING, Status.DISPATCHING),
                cutoff
        );
        for (ActionRun run : stale) {
            failRunFromWatchdog(run, "Action dispatch timed out");
        }
    }

    private Duration heartbeatTimeout() {
        return Duration.ofMinutes(Math.max(1, actionProperties.getTimeout().getHeartbeatMinutes()));
    }

    private void expireHeartbeatRuns(LocalDateTime cutoff) {
        List<ActionRun> stale = runRepository.findByStatusInAndLastHeartbeatAtBefore(
                List.of(Status.RUNNING, Status.IMPORTING_RESULTS),
                cutoff
        );
        for (ActionRun run : stale) {
            failRunFromWatchdog(run, "Action heartbeat timed out");
        }
    }

    private void expireCancellationRuns(LocalDateTime cutoff) {
        List<ActionRun> stale = runRepository.findByStatusInAndCancelRequestedAtBefore(List.of(Status.CANCEL_REQUESTED), cutoff);
        for (ActionRun run : stale) {
            cancelRunFromWatchdog(run, "Action cancellation timed out");
        }
    }

    private void failRunFromWatchdog(ActionRun run, String message) {
        if (run.getStatus().isTerminal()) {
            return;
        }
        run.setStatus(Status.FAILED);
        run.setStatusMessage(message);
        run.setErrorMessage(message);
        run.setCompletedAt(LocalDateTime.now());
        expireRunSecret(run);
        releaseLocks(run);
        if (run.getKind() == ActionRun.Kind.PROCESSING || run.isFileEvaluation()) {
            actionOutputService.discardDraft(run.getId());
        }
        runRepository.save(run);
        publishActionRunUpdatedAfterCommit(run);
        appendLogEvent(run, "WARN", message);
        actionAuditService.record("ACTION_RUN_WATCHDOG_FAILED", "FAILURE", run.getCreatedByUserId(),
                run.getProcessorDefinition().getId(), run.getId(), run.getWorkspaceId(), run.getProjectId(), Map.of("message", message));
        dispatchQueuedRunsAfterCommit();
    }

    private void cancelRunFromWatchdog(ActionRun run, String message) {
        if (run.getStatus() == Status.CANCELLED) {
            return;
        }
        finalizeCancelledRun(run, message);
        runRepository.save(run);
        publishActionRunUpdatedAfterCommit(run);
        appendLogEvent(run, "WARN", message);
        actionAuditService.record("ACTION_RUN_WATCHDOG_CANCELLED", "SUCCESS", run.getCreatedByUserId(),
                run.getProcessorDefinition().getId(), run.getId(), run.getWorkspaceId(), run.getProjectId(), Map.of("message", message));
        dispatchQueuedRunsAfterCommit();
    }

    private void pruneTerminalRuns(LocalDateTime cutoff) {
        List<ActionRun> expired = runRepository.findByStatusInAndCompletedAtBefore(terminalStatuses(), cutoff);
        if (expired.isEmpty()) {
            return;
        }
        int deleted = deleteRunsWithLogs(expired);
        log.info("Pruned {} expired LAREX Action run(s)", deleted);
    }

    private int deleteRunsWithLogs(List<ActionRun> runs) {
        if (runs == null || runs.isEmpty()) return 0;
        var protectedIds = runRepository.findActiveWorkflowChildIds(runs.stream().map(ActionRun::getId).toList());
        runs = runs.stream().filter(run -> !protectedIds.contains(run.getId())).toList();
        if (runs.isEmpty()) return 0;
        runs.forEach(trainingSnapshotService::cleanupSnapshot);
        List<String> runIds = runs.stream()
                .map(ActionRun::getId)
                .filter(Objects::nonNull)
                .toList();
        if (!runIds.isEmpty()) {
            runDismissalRepository.deleteByRunIds(runIds);
            logEventRepository.deleteByRunIds(runIds);
        }
        runRepository.deleteAll(runs);
        return runs.size();
    }

    private Set<String> dismissedTerminalRunIds(String userId, List<ActionRun> runs) {
        List<String> terminalRunIds = runs.stream()
                .filter(run -> terminalStatuses().contains(run.getStatus()))
                .map(ActionRun::getId)
                .filter(Objects::nonNull)
                .toList();
        if (terminalRunIds.isEmpty()) {
            return Set.of();
        }
        return runDismissalRepository.findRunIdsByUserIdAndRunIds(userId, terminalRunIds);
    }

    private int dismissRuns(List<ActionRun> runs, String userId) {
        List<ActionRun> terminalRuns = runs.stream()
                .filter(run -> terminalStatuses().contains(run.getStatus()))
                .filter(run -> run.getId() != null)
                .toList();
        if (terminalRuns.isEmpty()) {
            return 0;
        }
        Set<String> existing = runDismissalRepository.findRunIdsByUserIdAndRunIds(
                userId,
                terminalRuns.stream().map(ActionRun::getId).toList()
        );
        List<ActionRunDismissal> dismissals = terminalRuns.stream()
                .filter(run -> !existing.contains(run.getId()))
                .map(run -> {
                    ActionRunDismissal dismissal = new ActionRunDismissal();
                    dismissal.setRun(run);
                    dismissal.setUserId(userId);
                    return dismissal;
                })
                .toList();
        runDismissalRepository.saveAll(dismissals);
        return dismissals.size();
    }

    private ActionRun authenticateRun(String runId, String authorizationHeader) {
        return authenticateRun(runId, authorizationHeader, false);
    }

    private ActionRun authenticateRunForUpdate(String runId, String authorizationHeader) {
        return authenticateRun(runId, authorizationHeader, true);
    }

    private ActionRun authenticateResultRunForUpdate(String runId, String authorizationHeader) {
        String rawToken = extractBearerToken(authorizationHeader);
        if (rawToken == null) {
            throw new SecurityException("Missing Action run secret");
        }
        ActionRun run = runRepository.findWithProcessorDefinitionByIdForUpdate(runId)
                .orElseThrow(() -> new SecurityException("Invalid Action run secret"));
        if (!Objects.equals(run.getSecretHash(), sha256(rawToken))) {
            throw new SecurityException("Invalid Action run secret");
        }
        if (!terminalStatuses().contains(run.getStatus())
                && (run.getSecretExpiresAt() == null || !run.getSecretExpiresAt().isAfter(LocalDateTime.now()))) {
            throw new SecurityException("Action run secret has expired");
        }
        return run;
    }

    private ActionRun authenticateRun(String runId, String authorizationHeader, boolean forUpdate) {
        String rawToken = extractBearerToken(authorizationHeader);
        if (rawToken == null) {
            throw new SecurityException("Missing Action run secret");
        }
        ActionRun run = (forUpdate
                ? runRepository.findWithProcessorDefinitionByIdForUpdate(runId)
                : runRepository.findWithProcessorDefinitionById(runId))
                .orElseThrow(() -> new SecurityException("Invalid Action run secret"));
        requireValidRunSecret(rawToken, run.getSecretHash(), run.getStatus(), run.getSecretExpiresAt());
        return run;
    }

    private void requireValidRunSecret(String rawToken, String secretHash, Status status, LocalDateTime secretExpiresAt) {
        if (rawToken == null) {
            throw new SecurityException("Missing Action run secret");
        }
        if (!Objects.equals(secretHash, sha256(rawToken))) {
            throw new SecurityException("Invalid Action run secret");
        }
        if (terminalStatuses().contains(status)) {
            throw new SecurityException("Action run secret has expired");
        }
        if (secretExpiresAt == null || !secretExpiresAt.isAfter(LocalDateTime.now())) {
            throw new SecurityException("Action run secret has expired");
        }
    }

    private void expireRunSecret(ActionRun run) {
        LocalDateTime now = LocalDateTime.now();
        if (run.getSecretExpiresAt() == null || run.getSecretExpiresAt().isAfter(now)) {
            run.setSecretExpiresAt(now);
        }
    }

    private ActionDto.AssignmentResponse toAssignmentResponse(ActionProcessorAssignment assignment) {
        return toAssignmentResponse(assignment, activationService.executeRoleOverrides(assignment.getWorkspaceId()));
    }

    private ActionDto.AssignmentResponse toAssignmentResponse(ActionProcessorAssignment assignment,
                                                              Map<String, ExecuteRole> overrides) {
        ActionProcessorDefinition definition = assignment.getProcessorDefinition();
        return new ActionDto.AssignmentResponse(
                assignment.getId(),
                assignment.getWorkspaceId(),
                assignment.getProjectId(),
                assignment.isEnabled(),
                overrides.get(definition.getId()),
                definitionService.toDefinitionResponse(definition, overrides)
        );
    }

    private ActionDto.ExecutableProcessorResponse toExecutableResponse(ActionProcessorAssignment assignment,
                                                                       ActionProcessorDefinition definition,
                                                                       String workspaceId,
                                                                       Project project,
                                                                       String userId) {
        boolean executable = true;
        String blockedReason = null;
        ExecuteRole requiredRole = definitionService.effectiveExecuteRole(definition, workspaceId);
        if (project.isLocked() && definition.getActionKind() == ActionProcessorDefinition.ActionKind.PROCESSING) {
            executable = false;
            blockedReason = project.getLockedReason() == null ? "Project is locked" : project.getLockedReason();
        } else if (requiredRole == ExecuteRole.CURATOR && !workspaceAccessService.canManageProjects(workspaceId, userId)) {
            executable = false;
            blockedReason = curatorAccessRequiredReason(definition, workspaceId);
        } else if (requiredRole == ExecuteRole.EDITOR && !workspaceAccessService.hasWorkspaceAccess(workspaceId, userId)) {
            executable = false;
            blockedReason = "Workspace access is required";
        }
        return new ActionDto.ExecutableProcessorResponse(
                assignment == null ? null : assignment.getId(),
                definitionService.toDefinitionResponse(definition, workspaceId),
                executable,
                blockedReason
        );
    }

    Map<String, Object> resolveRunParameters(ActionProcessorDefinition definition,
                                             Map<String, Object> requestedParameters,
                                             ActionDto.ImageVariantSelection imageVariantSelection) {
        return resolveRunParameters(definition, requestedParameters, imageVariantSelection, null);
    }

    Map<String, Object> resolveRunParameters(ActionProcessorDefinition definition,
                                             Map<String, Object> requestedParameters,
                                             ActionDto.ImageVariantSelection imageVariantSelection,
                                             List<ImageType> requestedTypes) {
        ActionDto.InputRequirement imageRequirement = resolveImageRequirement(definition, requestedTypes);
        ActionDefinitionDocument document = definitionService.readParsedDocument(definition);
        Map<String, ActionDefinitionDocument.Parameter> definitions = document.parameters() == null ? Map.of() : document.parameters();
        Map<String, Object> resolved = new LinkedHashMap<>();

        for (Map.Entry<String, ActionDefinitionDocument.Parameter> entry : definitions.entrySet()) {
            resolved.put(entry.getKey(), defaultParameterValue(entry.getValue()));
        }
        if (requestedParameters != null) {
            for (Map.Entry<String, Object> entry : requestedParameters.entrySet()) {
                ActionDefinitionDocument.Parameter parameter = definitions.get(entry.getKey());
                if (parameter == null) {
                    throw new IllegalArgumentException("Unknown Action parameter " + entry.getKey());
                }
                resolved.put(entry.getKey(), coerceParameterValue(entry.getKey(), parameter, entry.getValue()));
            }
        }
        if (imageVariantSelection != null) {
            ActionDto.ImageVariantSelection normalized = normalizeImageVariantSelection(imageVariantSelection);
            ActionDto.InputRequirement images = definitionService.readInputRequirements(definition).images();
            if ("PER_PAGE".equals(normalized.mode())) {
                normalized.pageVariantLists().values().forEach(variants -> images.validateImageCount(variants.size()));
            } else {
                images.validateImageCount(normalizeVariants(normalized.variants()).size());
            }
            resolved.put(ActionRunPayloadService.IMAGE_VARIANT_SELECTION_PARAMETER_KEY, normalized);
        }
        Set<String> defaultedKeys = new LinkedHashSet<>(definitions.keySet());
        if (requestedParameters != null) {
            defaultedKeys.removeAll(requestedParameters.keySet());
        }
        definitionService.resolveAllowedParameterValues(definition, resolved, defaultedKeys);
        for (Map.Entry<String, ActionDefinitionDocument.Parameter> entry : definitions.entrySet()) {
            if (Boolean.TRUE.equals(entry.getValue().required())) {
                Object value = resolved.get(entry.getKey());
                if (value == null
                        || (value instanceof String text && text.isBlank())
                        || (value instanceof Collection<?> values && values.isEmpty())) {
                    throw new IllegalArgumentException("Action parameter " + entry.getKey() + " is required");
                }
            }
        }
        if (!imageRequirement.imageTypes().isEmpty()) {
            resolved.put(ActionRunPayloadService.IMAGE_REQUIREMENT_PARAMETER_KEY, imageRequirement);
        }
        return resolved;
    }

    private ActionDto.ImageVariantSelection normalizeImageVariantSelection(ActionDto.ImageVariantSelection selection) {
        String mode = selection.mode() == null ? "GLOBAL" : selection.mode().trim().toUpperCase(Locale.ROOT);
        if (!"PER_PAGE".equals(mode)) {
            mode = "GLOBAL";
        }
        String variant = selection.variant() == null ? null : selection.variant().trim();
        Map<String, String> pageVariants = selection.pageVariants() == null
                ? Map.of()
                : selection.pageVariants().entrySet().stream()
                .filter(entry -> entry.getKey() != null && !entry.getKey().isBlank())
                .filter(entry -> entry.getValue() != null && !entry.getValue().isBlank())
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        entry -> entry.getValue().trim(),
                        (left, right) -> left,
                        LinkedHashMap::new
                ));
        Map<String, List<String>> pageVariantLists = new LinkedHashMap<>();
        if (selection.pageVariantLists() != null) {
            selection.pageVariantLists().forEach((pageId, variants) -> {
                if (pageId != null && !pageId.isBlank()) pageVariantLists.put(pageId, normalizeVariants(variants));
            });
        }
        return new ActionDto.ImageVariantSelection(mode, variant, pageVariants, Boolean.TRUE.equals(selection.fallbackImage()),
                selection.variants() == null ? null : normalizeVariants(selection.variants()), pageVariantLists);
    }

    private Object defaultParameterValue(ActionDefinitionDocument.Parameter parameter) {
        if (parameter.defaultValue() != null) {
            return coerceParameterValue("default", parameter, parameter.defaultValue());
        }
        if (parameter.allowsMultiple()) {
            return List.of();
        }
        return switch (parameterType(parameter)) {
            case "boolean" -> false;
            case "number" -> 0.0;
            case "integer" -> 0;
            default -> "";
        };
    }

    private Object coerceParameterValue(String key, ActionDefinitionDocument.Parameter parameter, Object value) {
        if (!parameter.allowsMultiple()) {
            return coerceScalarParameterValue(key, parameter, value);
        }
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof Collection<?> values)) {
            throw new IllegalArgumentException("Action parameter " + key + " must be a list");
        }
        LinkedHashSet<Object> coerced = new LinkedHashSet<>();
        for (Object item : values) {
            if (item == null) {
                throw new IllegalArgumentException("Action parameter " + key + " must not contain empty values");
            }
            if (!coerced.add(coerceScalarParameterValue(key, parameter, item))) {
                throw new IllegalArgumentException("Action parameter " + key + " must not contain duplicate values");
            }
        }
        return List.copyOf(coerced);
    }

    private Object coerceScalarParameterValue(String key, ActionDefinitionDocument.Parameter parameter, Object value) {
        String type = parameterType(parameter);
        if ("boolean".equals(type)) {
            if (value instanceof Boolean booleanValue) {
                return booleanValue;
            }
            if (value instanceof String stringValue && ("true".equalsIgnoreCase(stringValue) || "false".equalsIgnoreCase(stringValue))) {
                return Boolean.parseBoolean(stringValue);
            }
            throw new IllegalArgumentException("Action parameter " + key + " must be boolean");
        }

        if ("number".equals(type) || "integer".equals(type)) {
            double numericValue = numericParameterValue(key, value);
            if (parameter.min() != null && numericValue < parameter.min()) {
                throw new IllegalArgumentException("Action parameter " + key + " must be greater than or equal to " + parameter.min());
            }
            if (parameter.max() != null && numericValue > parameter.max()) {
                throw new IllegalArgumentException("Action parameter " + key + " must be less than or equal to " + parameter.max());
            }
            if ("integer".equals(type)) {
                if (Math.rint(numericValue) != numericValue
                        || numericValue < Integer.MIN_VALUE
                        || numericValue > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException("Action parameter " + key + " must be a 32-bit integer");
                }
                return (int) numericValue;
            }
            return numericValue;
        }

        return value == null ? "" : String.valueOf(value);
    }

    private double numericParameterValue(String key, Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String stringValue && !stringValue.isBlank()) {
            try {
                return Double.parseDouble(stringValue);
            } catch (NumberFormatException ignored) {
                // Fall through to the consistent validation error below.
            }
        }
        throw new IllegalArgumentException("Action parameter " + key + " must be numeric");
    }

    private String parameterType(ActionDefinitionDocument.Parameter parameter) {
        return parameter.type() == null ? "string" : parameter.type().trim().toLowerCase(Locale.ROOT);
    }

    private List<Status> terminalStatuses() {
        return Status.terminalStatuses();
    }

    private List<Status> activeStatuses() {
        return List.of(
                Status.PENDING,
                Status.DISPATCHING,
                Status.RUNNING,
                Status.IMPORTING_RESULTS,
                Status.CANCEL_REQUESTED
        );
    }

    private List<Status> cancelableStatuses() {
        return List.of(
                Status.QUEUED,
                Status.PENDING,
                Status.DISPATCHING,
                Status.RUNNING,
                Status.IMPORTING_RESULTS,
                Status.CANCEL_REQUESTED
        );
    }

    private record ConcurrencyDecision(boolean available, long active, int maxActiveRuns, String scope) {
        private String message() {
            return "Action concurrency limit reached (" + active + "/" + maxActiveRuns + " active " + scope.toLowerCase(Locale.ROOT) + " run(s))";
        }
    }

    private record ImportResult(
            List<Map<String, Object>> stored,
            Set<String> xmlPageIds,
            Set<String> resultTypes
    ) {}

    private Map<String, String> projectLabelsById(String workspaceId) {
        return projectRepository.findByLibraryWorkspaceId(workspaceId).stream()
                .collect(Collectors.toMap(Project::getId, Project::getName, (left, ignored) -> left, LinkedHashMap::new));
    }

    private String resolveProjectLabel(String projectId) {
        if (projectId == null) {
            return null;
        }
        return projectRepository.findById(projectId)
                .map(Project::getName)
                .orElse(projectId);
    }

    private void requireCancelAccess(String workspaceId, ActionRun run, String userId) {
        if (!canCancelRun(workspaceId, run, userId)) {
            throw new SecurityException("You do not have permission to cancel this Action run");
        }
    }

    private boolean canCancelRun(String workspaceId, ActionRun run, String userId) {
        if (userId == null || userId.isBlank()) {
            return false;
        }
        if (globalAdminService.isGlobalAdmin()) {
            return true;
        }
        if (workspaceAccessService.canManageProjects(workspaceId, userId)) {
            return true;
        }
        return workspaceAccessService.hasWorkspaceAccess(workspaceId, userId)
                && userId.equals(run.getCreatedByUserId());
    }

    private ActionRun cancelRunInternal(ActionRun run, String actorUserId, String auditAction) {
        if (terminalStatuses().contains(run.getStatus())) {
            return run;
        }
        run.setCancelRequested(true);
        if (run.getCancelRequestedAt() == null) {
            run.setCancelRequestedAt(LocalDateTime.now());
        }
        if (run.getStatus() == Status.QUEUED || run.getStatus() == Status.PENDING) {
            finalizeCancelledRun(run, "Cancelled");
        } else {
            run.setStatus(Status.CANCEL_REQUESTED);
            run.setStatusMessage("Cancellation requested");
        }
        ActionRun saved = runRepository.save(run);
        publishActionRunUpdatedAfterCommit(saved);
        actionAuditService.record(auditAction, "SUCCESS", actorUserId, run.getProcessorDefinition().getId(), run.getId(),
                run.getWorkspaceId(), run.getProjectId(), Map.of("status", saved.getStatus().name()));
        if (saved.getStatus() == Status.CANCELLED) {
            dispatchQueuedRunsAfterCommit();
        }
        return saved;
    }

    private ActionRun forceCancelRunInternal(ActionRun run, String actorUserId) {
        if (terminalStatuses().contains(run.getStatus())) {
            return run;
        }
        finalizeCancelledRun(run, "Force cancelled");
        ActionRun saved = runRepository.save(run);
        publishActionRunUpdatedAfterCommit(saved);
        appendLogEvent(saved, "WARN", "Action run force cancelled");
        actionAuditService.record("ACTION_RUN_FORCE_CANCEL", "SUCCESS", actorUserId,
                run.getProcessorDefinition().getId(), run.getId(), run.getWorkspaceId(), run.getProjectId(), Map.of());
        dispatchQueuedRunsAfterCommit();
        return saved;
    }

    private void finalizeCancelledRun(ActionRun run, String statusMessage) {
        run.setCancelRequested(true);
        if (run.getCancelRequestedAt() == null) {
            run.setCancelRequestedAt(LocalDateTime.now());
        }
        run.setStatus(Status.CANCELLED);
        run.setStatusMessage(statusMessage == null || statusMessage.isBlank() ? "Cancelled" : statusMessage);
        run.setCompletedAt(LocalDateTime.now());
        if (run.getKind() == ActionRun.Kind.PROCESSING || run.isFileEvaluation()) {
            actionOutputService.discardDraft(run.getId());
        }
        expireRunSecret(run);
        releaseLocks(run);
    }

    private ActionDto.TargetSelection normalizeTargetSelection(ActionDto.StartRunRequest request, String projectId) {
        return normalizeTargetSelection(request, projectId, false);
    }

    private ActionDto.TargetSelection normalizeTargetSelection(ActionDto.StartRunRequest request, String projectId,
                                                               boolean allowUnreadableXml) {
        ActionDto.TargetSelection provided = request.targetSelection();
        if (provided == null) {
            List<Page> pages = resolveRunPages(projectId, request.pageIds());
            return new ActionDto.TargetSelection(
                    ActionTarget.PAGE,
                    pages.stream()
                            .map(page -> new ActionDto.TargetSelectionPage(page.getId(), List.of(), List.of()))
                            .toList()
            );
        }
        ActionTarget type = provided.type() == null ? ActionTarget.PAGE : provided.type();
        List<ActionDto.TargetSelectionPage> rawPages = provided.pages() == null ? List.of() : provided.pages();
        if (rawPages.isEmpty()) {
            throw new IllegalArgumentException("Action targetSelection.pages must not be empty");
        }
        List<String> pageIds = rawPages.stream()
                .map(ActionDto.TargetSelectionPage::pageId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (pageIds.size() != rawPages.size()) {
            throw new IllegalArgumentException("Each targetSelection page must include a pageId");
        }
        List<Page> pages = resolveRunPages(projectId, pageIds);
        Set<String> existingPageIds = pages.stream().map(Page::getId).collect(Collectors.toSet());
        List<ActionDto.TargetSelectionPage> normalizedPages = rawPages.stream()
                .filter(page -> existingPageIds.contains(page.pageId()))
                .map(page -> new ActionDto.TargetSelectionPage(
                        page.pageId(),
                        safeList(page.regionIds()).stream().filter(id -> id != null && !id.isBlank()).distinct().toList(),
                        safeList(page.textLineIds()).stream().filter(id -> id != null && !id.isBlank()).distinct().toList()
                ))
                .toList();
        validateTargetSelection(projectId, type, normalizedPages, allowUnreadableXml);
        return new ActionDto.TargetSelection(type, normalizedPages);
    }

    private void validateTargetSelection(String projectId, ActionTarget type, List<ActionDto.TargetSelectionPage> pages,
                                         boolean allowUnreadableXml) {
        if (type == ActionTarget.PAGE) {
            return;
        }
        for (ActionDto.TargetSelectionPage page : pages) {
            if (type == ActionTarget.REGION && safeList(page.regionIds()).isEmpty()) {
                throw new IllegalArgumentException("Region-targeted Actions require at least one region id");
            }
            if (type == ActionTarget.TEXT_LINE && safeList(page.textLineIds()).isEmpty()) {
                throw new IllegalArgumentException("Textline-targeted Actions require at least one textline id");
            }
            if (allowUnreadableXml && pageXmlRepository.findByPage_Id(page.pageId())
                    .filter(xml -> xml.getSchema() == XmlSchema.PAGE_XML).isEmpty()) {
                continue; // The impact response lists this page as skipped.
            }
            PageXml xml = primaryPageXml(page.pageId());
            PageDto pageDto;
            try {
                pageDto = annotationProcessingService.parseXmlToAnnotation(xml.getId());
            } catch (IOException | RuntimeException e) {
                // A preview must report unknown risk when XML cannot be inspected. Starting
                // still requires valid IDs in readable XML and retains the strict validation.
                if (allowUnreadableXml) continue;
                throw new IllegalArgumentException("Could not read PAGE XML for target selection", e);
            }
            Set<String> regionIds = new LinkedHashSet<>();
            Set<String> textLineIds = new LinkedHashSet<>();
            resultPageMergeService.collectTargetIds(pageDto.regions(), regionIds, textLineIds);
            if (type == ActionTarget.REGION) {
                for (String regionId : page.regionIds()) {
                    if (!regionIds.contains(regionId)) {
                        throw new IllegalArgumentException("Region does not exist on selected page: " + regionId);
                    }
                }
            }
            if (type == ActionTarget.TEXT_LINE) {
                for (String textLineId : page.textLineIds()) {
                    if (!textLineIds.contains(textLineId)) {
                        throw new IllegalArgumentException("TextLine does not exist on selected page: " + textLineId);
                    }
                }
            }
        }
    }

    private void requireTargetSupported(ActionProcessorDefinition definition, ActionTarget target) {
        if (!definitionService.readTargetTypes(definition).contains(target)) {
            throw new IllegalArgumentException("Action does not support target: " + target);
        }
    }

    private ActionDto.MachineTargetSelection buildMachineTargetSelection(ActionRun run, Set<String> includedPageIds) {
        ActionDto.TargetSelection selection = payloadService.readTargetSelection(run);
        List<ActionDto.MachineTargetPage> pages = selection.pages().stream()
                .filter(page -> includedPageIds == null || includedPageIds.contains(page.pageId()))
                .map(page -> buildMachineTargetPage(page, selection.type()))
                .toList();
        return new ActionDto.MachineTargetSelection(selection.type(), pages);
    }

    private ActionDto.MachineTargetPage buildMachineTargetPage(ActionDto.TargetSelectionPage targetPage, ActionTarget type) {
        if (type == ActionTarget.PAGE) {
            return new ActionDto.MachineTargetPage(targetPage.pageId(), List.of(), List.of());
        }
        return new ActionDto.MachineTargetPage(
                targetPage.pageId(),
                safeList(targetPage.regionIds()),
                safeList(targetPage.textLineIds())
        );
    }

    private <T> List<T> safeList(List<T> value) {
        return value == null ? List.of() : value;
    }

    private Optional<ActionDto.MachinePageInput> toMachinePageInput(Page page,
                                                                   Map<String, List<PageImage>> imagesByPage,
                                                                   Map<String, PageXml> xmlByPage,
                                                                   ActionDto.ImageVariantSelection imageVariantSelection,
                                                                   ActionDto.InputRequirements inputRequirements,
                                                                   ActionTarget target,
                                                                   String publicApiBaseUrl,
                                                                   String runId) {
        List<PageImage> images = imagesByPage.getOrDefault(page.getId(), List.of());
        boolean acceptsImages = inputRequirements.images().accepts(target);
        List<PageImage> selectedImages = acceptsImages
                ? selectImagesForPage(page.getId(), images, imageVariantSelection, inputRequirements.images())
                : List.of();
        if ((inputRequirements.images().required(target) || acceptsImages && imageVariantSelection != null)
                && selectedImages.isEmpty()) {
            return Optional.empty();
        }
        PageXml xml = inputRequirements.xml().accepts(target) ? xmlByPage.get(page.getId()) : null;
        if (inputRequirements.xml().required(target) && xml == null) {
            return Optional.empty();
        }
        return Optional.of(new ActionDto.MachinePageInput(
                page.getId(),
                page.getName(),
                page.getId(),
                null,
                selectedImages.stream()
                        .map(image -> toMachineImageFile(publicApiBaseUrl, runId, image))
                        .toList(),
                Optional.ofNullable(xml).stream()
                        .map(value -> toMachineXmlFile(publicApiBaseUrl, runId, value))
                        .toList()
        ));
    }

    private ActionDto.InputRequirements datasetInputRequirements(ActionRun run) {
        var images = inputRequirementsForRun(run).images();
        // Training always freezes images; evaluation honors the declared image level.
        ActionDto.InputLevel imageLevel = run.getKind() == ActionRun.Kind.EVALUATION
                ? images.levelFor(ActionTarget.PAGE) : ActionDto.InputLevel.REQUIRED;
        return new ActionDto.InputRequirements(
                new ActionDto.InputRequirement(imageLevel, List.of(), images.multiple(), images.imageTypes(), images.preferredImageType()),
                new ActionDto.InputRequirement(ActionDto.InputLevel.REQUIRED, List.of()));
    }

    private void requireImageTypeInputEnabled(ActionProcessorDefinition definition, ActionTarget target, List<ImageType> requestedTypes) {
        if (requestedTypes != null && !definitionService.readInputRequirements(definition).images().accepts(target))
            throw new IllegalArgumentException("imageTypes requires enabled image input for the selected target");
    }

    ActionDto.InputRequirement resolveImageRequirement(ActionProcessorDefinition definition, List<ImageType> requestedTypes) {
        var images = definitionService.readInputRequirements(definition).images();
        if (requestedTypes == null) return images;
        if (requestedTypes.isEmpty() || requestedTypes.stream().anyMatch(Objects::isNull) || requestedTypes.contains(ImageType.UNKNOWN))
            throw new IllegalArgumentException("imageTypes must contain COLOR, GRAYSCALE, or BINARY");
        if (!images.acceptsAnyTarget()) throw new IllegalArgumentException("imageTypes requires enabled image input");
        if (!images.imageTypes().isEmpty() && !images.imageTypes().containsAll(requestedTypes))
            throw new IllegalArgumentException("Step imageTypes must be a subset of the processor's accepted image types");
        return new ActionDto.InputRequirement(ActionDto.InputLevel.REQUIRED, List.of(), images.multiple(), requestedTypes.stream().distinct().toList(), images.preferredImageType());
    }

    private ActionDto.InputRequirements effectiveInputRequirements(ActionProcessorDefinition definition, Map<String, Object> parameters) {
        var requirements = definitionService.readInputRequirements(definition);
        var images = payloadService.readImageRequirement(parameters);
        return images == null ? requirements : new ActionDto.InputRequirements(images, requirements.xml());
    }

    private ActionDto.InputRequirements inputRequirementsForRun(ActionRun run) {
        return run.getInputRequirementsJson() == null || run.getInputRequirementsJson().isBlank()
                ? effectiveInputRequirements(run.getProcessorDefinition(), payloadService.readObjectMap(run.getParametersJson()))
                : payloadService.readSnapshotInputRequirements(run);
    }

    private List<String> processorPageIds(ActionRun run,
                                          ActionProcessorDefinition definition,
                                          ActionDto.ImageVariantSelection imageVariantSelection,
                                          ActionTarget target) {
        List<String> pageIds = payloadService.readPageIds(run);
        return eligibleProcessorPageIds(pageIds, definition, target, imageVariantSelection, inputRequirementsForRun(run));
    }

    private List<Page> processorPages(List<Page> pages,
                                      ActionProcessorDefinition definition,
                                      Map<String, Object> parameters,
                                      ActionTarget target) {
        ActionDto.ImageVariantSelection imageVariantSelection = payloadService.readImageVariantSelection(parameters);
        List<String> pageIds = pages.stream().map(Page::getId).toList();
        Set<String> includedPageIds = new LinkedHashSet<>(eligibleProcessorPageIds(
                pageIds,
                definition,
                target,
                imageVariantSelection,
                effectiveInputRequirements(definition, parameters)
        ));
        List<Page> includedPages = pages.stream()
                .filter(page -> includedPageIds.contains(page.getId()))
                .toList();
        if (includedPages.isEmpty()) {
            throw new IllegalArgumentException("No pages satisfy the Action's required inputs");
        }
        return includedPages;
    }

    List<String> eligibleProcessorPageIds(List<String> pageIds,
                                          ActionProcessorDefinition definition,
                                          ActionTarget target,
                                          ActionDto.ImageVariantSelection imageVariantSelection) {
        return eligibleProcessorPageIds(pageIds, definition, target, imageVariantSelection, definitionService.readInputRequirements(definition));
    }

    private List<String> eligibleProcessorPageIds(List<String> pageIds, ActionProcessorDefinition definition,
                                                  ActionTarget target, ActionDto.ImageVariantSelection imageVariantSelection,
                                                  ActionDto.InputRequirements requirements) {
        boolean acceptsImages = requirements.images().accepts(target);
        boolean integration = definition.getActionKind() == ActionProcessorDefinition.ActionKind.INTEGRATION;
        boolean checksImages = requirements.images().required(target)
                || acceptsImages && imageVariantSelection != null;
        boolean loadImages = checksImages || integration && acceptsImages;
        Map<String, List<PageImage>> imagesByPage = loadImages
                ? pageImageRepository.findByPageIdIn(pageIds).stream()
                        .collect(Collectors.groupingBy(image -> image.getPage().getId()))
                : Map.of();
        Set<String> pagesWithXml = requirements.xml().required(target) || integration && requirements.xml().accepts(target)
                ? pageXmlRepository.findByPage_IdIn(pageIds).stream()
                        .map(xml -> xml.getPage().getId())
                        .collect(Collectors.toSet())
                : Set.of();

        return pageIds.stream()
                .filter(pageId -> !checksImages || !selectImagesForPage(
                        pageId,
                        imagesByPage.getOrDefault(pageId, List.of()),
                        imageVariantSelection,
                        requirements.images()
                ).isEmpty())
                .filter(pageId -> !requirements.xml().required(target) || pagesWithXml.contains(pageId))
                .filter(pageId -> !integration || pagesWithXml.contains(pageId)
                        || acceptsImages && !selectImagesForPage(pageId, imagesByPage.getOrDefault(pageId, List.of()), imageVariantSelection, requirements.images()).isEmpty())
                .toList();
    }

    private ActionDto.InputRequirements resolvedInputRequirements(ActionDto.InputRequirements requirements,
                                                                  ActionTarget target) {
        return new ActionDto.InputRequirements(
                new ActionDto.InputRequirement(requirements.images().levelFor(target), List.of(), requirements.images().multiple(), requirements.images().imageTypes(), requirements.images().preferredImageType()),
                new ActionDto.InputRequirement(requirements.xml().levelFor(target), List.of())
        );
    }

    private Map<String, Object> restrictImageVariantParameters(Map<String, Object> parameters, List<Page> pages) {
        ActionDto.ImageVariantSelection images = payloadService.readImageVariantSelection(parameters);
        if (images == null) return parameters;
        Set<String> included = pages.stream().map(Page::getId).collect(Collectors.toSet());
        Map<String, String> variants = (images.pageVariants() == null ? Map.<String, String>of() : images.pageVariants()).entrySet().stream()
                .filter(entry -> included.contains(entry.getKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        Map<String, Object> result = new LinkedHashMap<>(parameters);
        result.put(ActionRunPayloadService.IMAGE_VARIANT_SELECTION_PARAMETER_KEY,
                new ActionDto.ImageVariantSelection(images.mode(), images.variant(), variants, images.fallbackImage(), images.variants(),
                        images.pageVariantLists() == null ? null : images.pageVariantLists().entrySet().stream()
                                .filter(entry -> included.contains(entry.getKey()))
                                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue))));
        return result;
    }

    private ActionDto.TargetSelection restrictTargetSelection(ActionDto.TargetSelection targetSelection,
                                                              List<Page> pages) {
        Set<String> includedPageIds = pages.stream()
                .map(Page::getId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return new ActionDto.TargetSelection(
                targetSelection.type(),
                targetSelection.pages().stream()
                        .filter(page -> includedPageIds.contains(page.pageId()))
                        .toList()
        );
    }

    private List<PageImage> selectImagesForPage(String pageId,
                                                List<PageImage> images,
                                                ActionDto.ImageVariantSelection selection,
                                                ActionDto.InputRequirement imageRequirement) {
        List<PageImage> sortedImages = images.stream()
                .filter(image -> imageRequirement.imageTypes().isEmpty() || imageRequirement.acceptsType(imageTypes.typeOf(image)))
                .sorted(Comparator.comparingInt((PageImage image) -> imageRequirement.preferenceRank(imageTypes.typeOf(image)))
                        .thenComparing(PageImage::getVariant, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(PageImage::getFileName, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(image -> Objects.toString(image.getId(), "")))
                .toList();
        if (selection == null) {
            return imageRequirement.multiple() ? sortedImages : sortedImages.stream().limit(1).toList();
        }
        List<String> wantedVariants = wantedImageVariants(pageId, selection);
        imageRequirement.validateImageCount(wantedVariants.size());
        if (wantedVariants.isEmpty()) {
            return imageRequirement.multiple() ? sortedImages : sortedImages.stream().limit(1).toList();
        }
        List<PageImage> matching = sortedImages.stream()
                .filter(image -> wantedVariants.contains(image.getVariant()))
                .toList();
        if (!matching.isEmpty()) {
            imageRequirement.validateImageCount(matching.size());
            return matching;
        }
        if (Boolean.TRUE.equals(selection.fallbackImage()) && !sortedImages.isEmpty()) {
            return List.of(sortedImages.getFirst());
        }
        return List.of();
    }

    private List<String> normalizeVariants(List<String> variants) {
        return variants == null ? List.of() : variants.stream().filter(Objects::nonNull)
                .map(String::trim).filter(value -> !value.isEmpty()).distinct().toList();
    }

    private List<String> wantedImageVariants(String pageId, ActionDto.ImageVariantSelection selection) {
        String mode = selection.mode() == null ? "GLOBAL" : selection.mode().trim().toUpperCase(Locale.ROOT);
        if ("PER_PAGE".equals(mode)) {
            if (selection.pageVariantLists() != null && selection.pageVariantLists().containsKey(pageId)) {
                return normalizeVariants(selection.pageVariantLists().get(pageId));
            }
            String legacy = selection.pageVariants() == null ? null : selection.pageVariants().get(pageId);
            return legacy == null ? List.of() : normalizeVariants(List.of(legacy));
        }
        if (selection.variants() != null) return normalizeVariants(selection.variants());
        return selection.variant() == null ? List.of() : normalizeVariants(List.of(selection.variant()));
    }

    private ActionDto.MachinePageFile toMachineImageFile(String publicApiBaseUrl, String runId, PageImage image) {
        return new ActionDto.MachinePageFile(
                image.getId(),
                image.getFileName(),
                image.getVariant(),
                image.getMimeType(),
                image.getFileSize(),
                publicApiBaseUrl + "/public/actions/runs/" + runId + "/files/images/" + image.getId(),
                imageTypes.typeOf(image)
        );
    }

    private ActionDto.MachinePageFile toMachineXmlFile(String publicApiBaseUrl, String runId, PageXml xml) {
        return new ActionDto.MachinePageFile(
                xml.getId(),
                xml.getFileName(),
                xml.getVariant(),
                xml.getMimeType(),
                xml.getFileSize(),
                publicApiBaseUrl + "/public/actions/runs/" + runId + "/files/xml/" + xml.getId()
        );
    }

    private MultipartFile resolveMultipart(MultiValueMap<String, MultipartFile> files, String fieldName) {
        if (fieldName == null || fieldName.isBlank()) {
            throw new IllegalArgumentException("Result file fieldName is required");
        }
        MultipartFile file = files == null ? null : files.getFirst(fieldName);
        if (file == null) {
            throw new IllegalArgumentException("Missing result file part: " + fieldName);
        }
        return file;
    }

    private void validateResultManifest(List<ActionDto.ResultFile> resultFiles,
                                        MultiValueMap<String, MultipartFile> files) {
        int fileCount = resultFiles.size();
        if (fileCount > actionProperties.getResults().getMaxFiles()) {
            throw new IllegalArgumentException("Too many Action result files: " + fileCount + " > " + actionProperties.getResults().getMaxFiles());
        }
        long totalBytes = 0L;
        Set<String> fieldNames = new LinkedHashSet<>();
        for (ActionDto.ResultFile resultFile : resultFiles) {
            if (resultFile.fieldName() == null || resultFile.fieldName().isBlank()) {
                throw new IllegalArgumentException("Result file fieldName is required");
            }
            if (!fieldNames.add(resultFile.fieldName())) {
                throw new IllegalArgumentException("Duplicate result file fieldName: " + resultFile.fieldName());
            }
            MultipartFile file = resolveMultipart(files, resultFile.fieldName());
            String resultType = normalize(resultFile.type());
            boolean genericFile = "file".equals(resultType) || "files".equals(resultType);
            if (file.isEmpty() && !genericFile) {
                throw new IllegalArgumentException("Missing result file part: " + resultFile.fieldName());
            }
            validateResultFileSize(file);
            totalBytes += file.getSize();
            if (totalBytes > actionProperties.getResults().getMaxTotalBytes()) {
                throw new IllegalArgumentException("Action result upload exceeds total size limit");
            }
        }
    }

    private long resultUploadBytes(List<ActionDto.ResultFile> resultFiles,
                                   MultiValueMap<String, MultipartFile> files) {
        return resultFiles.stream().mapToLong(file -> resolveMultipart(files, file.fieldName()).getSize()).sum();
    }

    private void validateResultFileSize(MultipartFile file) {
        if (file.getSize() > actionProperties.getResults().getMaxFileBytes()) {
            throw new IllegalArgumentException("Action result file exceeds size limit");
        }
    }

    private String extractBearerToken(String authorizationHeader) {
        if (authorizationHeader == null || authorizationHeader.isBlank()) {
            return null;
        }
        String prefix = "Bearer ";
        if (!authorizationHeader.regionMatches(true, 0, prefix, 0, prefix.length())) {
            return null;
        }
        String token = authorizationHeader.substring(prefix.length()).trim();
        return token.isEmpty() ? null : token;
    }

    private String generateOpaqueToken(int byteLength) {
        byte[] bytes = new byte[byteLength];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String sha256(String rawSecret) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawSecret.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                builder.append(String.format("%02x", b));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private String normalizeOptional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private int runHistoryLimit(int requestedLimit) {
        return Math.max(1, Math.min(MAX_RUN_HISTORY_LIMIT, requestedLimit));
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private String resolveImageVariant(ActionDto.ResultFile resultFile, List<String> declaredVariants) {
        if ((resultFile.variant() == null || resultFile.variant().isBlank()) && declaredVariants.size() != 1) {
            throw new IllegalArgumentException("Image results must name one of the declared variants: " + String.join(", ", declaredVariants));
        }
        String variant = normalizeVariant(resultFile.variant(), declaredVariants.isEmpty() ? null : declaredVariants.getFirst());
        if (!declaredVariants.contains(variant)) {
            throw new IllegalArgumentException("Image result variant " + variant + " is not declared for this processor");
        }
        return variant;
    }

    private String normalizeVariant(String value, String fallback) {
        String variant = value == null || value.isBlank() ? fallback : value.trim();
        if (!variant.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("Invalid output variant");
        }
        return variant;
    }

    private String chooseFileName(String preferred, String original, String fallback) {
        String value = preferred != null && !preferred.isBlank() ? preferred : original;
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private String baseName(String fileName) {
        if (fileName == null) {
            return "action";
        }
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private void appendLog(ActionRun run, String level, String logMessage) {
        if (logMessage == null || logMessage.isBlank()) {
            return;
        }
        String safeLogMessage = redactProcessorSecrets(logMessage).trim();
        appendLogEvent(run, level, safeLogMessage);
    }

    private void appendLogEvent(ActionRun run, String level, String logMessage) {
        if (logMessage == null || logMessage.isBlank()) {
            return;
        }
        ActionRunLogEvent event = new ActionRunLogEvent();
        event.setRun(run);
        event.setLevel(normalizeLogLevel(level));
        event.setMessage(limit(logMessage.trim(), 4000));
        logEventRepository.save(event);
    }

    private String normalizeLogLevel(String level) {
        if (level == null || level.isBlank()) {
            return "INFO";
        }
        String normalized = level.trim().toUpperCase(Locale.ROOT);
        return List.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR").contains(normalized) ? normalized : "INFO";
    }

    static String redactProcessorSecrets(String value) {
        if (value == null) {
            return null;
        }
        String redacted = ACTION_RUN_SECRET_PATTERN.matcher(value).replaceAll("lrx_act_[redacted]");
        return BEARER_TOKEN_PATTERN.matcher(redacted).replaceAll("Bearer [redacted]");
    }

    private String limit(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    public record MachineFile(String storagePath, String fileName, String mimeType, PageImage linkedImage) {
        public MachineFile(String storagePath, String fileName, String mimeType) {
            this(storagePath, fileName, mimeType, null);
        }
    }

    private static class RenamedMultipartFile implements MultipartFile {
        private final MultipartFile delegate;
        private final String originalFilename;
        private final String contentType;

        private RenamedMultipartFile(MultipartFile delegate, String originalFilename, String contentType) {
            this.delegate = delegate;
            this.originalFilename = originalFilename;
            this.contentType = contentType;
        }

        @Override
        public String getName() {
            return delegate.getName();
        }

        @Override
        public String getOriginalFilename() {
            return originalFilename;
        }

        @Override
        public String getContentType() {
            return contentType;
        }

        @Override
        public boolean isEmpty() {
            return delegate.isEmpty();
        }

        @Override
        public long getSize() {
            return delegate.getSize();
        }

        @Override
        public byte[] getBytes() throws IOException {
            return delegate.getBytes();
        }

        @Override
        public java.io.InputStream getInputStream() throws IOException {
            return delegate.getInputStream();
        }

        @Override
        public void transferTo(java.io.File dest) throws IOException, IllegalStateException {
            delegate.transferTo(dest);
        }
    }
}
