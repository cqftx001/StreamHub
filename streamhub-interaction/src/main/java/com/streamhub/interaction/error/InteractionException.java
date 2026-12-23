package com.streamhub.interaction.error;

import com.streamhub.common.error.BaseException;

public class InteractionException extends BaseException {
    public InteractionException(InteractionErrorCode code) {
        super(code);
    }
}
