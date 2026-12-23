package com.streamhub.auth.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthPropertiesTest {

    @Test
    void rejectsSecretsShorterThan256Bits() {
        assertThatThrownBy(() -> new AuthProperties("too-short", null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fillsDefaults() {
        AuthProperties properties = new AuthProperties("x".repeat(32), null, null, null, null, null);
        assertThat(properties.accessTokenTtl()).isEqualTo(Duration.ofMinutes(15));
        assertThat(properties.sessionTtl()).isEqualTo(Duration.ofDays(30));
        assertThat(properties.loginLimit().maxFailuresPerEmail()).isEqualTo(5);
        assertThat(properties.refreshCookie().sameSite()).isEqualTo("Strict");
        assertThat(properties.refreshCookie().secure()).isTrue();
    }
}
