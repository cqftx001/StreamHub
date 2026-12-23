package com.streamhub.feed.controller;

import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.security.AuthenticatedAccount;
import com.streamhub.feed.service.RecommendationService;
import com.streamhub.feed.vo.RecommendationPage;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class RecommendationController {
    private final RecommendationService recommendations;

    public RecommendationController(RecommendationService recommendations) {
        this.recommendations = recommendations;
    }

    @GetMapping("/api/v1/feed/recommend")
    public ResponseResult<RecommendationPage> recommend(@AuthenticationPrincipal AuthenticatedAccount account,
                                                        @RequestParam(defaultValue = "10") int size) {
        return ResponseResult.success(recommendations.recommend(account.accountId(), size));
    }

    @GetMapping("/api/v1/rank/hot")
    public ResponseResult<RecommendationPage> hot() {
        return ResponseResult.success(recommendations.hot());
    }
}
