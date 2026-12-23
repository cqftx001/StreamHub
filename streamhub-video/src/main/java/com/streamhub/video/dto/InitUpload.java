package com.streamhub.video.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record InitUpload(@NotBlank @Pattern(regexp = "[a-fA-F0-9]{32}") String md5,
                         @Positive @Max(2147483648L) long size,
                         @NotBlank @Size(max = 120) String title) {
}
