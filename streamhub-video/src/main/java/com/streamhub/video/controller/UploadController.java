package com.streamhub.video.controller;

import com.streamhub.common.api.ResponseResult;
import com.streamhub.common.security.AuthenticatedAccount;
import com.streamhub.video.dto.CompleteUpload;
import com.streamhub.video.dto.InitUpload;
import com.streamhub.video.service.UploadService;
import com.streamhub.video.vo.UploadPlan;
import com.streamhub.video.vo.VideoStatus;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/videos")
public class UploadController {
    private final UploadService uploads;

    public UploadController(UploadService uploads) {
        this.uploads = uploads;
    }

    @PostMapping("/upload/init")
    public ResponseResult<UploadPlan> init(@AuthenticationPrincipal AuthenticatedAccount account,
                                           @Valid @RequestBody InitUpload request) {
        return ResponseResult.success(uploads.init(account.accountId(), request));
    }

    @PostMapping("/upload/complete")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ResponseResult<VideoStatus> complete(@AuthenticationPrincipal AuthenticatedAccount account,
                                                 @Valid @RequestBody CompleteUpload request) {
        return ResponseResult.success(uploads.complete(account.accountId(), request));
    }

    @GetMapping("/{id}/status")
    public ResponseResult<VideoStatus> status(@AuthenticationPrincipal AuthenticatedAccount account,
                                              @PathVariable long id) {
        return ResponseResult.success(uploads.status(account.accountId(), id));
    }
}
