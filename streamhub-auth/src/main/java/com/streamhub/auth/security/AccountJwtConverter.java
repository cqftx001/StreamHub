package com.streamhub.auth.security;

import com.streamhub.auth.token.AccessTokenIssuer;
import com.streamhub.common.security.AuthenticatedAccount;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;

/** Turns a validated JWT into an {@link AccountAuthenticationToken}. */
public class AccountJwtConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        AuthenticatedAccount account = new AuthenticatedAccount(
                Long.parseLong(jwt.getSubject()),
                Long.parseLong(jwt.getClaimAsString(AccessTokenIssuer.CLAIM_SESSION_ID))
        );
        return new AccountAuthenticationToken(account, jwt);
    }
}
