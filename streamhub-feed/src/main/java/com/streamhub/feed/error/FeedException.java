package com.streamhub.feed.error;

import com.streamhub.common.error.BaseException;

public class FeedException extends BaseException {
    public FeedException(FeedErrorCode error) {
        super(error);
    }
}
