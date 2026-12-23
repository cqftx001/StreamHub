package com.streamhub.api.system;

import com.streamhub.common.api.ResponseResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Smoke-test endpoint showing the unified response format. Infrastructure health lives at /actuator/health.
 */
@RestController
@RequestMapping("/api/v1/system")
public class SystemController {

    @GetMapping("/ping")
    public ResponseResult<Map<String, String>> ping() {
        return ResponseResult.success(Map.of("service", "streamhub-api", "status", "UP"));
    }
}
