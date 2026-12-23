package com.streamhub.api.support;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Creates logged-in users for feature integration tests, so that each test does not repeat the auth
 * flow. Usage: {@code TestUser alice = new AuthTestClient(mockMvc).registerAndLogin();} then
 * {@code .header("Authorization", alice.bearer())}.
 */
public final class AuthTestClient {

    public static final String PASSWORD = "correct-horse-battery";
    private static final String REFRESH_COOKIE = "streamhub_refresh";

    private final MockMvc mockMvc;

    public AuthTestClient(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    /** Registers a user with a random e-mail and logs in. */
    public TestUser registerAndLogin() throws Exception {
        return registerAndLogin("user-" + UUID.randomUUID() + "@example.com");
    }

    public TestUser registerAndLogin(String email) throws Exception {
        MvcResult registered = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(email)))
                .andExpect(status().isCreated())
                .andReturn();
        // Ids are serialized as strings (JavaScript cannot hold 64-bit integers exactly).
        long accountId = Long.parseLong(JsonPath.read(registered.getResponse().getContentAsString(), "$.data.accountId")
                .toString());

        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(email)))
                .andExpect(status().isOk())
                .andReturn();
        String accessToken = JsonPath.read(login.getResponse().getContentAsString(), "$.data.accessToken");
        Cookie refresh = login.getResponse().getCookie(REFRESH_COOKIE);
        return new TestUser(accountId, email, accessToken, refresh == null ? null : refresh.getValue());
    }

    private static String credentials(String email) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}";
    }

    /** A registered, logged-in user. */
    public record TestUser(long accountId, String email, String accessToken, String refreshToken) {

        public String bearer() {
            return "Bearer " + accessToken;
        }
    }
}
