package com.streamhub.user.error;

import com.streamhub.common.error.ErrorCode;
import org.springframework.http.HttpStatus;

public enum UserErrorCode implements ErrorCode {
    NOT_FOUND("USER_1001", "User not found", HttpStatus.NOT_FOUND),
    SELF_FOLLOW("USER_1002", "Cannot follow yourself", HttpStatus.BAD_REQUEST),
    INVALID_PAGE("USER_1003", "Invalid cursor or page size", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus status;

    UserErrorCode(String code, String message, HttpStatus status) {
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
