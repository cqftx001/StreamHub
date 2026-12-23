package com.streamhub.interaction.controller;

import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.security.AuthenticatedAccount;
import com.streamhub.interaction.dto.CreateCommentRequest;
import com.streamhub.interaction.service.CommentService;
import com.streamhub.interaction.vo.CommentPage;
import com.streamhub.interaction.vo.CommentView;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class CommentController {
    private final CommentService comments;

    public CommentController(CommentService comments) {
        this.comments = comments;
    }

    @PostMapping("/videos/{id}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseResult<CommentView> create(@AuthenticationPrincipal AuthenticatedAccount account,
                                              @PathVariable long id,
                                              @Valid @RequestBody CreateCommentRequest request) {
        return ResponseResult.success(comments.create(id, account.accountId(), request.content(), request.parentId()));
    }

    @GetMapping("/videos/{id}/comments")
    public ResponseResult<CommentPage> list(@PathVariable long id,
                                            @RequestParam(required = false) String cursor,
                                            @RequestParam(defaultValue = "20") int size) {
        return ResponseResult.success(comments.list(id, cursor, size));
    }

    @GetMapping("/comments/{id}/replies")
    public ResponseResult<CommentPage> replies(@PathVariable long id,
                                               @RequestParam(required = false) String cursor,
                                               @RequestParam(defaultValue = "20") int size) {
        return ResponseResult.success(comments.replies(id, cursor, size));
    }

    @DeleteMapping("/comments/{id}")
    public ResponseResult<Void> delete(@AuthenticationPrincipal AuthenticatedAccount account, @PathVariable long id) {
        comments.delete(id, account.accountId());
        return ResponseResult.success();
    }
}
