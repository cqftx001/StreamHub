package com.streamhub.interaction.controller;

import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.security.AuthenticatedAccount;
import com.streamhub.interaction.service.LikedVideoService;
import com.streamhub.interaction.vo.LikedVideoPage;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MyLikesController {
    private final LikedVideoService likes;

    public MyLikesController(LikedVideoService likes) {
        this.likes = likes;
    }

    @GetMapping("/api/v1/users/me/likes")
    public ResponseResult<LikedVideoPage> likes(@AuthenticationPrincipal AuthenticatedAccount account,
                                                @RequestParam(required = false) String cursor,
                                                @RequestParam(defaultValue = "20") int size) {
        return ResponseResult.success(likes.list(account.accountId(), cursor, size));
    }
}
