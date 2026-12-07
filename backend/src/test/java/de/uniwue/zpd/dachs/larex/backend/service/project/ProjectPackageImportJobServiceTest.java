package de.uniwue.zpd.dachs.larex.backend.service.project;

import de.uniwue.zpd.dachs.larex.backend.dto.ProjectPackageDto;
import de.uniwue.zpd.dachs.larex.backend.exception.ResourceNotFoundException;
import de.uniwue.zpd.dachs.larex.backend.service.workspace.WorkspaceAccessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProjectPackageImportJobServiceTest {

    private static final ProjectPackageDto.ImportOptions OPTIONS = new ProjectPackageDto.ImportOptions(
            "preview-token",
            ProjectPackageDto.ProjectImportAction.AUTO,
            null,
            true,
            Map.of()
    );

    private final ProjectPackageService projectPackageService = mock(ProjectPackageService.class);
    private final WorkspaceAccessService workspaceAccessService = mock(WorkspaceAccessService.class);
    private final ProjectPackageService.ClaimedPackagePreview claimed =
            mock(ProjectPackageService.ClaimedPackagePreview.class);
    private final QueuedExecutor executor = new QueuedExecutor();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-07T10:00:00Z"));
    private ProjectPackageImportJobService service;
    private String startedJobId;

    @BeforeEach
    void setUp() throws Exception {
        when(claimed.pageCount()).thenReturn(3);
        when(projectPackageService.claimPreviewedProjectPackage("ws-1", "user-1", OPTIONS)).thenReturn(claimed);
        service = new ProjectPackageImportJobService(projectPackageService, workspaceAccessService, executor, clock);
    }

    @Test
    void startReturnsRunningJobAndStatusFollowsProgressUntilCompletion() throws Exception {
        ProjectPackageDto.ImportResult result = new ProjectPackageDto.ImportResult(
                "ws-1", "project-1", "Imported", 3, 3, 3, 0, List.of(), Map.of()
        );
        when(projectPackageService.importClaimedProjectPackage(eq(claimed), eq(OPTIONS), any()))
                .thenAnswer(invocation -> {
                    ProjectPackageService.ImportProgressListener listener = invocation.getArgument(2);
                    listener.pagesImported(2, 3);
                    assertEquals(2, service.getStatus("ws-1", "user-1", startedJobId).importedPages());
                    listener.pagesImported(3, 3);
                    return result;
                });

        ProjectPackageDto.ImportJobStatus started = service.start("ws-1", "user-1", OPTIONS);

        assertEquals(ProjectPackageDto.ImportJobState.RUNNING, started.state());
        assertEquals(0, started.importedPages());
        assertEquals(3, started.totalPages());
        startedJobId = started.jobId();

        executor.runAll();

        ProjectPackageDto.ImportJobStatus finished = service.getStatus("ws-1", "user-1", started.jobId());
        assertEquals(ProjectPackageDto.ImportJobState.COMPLETED, finished.state());
        assertEquals(3, finished.importedPages());
        assertSame(result, finished.result());
        assertNull(finished.message());
        verify(workspaceAccessService, atLeastOnce()).requireAdminAccess("ws-1", "user-1");
    }

    @Test
    void unexpectedFailuresHideInternalDetails() throws Exception {
        when(projectPackageService.importClaimedProjectPackage(eq(claimed), eq(OPTIONS), any()))
                .thenThrow(new IllegalStateException("database connection reset at 10.0.0.3"));

        String jobId = service.start("ws-1", "user-1", OPTIONS).jobId();
        executor.runAll();

        ProjectPackageDto.ImportJobStatus failed = service.getStatus("ws-1", "user-1", jobId);
        assertEquals(ProjectPackageDto.ImportJobState.FAILED, failed.state());
        assertEquals(ProjectPackageImportJobService.UNEXPECTED_FAILURE_MESSAGE, failed.message());
        assertNull(failed.code());
        assertNull(failed.result());
    }

    @Test
    void validationFailuresKeepTheirMessage() throws Exception {
        when(projectPackageService.importClaimedProjectPackage(eq(claimed), eq(OPTIONS), any()))
                .thenThrow(new IllegalArgumentException("Page 'p1' declares more than one head XML file"));

        String jobId = service.start("ws-1", "user-1", OPTIONS).jobId();
        executor.runAll();

        assertEquals(
                "Page 'p1' declares more than one head XML file",
                service.getStatus("ws-1", "user-1", jobId).message()
        );
    }

    @Test
    void claimErrorsAreReportedSynchronouslyWithoutCreatingAJob() {
        when(projectPackageService.claimPreviewedProjectPackage("ws-1", "user-1", OPTIONS))
                .thenThrow(new IllegalArgumentException("Project package preview has expired. Select the package again."));

        assertThrows(IllegalArgumentException.class, () -> service.start("ws-1", "user-1", OPTIONS));
        assertTrue(executor.tasks.isEmpty());
    }

    @Test
    void rejectedJobsReleaseTheClaimedPreview() throws Exception {
        TaskExecutor rejecting = task -> {
            throw new TaskRejectedException("queue full");
        };
        service = new ProjectPackageImportJobService(projectPackageService, workspaceAccessService, rejecting, clock);

        IllegalArgumentException error =
                assertThrows(IllegalArgumentException.class, () -> service.start("ws-1", "user-1", OPTIONS));

        assertTrue(error.getMessage().contains("Too many project packages"));
        verify(projectPackageService).releaseClaimedProjectPackage(claimed);
        verify(projectPackageService, never()).importClaimedProjectPackage(any(), any(), any());
    }

    @Test
    void jobsAreOnlyVisibleToTheirOwnerInTheirWorkspace() {
        String jobId = service.start("ws-1", "user-1", OPTIONS).jobId();

        assertThrows(ResourceNotFoundException.class, () -> service.getStatus("ws-1", "user-2", jobId));
        assertThrows(ResourceNotFoundException.class, () -> service.getStatus("ws-2", "user-1", jobId));
        assertThrows(ResourceNotFoundException.class, () -> service.getStatus("ws-1", "user-1", "unknown"));
    }

    @Test
    void finishedJobsAreForgottenAfterTheRetentionPeriodWhileRunningJobsStay() throws Exception {
        when(projectPackageService.importClaimedProjectPackage(eq(claimed), eq(OPTIONS), any()))
                .thenReturn(new ProjectPackageDto.ImportResult("ws-1", "p", "P", 0, 0, 0, 0, List.of(), Map.of()));
        String finishedJobId = service.start("ws-1", "user-1", OPTIONS).jobId();
        executor.runAll();
        String runningJobId = service.start("ws-1", "user-1", OPTIONS).jobId();

        clock.advance(ProjectPackageImportJobService.FINISHED_JOB_RETENTION.plusMinutes(1));

        assertThrows(ResourceNotFoundException.class, () -> service.getStatus("ws-1", "user-1", finishedJobId));
        assertEquals(
                ProjectPackageDto.ImportJobState.RUNNING,
                service.getStatus("ws-1", "user-1", runningJobId).state()
        );
    }

    private static final class QueuedExecutor implements TaskExecutor {
        private final List<Runnable> tasks = new ArrayList<>();

        @Override
        public void execute(Runnable task) {
            tasks.add(task);
        }

        void runAll() {
            List<Runnable> pending = new ArrayList<>(tasks);
            tasks.clear();
            pending.forEach(Runnable::run);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
