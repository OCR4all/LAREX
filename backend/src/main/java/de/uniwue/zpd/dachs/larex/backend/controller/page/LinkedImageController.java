package de.uniwue.zpd.dachs.larex.backend.controller.page;

import de.uniwue.zpd.dachs.larex.backend.service.image.source.LinkedImageMaterializationService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/projects/{projectId}/linked-images")
public class LinkedImageController {

    private final LinkedImageMaterializationService materialization;

    public LinkedImageController(LinkedImageMaterializationService materialization) {
        this.materialization = materialization;
    }

    @PostMapping("/{imageId}/materialize")
    public ResponseEntity<Map<String, Boolean>> materializeImage(
            @PathVariable String projectId,
            @PathVariable String imageId,
            @AuthenticationPrincipal(expression = "subject") String userId) throws IOException {
        return ResponseEntity.ok(Map.of("materialized", materialization.materializeImage(projectId, imageId, userId)));
    }

    @PostMapping("/materialize")
    public ResponseEntity<LinkedImageMaterializationService.Status> materializeProject(
            @PathVariable String projectId,
            @AuthenticationPrincipal(expression = "subject") String userId) {
        return ResponseEntity.accepted().body(materialization.start(projectId, userId));
    }

    @GetMapping("/materialize")
    public ResponseEntity<LinkedImageMaterializationService.Status> materializationStatus(
            @PathVariable String projectId,
            @AuthenticationPrincipal(expression = "subject") String userId) {
        return ResponseEntity.ok(materialization.status(projectId, userId));
    }
}
