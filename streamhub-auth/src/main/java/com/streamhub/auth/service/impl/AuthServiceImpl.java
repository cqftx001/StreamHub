package com.streamhub.auth.service.impl;

import com.streamhub.auth.config.AuthProperties;
import com.streamhub.auth.dto.ClientInfo;
import com.streamhub.auth.dto.LoginRequest;
import com.streamhub.auth.dto.RegisterRequest;
import com.streamhub.auth.entity.AccountStatus;
import com.streamhub.auth.entity.AuthAccount;
import com.streamhub.auth.entity.AuthRefreshToken;
import com.streamhub.auth.entity.AuthSession;
import com.streamhub.auth.entity.RefreshTokenStatus;
import com.streamhub.auth.entity.SessionStatus;
import com.streamhub.auth.error.AuthErrorCode;
import com.streamhub.auth.error.AuthException;
import com.streamhub.auth.mapper.AuthAccountMapper;
import com.streamhub.auth.mapper.AuthRefreshTokenMapper;
import com.streamhub.auth.mapper.AuthSessionMapper;
import com.streamhub.auth.security.LoginAttemptLimiter;
import com.streamhub.auth.service.AuthService;
import com.streamhub.auth.service.IssuedTokens;
import com.streamhub.auth.token.AccessTokenIssuer;
import com.streamhub.auth.token.AccessTokenIssuer.IssuedAccessToken;
import com.streamhub.auth.token.RefreshTokenCodec;
import com.streamhub.auth.token.SessionRegistry;
import com.streamhub.auth.vo.AccountView;
import com.streamhub.common.event.AccountRegisteredEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * Login, dual-token rotation and logout.
 *
 * <p><b>Ordering rule with Redis.</b> Every flow writes the {@link SessionRegistry} as the last step
 * <i>inside</i> the database transaction. If the Redis write fails, the transaction rolls back and the
 * client can simply retry with the same credentials or refresh token. If the commit fails after Redis
 * was written, the client never received the new tokens; its old refresh token is still ACTIVE in the
 * database, so retrying the refresh succeeds and overwrites Redis again. Either way the two stores
 * converge without a compensation job.</p>
 */
@Service
public class AuthServiceImpl implements AuthService {

    private final AuthAccountMapper accountMapper;
    private final AuthSessionMapper sessionMapper;
    private final AuthRefreshTokenMapper refreshTokenMapper;
    private final PasswordEncoder passwordEncoder;
    private final AccessTokenIssuer accessTokenIssuer;
    private final RefreshTokenCodec refreshTokenCodec;
    private final SessionRegistry sessionRegistry;
    private final LoginAttemptLimiter loginAttemptLimiter;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;
    private final AuthProperties properties;
    private final Clock clock;

    /**
     * BCrypt hash of a random string. Checked when the email does not exist so that "unknown email"
     * and "wrong password" take the same time and cannot be told apart.
     */
    private final String dummyPasswordHash;

    public AuthServiceImpl(AuthAccountMapper accountMapper,
                           AuthSessionMapper sessionMapper,
                           AuthRefreshTokenMapper refreshTokenMapper,
                           PasswordEncoder passwordEncoder,
                           AccessTokenIssuer accessTokenIssuer,
                           RefreshTokenCodec refreshTokenCodec,
                           SessionRegistry sessionRegistry,
                           LoginAttemptLimiter loginAttemptLimiter,
                           TransactionTemplate authTransactionTemplate,
                           ApplicationEventPublisher events,
                           AuthProperties properties,
                           Clock clock) {
        this.accountMapper = accountMapper;
        this.sessionMapper = sessionMapper;
        this.refreshTokenMapper = refreshTokenMapper;
        this.passwordEncoder = passwordEncoder;
        this.accessTokenIssuer = accessTokenIssuer;
        this.refreshTokenCodec = refreshTokenCodec;
        this.sessionRegistry = sessionRegistry;
        this.loginAttemptLimiter = loginAttemptLimiter;
        this.tx = authTransactionTemplate;
        this.events = events;
        this.properties = properties;
        this.clock = clock;
        this.dummyPasswordHash = passwordEncoder.encode(refreshTokenCodec.generate());
    }

