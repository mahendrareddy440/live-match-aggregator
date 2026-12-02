package io.livematch.aggregator.api;

import io.livematch.aggregator.api.ApiModels.ErrorResponse;
import io.livematch.aggregator.service.MatchNotFoundException;
import io.livematch.aggregator.service.UnknownProviderMatchException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(MatchNotFoundException.class)
    ResponseEntity<ErrorResponse> notFound(MatchNotFoundException e) {
        return error(HttpStatus.NOT_FOUND, "match_not_found", e.getMessage());
    }

    @ExceptionHandler(UnknownProviderMatchException.class)
    ResponseEntity<ErrorResponse> unknownProviderMatch(UnknownProviderMatchException e) {
        return error(HttpStatus.UNPROCESSABLE_ENTITY, "unknown_provider_match", e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> invalid(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getAllErrors().stream()
                .map(err -> err instanceof org.springframework.validation.FieldError fe
                        ? fe.getField() + " " + fe.getDefaultMessage() : err.getDefaultMessage())
                .sorted().collect(Collectors.joining("; "));
        return error(HttpStatus.BAD_REQUEST, "invalid_request", message);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> unreadable(HttpMessageNotReadableException e) {
        return error(HttpStatus.BAD_REQUEST, "invalid_request", "malformed JSON body: " + e.getMostSpecificCause().getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ErrorResponse> badArgument(IllegalArgumentException e) {
        return error(HttpStatus.BAD_REQUEST, "invalid_request", e.getMessage());
    }

    private static ResponseEntity<ErrorResponse> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(new ErrorResponse(code, message));
    }
}
