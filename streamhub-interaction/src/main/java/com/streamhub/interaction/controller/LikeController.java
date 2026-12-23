package com.streamhub.interaction.controller;

import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.port.VideoCounterQuery;
import com.streamhub.common.security.AuthenticatedAccount;
import com.streamhub.interaction.service.LikeService;
import com.streamhub.interaction.vo.VideoStats;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/videos/{id}")
public class LikeController {
    private final LikeService likes;
    private final VideoCounterQuery counters;

    public LikeController(LikeService likes, VideoCounterQuery counters) {
        this.likes = likes;
        this.counters = counters;
    }

    @PostMapping("/like")
    public ResponseResult<Void> like(@AuthenticationPrincipal AuthenticatedAccount account, @PathVariable long id) {
        likes.change(id, account.accountId(), true);
        return ResponseResult.success();
    }

    @DeleteMapping("/like")
    public ResponseResult<Void> unlike(@AuthenticationPrincipal AuthenticatedAccount account, @PathVariable long id) {
        likes.change(id, account.accountId(), false);
        return ResponseResult.success();
    }

    @GetMapping("/stats")
    public ResponseResult<VideoStats> stats(@PathVariable long id) {
        likes.checkPublished(id);
        return ResponseResult.success(VideoStats.from(counters.findCounters(List.of(id)).get(id)));
    }
}