    @Override
    public AccountView register(RegisterRequest request) {
        Instant now = clock.instant();
        AuthAccount account = new AuthAccount();
        account.setEmail(normalize(request.email()));
        account.setPasswordHash(passwordEncoder.encode(request.password()));
        account.setStatus(AccountStatus.ACTIVE);
        account.setCreatedAt(now);
        account.setUpdatedAt(now);

        tx.executeWithoutResult(status -> {
            try {
                accountMapper.insert(account);
            } catch (DuplicateKeyException e) {
                // The unique index is the real guard: two concurrent registrations cannot both pass a pre-check.
                throw new AuthException(AuthErrorCode.EMAIL_ALREADY_REGISTERED);
            }
            events.publishEvent(new AccountRegisteredEvent(account.getId(), account.getEmail(), now));
        });
        return toView(account);
    }

    @Override
    public IssuedTokens login(LoginRequest request, ClientInfo client) {
        String email = normalize(request.email());
        loginAttemptLimiter.assertAllowed(email, client.ip());

        AuthAccount account = accountMapper.selectByEmail(email);
        boolean passwordMatches = passwordEncoder.matches(
                request.password(), account == null ? dummyPasswordHash : account.getPasswordHash());
        if (account == null || !passwordMatches) {
            loginAttemptLimiter.recordFailure(email, client.ip());
            throw new AuthException(AuthErrorCode.INVALID_CREDENTIALS);
        }
        if (!account.isActive()) {
            throw new AuthException(AuthErrorCode.ACCOUNT_DISABLED);
        }
        loginAttemptLimiter.reset(email);

        return tx.execute(status -> {
            Instant now = clock.instant();
            AuthSession session = new AuthSession();
            session.setAccountId(account.getId());
            session.setStatus(SessionStatus.ACTIVE);
            session.setClientIp(client.ip());
            session.setUserAgent(client.userAgent());
            session.setCreatedAt(now);
            session.setExpiresAt(now.plus(properties.sessionTtl()));
            sessionMapper.insert(session);

            String refreshToken = insertRefreshToken(session, now);
            IssuedAccessToken accessToken = accessTokenIssuer.issue(
                    account.getId(), session.getId(), session.getExpiresAt());
            sessionRegistry.register(session.getId(), account.getId(), accessToken.tokenId(), session.getExpiresAt());
            return toTokenPair(accessToken, refreshToken, session.getExpiresAt(), now);
        });
    }

