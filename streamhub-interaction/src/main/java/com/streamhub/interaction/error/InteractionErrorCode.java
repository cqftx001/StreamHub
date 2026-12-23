package com.streamhub.interaction.error;

import com.streamhub.common.error.ErrorCode;
import org.springframework.http.HttpStatus;

public enum InteractionErrorCode implements ErrorCode {
    NOT_FOUND("INTERACTION_1001", "Video not found", HttpStatus.NOT_FOUND),
    RATE_LIMITED("INTERACTION_1002", "Too many like requests", HttpStatus.TOO_MANY_REQUESTS),
    UNAVAILABLE("INTERACTION_1003", "Likes temporarily unavailable", HttpStatus.SERVICE_UNAVAILABLE),
    INVALID_PAGE("INTERACTION_1004", "Invalid cursor or page size", HttpStatus.BAD_REQUEST),
    COMMENT_NOT_FOUND("INTERACTION_1005", "Comment not found", HttpStatus.NOT_FOUND),
    COMMENT_FORBIDDEN("INTERACTION_1006", "You can only delete your own comments", HttpStatus.FORBIDDEN);

    private final String code;
    private final String message;
    private final HttpStatus status;

    InteractionErrorCode(String code, String message, HttpStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public HttpStatus getHttpStatus() {
        return status;
    }
}
