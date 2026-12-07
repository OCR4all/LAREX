package de.uniwue.zpd.dachs.larex.backend.service.project;

import de.uniwue.zpd.dachs.larex.backend.dto.ProjectPackageDto;
import de.uniwue.zpd.dachs.larex.backend.exception.InvalidPageXmlException;
import de.uniwue.zpd.dachs.larex.backend.exception.ProjectNameConflictException;
import de.uniwue.zpd.dachs.larex.backend.exception.ResourceNotFoundException;
import de.uniwue.zpd.dachs.larex.backend.exception.StorageQuotaExceededException;
import de.uniwue.zpd.dachs.larex.backend.service.workspace.WorkspaceAccessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class ProjectPackageImportJobService {

    static final Duration FINISHED_JOB_RETENTION = Duration.ofHours(1);
    static final String UNEXPECTED_FAILURE_MESSAGE = "An unexpected error occurred. Please try again later.";

    private static final Logger log = LoggerFactory.getLogger(ProjectPackageImportJobService.class);

    private final ProjectPackageService projectPackageService;
    private final WorkspaceAccessService workspaceAccessService;
    private final TaskExecutor executor;
    private final Clock clock;
    private final Map<String, ImportJob> jobs = new ConcurrentHashMap<>();

    @Autowired
    public ProjectPackageImportJobService(ProjectPackageService projectPackageService,
                                          WorkspaceAccessService workspaceAccessService,
                                          @Qualifier("projectPackageImportTaskExecutor") TaskExecutor executor) {
        this(projectPackageService, workspaceAccessService, executor, Clock.systemUTC());
    }

    ProjectPackageImportJobService(ProjectPackageService projectPackageService,
                                   WorkspaceAccessService workspaceAccessService,
                                   TaskExecutor executor,
                                   Clock clock) {
        this.projectPackageService = projectPackageService;
        this.workspaceAccessService = workspaceAccessService;
        this.executor = executor;
        this.clock = clock;
    }

    public ProjectPackageDto.ImportJobStatus start(String workspaceId,
                                                   String userId,
                                                   ProjectPackageDto.ImportOptions options) {
        pruneFinishedJobs();
        ProjectPackageService.ClaimedPackagePreview claimed =
                projectPackageService.claimPreviewedProjectPackage(workspaceId, userId, options);
        ImportJob job = new ImportJob(UUID.randomUUID().toString(), workspaceId, userId, claimed.pageCount());
        jobs.put(job.id, job);
        try {
            executor.execute(() -> run(job, claimed, options));
        } catch (TaskRejectedException rejected) {
            jobs.remove(job.id);
            projectPackageService.releaseClaimedProjectPackage(claimed);
            throw new IllegalArgumentException(
                    "Too many project packages are being imported right now. Select the package again in a few minutes."
            );
        }
        return job.toStatus();
    }

    public ProjectPackageDto.ImportJobStatus getStatus(String workspaceId, String userId, String jobId) {
        workspaceAccessService.requireAdminAccess(workspaceId, userId);
        pruneFinishedJobs();
        ImportJob job = jobs.get(jobId);
        if (job == null || !job.workspaceId.equals(workspaceId) || !job.userId.equals(userId)) {
            throw new ResourceNotFoundException(
                    "Project package import is no longer tracked, possibly because the server restarted. "
                            + "Check the project list, then select the package again if the project is missing."
            );
        }
        return job.toStatus();
    }

    private void run(ImportJob job,
                     ProjectPackageService.ClaimedPackagePreview claimed,
                     ProjectPackageDto.ImportOptions options) {
        try {
            ProjectPackageDto.ImportResult result = projectPackageService.importClaimedProjectPackage(
                    claimed,
                    options,
                    job::updateProgress
            );
            job.complete(result, clock.instant());
        } catch (Throwable error) {
            Failure failure = describe(error);
            if (failure.unexpected()) {
                log.error("Project package import job {} failed", job.id, error);
            } else {
                log.info("Project package import job {} was rejected: {}", job.id, failure.message());
            }
            job.fail(failure.message(), failure.code(), clock.instant());
            if (error instanceof Error fatal) {
                throw fatal;
            }
        }
    }

    private void pruneFinishedJobs() {
        Instant cutoff = clock.instant().minus(FINISHED_JOB_RETENTION);
        jobs.values().removeIf(job -> job.finishedBefore(cutoff));
    }

    static Failure describe(Throwable error) {
        if (error instanceof StorageQuotaExceededException) {
            return Failure.expected(error.getMessage(), StorageQuotaExceededException.ERROR_CODE);
        }
        if (error instanceof ProjectNameConflictException) {
            return Failure.expected(error.getMessage(), "PROJECT_NAME_CONFLICT");
        }
        if (error instanceof IllegalArgumentException
                || error instanceof ResourceNotFoundException
                || error instanceof InvalidPageXmlException
                || error instanceof SecurityException) {
            return Failure.expected(error.getMessage(), null);
        }
        return new Failure(UNEXPECTED_FAILURE_MESSAGE, null, true);
    }

    record Failure(String message, String code, boolean unexpected) {
        static Failure expected(String message, String code) {
            if (message == null || message.isBlank()) {
                return new Failure(UNEXPECTED_FAILURE_MESSAGE, code, false);
            }
            return new Failure(message, code, false);
        }
    }

    private static final class ImportJob {
        private final String id;
        private final String workspaceId;
        private final String userId;
        private volatile ProjectPackageDto.ImportJobState state = ProjectPackageDto.ImportJobState.RUNNING;
        private volatile int importedPages;
        private volatile int totalPages;
        private volatile ProjectPackageDto.ImportResult result;
        private volatile String message;
        private volatile String code;
        private volatile Instant finishedAt;

        private ImportJob(String id, String workspaceId, String userId, int totalPages) {
            this.id = id;
            this.workspaceId = workspaceId;
            this.userId = userId;
            this.totalPages = totalPages;
        }

        private void updateProgress(int importedPages, int totalPages) {
            this.totalPages = totalPages;
            this.importedPages = importedPages;
        }

        private synchronized void complete(ProjectPackageDto.ImportResult result, Instant finishedAt) {
            this.result = result;
            this.finishedAt = finishedAt;
            this.state = ProjectPackageDto.ImportJobState.COMPLETED;
        }

        private synchronized void fail(String message, String code, Instant finishedAt) {
            this.message = message;
            this.code = code;
            this.finishedAt = finishedAt;
            this.state = ProjectPackageDto.ImportJobState.FAILED;
        }

        private boolean finishedBefore(Instant cutoff) {
            Instant finished = finishedAt;
            return finished != null && finished.isBefore(cutoff);
        }

        private synchronized ProjectPackageDto.ImportJobStatus toStatus() {
            return new ProjectPackageDto.ImportJobStatus(
                    id,
                    state,
                    importedPages,
                    totalPages,
                    result,
                    message,
                    code
            );
        }
    }
}
