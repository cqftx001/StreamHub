package com.streamhub.user.error;

import com.streamhub.common.error.BaseException;

public class UserException extends BaseException {
    public UserException(UserErrorCode error) {
        super(error);
    }
}
