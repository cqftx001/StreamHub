package com.streamhub.user.controller;

import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.security.AuthenticatedAccount;
import com.streamhub.user.dto.UpdateProfile;
import com.streamhub.user.service.ProfileService;
import com.streamhub.user.vo.UserProfile;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users")
public class ProfileController {
    private final ProfileService profiles;

    public ProfileController(ProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping("/me")
    public ResponseResult<UserProfile> me(@AuthenticationPrincipal AuthenticatedAccount account) {
        return ResponseResult.success(profiles.current(account.accountId()));
    }

    @PutMapping("/me")
    public ResponseResult<UserProfile> update(@AuthenticationPrincipal AuthenticatedAccount account,
                                              @Valid @RequestBody UpdateProfile profile) {
        return ResponseResult.success(profiles.update(account.accountId(), profile));
    }

    @GetMapping("/{id}")
    public ResponseResult<UserProfile> profile(@PathVariable long id) {
        return ResponseResult.success(profiles.get(id));
    }
}
