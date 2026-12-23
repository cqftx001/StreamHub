package com.streamhub.auth.error;

import com.streamhub.common.error.ErrorCode;
import org.springframework.http.HttpStatus;

public enum AuthErrorCode implements ErrorCode {

    EMAIL_ALREADY_REGISTERED("AUTH_1001", "Email is already registered", HttpStatus.CONFLICT),
    INVALID_CREDENTIALS("AUTH_1002", "Email or password is incorrect", HttpStatus.UNAUTHORIZED),
    ACCOUNT_DISABLED("AUTH_1003", "Account is disabled", HttpStatus.FORBIDDEN),
    INVALID_REFRESH_TOKEN("AUTH_1004", "Refresh token is invalid or expired", HttpStatus.UNAUTHORIZED),
    REFRESH_TOKEN_REUSED("AUTH_1005", "Refresh token was already used; the session has been revoked", HttpStatus.UNAUTHORIZED),
    TOO_MANY_LOGIN_ATTEMPTS("AUTH_1006", "Too many failed login attempts, try again later", HttpStatus.TOO_MANY_REQUESTS),
    INVALID_ACCESS_TOKEN("AUTH_1007", "Access token is missing, invalid or revoked", HttpStatus.UNAUTHORIZED),
    AUTH_SERVICE_UNAVAILABLE("AUTH_1008", "Authentication is temporarily unavailable", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;

    AuthErrorCode(String code, String message, HttpStatus httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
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
        return httpStatus;
    }
}
