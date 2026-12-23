package com.streamhub.auth.token;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * Opaque refresh tokens: 256 random bits, base64url. The database only ever sees the SHA-256 hex,
 * so a leaked table cannot be replayed. A plain hash (no salt, no BCrypt) is enough because the
 * input is high-entropy random data, and it keeps the lookup an indexed equality match.
 */
@Component
public class RefreshTokenCodec {

    private static final int TOKEN_BYTES = 32;

    private final SecureRandom random = new SecureRandom();

    public String generate() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public String hash(String token) {
        return Sha256.hex(token);
    }
}
