package com.streamhub.video.controller;

import com.streamhub.common.api.ResponseResult;
import com.streamhub.video.service.AuthorVideoService;
import com.streamhub.video.vo.AuthorVideoPage;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuthorVideoController {
    private final AuthorVideoService videos;

    public AuthorVideoController(AuthorVideoService videos) {
        this.videos = videos;
    }

    @GetMapping("/api/v1/users/{id}/videos")
    public ResponseResult<AuthorVideoPage> page(@PathVariable long id,
                                                @RequestParam(required = false) String cursor,
                                                @RequestParam(defaultValue = "20") int size) {
        return ResponseResult.success(videos.page(id, cursor, size));
    }
}
