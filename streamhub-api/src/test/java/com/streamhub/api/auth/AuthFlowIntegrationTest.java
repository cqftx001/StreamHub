package com.streamhub.api.auth;

import com.jayway.jsonpath.JsonPath;
import com.streamhub.api.TestInfrastructure;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestInfrastructure.class)
class AuthFlowIntegrationTest {

    private static final String PASSWORD = "correct-horse-battery";
    private static final String REFRESH_COOKIE = "streamhub_refresh";

    @Autowired
    private MockMvc mockMvc;

    @Test
    void registerLoginMeAndLogout() throws Exception {
        String email = newEmail();
        mockMvc.perform(json(post("/api/v1/auth/register"), credentials(email, PASSWORD)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.accountId", notNullValue()))
                .andExpect(jsonPath("$.data.email").value(email));

        Tokens tokens = login(email, PASSWORD);

        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", tokens.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(email));

        mockMvc.perform(post("/api/v1/auth/logout").header("Authorization", tokens.bearer()))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", containsString(REFRESH_COOKIE + "=;")))
                .andExpect(header().string("Set-Cookie", containsString("Max-Age=0")));

        // Logout revokes the access token immediately (it has not expired yet) and the refresh token.
        expectRejectedAccessToken(tokens.accessToken());
        refresh(tokens.refreshToken()).andExpect(jsonPath("$.code").value("AUTH_1004"));
    }

    @Test
    void emailIsUniqueIgnoringCase() throws Exception {
        String email = newEmail();
        register(email);
        mockMvc.perform(json(post("/api/v1/auth/register"), credentials(email.toUpperCase(), PASSWORD)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AUTH_1001"));
    }

    @Test
    void refreshRotatesBothTokens() throws Exception {
        String email = newEmail();
        register(email);
        Tokens first = login(email, PASSWORD);

        Tokens second = tokensFrom(refresh(first.refreshToken()).andExpect(status().isOk()).andReturn());

        assertThat(second.refreshToken()).isNotEqualTo(first.refreshToken());
        expectRejectedAccessToken(first.accessToken());
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", second.bearer()))
                .andExpect(status().isOk());
    }

    @Test
    void reusingARefreshTokenRevokesTheWholeSession() throws Exception {
        String email = newEmail();
        register(email);
        Tokens first = login(email, PASSWORD);
        Tokens second = tokensFrom(refresh(first.refreshToken()).andExpect(status().isOk()).andReturn());

        refresh(first.refreshToken())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_1005"));

        // Both the attacker's and the legitimate client's tokens are now dead.
        expectRejectedAccessToken(second.accessToken());
        refresh(second.refreshToken()).andExpect(jsonPath("$.code").value("AUTH_1004"));
    }

    @Test
    void concurrentRefreshWithTheSameTokenHasExactlyOneWinner() throws Exception {
        String email = newEmail();
        register(email);
        Tokens tokens = login(email, PASSWORD);

        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            calls.add(() -> {
                start.await();
                return refresh(tokens.refreshToken()).andReturn().getResponse().getStatus();
            });
        }
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<Integer>> futures = new ArrayList<>();
            for (Callable<Integer> call : calls) {
                futures.add(pool.submit(call));
            }
            start.countDown();
            for (Future<Integer> future : futures) {
                statuses.add(future.get());
            }
        }

        // The session row lock serializes the refreshes: one succeeds, the rest see a USED token.
        assertThat(statuses).filteredOn(s -> s == 200).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == 401).hasSize(threads - 1);
    }

    @Test
    void unknownEmailAndWrongPasswordLookTheSame() throws Exception {
        String email = newEmail();
        register(email);
        mockMvc.perform(json(post("/api/v1/auth/login"), credentials(email, "wrong-password")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_1002"));
        mockMvc.perform(json(post("/api/v1/auth/login"), credentials(newEmail(), PASSWORD)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_1002"));
    }

    @Test
    void repeatedFailuresLockTheEmailEvenForTheRightPassword() throws Exception {
        String email = newEmail();
        register(email);
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(json(post("/api/v1/auth/login"), credentials(email, "wrong-password")))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(json(post("/api/v1/auth/login"), credentials(email, PASSWORD)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("AUTH_1006"));
    }

    @Test
    void protectedEndpointWithoutTokenReturnsUnifiedJson() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("AUTH_1007"))
                .andExpect(jsonPath("$.requestId", notNullValue()));
    }

    @Test
    void tamperedTokenIsRejected() throws Exception {
        String email = newEmail();
        register(email);
        Tokens tokens = login(email, PASSWORD);
        String tampered = tokens.accessToken().substring(0, tokens.accessToken().length() - 2) + "xx";
        expectRejectedAccessToken(tampered);
    }

    @Test
    void validationErrorsUseTheCommonFormat() throws Exception {
        mockMvc.perform(json(post("/api/v1/auth/register"), credentials("not-an-email", "short")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_1001"));
    }

    // ---- helpers ----

    @Test
    void refreshTokenOnlyTravelsInAHardenedCookie() throws Exception {
        String email = newEmail();
        register(email);
        mockMvc.perform(json(post("/api/v1/auth/login"), credentials(email, PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refreshToken").doesNotExist())
                .andExpect(header().string("Set-Cookie", containsString("HttpOnly")))
                .andExpect(header().string("Set-Cookie", containsString("Secure")))
                .andExpect(header().string("Set-Cookie", containsString("SameSite=Strict")))
                .andExpect(header().string("Set-Cookie", containsString("Path=/api/v1/auth")));
    }

    @Test
    void refreshWithoutCookieIsRejected() throws Exception {
        mockMvc.perform(post("/api/v1/auth/refresh"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_1004"));
    }

    private void register(String email) throws Exception {
        mockMvc.perform(json(post("/api/v1/auth/register"), credentials(email, PASSWORD)))
                .andExpect(status().isCreated());
    }

    private Tokens login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(json(post("/api/v1/auth/login"), credentials(email, password)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andReturn();
        return tokensFrom(result);
    }

    private ResultActions refresh(String refreshToken) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie(REFRESH_COOKIE, refreshToken)));
    }

    private void expectRejectedAccessToken(String accessToken) throws Exception {
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_1007"));
    }

    private static Tokens tokensFrom(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString();
        Cookie refreshCookie = result.getResponse().getCookie(REFRESH_COOKIE);
        assertThat(refreshCookie).isNotNull();
        return new Tokens(JsonPath.read(body, "$.data.accessToken"), refreshCookie.getValue());
    }

    private static org.springframework.test.web.servlet.RequestBuilder json(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder, String body) {
        return builder.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String credentials(String email, String password) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
    }

    private static String newEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    private record Tokens(String accessToken, String refreshToken) {
        String bearer() {
            return "Bearer " + accessToken;
        }
    }
}
