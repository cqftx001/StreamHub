package com.streamhub.interaction.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.streamhub.interaction.entity.Comment;
import com.streamhub.interaction.error.InteractionErrorCode;
import com.streamhub.interaction.error.InteractionException;
import com.streamhub.interaction.mapper.CommentMapper;
import com.streamhub.interaction.mapper.CounterMapper;
import com.streamhub.interaction.vo.CommentPage;
import com.streamhub.interaction.vo.CommentView;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Comments are two levels: top-level comments, and replies kept flat under the top-level comment of their
 * thread ({@code root_id}), each naming the comment it answers ({@code parent_id}).
 */
@Service
public class CommentService {
    static final int PREVIEW_REPLIES = 3;

    private final CommentMapper comments;
    private final CounterMapper counters;
    private final VideoGuard videos;
    private final CountChanges changes;

    public CommentService(CommentMapper comments, CounterMapper counters, VideoGuard videos, CountChanges changes) {
        this.comments = comments;
        this.counters = counters;
        this.videos = videos;
        this.changes = changes;
    }

    @Transactional
    public CommentView create(long video, long user, String content, Long parentId) {
        videos.checkPublished(video);
        long root = 0;
        long parent = 0;
        long replyTo = 0;
        if (parentId != null) {
            var answered = comments.find(parentId);
            if (answered == null || !answered.visible() || answered.videoId() != video) {
                throw new InteractionException(InteractionErrorCode.COMMENT_NOT_FOUND);
            }
            root = answered.topLevel() ? answered.id() : answered.rootId();
            // A shared lock on the thread's root waits for, and then sees, a concurrent thread deletion.
            if (!Integer.valueOf(1).equals(comments.lockThread(root))) {
                throw new InteractionException(InteractionErrorCode.COMMENT_NOT_FOUND);
            }
            parent = answered.id();
            replyTo = answered.userId();
        }
        var comment = new Comment(IdWorker.getId(), video, user, root, parent, replyTo, content.strip(), 1,
                LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS));
        comments.insert(comment);
        counters.addComments(video, 1);
        changes.changed(video);
        return CommentView.of(comment);
    }

    /**
     * Only the author may delete. Deleting a top-level comment also hides its replies. Deleting a comment
     * that is already gone is a no-op, so retries are safe.
     */
    @Transactional
    public void delete(long id, long user) {
        var comment = comments.find(id);
        if (comment == null) {
            throw new InteractionException(InteractionErrorCode.COMMENT_NOT_FOUND);
        }
        if (comment.userId() != user) {
            throw new InteractionException(InteractionErrorCode.COMMENT_FORBIDDEN);
        }
        int hidden = comments.hide(id);
        if (hidden == 1 && comment.topLevel()) {
            hidden += comments.hideThread(id);
        }
        if (hidden > 0) {
            counters.addComments(comment.videoId(), -hidden);
            changes.changed(comment.videoId());
        }
    }

    /** Top-level comments newest first, each with its reply count and first {@value PREVIEW_REPLIES} replies. */
    public CommentPage list(long video, String cursor, int size) {
        Paging.checkSize(size);
        long before = Paging.idCursor(cursor, Long.MAX_VALUE);
        videos.checkPublished(video);
        var rows = comments.topLevel(video, before, size + 1);
        boolean more = rows.size() > size;
        var page = more ? rows.subList(0, size) : rows;
        if (page.isEmpty()) {
            return new CommentPage(List.of(), null);
        }
        var roots = page.stream().map(Comment::id).toList();
        Map<Long, List<CommentView>> previews = new HashMap<>();
        for (var reply : comments.firstReplies(roots, PREVIEW_REPLIES)) {
            previews.computeIfAbsent(reply.rootId(), k -> new ArrayList<>()).add(CommentView.of(reply));
        }
        Map<Long, Long> counts = new LinkedHashMap<>();
        comments.replyCounts(roots).forEach(c -> counts.put(c.rootId(), c.replies()));
        var items = page.stream().map(c -> CommentView.of(c, counts.getOrDefault(c.id(), 0L),
                previews.getOrDefault(c.id(), List.of()))).toList();
        return new CommentPage(items, more ? Long.toString(page.getLast().id()) : null);
    }

    /** All replies of one thread, oldest first, for "show more replies". */
    public CommentPage replies(long root, String cursor, int size) {
        Paging.checkSize(size);
        long after = Paging.idCursor(cursor, 0);
        var top = comments.find(root);
        if (top == null || !top.visible() || !top.topLevel()) {
            throw new InteractionException(InteractionErrorCode.COMMENT_NOT_FOUND);
        }
        videos.checkPublished(top.videoId());
        var rows = comments.replies(root, after, size + 1);
        boolean more = rows.size() > size;
        var page = more ? rows.subList(0, size) : rows;
        return new CommentPage(page.stream().map(CommentView::of).toList(),
                more ? Long.toString(page.getLast().id()) : null);
    }
}
