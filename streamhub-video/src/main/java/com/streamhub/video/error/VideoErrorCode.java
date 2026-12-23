package com.streamhub.video.error;

import com.streamhub.common.error.ErrorCode;
import org.springframework.http.HttpStatus;

public enum VideoErrorCode implements ErrorCode {
    NOT_FOUND("VIDEO_1001", "Video not found", HttpStatus.NOT_FOUND),
    INVALID_PARTS("VIDEO_1002", "Invalid upload parts or size", HttpStatus.BAD_REQUEST),
    STORAGE("VIDEO_1003", "Object storage unavailable", HttpStatus.SERVICE_UNAVAILABLE),
    INVALID_UPLOAD("VIDEO_1004", "Upload does not match video", HttpStatus.CONFLICT),
    INVALID_PAGE("VIDEO_1005", "Invalid video cursor or page size", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus status;

    VideoErrorCode(String code, String message, HttpStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }

    @Override
    public String getCode() {
        return code;
    }

    @Override
    public String getMessage() {
        return message;
    }

    @Override
    public HttpStatus getHttpStatus() {
        return status;
    }
}
