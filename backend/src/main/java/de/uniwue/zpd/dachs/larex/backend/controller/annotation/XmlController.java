package de.uniwue.zpd.dachs.larex.backend.controller.annotation;

import de.uniwue.zpd.dachs.larex.backend.entity.PageXml;
import de.uniwue.zpd.dachs.larex.backend.service.page.PageService;
import de.uniwue.zpd.dachs.larex.backend.service.upload.UploadPathService;
import de.uniwue.zpd.dachs.larex.backend.util.DownloadHeaders;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@RestController
@RequestMapping("/xml")
public class XmlController {

    private final PageService pageService;
    private final UploadPathService uploadPathService;

    public XmlController(PageService pageService, UploadPathService uploadPathService) {
        this.pageService = pageService;
        this.uploadPathService = uploadPathService;
    }

    @GetMapping("/{xmlId}/blob")
    public ResponseEntity<Resource> getXmlBlob(
            @PathVariable String xmlId,
            @AuthenticationPrincipal(expression = "subject") String userId) {

        try {
            PageXml xml = pageService.getXmlById(xmlId, userId);
            if (xml == null) {
                return ResponseEntity.notFound().build();
            }

            Path filePath = uploadPathService.resolve(xml.getFilePath());
            if (!Files.exists(filePath)) {
                return ResponseEntity.notFound().build();
            }

            FileSystemResource resource = new FileSystemResource(filePath);
            HttpHeaders headers = DownloadHeaders.xml(xml.getFileName());
            headers.setContentLength(resource.contentLength());
            return ResponseEntity.ok().headers(headers).body(resource);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        } catch (IOException e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }
}
