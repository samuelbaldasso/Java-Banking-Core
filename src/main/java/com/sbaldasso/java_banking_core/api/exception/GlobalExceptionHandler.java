package com.sbaldasso.java_banking_core.api.exception;

import com.sbaldasso.java_banking_core.domain.exception.DomainException;
import com.sbaldasso.java_banking_core.domain.exception.DuplicateExternalIdException;
import com.sbaldasso.java_banking_core.domain.exception.InvalidAccountException;
import com.sbaldasso.java_banking_core.domain.exception.InvalidTransactionException;
import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Global exception handler for REST API.
 * Returns RFC 7807 Problem Details for errors.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // Unique index created in V2__create_ledger_transactions_table.sql
    private static final String EXTERNAL_ID_CONSTRAINT = "idx_transactions_external_id";

    /**
     * Handles invalid account exceptions (404 or 400).
     */
    @ExceptionHandler(InvalidAccountException.class)
    public ProblemDetail handleInvalidAccountException(InvalidAccountException ex) {
        // If message contains "not found", return 404, otherwise 400
        HttpStatus status = ex.getMessage().toLowerCase().contains("not found")
                ? HttpStatus.NOT_FOUND
                : HttpStatus.BAD_REQUEST;

        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(status, ex.getMessage());
        problemDetail.setTitle("Invalid Account");
        problemDetail.setType(URI.create("https://banking-ledger.com/errors/invalid-account"));
        problemDetail.setProperty("timestamp", Instant.now());

        return problemDetail;
    }

    /**
     * Handles invalid transaction exceptions (400 or 404).
     */
    @ExceptionHandler(InvalidTransactionException.class)
    public ProblemDetail handleInvalidTransactionException(InvalidTransactionException ex) {
        HttpStatus status = ex.getMessage().toLowerCase().contains("not found")
                ? HttpStatus.NOT_FOUND
                : HttpStatus.BAD_REQUEST;

        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(status, ex.getMessage());
        problemDetail.setTitle("Invalid Transaction");
        problemDetail.setType(URI.create("https://banking-ledger.com/errors/invalid-transaction"));
        problemDetail.setProperty("timestamp", Instant.now());

        return problemDetail;
    }

    /**
     * Handles general domain exceptions (400).
     */
    @ExceptionHandler(DomainException.class)
    public ProblemDetail handleDomainException(DomainException ex) {
        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST,
                ex.getMessage());
        problemDetail.setTitle("Business Rule Violation");
        problemDetail.setType(URI.create("https://banking-ledger.com/errors/domain-error"));
        problemDetail.setProperty("timestamp", Instant.now());

        return problemDetail;
    }

    /**
     * Handles illegal argument exceptions (400).
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleIllegalArgumentException(IllegalArgumentException ex) {
        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST,
                ex.getMessage());
        problemDetail.setTitle("Invalid Request");
        problemDetail.setType(URI.create("https://banking-ledger.com/errors/invalid-request"));
        problemDetail.setProperty("timestamp", Instant.now());

        return problemDetail;
    }

    /**
     * Handles malformed request bodies, e.g. invalid JSON or an unknown enum value (400).
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleHttpMessageNotReadableException(HttpMessageNotReadableException ex) {
        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST,
                "Malformed request body");
        problemDetail.setTitle("Invalid Request");
        problemDetail.setType(URI.create("https://banking-ledger.com/errors/invalid-request"));
        problemDetail.setProperty("timestamp", Instant.now());

        return problemDetail;
    }

    /**
     * Handles path/query parameters that cannot be converted to the expected type,
     * e.g. a non-UUID account ID (400).
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleMethodArgumentTypeMismatchException(MethodArgumentTypeMismatchException ex) {
        String message = "Invalid value for parameter '" + ex.getName() + "'";

        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, message);
        problemDetail.setTitle("Invalid Request");
        problemDetail.setType(URI.create("https://banking-ledger.com/errors/invalid-request"));
        problemDetail.setProperty("timestamp", Instant.now());

        return problemDetail;
    }

    /**
     * Handles missing required query parameters (400).
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ProblemDetail handleMissingServletRequestParameterException(MissingServletRequestParameterException ex) {
        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problemDetail.setTitle("Invalid Request");
        problemDetail.setType(URI.create("https://banking-ledger.com/errors/invalid-request"));
        problemDetail.setProperty("timestamp", Instant.now());

        return problemDetail;
    }

    /**
     * Handles request bodies that fail Bean Validation (400), listing each invalid
     * field.
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleMethodArgumentNotValidException(MethodArgumentNotValidException ex) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));

        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST,
                "Request has invalid fields");
        problemDetail.setTitle("Invalid Request");
        problemDetail.setType(URI.create("https://banking-ledger.com/errors/invalid-request"));
        problemDetail.setProperty("errors", errors);
        problemDetail.setProperty("timestamp", Instant.now());

        return problemDetail;
    }

    /**
     * Handles an external ID that already belongs to a different transaction (409).
     */
    @ExceptionHandler(DuplicateExternalIdException.class)
    public ProblemDetail handleDuplicateExternalIdException(DuplicateExternalIdException ex) {
        return duplicateExternalId(ex.getMessage());
    }

    /**
     * Handles two concurrent requests that use the same external ID for different
     * accounts (409). Any other integrity violation is a server error (500).
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleDataIntegrityViolationException(DataIntegrityViolationException ex) {
        if (!(ex.getCause() instanceof ConstraintViolationException violation)
                || !EXTERNAL_ID_CONSTRAINT.equals(violation.getConstraintName())) {
            return handleGenericException(ex);
        }

        return duplicateExternalId("External ID is already used by another transaction");
    }

    private ProblemDetail duplicateExternalId(String detail) {
        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail);
        problemDetail.setTitle("Duplicate External ID");
        problemDetail.setType(URI.create("https://banking-ledger.com/errors/duplicate-external-id"));
        problemDetail.setProperty("timestamp", Instant.now());

        return problemDetail;
    }

    /**
     * Handles a caller who may use the endpoint but not this account (403).
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ProblemDetail handleAccessDeniedException(AccessDeniedException ex) {
        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(
                HttpStatus.FORBIDDEN,
                "You cannot do this with an account that is not yours");
        problemDetail.setTitle("Access Denied");
        problemDetail.setType(URI.create("https://banking-ledger.com/errors/access-denied"));
        problemDetail.setProperty("timestamp", Instant.now());

        return problemDetail;
    }

    /**
     * Handles all other exceptions (500).
     */
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleGenericException(Exception ex) {
        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "An unexpected error occurred");
        problemDetail.setTitle("Internal Server Error");
        problemDetail.setType(URI.create("https://banking-ledger.com/errors/internal-error"));
        problemDetail.setProperty("timestamp", Instant.now());

        // Log the actual exception for debugging
        logger.error("Unexpected error", ex);

        return problemDetail;
    }
}
