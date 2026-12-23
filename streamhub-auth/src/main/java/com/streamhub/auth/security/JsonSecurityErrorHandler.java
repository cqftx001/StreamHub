package com.streamhub.auth.security;

import com.streamhub.auth.error.AuthErrorCode;
import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.error.CommonErrorCode;
import com.streamhub.common.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;

/**
 * Writes 401 / 403 / 503 from the security filter chain in the same {@link ResponseResult} format as
 * the controllers. Exceptions thrown inside filters never reach the {@code @RestControllerAdvice}.
 */
public class JsonSecurityErrorHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    private final JsonMapper jsonMapper;

    public JsonSecurityErrorHandler(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException exception) throws IOException {
        ErrorCode errorCode = exception instanceof AuthenticationServiceException
                ? AuthErrorCode.AUTH_SERVICE_UNAVAILABLE
                : AuthErrorCode.INVALID_ACCESS_TOKEN;
        if (errorCode == AuthErrorCode.INVALID_ACCESS_TOKEN) {
            response.setHeader("WWW-Authenticate", "Bearer");
        }
        write(response, errorCode);
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException exception) throws IOException {
        write(response, CommonErrorCode.FORBIDDEN);
    }

    private void write(HttpServletResponse response, ErrorCode errorCode) throws IOException {
        response.setStatus(errorCode.getHttpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        jsonMapper.writeValue(response.getOutputStream(),
                ResponseResult.fail(errorCode.getCode(), errorCode.getMessage()));
    }
}
