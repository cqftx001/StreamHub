package com.streamhub.interaction.controller;

import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.security.AuthenticatedAccount;
import com.streamhub.interaction.service.FavoriteService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/videos/{id}/favorite")
public class FavoriteController {
    private final FavoriteService favorites;

    public FavoriteController(FavoriteService favorites) {
        this.favorites = favorites;
    }

    @PostMapping
    public ResponseResult<Void> favorite(@AuthenticationPrincipal AuthenticatedAccount account, @PathVariable long id) {
        favorites.favorite(id, account.accountId());
        return ResponseResult.success();
    }

    @DeleteMapping
    public ResponseResult<Void> unfavorite(@AuthenticationPrincipal AuthenticatedAccount account,
                                           @PathVariable long id) {
        favorites.unfavorite(id, account.accountId());
        return ResponseResult.success();
    }
}
