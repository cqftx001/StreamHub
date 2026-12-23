package com.streamhub.video.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

public record CompleteUpload(@Positive long videoId, @NotBlank @Size(max = 1024) String uploadId,
                             @NotEmpty @Size(max = 256) List<@NotNull @Valid Part> parts) {
    public record Part(@Positive int partNumber, @NotBlank @Size(max = 256) String etag) {
    }
}
