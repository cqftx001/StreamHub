package com.streamhub.auth.error;

import com.streamhub.common.error.BaseException;

public class AuthException extends BaseException {

    public AuthException(AuthErrorCode errorCode) {
        super(errorCode);
    }
}
