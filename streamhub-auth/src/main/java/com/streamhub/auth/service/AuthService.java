package com.streamhub.auth.service;

import com.streamhub.auth.dto.ClientInfo;
import com.streamhub.auth.dto.LoginRequest;
import com.streamhub.auth.dto.RegisterRequest;
import com.streamhub.auth.vo.AccountView;

public interface AuthService {

    AccountView register(RegisterRequest request);

    IssuedTokens login(LoginRequest request, ClientInfo client);

    /** @param refreshToken value of the refresh cookie; {@code null} when the cookie is missing */
    IssuedTokens refresh(String refreshToken);

    void logout(long accountId, long sessionId);

    AccountView currentAccount(long accountId);
}
