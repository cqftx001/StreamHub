package com.streamhub.common.api;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.streamhub.common.web.RequestContext;

import java.time.LocalDateTime;

/**
 * Unified response body for every HTTP API.
 *
 * <p>Ported from CampusHub. {@code requestId} is read from the current request context
 * so controllers do not have to pass it around.</p>
 */
public class ResponseResult<T> {

    public static final String SUCCESS_CODE = "0000";

    private final String code;
    private final String message;
    private final T data;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private final LocalDateTime timestamp;

    private final String requestId;

    private ResponseResult(String code, String message, T data, String requestId) {
        this.code = code;
        this.message = message;
        this.data = data;
        this.requestId = requestId;
        this.timestamp = LocalDateTime.now();
    }

    public static <T> ResponseResult<T> success(T data) {
        return new ResponseResult<>(SUCCESS_CODE, "Success", data, RequestContext.currentRequestId());
    }

    public static <T> ResponseResult<T> success() {
        return success(null);
    }

    public static <T> ResponseResult<T> fail(String code, String message) {
        return new ResponseResult<>(code, message, null, RequestContext.currentRequestId());
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public T getData() {
        return data;
    }

    public LocalDateTime getTimestamp() {
        return timestamp;
    }

    public String getRequestId() {
        return requestId;
    }
}
