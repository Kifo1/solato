package de.kifo.solato.config;

import de.kifo.solato.features.auth.dto.AuthResponse;
import de.kifo.solato.features.auth.service.EmailDeliveryException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<@NonNull AuthResponse> handleValidationException(MethodArgumentNotValidException ex) {
        List<FieldError> fieldErrors = ex.getBindingResult().getFieldErrors();

        List<String> failedFields = fieldErrors.stream()
                .map(FieldError::getField)
                .distinct()
                .sorted()
                .toList();
        log.warn("Validation failed for fields: {}", failedFields);

        String message = fieldErrors.stream()
                .sorted(Comparator.comparing(FieldError::getField)
                        .thenComparing(err -> err.getDefaultMessage() == null ? "" : err.getDefaultMessage()))
                .map(FieldError::getDefaultMessage)
                .filter(msg -> msg != null && !msg.isBlank())
                .distinct()
                .collect(Collectors.joining("; "));

        if (message.isBlank()) {
            message = ex.getBindingResult().getGlobalErrors().stream()
                    .map(ObjectError::getDefaultMessage)
                    .filter(msg -> msg != null && !msg.isBlank())
                    .distinct()
                    .collect(Collectors.joining("; "));
        }

        if (message.isBlank()) {
            message = "Validation failed.";
        }

        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new AuthResponse(message, false));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<@NonNull AuthResponse> handleUnreadableMessage(HttpMessageNotReadableException ex) {
        log.warn("Request body missing or unreadable");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new AuthResponse("Request body is missing or malformed.", false));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<@NonNull AuthResponse> handleConstraintViolation(ConstraintViolationException ex) {
        String message = ex.getConstraintViolations().stream()
                .map(ConstraintViolation::getMessage)
                .filter(msg -> msg != null && !msg.isBlank())
                .sorted()
                .distinct()
                .collect(Collectors.joining("; "));

        if (message.isBlank()) {
            message = "Validation failed.";
        }

        log.warn("Constraint violation occurred");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new AuthResponse(message, false));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<@NonNull AuthResponse> handleMissingParam(MissingServletRequestParameterException ex) {
        log.warn("Missing request parameter: {}", ex.getParameterName());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new AuthResponse("Missing required parameter: " + ex.getParameterName(), false));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<@NonNull AuthResponse> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException ex) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(new AuthResponse("Unsupported content type.", false));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<@NonNull AuthResponse> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(new AuthResponse("HTTP method not supported.", false));
    }

    @ExceptionHandler(EmailDeliveryException.class)
    public ResponseEntity<@NonNull AuthResponse> handleEmailDeliveryException(EmailDeliveryException ex) {
        log.error("Email delivery failed: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new AuthResponse(ex.getMessage(), false));
    }
}
