package com.streamhub.video.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateVideo(@NotBlank @Size(max = 120) String title) {
}
