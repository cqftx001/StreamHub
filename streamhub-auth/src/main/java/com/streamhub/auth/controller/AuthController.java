package com.streamhub.auth.controller;

import com.streamhub.auth.dto.ClientInfo;
import com.streamhub.auth.dto.LoginRequest;
import com.streamhub.auth.dto.RegisterRequest;
import com.streamhub.auth.security.RefreshCookieWriter;
import com.streamhub.auth.service.AuthService;
import com.streamhub.auth.service.IssuedTokens;
import com.streamhub.auth.vo.AccessTokenView;
import com.streamhub.auth.vo.AccountView;
import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.security.AuthenticatedAccount;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The access token is returned in the body and sent back as {@code Authorization: Bearer ...}.
 * The refresh token only ever travels in an HttpOnly cookie.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private static final String TOKEN_TYPE = "Bearer";

    private final AuthService authService;
    private final RefreshCookieWriter refreshCookie;

    public AuthController(AuthService authService, RefreshCookieWriter refreshCookie) {
        this.authService = authService;
        this.refreshCookie = refreshCookie;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseResult<AccountView> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseResult.success(authService.register(request));
    }

    @PostMapping("/login")
    public ResponseResult<AccessTokenView> login(@Valid @RequestBody LoginRequest request,
                                                 HttpServletRequest httpRequest,
                                                 HttpServletResponse httpResponse) {
        ClientInfo client = new ClientInfo(httpRequest.getRemoteAddr(), httpRequest.getHeader("User-Agent"));
        return ResponseResult.success(respond(authService.login(request, client), httpResponse));
    }

    @PostMapping("/refresh")
    public ResponseResult<AccessTokenView> refresh(HttpServletRequest httpRequest,
                                                   HttpServletResponse httpResponse) {
        return ResponseResult.success(respond(authService.refresh(readRefreshCookie(httpRequest)), httpResponse));
    }

    @PostMapping("/logout")
    public ResponseResult<Void> logout(@AuthenticationPrincipal AuthenticatedAccount account,
                                       HttpServletResponse httpResponse) {
        authService.logout(account.accountId(), account.sessionId());
        refreshCookie.clear(httpResponse);
        return ResponseResult.success();
    }

    @GetMapping("/me")
    public ResponseResult<AccountView> me(@AuthenticationPrincipal AuthenticatedAccount account) {
        return ResponseResult.success(authService.currentAccount(account.accountId()));
    }

    private AccessTokenView respond(IssuedTokens tokens, HttpServletResponse httpResponse) {
        refreshCookie.write(httpResponse, tokens.refreshToken(), tokens.refreshTokenExpiresAt());
        return new AccessTokenView(TOKEN_TYPE, tokens.accessToken(), tokens.accessTokenExpiresIn());
    }

    private String readRefreshCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (refreshCookie.cookieName().equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
