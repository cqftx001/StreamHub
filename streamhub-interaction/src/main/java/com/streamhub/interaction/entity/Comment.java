package com.streamhub.interaction.entity;

import java.time.LocalDateTime;

/** A row of {@code interaction_comment}; {@code rootId == 0} marks a top-level comment. */
public record Comment(long id, long videoId, long userId, long rootId, long parentId, long replyToUserId,
                      String content, int status, LocalDateTime createdAt) {

    public boolean visible() {
        return status == 1;
    }

    public boolean topLevel() {
        return rootId == 0;
    }
}