    @Override
    public IssuedTokens refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new AuthException(AuthErrorCode.INVALID_REFRESH_TOKEN);
        }
        String tokenHash = refreshTokenCodec.hash(refreshToken);
        // Plain read outside the transaction, only to find which session to lock.
        AuthRefreshToken found = refreshTokenMapper.selectByHash(tokenHash);
        if (found == null) {
            throw new AuthException(AuthErrorCode.INVALID_REFRESH_TOKEN);
        }

        RefreshOutcome outcome = tx.execute(status -> {
            Instant now = clock.instant();
            // Lock order: session row first, then the token row. Every writer of the chain follows it.
            AuthSession session = sessionMapper.selectByIdForUpdate(found.getSessionId());
            if (session == null || !session.isUsableAt(now)) {
                return RefreshOutcome.invalid();
            }
            AuthRefreshToken current = refreshTokenMapper.selectByIdForUpdate(found.getId());

            if (current.getStatus() == RefreshTokenStatus.USED) {
                // A used token came back: either an attacker or the legitimate client holds a stolen copy.
                // We cannot tell which, so the whole session is killed and both must log in again.
                revokeSession(session, AuthSession.REASON_REFRESH_TOKEN_REUSE, now);
                return RefreshOutcome.reused();
            }
            if (current.getStatus() != RefreshTokenStatus.ACTIVE || !now.isBefore(current.getExpiresAt())) {
                return RefreshOutcome.invalid();
            }
            AuthAccount account = accountMapper.selectById(session.getAccountId());
            if (account == null || !account.isActive()) {
                return RefreshOutcome.invalid();
            }

            refreshTokenMapper.markUsed(current.getId(), now);
            String newRefreshToken = insertRefreshToken(session, now);
            session.setLastRefreshedAt(now);
            sessionMapper.updateById(session);

            IssuedAccessToken accessToken = accessTokenIssuer.issue(
                    account.getId(), session.getId(), session.getExpiresAt());
            if (!sessionRegistry.rotate(session.getId(), account.getId(), accessToken.tokenId(), session.getExpiresAt())) {
                // Redis no longer knows the session (revoked or expired there): do not resurrect it.
                status.setRollbackOnly();
                return RefreshOutcome.invalid();
            }
            return RefreshOutcome.success(toTokenPair(accessToken, newRefreshToken, session.getExpiresAt(), now));
        });

        return switch (outcome.result()) {
            case SUCCESS -> outcome.tokens();
            case REUSED -> throw new AuthException(AuthErrorCode.REFRESH_TOKEN_REUSED);
            case INVALID -> throw new AuthException(AuthErrorCode.INVALID_REFRESH_TOKEN);
        };
    }

    @Override
    public void logout(long accountId, long sessionId) {
        tx.executeWithoutResult(status -> {
            AuthSession session = sessionMapper.selectByIdForUpdate(sessionId);
            if (session == null || session.getAccountId() != accountId) {
                throw new AuthException(AuthErrorCode.INVALID_ACCESS_TOKEN);
            }
            if (session.getStatus() == SessionStatus.ACTIVE) {
                revokeSession(session, AuthSession.REASON_LOGOUT, clock.instant());
            }
        });
    }

    @Override
    public AccountView currentAccount(long accountId) {
        AuthAccount account = accountMapper.selectById(accountId);
        if (account == null) {
            throw new AuthException(AuthErrorCode.INVALID_ACCESS_TOKEN);
        }
        return toView(account);
    }

    /** Must run inside a transaction that holds the session row lock. */
    private void revokeSession(AuthSession session, String reason, Instant now) {
        session.setStatus(SessionStatus.REVOKED);
        session.setRevokeReason(reason);
        session.setRevokedAt(now);
        sessionMapper.updateById(session);
        refreshTokenMapper.revokeActiveBySession(session.getId());
        sessionRegistry.revoke(session.getId());
    }

    private String insertRefreshToken(AuthSession session, Instant now) {
        String value = refreshTokenCodec.generate();
        AuthRefreshToken token = new AuthRefreshToken();
        token.setSessionId(session.getId());
        token.setTokenHash(refreshTokenCodec.hash(value));
        token.setStatus(RefreshTokenStatus.ACTIVE);
        token.setCreatedAt(now);
        token.setExpiresAt(session.getExpiresAt());
        refreshTokenMapper.insert(token);
        return value;
    }

    private static IssuedTokens toTokenPair(IssuedAccessToken accessToken, String refreshToken,
                                            Instant refreshExpiresAt, Instant now) {
        return new IssuedTokens(
                accessToken.value(),
                Duration.between(now, accessToken.expiresAt()).toSeconds(),
                refreshToken,
                refreshExpiresAt
        );
    }

    private static AccountView toView(AuthAccount account) {
        return new AccountView(Long.toString(account.getId()), account.getEmail());
    }

    private static String normalize(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private enum Result { SUCCESS, REUSED, INVALID }

    private record RefreshOutcome(Result result, IssuedTokens tokens) {
        static RefreshOutcome success(IssuedTokens tokens) {
            return new RefreshOutcome(Result.SUCCESS, tokens);
        }

        static RefreshOutcome reused() {
            return new RefreshOutcome(Result.REUSED, null);
        }

        static RefreshOutcome invalid() {
            return new RefreshOutcome(Result.INVALID, null);
        }
    }
}
