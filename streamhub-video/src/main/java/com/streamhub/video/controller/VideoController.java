package com.streamhub.video.controller;

import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.security.AuthenticatedAccount;
import com.streamhub.video.dto.UpdateVideo;
import com.streamhub.video.service.VideoEditService;
import com.streamhub.video.service.VideoReadService;
import com.streamhub.video.vo.VideoDetail;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/videos/{id}")
public class VideoController {
    private final VideoReadService videos;
    private final VideoEditService edits;

    public VideoController(VideoReadService videos, VideoEditService edits) {
        this.edits = edits;
        this.videos = videos;
    }

    @GetMapping
    public ResponseResult<VideoDetail> detail(@PathVariable long id) {
        return ResponseResult.success(videos.detail(id));
    }

    @PutMapping
    public ResponseResult<Void> rename(@AuthenticationPrincipal AuthenticatedAccount account,
                                       @PathVariable long id, @Valid @RequestBody UpdateVideo request) {
        edits.rename(id, account.accountId(), request.title());
        return ResponseResult.success();
    }

    @DeleteMapping
    public ResponseResult<Void> delete(@AuthenticationPrincipal AuthenticatedAccount account, @PathVariable long id) {
        edits.delete(id, account.accountId());
        return ResponseResult.success();
    }
}
