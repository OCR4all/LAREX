package de.uniwue.zpd.dachs.larex.backend.exception;

import de.uniwue.zpd.dachs.larex.backend.service.admin.ErrorEventContextResolver;
import de.uniwue.zpd.dachs.larex.backend.service.admin.ErrorEventService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.unit.DataSize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class RequestRejectionExceptionHandlerTest {

    private final MockMvc mvc = standaloneSetup(new RejectingController())
            .setControllerAdvice(new GlobalExceptionHandler(mock(ErrorEventService.class),
                    mock(ErrorEventContextResolver.class), new ObjectMapper(),
                    DataSize.ofMegabytes(100), DataSize.ofMegabytes(480)))
            .build();

    @Test
    void oversizedUploadNamesTheConfiguredLimits() throws Exception {
        mvc.perform(post("/upload"))
                .andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.code").value("UPLOAD_TOO_LARGE"))
                .andExpect(jsonPath("$.message").value(
                        "The upload is larger than this server accepts (100 MB per file, 480 MB per upload)."
                                + " Upload a smaller file or ask an administrator to raise the upload limit."));
    }

    @Test
    void responseStatusExceptionKeepsItsStatusAndReason() throws Exception {
        mvc.perform(get("/status"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Select at least one page"));
    }

    @Test
    void unsupportedMethodIsNotReportedAsServerError() throws Exception {
        mvc.perform(delete("/status"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().exists("Allow"));
    }

    @RestController
    static class RejectingController {

        @PostMapping("/upload")
        void upload() {
            throw new MaxUploadSizeExceededException(-1);
        }

        @GetMapping("/status")
        void status() {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select at least one page");
        }
    }
}
