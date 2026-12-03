package com.almonium.lexicon.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Every refusal reads {@code {"success": false, "message": ...}}, the shape the Almonium backend answers in, which
 * is what the publishing programs already read.
 */
@Slf4j
@RestControllerAdvice
public class ErrorAnswers {
    public record Refusal(boolean success, String message) {}

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Refusal> refused(ResponseStatusException exception) {
        log.warn("Request rejected with {}: {}", exception.getStatusCode(), exception.getReason());
        String message = exception.getReason() != null ? exception.getReason() : "Request rejected";
        return ResponseEntity.status(exception.getStatusCode()).body(new Refusal(false, message));
    }

    @ExceptionHandler({
        MissingRequestHeaderException.class,
        MissingServletRequestParameterException.class,
        MethodArgumentTypeMismatchException.class,
        HttpMessageNotReadableException.class
    })
    public ResponseEntity<Refusal> malformed(Exception exception) {
        return ResponseEntity.badRequest().body(new Refusal(false, "Malformed request"));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Refusal> unknown(NoResourceFoundException ignored) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new Refusal(false, "Not found"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Refusal> failed(Exception exception) {
        log.error("An error occurred: {}", exception.getMessage(), exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(new Refusal(false, "Something went wrong"));
    }
}
