package com.streamhub.user.controller;

import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.port.FollowQuery;
import com.streamhub.common.security.AuthenticatedAccount;
import com.streamhub.user.service.FollowService;
import com.streamhub.user.vo.FollowPage;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users/{id}")
public class FollowController {
    private final FollowService service;
    private final FollowQuery query;

    public FollowController(FollowService service, FollowQuery query) {
        this.service = service;
        this.query = query;
    }

    @PostMapping("/follow")
    public ResponseResult<Void> follow(@AuthenticationPrincipal AuthenticatedAccount account,
                                        @PathVariable long id) {
        service.follow(account.accountId(), id);
        return ResponseResult.success();
    }

    @DeleteMapping("/follow")
    public ResponseResult<Void> unfollow(@AuthenticationPrincipal AuthenticatedAccount account,
                                          @PathVariable long id) {
        service.unfollow(account.accountId(), id);
        return ResponseResult.success();
    }

    @GetMapping("/followers")
    public ResponseResult<FollowPage> followers(@PathVariable long id,
                                                 @RequestParam(required = false) Long cursor,
                                                 @RequestParam(defaultValue = "20") int size) {
        return ResponseResult.success(FollowPage.from(query.followers(id, cursor, size)));
    }

    @GetMapping("/followings")
    public ResponseResult<FollowPage> followings(@PathVariable long id,
                                                  @RequestParam(required = false) Long cursor,
                                                  @RequestParam(defaultValue = "20") int size) {
        return ResponseResult.success(FollowPage.from(query.followees(id, cursor, size)));
    }
}
