package com.streamhub.auth.security;

import com.streamhub.common.security.AuthenticatedAccount;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;

/**
 * Authentication whose principal is the module-neutral {@link AuthenticatedAccount}.
 * No roles or authorities: every logged-in account has the same permissions.
 */
public class AccountAuthenticationToken extends AbstractAuthenticationToken {

    private final AuthenticatedAccount account;
    private final Jwt jwt;

    public AccountAuthenticationToken(AuthenticatedAccount account, Jwt jwt) {
        super(List.of());
        this.account = account;
        this.jwt = jwt;
        setAuthenticated(true);
    }

    @Override
    public Object getCredentials() {
        return jwt;
    }

    @Override
    public AuthenticatedAccount getPrincipal() {
        return account;
    }
}
