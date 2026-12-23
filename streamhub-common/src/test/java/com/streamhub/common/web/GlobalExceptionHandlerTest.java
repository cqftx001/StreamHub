package com.streamhub.common.web;

import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.error.BaseException;
import com.streamhub.common.error.CommonErrorCode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(new RequestIdFilter())
                .build();
    }

    @Test
    void successResponseCarriesRequestIdFromHeader() throws Exception {
        mockMvc.perform(get("/ok").header(RequestContext.REQUEST_ID_HEADER, "test-request-0001"))
                .andExpect(status().isOk())
                .andExpect(header().string(RequestContext.REQUEST_ID_HEADER, "test-request-0001"))
                .andExpect(jsonPath("$.code").value(ResponseResult.SUCCESS_CODE))
                .andExpect(jsonPath("$.data").value("pong"))
                .andExpect(jsonPath("$.requestId").value("test-request-0001"));
    }

    @Test
    void unsafeIncomingRequestIdIsReplaced() throws Exception {
        mockMvc.perform(get("/ok").header(RequestContext.REQUEST_ID_HEADER, "<script>"))
                .andExpect(jsonPath("$.requestId", notNullValue()))
                .andExpect(jsonPath("$.requestId").value(org.hamcrest.Matchers.not("<script>")));
    }

    @Test
    void businessExceptionUsesItsErrorCode() throws Exception {
        mockMvc.perform(get("/forbidden"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(CommonErrorCode.FORBIDDEN.getCode()))
                .andExpect(jsonPath("$.requestId", notNullValue()));
    }

    @Test
    void validationErrorListsTheField() throws Exception {
        mockMvc.perform(post("/validate").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(CommonErrorCode.VALIDATION_ERROR.getCode()))
                .andExpect(jsonPath("$.message", containsString("name")));
    }

    @Test
    void unexpectedExceptionHidesDetails() throws Exception {
        mockMvc.perform(get("/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(CommonErrorCode.INTERNAL_SERVER_ERROR.getCode()))
                .andExpect(jsonPath("$.message").value(CommonErrorCode.INTERNAL_SERVER_ERROR.getMessage()));
    }

    @RestController
    static class TestController {

        @GetMapping("/ok")
        ResponseResult<String> ok() {
            return ResponseResult.success("pong");
        }

        @GetMapping("/forbidden")
        ResponseResult<Void> forbidden() {
            throw new BaseException(CommonErrorCode.FORBIDDEN);
        }

        @PostMapping("/validate")
        ResponseResult<Void> validate(@Valid @RequestBody NameRequest request) {
            return ResponseResult.success();
        }

        @GetMapping("/boom")
        ResponseResult<Void> boom() {
            throw new IllegalStateException("secret internal detail");
        }
    }

    record NameRequest(@NotBlank String name) {
    }
}
