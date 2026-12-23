package com.streamhub.feed.error;

import com.streamhub.common.error.ErrorCode;
import org.springframework.http.HttpStatus;

public enum FeedErrorCode implements ErrorCode {
    INVALID_PAGE("FEED_1001", "Invalid feed cursor or page size", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus status;

    FeedErrorCode(String code, String message, HttpStatus status) {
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
