package de.uniwue.zpd.dachs.larex.backend.exception;

import de.uniwue.zpd.dachs.larex.backend.util.ByteSizes;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import de.uniwue.zpd.dachs.larex.backend.dto.ErrorResponseDto;
import de.uniwue.zpd.dachs.larex.backend.dto.ErrorEventCaptureRequest;
import de.uniwue.zpd.dachs.larex.backend.dto.StorageQuotaErrorResponseDto;
import de.uniwue.zpd.dachs.larex.backend.dto.AnnotationCollaborationDto;
import de.uniwue.zpd.dachs.larex.backend.service.admin.ErrorEventContextResolver;
import de.uniwue.zpd.dachs.larex.backend.service.admin.ErrorEventService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.LinkedHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.ErrorResponse;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.util.unit.DataSize;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Global exception handler for all REST controllers
 * Provides consistent error responses to the frontend
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(de.uniwue.zpd.dachs.larex.backend.service.image.ImagePresentationException.class)
    public ResponseEntity<ErrorResponseDto> handleImagePresentation(
            de.uniwue.zpd.dachs.larex.backend.service.image.ImagePresentationException error, HttpServletRequest request) {
        var response = ResponseEntity.status(error.status()).header("Cache-Control", "no-store");
        if (error.status() == 503 || error.status() == 504) response.header("Retry-After", "2");
        return response.body(new ErrorResponseDto(error.status(), "Image display unavailable", error.getMessage(),
                request.getRequestURI(), List.of(), "IMAGE_PRESENTATION_FAILED"));
    }

    @ExceptionHandler(de.uniwue.zpd.dachs.larex.backend.service.image.source.LinkedImageException.class)
    public ResponseEntity<ErrorResponseDto> handleLinkedImage(
            de.uniwue.zpd.dachs.larex.backend.service.image.source.LinkedImageException error, HttpServletRequest request) {
        var response = ResponseEntity.status(error.status()).header("Cache-Control", "no-store");
        if (error.status() == 503) response.header("Retry-After", "2");
        return response.body(new ErrorResponseDto(error.status(), "Linked image unavailable", error.getMessage(),
                request.getRequestURI(), List.of(), "LINKED_IMAGE_" + error.reason().name()));
    }

    @ExceptionHandler(InvalidPageXmlException.class)
    public ResponseEntity<ErrorResponseDto> handleInvalidPageXml(
            InvalidPageXmlException error, HttpServletRequest request) {
        return ResponseEntity.unprocessableContent().body(new ErrorResponseDto(
                422, error.title(), error.getMessage(), request.getRequestURI(),
                error.getValidation().errors().stream()
                        .map(detail -> error.isImportFormat()
                                ? detail.message()
                                : "Line " + detail.line() + ", column " + detail.column() + ": " + detail.message())
                        .toList(),
                "INVALID_PAGE_XML"));
    }

    @ExceptionHandler(ActionPageResultRejectedException.class)
    public ResponseEntity<ErrorResponseDto> handleActionPageResultRejected(
            ActionPageResultRejectedException error, HttpServletRequest request) {
        return ResponseEntity.unprocessableContent().body(new ErrorResponseDto(
                422, "Page result rejected", error.getMessage(), request.getRequestURI(),
                List.of(error.getPageId()), "ACTION_PAGE_RESULT_REJECTED"));
    }

    private static final Logger logger = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private final ErrorEventService errorEventService;
    private final ErrorEventContextResolver errorEventContextResolver;
    private final ObjectMapper objectMapper;
    private final DataSize maxUploadFileSize;
    private final DataSize maxUploadRequestSize;

    public GlobalExceptionHandler(
            ErrorEventService errorEventService,
            ErrorEventContextResolver errorEventContextResolver,
            ObjectMapper objectMapper,
            @Value("${spring.servlet.multipart.max-file-size:#{null}}") DataSize maxUploadFileSize,
            @Value("${spring.servlet.multipart.max-request-size:#{null}}") DataSize maxUploadRequestSize) {
        this.errorEventService = errorEventService;
        this.errorEventContextResolver = errorEventContextResolver;
        this.objectMapper = objectMapper;
        this.maxUploadFileSize = maxUploadFileSize;
        this.maxUploadRequestSize = maxUploadRequestSize;
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponseDto> handleMaxUploadSizeExceeded(
            MaxUploadSizeExceededException ex, HttpServletRequest request) {
        String message = "The upload is larger than this server accepts" + describeUploadLimits()
                + ". Upload a smaller file or ask an administrator to raise the upload limit.";
        String errorId = captureEvent(request, HttpStatus.CONTENT_TOO_LARGE.value(), "Upload Too Large",
                message, "UPLOAD_TOO_LARGE", ex, null, true);
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).body(new ErrorResponseDto(
                HttpStatus.CONTENT_TOO_LARGE.value(), "Upload Too Large", message,
                request.getRequestURI(), "UPLOAD_TOO_LARGE", errorId));
    }

    /**
     * Handle locked annotation lease conflicts.
     */
    @ExceptionHandler(AnnotationLeaseLockedException.class)
    public ResponseEntity<AnnotationCollaborationDto.LockErrorResponse> handleAnnotationLeaseLockedException(
            AnnotationLeaseLockedException ex, HttpServletRequest request) {

        AnnotationCollaborationDto.LockErrorResponse errorResponse = new AnnotationCollaborationDto.LockErrorResponse(
                HttpStatus.LOCKED.value(),
                "Annotation Locked",
                ex.getMessage(),
                request.getRequestURI(),
                ex.getOwner(),
                ex.getReason()
        );

        return ResponseEntity.status(HttpStatus.LOCKED).body(errorResponse);
    }

    /**
     * Handle validation errors from @Valid annotations
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponseDto> handleValidationErrors(
            MethodArgumentNotValidException ex, HttpServletRequest request) {

        List<String> errors = ex.getBindingResult()
                .getFieldErrors()
                .stream()
                .map(this::formatFieldError)
                .collect(Collectors.toList());

        ErrorResponseDto errorResponse = new ErrorResponseDto(
                HttpStatus.BAD_REQUEST.value(),
                "Validation Failed",
                "Invalid input data provided",
                request.getRequestURI(),
                errors
        );

        return ResponseEntity.badRequest().body(errorResponse);
    }

    /**
     * Handle constraint validation errors
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResponseDto> handleConstraintViolationException(
            ConstraintViolationException ex, HttpServletRequest request) {

        List<String> errors = ex.getConstraintViolations()
                .stream()
                .map(ConstraintViolation::getMessage)
                .collect(Collectors.toList());

        ErrorResponseDto errorResponse = new ErrorResponseDto(
                HttpStatus.BAD_REQUEST.value(),
                "Validation Failed",
                "Constraint validation failed",
                request.getRequestURI(),
                errors
        );

        return ResponseEntity.badRequest().body(errorResponse);
    }

    /**
     * Handle typed admin user-management errors with stable machine-readable codes.
     */
    @ExceptionHandler(AdminUserManagementException.class)
    public ResponseEntity<ErrorResponseDto> handleAdminUserManagementException(
            AdminUserManagementException ex, HttpServletRequest request) {

        HttpStatus status = resolveAdminUserStatus(ex.getCode());
        String errorId = captureEvent(
                request,
                status.value(),
                status.getReasonPhrase(),
                ex.getMessage(),
                ex.getCode().name(),
                ex,
                null,
                shouldPersist(status)
        );
        ErrorResponseDto errorResponse = new ErrorResponseDto(
                status.value(),
                status.getReasonPhrase(),
                ex.getMessage(),
                request.getRequestURI(),
                ex.getCode().name(),
                errorId
        );

        return ResponseEntity.status(status).body(errorResponse);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponseDto> handleMethodArgumentTypeMismatch(
            MethodArgumentTypeMismatchException ex,
            HttpServletRequest request) {
        return ResponseEntity.badRequest().body(new ErrorResponseDto(
                HttpStatus.BAD_REQUEST.value(),
                "Invalid Request",
                "Invalid value for parameter '" + ex.getName() + "'.",
                request.getRequestURI()
        ));
    }

    /**
     * Handle IllegalArgumentException (business logic validation)
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponseDto> handleIllegalArgumentException(
            IllegalArgumentException ex, HttpServletRequest request) {

        ErrorResponseDto errorResponse = new ErrorResponseDto(
                HttpStatus.BAD_REQUEST.value(),
                "Invalid Request",
                ex.getMessage(),
                request.getRequestURI()
        );

        return ResponseEntity.badRequest().body(errorResponse);
    }

    @ExceptionHandler(ActionScopeLockedException.class)
    public ResponseEntity<ErrorResponseDto> handleActionScopeLockedException(
            ActionScopeLockedException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.LOCKED).body(new ErrorResponseDto(
                HttpStatus.LOCKED.value(),
                "Action scope is locked",
                ex.getMessage(),
                request.getRequestURI(),
                "ACTION_SCOPE_LOCKED"
        ));
    }

    @ExceptionHandler(ActionConcurrencyLimitException.class)
    public ResponseEntity<ErrorResponseDto> handleActionConcurrencyLimitException(
            ActionConcurrencyLimitException ex, HttpServletRequest request) {

        ErrorResponseDto errorResponse = new ErrorResponseDto(
                HttpStatus.CONFLICT.value(),
                "Concurrency limit reached",
                ex.getMessage(),
                request.getRequestURI(),
                "ACTION_CONCURRENCY_LIMIT_REACHED"
        );

        return ResponseEntity.status(HttpStatus.CONFLICT).body(errorResponse);
    }

    @ExceptionHandler(ActionParameterValueDiscoveryException.class)
    public ResponseEntity<ErrorResponseDto> handleActionParameterValueDiscoveryException(
            ActionParameterValueDiscoveryException ex, HttpServletRequest request) {
        ErrorResponseDto errorResponse = new ErrorResponseDto(
                HttpStatus.BAD_GATEWAY.value(),
                "Action parameter discovery failed",
                ex.getMessage(),
                request.getRequestURI(),
                "ACTION_PARAMETER_VALUE_DISCOVERY_FAILED"
        );
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(errorResponse);
    }

    /**
     * Handle malformed JSON / unreadable request bodies.
     * This includes cases like unknown properties when DTOs are configured strictly.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponseDto> handleHttpMessageNotReadableException(
            HttpMessageNotReadableException ex, HttpServletRequest request) {

        String message = ex.getMostSpecificCause() != null && ex.getMostSpecificCause().getMessage() != null
                ? ex.getMostSpecificCause().getMessage()
                : "Request body is not readable";

        ErrorResponseDto errorResponse = new ErrorResponseDto(
                HttpStatus.BAD_REQUEST.value(),
                "Invalid JSON",
                message,
                request.getRequestURI()
        );

        return ResponseEntity.badRequest().body(errorResponse);
    }

    @ExceptionHandler(ActionRunFailedException.class)
    public ResponseEntity<ErrorResponseDto> handleActionRunFailed(
            ActionRunFailedException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorResponseDto(
                HttpStatus.CONFLICT.value(), "Action run failed", ex.getMessage(),
                request.getRequestURI(), "ACTION_RUN_FAILED"));
    }

    @ExceptionHandler(PageMoveConflictException.class)
    public ResponseEntity<ErrorResponseDto> handlePageMoveConflictException(
            PageMoveConflictException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorResponseDto(
                HttpStatus.CONFLICT.value(), "Page Move Conflict", ex.getMessage(),
                request.getRequestURI(), "PAGE_MOVE_CONFLICT"));
    }

    @ExceptionHandler(PageCopyConflictException.class)
    public ResponseEntity<ErrorResponseDto> handlePageCopyConflictException(
            PageCopyConflictException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorResponseDto(
                HttpStatus.CONFLICT.value(), "Page Copy Conflict", ex.getMessage(),
                request.getRequestURI(), "PAGE_COPY_CONFLICT"));
    }

    @ExceptionHandler(ProjectNameConflictException.class)
    public ResponseEntity<ErrorResponseDto> handleProjectNameConflictException(
            ProjectNameConflictException ex, HttpServletRequest request) {

        ErrorResponseDto errorResponse = new ErrorResponseDto(
                HttpStatus.CONFLICT.value(),
                "Project Name Conflict",
                ex.getMessage(),
                request.getRequestURI(),
                "PROJECT_NAME_CONFLICT"
        );

        return ResponseEntity.status(HttpStatus.CONFLICT).body(errorResponse);
    }

    @ExceptionHandler(LabelSetNameConflictException.class)
    public ResponseEntity<ErrorResponseDto> handleLabelSetNameConflictException(
            LabelSetNameConflictException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorResponseDto(
                HttpStatus.CONFLICT.value(), "Label Set Name Conflict", ex.getMessage(),
                request.getRequestURI(), "LABEL_SET_NAME_CONFLICT"));
    }

    /**
     * Handle database constraint violations (e.g., unique constraint violations)
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorResponseDto> handleDataIntegrityViolationException(
            DataIntegrityViolationException ex, HttpServletRequest request) {

        String message = "Data integrity violation";
        String code = null;

        // Try to provide more specific error messages for common constraint violations
        if (ex.getMessage() != null) {
            String exMessage = ex.getMessage().toLowerCase();
            if (exMessage.contains("unique constraint") || exMessage.contains("duplicate key")) {
                if (exMessage.contains("workspace") && exMessage.contains("name")) {
                    message = "A workspace with this name already exists";
                } else if (exMessage.contains("uk_project_name_library")
                        || (exMessage.contains("project") && exMessage.contains("name"))) {
                    message = "A project with this name already exists in this workspace";
                    code = "PROJECT_NAME_CONFLICT";
                } else {
                    message = "This value already exists and must be unique";
                }
            } else if (exMessage.contains("foreign key constraint")) {
                message = "Cannot perform this operation due to related data constraints";
            } else if (exMessage.contains("not null constraint")) {
                message = "Required field cannot be empty";
            }
        }

        String errorId = captureEvent(
                request,
                HttpStatus.CONFLICT.value(),
                "Data Conflict",
                message,
                code,
                ex,
                null,
                true
        );
        ErrorResponseDto errorResponse = new ErrorResponseDto(
                HttpStatus.CONFLICT.value(),
                "Data Conflict",
                message,
                request.getRequestURI(),
                code,
                errorId
        );

        return ResponseEntity.status(HttpStatus.CONFLICT).body(errorResponse);
    }

    /**
     * Handle SecurityException (access denied)
     */
    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<ErrorResponseDto> handleSecurityException(
            SecurityException ex, HttpServletRequest request) {
        String errorId = captureEvent(
                request,
                HttpStatus.FORBIDDEN.value(),
                "Access Denied",
                ex.getMessage(),
                null,
                ex,
                null,
                true
        );
        ErrorResponseDto errorResponse = new ErrorResponseDto(
                HttpStatus.FORBIDDEN.value(),
                "Access Denied",
                ex.getMessage(),
                request.getRequestURI(),
                (String) null,
                errorId
        );

        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(errorResponse);
    }

    /**
     * Handle Spring Security authorization failures.
     */
    @ExceptionHandler({AccessDeniedException.class, AuthorizationDeniedException.class})
    public ResponseEntity<ErrorResponseDto> handleAccessDeniedException(
            RuntimeException ex, HttpServletRequest request) {

        String message = "You do not have permission to perform this action.";
        String errorId = captureEvent(
                request,
                HttpStatus.FORBIDDEN.value(),
                "Access Denied",
                message,
                null,
                ex,
                null,
                true
        );
        ErrorResponseDto errorResponse = new ErrorResponseDto(
                HttpStatus.FORBIDDEN.value(),
                "Access Denied",
                message,
                request.getRequestURI(),
                (String) null,
                errorId
        );

        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(errorResponse);
    }

    /**
     * Handle ResourceNotFoundException (custom exception)
     */
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ErrorResponseDto> handleResourceNotFoundException(
            ResourceNotFoundException ex, HttpServletRequest request) {

        ErrorResponseDto errorResponse = new ErrorResponseDto(
                HttpStatus.NOT_FOUND.value(),
                "Resource Not Found",
                ex.getMessage(),
                request.getRequestURI()
        );

        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorResponse);
    }

    /**
     * A streaming client can close its connection before the archive is complete. There is no
     * usable response channel left for an error DTO in that case, so handling it as a normal API
     * error only produces a misleading converter warning.
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public ResponseEntity<Void> handleAsyncRequestNotUsableException(
            AsyncRequestNotUsableException ex, HttpServletRequest request) {
        if (isClientDisconnect(ex)) {
            logger.debug("Client disconnected while streaming {}", request.getRequestURI());
            return ResponseEntity.noContent().build();
        }

        logger.warn("Async response became unusable at {}", request.getRequestURI(), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
    }

    @ExceptionHandler(StorageQuotaExceededException.class)
    public ResponseEntity<StorageQuotaErrorResponseDto> handleStorageQuotaExceededException(
            StorageQuotaExceededException ex, HttpServletRequest request) {
        String errorId = captureEvent(
                request,
                HttpStatus.INSUFFICIENT_STORAGE.value(),
                HttpStatus.INSUFFICIENT_STORAGE.getReasonPhrase(),
                ex.getMessage(),
                StorageQuotaExceededException.ERROR_CODE,
                ex,
                serializeDetails(new LinkedHashMap<>() {{
                    put("blockedOperation", ex.getBlockedOperation());
                    put("workspaceId", ex.getWorkspaceId());
                    put("requiredBytes", ex.getRequiredBytes());
                    put("quotaLimitBytes", ex.getQuotaLimitBytes());
                    put("currentUsageBytes", ex.getCurrentUsageBytes());
                    put("reservedBytes", ex.getReservedBytes());
                    put("availableBytes", ex.getAvailableBytes());
                    put("usagePercentage", ex.getUsagePercentage());
                }}),
                true
        );

        StorageQuotaErrorResponseDto errorResponse = new StorageQuotaErrorResponseDto(
                HttpStatus.INSUFFICIENT_STORAGE.value(),
                HttpStatus.INSUFFICIENT_STORAGE.getReasonPhrase(),
                ex.getMessage(),
                request.getRequestURI(),
                StorageQuotaExceededException.ERROR_CODE,
                errorId,
                ex.getBlockedOperation(),
                ex.getWorkspaceId(),
                ex.getRequiredBytes(),
                ex.getQuotaLimitBytes(),
                ex.getCurrentUsageBytes(),
                ex.getReservedBytes(),
                ex.getAvailableBytes(),
                ex.getUsagePercentage()
        );

        return ResponseEntity.status(HttpStatus.INSUFFICIENT_STORAGE).body(errorResponse);
    }

    /**
     * Handle all other unexpected exceptions
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponseDto> handleGenericException(
            Exception ex, HttpServletRequest request, HttpServletResponse response) {
        if (ex instanceof ErrorResponse errorResponse && !response.isCommitted()) {
            return handleErrorResponse(ex, errorResponse, request, response);
        }

        // Log the full exception for debugging
        logger.error("Unexpected error at {}: {}", request.getRequestURI(), ex.getMessage(), ex);

        String errorId = captureEvent(
                request,
                HttpStatus.INTERNAL_SERVER_ERROR.value(),
                "Internal Server Error",
                "An unexpected error occurred. Please try again later.",
                null,
                ex,
                null,
                true
        );
        if (response.isCommitted()) {
            // A started download cannot be replaced with JSON. The original
            // failure has been logged and captured above.
            return null;
        }
        response.resetBuffer();
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, null);
        response.setHeader(HttpHeaders.CONTENT_LENGTH, null);
        ErrorResponseDto errorResponse = new ErrorResponseDto(
                HttpStatus.INTERNAL_SERVER_ERROR.value(),
                "Internal Server Error",
                "An unexpected error occurred. Please try again later.",
                request.getRequestURI(),
                (String) null,
                errorId
        );

        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_JSON)
                .body(errorResponse);
    }

    private ResponseEntity<ErrorResponseDto> handleErrorResponse(
            Exception ex, ErrorResponse errorResponse, HttpServletRequest request, HttpServletResponse response) {
        response.resetBuffer();
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, null);
        response.setHeader(HttpHeaders.CONTENT_LENGTH, null);
        int status = errorResponse.getStatusCode().value();
        HttpStatus resolved = HttpStatus.resolve(status);
        String error = resolved != null ? resolved.getReasonPhrase() : "Error";
        String detail = errorResponse.getBody().getDetail();
        String message = detail != null && !detail.isBlank() ? detail : error;
        if (status >= 500) {
            logger.error("Request failed at {}: {}", request.getRequestURI(), message, ex);
        } else {
            logger.debug("Request rejected at {} with {}: {}", request.getRequestURI(), status, message);
        }
        String errorId = captureEvent(request, status, error, message, null, ex, null,
                resolved != null && shouldPersist(resolved));
        return ResponseEntity.status(status)
                .headers(errorResponse.getHeaders())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorResponseDto(status, error, message, request.getRequestURI(), (String) null, errorId));
    }

    private String describeUploadLimits() {
        if (maxUploadFileSize == null && maxUploadRequestSize == null) {
            return "";
        }
        if (maxUploadRequestSize == null) {
            return " (" + ByteSizes.format(maxUploadFileSize.toBytes()) + " per file)";
        }
        if (maxUploadFileSize == null) {
            return " (" + ByteSizes.format(maxUploadRequestSize.toBytes()) + " per upload)";
        }
        if (maxUploadFileSize.toBytes() >= maxUploadRequestSize.toBytes()) {
            return " (up to " + ByteSizes.format(maxUploadRequestSize.toBytes()) + ")";
        }
        return " (" + ByteSizes.format(maxUploadFileSize.toBytes()) + " per file, "
                + ByteSizes.format(maxUploadRequestSize.toBytes()) + " per upload)";
    }

    /**
     * Format field error for better readability
     */
    private String formatFieldError(FieldError fieldError) {
        return fieldError.getField() + ": " + fieldError.getDefaultMessage();
    }

    private HttpStatus resolveAdminUserStatus(AdminUserErrorCode code) {
        return switch (code) {
            case ADMIN_USER_DUPLICATE_USERNAME,
                    ADMIN_USER_DUPLICATE_EMAIL,
                    ADMIN_USER_IDENTITY_PROVIDER_CONFLICT -> HttpStatus.CONFLICT;
            case ADMIN_USER_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case ADMIN_USER_SERVICE_ACCOUNT_FORBIDDEN,
                    ADMIN_USER_SELF_DISABLE_FORBIDDEN,
                    ADMIN_USER_PROVISIONING_DISABLED,
                    ADMIN_USER_EXTERNALLY_MANAGED -> HttpStatus.FORBIDDEN;
            case ADMIN_USER_INVALID_USERNAME,
                    ADMIN_USER_ALREADY_ENABLED,
                    ADMIN_USER_ALREADY_DISABLED,
                    ADMIN_USER_RESEND_NOT_ALLOWED,
                    ADMIN_USER_IDENTITY_PROVIDER_VALIDATION_FAILED -> HttpStatus.BAD_REQUEST;
            case ADMIN_USER_SETUP_EMAIL_FAILED, ADMIN_USER_KEYCLOAK_OPERATION_FAILED -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }

    private boolean shouldPersist(HttpStatus status) {
        return status.is5xxServerError()
                || status == HttpStatus.FORBIDDEN
                || status == HttpStatus.CONFLICT
                || status == HttpStatus.INSUFFICIENT_STORAGE;
    }

    private boolean isClientDisconnect(Throwable exception) {
        Throwable current = exception;
        while (current != null) {
            String message = current.getMessage();
            if (message != null) {
                String normalized = message.toLowerCase(java.util.Locale.ROOT);
                if (normalized.contains("disconnected client")
                        || normalized.contains("connection reset")
                        || normalized.contains("broken pipe")
                        || normalized.contains("closed channel")
                        || normalized.contains("clientabort")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    private String captureEvent(
            HttpServletRequest request,
            int status,
            String error,
            String message,
            String code,
            Exception ex,
            String detailsJson,
            boolean persist
    ) {
        if (!persist) {
            return null;
        }

        return errorEventService.capture(new ErrorEventCaptureRequest(
                status,
                code,
                error,
                message,
                request.getRequestURI(),
                request.getMethod(),
                ex.getClass().getName(),
                errorEventContextResolver.resolveUserId(),
                errorEventContextResolver.resolveUsername(),
                errorEventContextResolver.resolveWorkspaceId(request),
                detailsJson,
                status >= 500 ? stackTraceOf(ex) : null
        ));
    }

    private String serializeDetails(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            return null;
        }
    }

    private String stackTraceOf(Exception ex) {
        StringWriter stringWriter = new StringWriter();
        ex.printStackTrace(new PrintWriter(stringWriter));
        return stringWriter.toString();
    }
}
