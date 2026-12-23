package com.streamhub.common.error;

import org.springframework.http.HttpStatus;

/**
 * Every module defines its own enum implementing this interface,
 * e.g. {@code AuthErrorCode}, {@code FeedErrorCode}.
 */
public interface ErrorCode {

    String getCode();

    String getMessage();

    HttpStatus getHttpStatus();
}
