package com.streamhub.feed.controller;

import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.security.AuthenticatedAccount;
import com.streamhub.feed.service.FollowingFeedService;
import com.streamhub.feed.vo.FollowingFeedPage;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class FollowingFeedController {
    private final FollowingFeedService feed;

    public FollowingFeedController(FollowingFeedService feed) {
        this.feed = feed;
    }

    @GetMapping("/api/v1/feed/following")
    public ResponseResult<FollowingFeedPage> following(@AuthenticationPrincipal AuthenticatedAccount account,
                                                       @RequestParam(required = false) String cursor,
                                                       @RequestParam(defaultValue = "10") int size) {
        return ResponseResult.success(feed.page(account.accountId(), cursor, size));
    }
}
