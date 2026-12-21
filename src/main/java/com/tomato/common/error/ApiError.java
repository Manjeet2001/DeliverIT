package com.tomato.common.error;

import java.time.Instant;
import java.util.List;

/**
 * Consistent JSON error envelope returned by every API error across Tomato.
 */
public record ApiError(ErrorBody error) {

    public record ErrorBody(
            String code,
            String message,
            Instant timestamp,
            String path,
            List<FieldViolation> details
    ) {}

    public record FieldViolation(String field, String message) {}

    public static ApiError of(String code, String message, String path) {
        return new ApiError(new ErrorBody(code, message, Instant.now(), path, List.of()));
    }

    public static ApiError of(String code, String message, String path, List<FieldViolation> details) {
        return new ApiError(new ErrorBody(code, message, Instant.now(), path, details));
    }
}
