package com.streamhub.interaction.vo;

import com.streamhub.interaction.entity.Comment;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

/**
 * A comment. Ids are strings so JavaScript keeps them exact. For a top-level comment {@code rootId} and
 * {@code parentId} are {@code null}; {@code replies} and {@code replyCount} are only filled on top-level
 * comments in the comment list.
 */
public record CommentView(String id, String videoId, String userId, String rootId, String parentId,
                          String replyToUserId, String content, Instant createdAt, Long replyCount,
                          List<CommentView> replies) {

    public static CommentView of(Comment c) {
        return of(c, null, null);
    }

    public static CommentView of(Comment c, Long replyCount, List<CommentView> replies) {
        return new CommentView(Long.toString(c.id()), Long.toString(c.videoId()), Long.toString(c.userId()),
                c.topLevel() ? null : Long.toString(c.rootId()),
                c.topLevel() ? null : Long.toString(c.parentId()),
                c.replyToUserId() == 0 ? null : Long.toString(c.replyToUserId()),
                c.content(), c.createdAt().toInstant(ZoneOffset.UTC), replyCount, replies);
    }
}
