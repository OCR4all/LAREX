package de.uniwue.zpd.dachs.larex.backend.controller.project;

import de.uniwue.zpd.dachs.larex.backend.dto.ProjectPackageDto;
import de.uniwue.zpd.dachs.larex.backend.service.project.ProjectPackageImportJobService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/workspaces/{workspaceId}/projects/import-package")
public class ProjectPackageImportController {

    private final ProjectPackageImportJobService importJobService;

    public ProjectPackageImportController(ProjectPackageImportJobService importJobService) {
        this.importJobService = importJobService;
    }

    @PostMapping(value = "/confirm", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ProjectPackageDto.ImportJobStatus> importPreviewedProjectPackage(
            @PathVariable String workspaceId,
            @Valid @RequestBody ProjectPackageDto.ImportOptions options,
            @AuthenticationPrincipal(expression = "subject") String userId) {

        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(importJobService.start(workspaceId, userId, options));
    }

    @GetMapping("/jobs/{jobId}")
    public ResponseEntity<ProjectPackageDto.ImportJobStatus> getImportJobStatus(
            @PathVariable String workspaceId,
            @PathVariable String jobId,
            @AuthenticationPrincipal(expression = "subject") String userId) {

        return ResponseEntity.ok(importJobService.getStatus(workspaceId, userId, jobId));
    }
}
