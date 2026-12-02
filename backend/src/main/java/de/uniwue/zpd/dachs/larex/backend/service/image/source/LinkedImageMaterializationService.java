package de.uniwue.zpd.dachs.larex.backend.service.image.source;

import de.uniwue.zpd.dachs.larex.backend.entity.PageImage;
import de.uniwue.zpd.dachs.larex.backend.exception.ResourceNotFoundException;
import de.uniwue.zpd.dachs.larex.backend.exception.StorageQuotaExceededException;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageImageRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.project.ProjectRepository;
import de.uniwue.zpd.dachs.larex.backend.service.workspace.WorkspaceAccessService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class LinkedImageMaterializationService {

    private static final Logger log = LoggerFactory.getLogger(LinkedImageMaterializationService.class);

    public record Status(boolean running, int total, int completed, int failed, int remaining, String lastError) {
    }

    private static final class Progress {
        final int total;
        final AtomicInteger completed = new AtomicInteger();
        final AtomicInteger failed = new AtomicInteger();
        volatile boolean running = true;
        volatile String lastError;

        Progress(int total) {
            this.total = total;
        }
    }

    private final PageImageRepository pageImageRepository;
    private final ProjectRepository projectRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final LinkedImageMaterializer materializer;
    private final TransactionTemplate transactions;
    private final Map<String, Progress> progress = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "linked-image-materialize");
        thread.setDaemon(true);
        return thread;
    });

    public LinkedImageMaterializationService(PageImageRepository pageImageRepository,
                                             ProjectRepository projectRepository,
                                             WorkspaceAccessService workspaceAccessService,
                                             LinkedImageMaterializer materializer,
                                             PlatformTransactionManager transactionManager) {
        this.pageImageRepository = pageImageRepository;
        this.projectRepository = projectRepository;
        this.workspaceAccessService = workspaceAccessService;
        this.materializer = materializer;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public boolean materializeImage(String projectId, String imageId, String userId) throws IOException {
        ProjectAccess access = requireManageAccess(projectId, userId);
        String imageProjectId = pageImageRepository.findProjectIdById(imageId)
                .orElseThrow(() -> new ResourceNotFoundException("Image", imageId));
        if (!Objects.equals(imageProjectId, projectId)) {
            throw new ResourceNotFoundException("Image", imageId);
        }
        return materializer.materialize(imageId, userId,
                workspaceAccessService.canReviewPages(access.workspaceId(), userId));
    }

    public Status start(String projectId, String userId) {
        ProjectAccess access = requireManageAccess(projectId, userId);
        boolean canReviewPages = workspaceAccessService.canReviewPages(access.workspaceId(), userId);
        List<String> imageIds = pageImageRepository.findIdsByProjectIdAndSourceKind(projectId, PageImage.SourceKind.REMOTE);
        Progress next = new Progress(imageIds.size());
        Progress current = progress.compute(projectId, (key, existing) ->
                existing != null && existing.running ? existing : next);
        if (current == next) {
            if (imageIds.isEmpty()) {
                next.running = false;
            } else {
                executor.submit(() -> run(projectId, imageIds, userId, canReviewPages, next));
            }
        }
        return toStatus(current, projectId);
    }

    public Status status(String projectId, String userId) {
        requireManageAccess(projectId, userId);
        Progress current = progress.get(projectId);
        if (current == null) {
            int remaining = pageImageRepository.findIdsByProjectIdAndSourceKind(projectId, PageImage.SourceKind.REMOTE).size();
            return new Status(false, 0, 0, 0, remaining, null);
        }
        return toStatus(current, projectId);
    }

    private void run(String projectId, List<String> imageIds, String userId, boolean canReviewPages, Progress state) {
        try {
            for (String imageId : imageIds) {
                try {
                    materializer.materialize(imageId, userId, canReviewPages);
                    state.completed.incrementAndGet();
                } catch (StorageQuotaExceededException e) {
                    state.failed.addAndGet(imageIds.size() - state.completed.get() - state.failed.get());
                    state.lastError = e.getMessage();
                    return;
                } catch (Exception e) {
                    state.failed.incrementAndGet();
                    state.lastError = e.getMessage();
                    log.warn("Could not download linked image {} of project {}: {}", imageId, projectId, e.getMessage());
                }
            }
        } finally {
            state.running = false;
        }
    }

    private Status toStatus(Progress state, String projectId) {
        int remaining = state.running
                ? Math.max(0, state.total - state.completed.get() - state.failed.get())
                : pageImageRepository.findIdsByProjectIdAndSourceKind(projectId, PageImage.SourceKind.REMOTE).size();
        return new Status(state.running, state.total, state.completed.get(), state.failed.get(), remaining, state.lastError);
    }

    private record ProjectAccess(String workspaceId, boolean locked) {
    }

    private ProjectAccess requireManageAccess(String projectId, String userId) {
        ProjectAccess access = transactions.execute(status -> projectRepository.findById(projectId)
                .map(project -> new ProjectAccess(project.getLibrary().getWorkspaceId(), project.isLocked()))
                .orElseThrow(() -> new ResourceNotFoundException("Project", projectId)));
        workspaceAccessService.requireManageProjectsAccess(access.workspaceId(), userId);
        if (access.locked()) {
            throw new IllegalArgumentException("The project is locked.");
        }
        return access;
    }

    @PreDestroy
    public void close() {
        executor.shutdownNow();
    }
}
