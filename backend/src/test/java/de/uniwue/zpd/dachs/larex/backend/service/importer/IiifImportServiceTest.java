package de.uniwue.zpd.dachs.larex.backend.service.importer;

import de.uniwue.zpd.dachs.larex.backend.service.workspace.WorkspaceLinkedImagesService;
import tools.jackson.databind.ObjectMapper;
import de.uniwue.zpd.dachs.larex.backend.config.IiifProperties;
import de.uniwue.zpd.dachs.larex.backend.dto.IiifImportDto;
import de.uniwue.zpd.dachs.larex.backend.entity.IiifImportJob;
import de.uniwue.zpd.dachs.larex.backend.entity.IiifImportJobItem;
import de.uniwue.zpd.dachs.larex.backend.entity.Library;
import de.uniwue.zpd.dachs.larex.backend.entity.Page;
import de.uniwue.zpd.dachs.larex.backend.entity.PageImage;
import de.uniwue.zpd.dachs.larex.backend.entity.Project;
import de.uniwue.zpd.dachs.larex.backend.repository.importing.IiifImportJobItemRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.importing.IiifImportJobRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageImageRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.project.ProjectRepository;
import de.uniwue.zpd.dachs.larex.backend.service.page.PageOrderService;
import de.uniwue.zpd.dachs.larex.backend.service.notification.JobRealtimePublisher;
import de.uniwue.zpd.dachs.larex.backend.service.storage.WorkspaceQuotaGuardService;
import de.uniwue.zpd.dachs.larex.backend.service.workspace.WorkspaceAccessService;
import de.uniwue.zpd.dachs.larex.backend.service.importer.annotation.IiifAnnotationImporter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IiifImportServiceTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String PROJECT_ID = "project-1";
    private static final String USER_ID = "user-1";
    private static final long UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES = 10L * 1024L * 1024L;

    @Mock
    private ProjectRepository projectRepository;
    @Mock
    private PageRepository pageRepository;
    @Mock
    private PageImageRepository pageImageRepository;
    @Mock
    private IiifImportJobRepository iiifImportJobRepository;
    @Mock
    private IiifImportJobItemRepository iiifImportJobItemRepository;
    @Mock
    private WorkspaceAccessService workspaceAccessService;
    @Mock
    private WorkspaceQuotaGuardService workspaceQuotaGuardService;
    @Mock
    private PageOrderService pageOrderService;
    @Mock
    private IiifImportQueueService iiifImportQueueService;
    @Mock
    private IiifRemoteRequestThrottler iiifRemoteRequestThrottler;
    @Mock
    private TaskExecutor previewTaskExecutor;
    @Mock
    private JobRealtimePublisher jobRealtimePublisher;

    private final IiifProperties iiifProperties = new IiifProperties();
    private final WorkspaceLinkedImagesService linkedImages = mock(WorkspaceLinkedImagesService.class);
    private IiifImportService service;
    private Project project;

    @BeforeEach
    void setUp() {
        service = new IiifImportService(
                projectRepository,
                pageRepository,
                pageImageRepository,
                iiifImportJobRepository,
                iiifImportJobItemRepository,
                workspaceAccessService,
                workspaceQuotaGuardService,
                pageOrderService,
                iiifImportQueueService,
                iiifRemoteRequestThrottler,
                new ObjectMapper(),
                previewTaskExecutor,
                jobRealtimePublisher,
                new IiifRemoteUrlGuard(true),
                mock(IiifAnnotationImporter.class),
                linkedImages,
                iiifProperties
        );
        lenient().when(pageOrderService.reserveAppendSortOrders(any(), anyInt())).thenAnswer(invocation -> {
            int count = invocation.getArgument(1);
            List<Integer> sortOrders = new ArrayList<>(count);
            for (int index = 0; index < count; index++) {
                sortOrders.add((index + 1) * PageOrderService.SORT_ORDER_STEP);
            }
            return sortOrders;
        });

        Library library = new Library(WORKSPACE_ID, "Library");
        project = new Project("Project", "desc", library);
        project.setId(PROJECT_ID);

        lenient().when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(project));
        lenient().when(pageRepository.findByProjectIdAndLowerNameIn(eq(PROJECT_ID), anyCollection())).thenReturn(List.of());
        lenient().when(pageImageRepository.findByPageIds(anyCollection())).thenReturn(List.of());
    }

    @Test
    void previewFromManifestFile_parsesV3ManifestWithDirectAndServiceImages() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "manifest.json",
                "application/json",
                """
                {
                  "@context": "http://iiif.io/api/presentation/3/context.json",
                  "id": "https://example.org/iiif/manifest/1",
                  "type": "Manifest",
                  "label": { "en": ["Example Manifest"] },
                  "provider": [{ "label": { "en": ["Example Provider"] } }],
                  "thumbnail": [{ "id": "https://example.org/thumb.jpg" }],
                  "items": [
                    {
                      "id": "https://example.org/canvas/1",
                      "type": "Canvas",
                      "label": { "en": ["Page 1"] },
                      "items": [
                        {
                          "items": [
                            {
                              "body": {
                                "type": "Image",
                                "id": "https://example.org/images/1/full.jpg",
                                "format": "image/jpeg",
                                "width": 3000,
                                "height": 2000
                              }
                            }
                          ]
                        }
                      ]
                    },
                    {
                      "id": "https://example.org/canvas/2",
                      "type": "Canvas",
                      "items": [
                        {
                          "items": [
                            {
                              "body": {
                                "service": [{ "id": "https://example.org/image-service/2" }]
                              }
                            }
                          ]
                        }
                      ]
                    }
                  ]
                }
                """.getBytes(StandardCharsets.UTF_8)
        );

        IiifImportDto.PreviewResponse response = service.previewFromManifestFile(WORKSPACE_ID, PROJECT_ID, USER_ID, file);

        assertNotNull(response.previewToken());
        assertEquals("3", response.manifest().presentationVersion());
        assertEquals("Example Manifest", response.manifest().label());
        assertEquals("Example Provider", response.manifest().provider());
        assertEquals("https://example.org/thumb.jpg", response.manifest().thumbnailUrl());
        assertEquals(2, response.totalCanvases());
        assertEquals(2, response.importableCanvasCount());
        assertEquals(1, response.unknownSizeCanvasCount());
        assertEquals(4_500_000L + UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES, response.estimatedStorageBytes());

        IiifImportDto.CanvasPreview first = response.canvases().get(0);
        assertEquals("Page 1", first.pageName());
        assertEquals("https://example.org/images/1/full.jpg", first.imageUrl());
        assertEquals(4_500_000L, first.estimatedBytes());

        IiifImportDto.CanvasPreview second = response.canvases().get(1);
        assertEquals("Example Manifest-0002", second.pageName());
        assertEquals("https://example.org/image-service/2/full/max/0/default.jpg", second.imageUrl());
        assertTrue(response.warnings().stream().anyMatch(warning -> warning.contains("approximated from manifest dimensions")));
        verifyNoInteractions(iiifRemoteRequestThrottler);
    }

    @Test
    void previewFromManifestFile_parsesV2ManifestAndDetectsExistingIiifConflict() throws Exception {
        Page existingPage = new Page();
        existingPage.setId("page-1");
        existingPage.setName("folio 1r");

        PageImage existingIiifImage = new PageImage();
        existingIiifImage.setVariant("iiif");

        when(pageRepository.findByProjectIdAndLowerNameIn(eq(PROJECT_ID), anyCollection())).thenReturn(List.of(existingPage));
        when(pageImageRepository.findByPageIds(anyCollection())).thenReturn(List.<Object[]>of(new Object[]{"page-1", existingIiifImage}));

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "manifest-v2.json",
                "application/json",
                """
                {
                  "@context": "http://iiif.io/api/presentation/2/context.json",
                  "@id": "https://example.org/iiif/manifest/2",
                  "label": "Manifest Two",
                  "sequences": [
                    {
                      "canvases": [
                        {
                          "@id": "https://example.org/canvas/1",
                          "label": "folio 1r",
                          "width": 1000,
                          "height": 2000,
                          "images": [
                            {
                              "resource": {
                                "format": "image/png",
                                "service": { "@id": "https://example.org/image-service/1" }
                              }
                            }
                          ]
                        },
                        {
                          "@id": "https://example.org/canvas/2",
                          "label": "folio 1v",
                          "images": []
                        }
                      ]
                    }
                  ]
                }
                """.getBytes(StandardCharsets.UTF_8)
        );

        IiifImportDto.PreviewResponse response = service.previewFromManifestFile(WORKSPACE_ID, PROJECT_ID, USER_ID, file);

        assertEquals("2", response.manifest().presentationVersion());
        assertEquals(2, response.totalCanvases());
        assertEquals(1, response.importableCanvasCount());

        IiifImportDto.CanvasPreview first = response.canvases().get(0);
        assertNotNull(first.conflict());
        assertEquals("IMAGE_VARIANT_EXISTS", first.conflict().conflictType());
        assertTrue(first.conflict().existingIiifImage());
        assertEquals("https://example.org/image-service/1/full/full/0/default.jpg", first.imageUrl());
        assertEquals(1_500_000L, first.estimatedBytes());
        assertEquals(0, response.unknownSizeCanvasCount());

        IiifImportDto.CanvasPreview second = response.canvases().get(1);
        assertFalse(second.importable());
        assertNull(second.imageUrl());
        assertTrue(second.warnings().stream().anyMatch(warning -> warning.contains("No downloadable canvas image")));
        assertTrue(response.warnings().stream().anyMatch(warning -> warning.contains("will be skipped")));
    }

    @Test
    void previewFromManifestFile_parsesCollectionAndFlattensMemberManifests() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "collection.json",
                "application/json",
                """
                {
                  "@context": "http://iiif.io/api/presentation/3/context.json",
                  "id": "https://example.org/iiif/collection/1",
                  "type": "Collection",
                  "label": { "en": ["Collection One"] },
                  "items": [
                    {
                      "id": "https://example.org/iiif/manifest/1",
                      "type": "Manifest",
                      "label": { "en": ["Manifest One"] },
                      "items": [
                        {
                          "id": "https://example.org/canvas/1",
                          "type": "Canvas",
                          "label": { "en": ["Page A"] },
                          "items": [
                            {
                              "items": [
                                {
                                  "body": {
                                    "type": "Image",
                                    "id": "https://example.org/images/1/full.jpg"
                                  }
                                }
                              ]
                            }
                          ]
                        }
                      ]
                    },
                    {
                      "id": "https://example.org/iiif/manifest/2",
                      "type": "Manifest",
                      "label": { "en": ["Manifest Two"] },
                      "items": [
                        {
                          "id": "https://example.org/canvas/2",
                          "type": "Canvas",
                          "label": { "en": ["Page B"] },
                          "items": [
                            {
                              "items": [
                                {
                                  "body": {
                                    "service": [{ "id": "https://example.org/image-service/2" }]
                                  }
                                }
                              ]
                            }
                          ]
                        }
                      ]
                    }
                  ]
                }
                """.getBytes(StandardCharsets.UTF_8)
        );

        IiifImportDto.PreviewResponse response = service.previewFromManifestFile(WORKSPACE_ID, PROJECT_ID, USER_ID, file);

        assertEquals("COLLECTION", response.manifest().resourceType());
        assertEquals(2, response.manifest().manifestCount());
        assertEquals(2, response.totalCanvases());
        assertEquals("Manifest One", response.canvases().get(0).sourceManifestLabel());
        assertEquals("Manifest Two", response.canvases().get(1).sourceManifestLabel());
        assertNotNull(response.canvases().get(0).thumbnailUrl());
        assertTrue(response.warnings().stream().anyMatch(warning -> warning.contains("Expanded IIIF collection into 2 manifests")));
    }

    @Test
    void startImportJob_reservesEstimatedBytesForUnknownSizesAndSerializesPayloads() throws Exception {
        Page existingPage = new Page();
        existingPage.setId("page-1");
        existingPage.setName("folio 1r");

        when(pageRepository.findByProjectIdAndLowerNameIn(eq(PROJECT_ID), anyCollection())).thenReturn(List.of(existingPage));
        when(pageRepository.findPageNamesByProjectId(PROJECT_ID)).thenReturn(List.of("folio 1r"));
        when(iiifImportJobRepository.findActiveJobsForProject(eq(PROJECT_ID), anyList())).thenReturn(List.of());
        when(workspaceQuotaGuardService.reserveBytesOrThrow(eq(WORKSPACE_ID), eq(2L * UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES), eq("iiif-import-job")))
                .thenReturn(2L * UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES);

        AtomicReference<IiifImportJob> savedJob = new AtomicReference<>();
        when(iiifImportJobRepository.save(any(IiifImportJob.class))).thenAnswer(invocation -> {
            IiifImportJob job = invocation.getArgument(0);
            if (job.getId() == null) {
                job.setId("job-1");
            }
            savedJob.set(job);
            return job;
        });

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "manifest.json",
                "application/json",
                """
                {
                  "@context": "http://iiif.io/api/presentation/3/context.json",
                  "id": "https://example.org/iiif/manifest/3",
                  "type": "Manifest",
                  "label": { "en": ["Rename Test"] },
                  "items": [
                    {
                      "id": "canvas-1",
                      "type": "Canvas",
                      "label": { "en": ["folio 1r"] },
                      "items": [{ "items": [{ "body": { "type": "Image", "id": "https://example.org/images/1.jpg" } }] }]
                    },
                    {
                      "id": "canvas-2",
                      "type": "Canvas",
                      "label": { "en": ["folio 1v"] },
                      "items": [{ "items": [{ "body": { "type": "Image", "id": "https://example.org/images/2.jpg" } }] }]
                    }
                  ]
                }
                """.getBytes(StandardCharsets.UTF_8)
        );

        IiifImportDto.PreviewResponse preview = service.previewFromManifestFile(WORKSPACE_ID, PROJECT_ID, USER_ID, file);

        IiifImportDto.JobResponse response = service.startImportJob(
                WORKSPACE_ID,
                PROJECT_ID,
                USER_ID,
                new IiifImportDto.StartJobRequest(
                        preview.previewToken(),
                        null,
                        List.of(new IiifImportDto.Resolution("canvas-1", "RENAME", "folio 1r copy")),
                        null,
                        null
                )
        );

        assertEquals("job-1", response.id());
        assertEquals(USER_ID, response.createdByUserId());
        assertEquals("PENDING", response.status());
        assertEquals(1, response.queuePosition());
        assertEquals(2L * UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES, response.estimatedStorageBytes());
        verify(workspaceQuotaGuardService).reserveBytesOrThrow(WORKSPACE_ID, 2L * UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES, "iiif-import-job");
        verify(iiifImportQueueService).enqueue("job-1");

        List<IiifJobCanvasPayload> payloads = service.readJobPayloads(savedJob.get());
        assertEquals(2, payloads.size());
        assertEquals("RENAME", payloads.get(0).action());
        assertEquals(1000, payloads.get(0).sortOrder());
        assertEquals("folio 1r copy", payloads.get(0).finalPageName());
        assertNull(payloads.get(0).targetPageId());
        assertEquals("IMPORT", payloads.get(1).action());
        assertEquals(2000, payloads.get(1).sortOrder());
        assertEquals("folio 1v", payloads.get(1).finalPageName());
    }

    @Test
    void startImportJob_linkModeReservesNoStorage() throws Exception {
        when(linkedImages.allowsLinking(WORKSPACE_ID)).thenReturn(true);
        when(iiifImportJobRepository.findActiveJobsForProject(eq(PROJECT_ID), anyList())).thenReturn(List.of());
        when(iiifImportJobRepository.save(any(IiifImportJob.class))).thenAnswer(invocation -> {
            IiifImportJob job = invocation.getArgument(0);
            job.setId("job-1");
            return job;
        });

        IiifImportDto.JobResponse response = service.startImportJob(WORKSPACE_ID, PROJECT_ID, USER_ID,
                new IiifImportDto.StartJobRequest(singleCanvasPreview().previewToken(), null, List.of(), "LINK", null));

        assertEquals(0L, response.estimatedStorageBytes());
        assertEquals("LINK", response.imageMode());
        verify(workspaceQuotaGuardService, never()).reserveBytesOrThrow(eq(WORKSPACE_ID), org.mockito.ArgumentMatchers.longThat(bytes -> bytes > 0), anyString());
    }

    @Test
    void startImportJob_linkModeRequiresWorkspaceOptIn() throws Exception {
        when(linkedImages.allowsLinking(WORKSPACE_ID)).thenReturn(false);
        when(iiifImportJobRepository.findActiveJobsForProject(eq(PROJECT_ID), anyList())).thenReturn(List.of());
        String token = singleCanvasPreview().previewToken();

        assertThrows(IllegalArgumentException.class, () -> service.startImportJob(WORKSPACE_ID, PROJECT_ID, USER_ID,
                new IiifImportDto.StartJobRequest(token, null, List.of(), "LINK", null)));
        verify(iiifImportJobRepository, never()).save(any(IiifImportJob.class));
    }

    private IiifImportDto.PreviewResponse singleCanvasPreview() throws Exception {
        return service.previewFromManifestFile(WORKSPACE_ID, PROJECT_ID, USER_ID, new MockMultipartFile(
                "file", "manifest.json", "application/json", """
                {
                  "@context": "http://iiif.io/api/presentation/3/context.json",
                  "id": "https://example.org/iiif/manifest/link",
                  "type": "Manifest",
                  "label": { "en": ["Link"] },
                  "items": [{
                    "id": "canvas-1", "type": "Canvas", "label": { "en": ["folio 1r"] }, "width": 1000, "height": 1500,
                    "items": [{ "items": [{ "body": { "type": "Image", "id": "https://example.org/images/1.jpg", "width": 1000, "height": 1500 } }] }]
                  }]
                }
                """.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void startImportJob_keepsReplacePagePositionAndAppendsNewPages() throws Exception {
        Page existingPage = new Page();
        existingPage.setId("page-1");
        existingPage.setName("folio 1r");

        when(pageRepository.findByProjectIdAndLowerNameIn(eq(PROJECT_ID), anyCollection())).thenReturn(List.of(existingPage));
        when(pageRepository.findPageNamesByProjectId(PROJECT_ID)).thenReturn(List.of("folio 1r"));
        when(iiifImportJobRepository.findActiveJobsForProject(eq(PROJECT_ID), anyList())).thenReturn(List.of());
        when(workspaceQuotaGuardService.reserveBytesOrThrow(eq(WORKSPACE_ID), eq(2L * UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES), eq("iiif-import-job")))
                .thenReturn(2L * UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES);

        AtomicReference<IiifImportJob> savedJob = new AtomicReference<>();
        when(iiifImportJobRepository.save(any(IiifImportJob.class))).thenAnswer(invocation -> {
            IiifImportJob job = invocation.getArgument(0);
            if (job.getId() == null) {
                job.setId("job-replace");
            }
            savedJob.set(job);
            return job;
        });

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "manifest.json",
                "application/json",
                """
                {
                  "@context": "http://iiif.io/api/presentation/3/context.json",
                  "id": "https://example.org/iiif/manifest/replace",
                  "type": "Manifest",
                  "label": { "en": ["Replace Test"] },
                  "items": [
                    {
                      "id": "canvas-1",
                      "type": "Canvas",
                      "label": { "en": ["folio 1r"] },
                      "items": [{ "items": [{ "body": { "type": "Image", "id": "https://example.org/images/1.jpg" } }] }]
                    },
                    {
                      "id": "canvas-2",
                      "type": "Canvas",
                      "label": { "en": ["folio 1v"] },
                      "items": [{ "items": [{ "body": { "type": "Image", "id": "https://example.org/images/2.jpg" } }] }]
                    }
                  ]
                }
                """.getBytes(StandardCharsets.UTF_8)
        );

        when(workspaceAccessService.canReviewPages(WORKSPACE_ID, USER_ID)).thenReturn(true);
        IiifImportDto.PreviewResponse preview = service.previewFromManifestFile(WORKSPACE_ID, PROJECT_ID, USER_ID, file);

        service.startImportJob(
                WORKSPACE_ID,
                PROJECT_ID,
                USER_ID,
                new IiifImportDto.StartJobRequest(
                        preview.previewToken(),
                        null,
                        List.of(new IiifImportDto.Resolution("canvas-1", "REPLACE", null)),
                        null,
                        null
                )
        );

        List<IiifJobCanvasPayload> payloads = service.readJobPayloads(savedJob.get());
        assertEquals(2, payloads.size());
        assertEquals("REPLACE", payloads.get(0).action());
        assertEquals("page-1", payloads.get(0).targetPageId());
        assertNull(payloads.get(0).sortOrder());
        assertTrue(payloads.get(0).canReviewPages());
        assertEquals("IMPORT", payloads.get(1).action());
        assertEquals(1000, payloads.get(1).sortOrder());
    }

    @Test
    void startImportJob_importsOnlySelectedCanvasIds() throws Exception {
        when(pageRepository.findByProjectIdAndLowerNameIn(eq(PROJECT_ID), anyCollection())).thenReturn(List.of());
        when(pageRepository.findPageNamesByProjectId(PROJECT_ID)).thenReturn(List.of());
        when(iiifImportJobRepository.findActiveJobsForProject(eq(PROJECT_ID), anyList())).thenReturn(List.of());
        when(workspaceQuotaGuardService.reserveBytesOrThrow(eq(WORKSPACE_ID), eq(UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES), eq("iiif-import-job")))
                .thenReturn(UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES);

        AtomicReference<IiifImportJob> savedJob = new AtomicReference<>();
        when(iiifImportJobRepository.save(any(IiifImportJob.class))).thenAnswer(invocation -> {
            IiifImportJob job = invocation.getArgument(0);
            if (job.getId() == null) {
                job.setId("job-selected");
            }
            savedJob.set(job);
            return job;
        });

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "manifest.json",
                "application/json",
                """
                {
                  "@context": "http://iiif.io/api/presentation/3/context.json",
                  "id": "https://example.org/iiif/manifest/selected",
                  "type": "Manifest",
                  "label": { "en": ["Selection Test"] },
                  "items": [
                    {
                      "id": "canvas-1",
                      "type": "Canvas",
                      "label": { "en": ["folio 1r"] },
                      "items": [{ "items": [{ "body": { "type": "Image", "id": "https://example.org/images/1.jpg" } }] }]
                    },
                    {
                      "id": "canvas-2",
                      "type": "Canvas",
                      "label": { "en": ["folio 1v"] },
                      "items": [{ "items": [{ "body": { "type": "Image", "id": "https://example.org/images/2.jpg" } }] }]
                    }
                  ]
                }
                """.getBytes(StandardCharsets.UTF_8)
        );

        IiifImportDto.PreviewResponse preview = service.previewFromManifestFile(WORKSPACE_ID, PROJECT_ID, USER_ID, file);

        IiifImportDto.JobResponse response = service.startImportJob(
                WORKSPACE_ID,
                PROJECT_ID,
                USER_ID,
                new IiifImportDto.StartJobRequest(preview.previewToken(), List.of("canvas-2"), List.of(), null, null)
        );

        assertEquals("job-selected", response.id());

        List<IiifJobCanvasPayload> payloads = service.readJobPayloads(savedJob.get());
        assertEquals(1, payloads.size());
        assertEquals("canvas-2", payloads.get(0).canvasId());
        assertEquals("folio 1v", payloads.get(0).finalPageName());
    }

    @Test
    void retryFailedImportJob_createsNewJobFromFailedPayloadsOnly() throws Exception {
        when(iiifImportJobRepository.findActiveJobsForProject(eq(PROJECT_ID), anyList())).thenReturn(List.of());
        when(workspaceQuotaGuardService.reserveBytesOrThrow(eq(WORKSPACE_ID), eq(UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES), eq("iiif-import-job")))
                .thenReturn(UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES);

        IiifImportJob sourceJob = new IiifImportJob();
        sourceJob.setId("job-source");
        sourceJob.setProjectId(PROJECT_ID);
        sourceJob.setWorkspaceId(WORKSPACE_ID);
        sourceJob.setSourceType(IiifImportJob.SourceType.MANIFEST_URL);
        sourceJob.setSourceReference("https://example.org/iiif/manifest/retry");
        sourceJob.setManifestSummaryJson(new ObjectMapper().writeValueAsString(new IiifImportDto.ManifestSummary(
                "https://example.org/iiif/manifest/retry",
                "https://example.org/iiif/manifest/retry",
                "MANIFEST_URL",
                "https://example.org/iiif/manifest/retry",
                "MANIFEST",
                "Retry Manifest",
                null,
                null,
                "3",
                1
        )));
        sourceJob.setWarningsJson("[]");
        sourceJob.setCanvasPayloadJson(new ObjectMapper().writeValueAsString(List.of(
                new IiifJobCanvasPayload("canvas-1", "Canvas 1", 1, null, "Page 1", "Page 1", "desc", "IMPORT", "https://example.org/images/1.jpg", UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES, null, "canvas-1", "{}", null, null, null, null, true, null),
                new IiifJobCanvasPayload("canvas-2", "Canvas 2", 2, null, "Page 2", "Page 2", "desc", "IMPORT", "https://example.org/images/2.jpg", UNKNOWN_IMAGE_SIZE_ESTIMATE_BYTES, null, "canvas-2", "{}", null, null, null, null, true, null)
        )));
        sourceJob.setResultsJson(null);
        when(iiifImportJobItemRepository.findByJobIdOrderByCanvasIndexAsc("job-source"))
                .thenReturn(List.of(
                        IiifImportJobItem.fromResult(
                                "job-source",
                                new IiifImportDto.ItemResult("canvas-1", "Canvas 1", 1, "Page 1", "Page 1", "IMPORT", "FAILED", null, "HTTP 403"),
                                null
                        ),
                        IiifImportJobItem.fromResult(
                                "job-source",
                                new IiifImportDto.ItemResult("canvas-2", "Canvas 2", 2, "Page 2", "Page 2", "IMPORT", "IMPORTED", "page-2", "Imported"),
                                1_000L
                        )
                ));

        when(iiifImportJobRepository.findByIdAndWorkspaceIdAndProjectId("job-source", WORKSPACE_ID, PROJECT_ID))
                .thenReturn(Optional.of(sourceJob));

        AtomicReference<IiifImportJob> savedJob = new AtomicReference<>();
        when(iiifImportJobRepository.save(any(IiifImportJob.class))).thenAnswer(invocation -> {
            IiifImportJob job = invocation.getArgument(0);
            if (job.getId() == null) {
                job.setId("job-retry");
            }
            savedJob.set(job);
            return job;
        });

        IiifImportDto.JobResponse response = service.retryFailedImportJob(WORKSPACE_ID, PROJECT_ID, USER_ID, "job-source");

        assertEquals("job-retry", response.id());

        List<IiifJobCanvasPayload> payloads = service.readJobPayloads(savedJob.get());
        assertEquals(1, payloads.size());
        assertEquals("canvas-1", payloads.get(0).canvasId());
        assertFalse(payloads.get(0).canReviewPages());
    }

    @Test
    void cancelPendingImportReleasesItsQuotaReservationImmediately() {
        IiifImportJob job = new IiifImportJob();
        job.setId("job-pending");
        job.setProjectId(PROJECT_ID);
        job.setWorkspaceId(WORKSPACE_ID);
        job.setCreatedByUserId(USER_ID);
        job.setSourceType(IiifImportJob.SourceType.MANIFEST_URL);
        job.setSourceReference("https://example.org/manifest");
        job.setStatus(IiifImportJob.Status.PENDING);
        job.setReservedBytes(25L * 1024L * 1024L);
        job.setWarningsJson("[]");
        job.setResultsJson("[]");
        when(iiifImportJobRepository.findByIdAndWorkspaceIdAndProjectId(
                "job-pending", WORKSPACE_ID, PROJECT_ID)).thenReturn(Optional.of(job));
        when(iiifImportJobRepository.save(job)).thenReturn(job);

        IiifImportDto.JobResponse response = service.cancelImportJob(
                WORKSPACE_ID, PROJECT_ID, USER_ID, "job-pending");

        assertEquals("CANCELLED", response.status());
        assertNull(response.queuePosition());
        assertTrue(job.isQuotaReservationReleased());
        verify(workspaceQuotaGuardService).releaseReservation(WORKSPACE_ID, 25L * 1024L * 1024L);
    }

    @Test
    void listImportJobsReturnsCurrentUsersUndismissedWorkspaceJobsWithProjectName() {
        IiifImportJob job = createCompletedJob("job-visible");
        IiifImportJobItem item = IiifImportJobItem.fromResult(
                job.getId(),
                new IiifImportDto.ItemResult(
                        "canvas-1", "Canvas 1", 1, "Page 1", "Page 1",
                        "IMPORT", "IMPORTED", "page-1", "Imported"
                ),
                1_000L
        );
        when(iiifImportJobRepository
                .findTop100ByWorkspaceIdAndCreatedByUserIdAndDismissedFalseOrderByCreatedDesc(WORKSPACE_ID, USER_ID))
                .thenReturn(List.of(job));
        when(projectRepository.findAllById(anyCollection())).thenReturn(List.of(project));
        when(iiifImportJobItemRepository.findByJobIdInOrderByJobIdAscCanvasIndexAsc(List.of(job.getId())))
                .thenReturn(List.of(item));

        List<IiifImportDto.JobResponse> response = service.listImportJobs(WORKSPACE_ID, USER_ID);

        assertEquals(1, response.size());
        assertEquals("job-visible", response.getFirst().id());
        assertEquals("Project", response.getFirst().projectName());
        assertEquals(1, response.getFirst().results().size());
        assertEquals("canvas-1", response.getFirst().results().getFirst().canvasId());
        verify(workspaceAccessService).requireWorkspaceAccess(WORKSPACE_ID, USER_ID);
        verify(iiifImportJobItemRepository)
                .findByJobIdInOrderByJobIdAscCanvasIndexAsc(List.of(job.getId()));
    }

    @Test
    void listImportJobsResolvesQueuePositionsInOneOrderedLookup() {
        IiifImportJob first = createCompletedJob("job-first");
        first.setStatus(IiifImportJob.Status.PENDING);
        IiifImportJob visible = createCompletedJob("job-visible");
        visible.setStatus(IiifImportJob.Status.PENDING);
        when(iiifImportJobRepository
                .findTop100ByWorkspaceIdAndCreatedByUserIdAndDismissedFalseOrderByCreatedDesc(WORKSPACE_ID, USER_ID))
                .thenReturn(List.of(visible));
        when(iiifImportJobRepository.findPendingJobIdsInQueueOrder())
                .thenReturn(List.of(first.getId(), visible.getId()));
        when(projectRepository.findAllById(anyCollection())).thenReturn(List.of(project));

        List<IiifImportDto.JobResponse> response = service.listImportJobs(WORKSPACE_ID, USER_ID);

        assertEquals(2, response.getFirst().queuePosition());
    }

    @Test
    void dismissImportJobPersistsTerminalJobDismissal() {
        IiifImportJob job = createCompletedJob("job-completed");
        when(iiifImportJobRepository.findByIdAndWorkspaceIdAndCreatedByUserId(
                "job-completed", WORKSPACE_ID, USER_ID)).thenReturn(Optional.of(job));

        service.dismissImportJob(WORKSPACE_ID, USER_ID, "job-completed");

        assertTrue(job.isDismissed());
        verify(iiifImportJobRepository).save(job);
    }

    @Test
    void dismissImportJobRejectsActiveJob() {
        IiifImportJob job = createCompletedJob("job-active");
        job.setStatus(IiifImportJob.Status.IMPORTING);
        when(iiifImportJobRepository.findByIdAndWorkspaceIdAndCreatedByUserId(
                "job-active", WORKSPACE_ID, USER_ID)).thenReturn(Optional.of(job));

        assertThrows(
                IllegalStateException.class,
                () -> service.dismissImportJob(WORKSPACE_ID, USER_ID, "job-active")
        );
        assertFalse(job.isDismissed());
    }

    @Test
    void startImportJob_rejectsExpiredPreviewToken() {
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> service.startImportJob(
                        WORKSPACE_ID,
                        PROJECT_ID,
                        USER_ID,
                        new IiifImportDto.StartJobRequest("expired-token", null, List.of(), null, null)
                )
        );

        assertEquals("IIIF preview has expired. Preview the manifest again.", exception.getMessage());
    }

    private IiifImportJob createCompletedJob(String id) {
        IiifImportJob job = new IiifImportJob();
        job.setId(id);
        job.setProjectId(PROJECT_ID);
        job.setWorkspaceId(WORKSPACE_ID);
        job.setCreatedByUserId(USER_ID);
        job.setSourceType(IiifImportJob.SourceType.MANIFEST_URL);
        job.setSourceReference("https://example.org/manifest");
        job.setStatus(IiifImportJob.Status.COMPLETED);
        job.setWarningsJson("[]");
        job.setResultsJson("[]");
        return job;
    }
}
