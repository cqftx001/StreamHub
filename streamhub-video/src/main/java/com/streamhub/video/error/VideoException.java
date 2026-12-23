package com.streamhub.video.error;

import com.streamhub.common.error.BaseException;

public class VideoException extends BaseException {
    public VideoException(VideoErrorCode error) {
        super(error);
    }
}
