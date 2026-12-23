package com.streamhub.api.video;

import com.jayway.jsonpath.JsonPath;
import com.streamhub.api.TestInfrastructure;
import com.streamhub.api.support.AuthTestClient;
import com.streamhub.video.service.MultipartStorage;
import com.streamhub.video.vo.UploadPlan;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Collections;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real JWT/session filters, controller, validation, database and Kafka. RustFS is covered in video. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestInfrastructure.class)
class UploadHttpIntegrationTest {
    private static final String INIT = "/api/v1/videos/upload/init";
    private static final String COMPLETE = "/api/v1/videos/upload/complete";
    private static final String STATUS = "/api/v1/videos/{id}/status";
    private static final String MD5 = "0123456789abcdef0123456789abcdef";
    private static final String PART = """
            {"partNumber":1,"etag":"tag"}
            """;

    @Autowired MockMvc mvc;
    @MockitoBean MultipartStorage storage;

    @Test
    void requiresAuthenticationBeforeParsingUploadRequests() throws Exception {
        for (String path : List.of(INIT, COMPLETE)) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.requestId").isNotEmpty());
        }
        mvc.perform(get(STATUS, 1)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.requestId").isNotEmpty());
        verifyNoInteractions(storage);
    }

    @Test
    void validatesDigestSizeAndPartCountBeforeStorage() throws Exception {
        var user = new AuthTestClient(mvc).registerAndLogin();
        for (String body : List.of(init("not-md5", 100), init(MD5, 0), init(MD5, 2147483649L))) {
            mvc.perform(post(INIT).header("Authorization", user.bearer())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMON_1001"));
        }
        for (int count : List.of(0, 257)) {
            String parts = String.join(",", Collections.nCopies(count, PART));
            mvc.perform(post(COMPLETE).header("Authorization", user.bearer())
                            .contentType(MediaType.APPLICATION_JSON).content(complete("1", parts)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMON_1001"));
        }
        verifyNoInteractions(storage);
    }

    @Test
    void onlyOwnerCanCompleteAndReadStatus() throws Exception {
        var auth = new AuthTestClient(mvc);
        var owner = auth.registerAndLogin();
        var other = auth.registerAndLogin();
        when(storage.start(anyLong(), anyString(), anyLong())).thenAnswer(call ->
                new UploadPlan(call.getArgument(0, Long.class).toString(), false, "session", 8388608,
                        List.of("https://storage.example.test/part")));
        var response = mvc.perform(post(INIT).header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(init(MD5, 100)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.requestId").isNotEmpty())
                .andExpect(jsonPath("$.data.videoId").isString())
                .andExpect(jsonPath("$.data.instant").value(false))
                .andReturn().getResponse();
        String id = JsonPath.read(response.getContentAsString(), "$.data.videoId");
        mvc.perform(get(STATUS, id).header("Authorization", other.bearer()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("VIDEO_1001"));
        mvc.perform(post(COMPLETE).header("Authorization", other.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(complete(id, PART)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("VIDEO_1001"));
        mvc.perform(get(STATUS, id).header("Authorization", owner.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("UPLOADING"));
        mvc.perform(post(COMPLETE).header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(complete(id, PART)))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.requestId").isNotEmpty()).andExpect(jsonPath("$.data.videoId").value(id))
                .andExpect(jsonPath("$.data.status").value("TRANSCODING"));
        verify(storage).finish(any(), any());
        mvc.perform(get(STATUS, id).header("Authorization", owner.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("TRANSCODING"));
    }

    private static String init(String digest, long size) {
        return """
                {"md5":"%s","size":%d,"title":"demo"}
                """.formatted(digest, size);
    }

    private static String complete(String id, String parts) {
        return """
                {"videoId":"%s","uploadId":"session","parts":[%s]}
                """.formatted(id, parts);
    }
}
